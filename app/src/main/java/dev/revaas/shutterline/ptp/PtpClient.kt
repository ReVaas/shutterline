package dev.revaas.shutterline.ptp

import dev.revaas.shutterline.ConnectionLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.SocketFactory

open class PtpException(message: String) : Exception(message)

/**
 * A minimal PTP/IP client for the Fujifilm Wi-Fi protocol: connect, do the Fujifilm init,
 * open a session, and read device properties. Enough to read the camera's current settings;
 * writing (SET_PROP) and object transfer build on the same framing later.
 *
 * The socket is created from the Wi-Fi [SocketFactory] so it goes over the camera network.
 */
class PtpClient(
    private val socketFactory: SocketFactory,
    private val host: String = "192.168.0.1",
    private val port: Int = 55740,
    private val clientName: String = "Shutterline",
) {
    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var output: OutputStream? = null
    private var eventSocket: Socket? = null
    private val eventPort = 55741
    private var tid = 1

    /**
     * The camera's current property values, accumulated from the 0xD212 event list. That list is
     * a change queue: the first read after the session opens carries the full current state, and
     * later reads carry only what has changed, so we merge every read into this map.
     */
    private val liveValues = LinkedHashMap<Int, Int>()

    // Fujifilm device-property codes used for the remote-registration handshake.
    private val dpcEvents = 0xD212          // EventList: current values of many props at once
    private val dpcCameraState = 0xDF00     // CameraState (0 = waiting for the user to accept)
    private val dpcClientState = 0xDF01     // ClientState: the mode the client is asking for
    private val dpcRemoteVersion = 0xDF24
    private val dpcGalleryExVersion = 0xDF28 // RemotePhotoViewExVersion: read + echoed in gallery setup
    private val dpcUnknownDf2a = 0xDF2A      // read + echoed during the live-view switch
    private val fujiGalleryMode = 20        // ClientState: XApp image-view (gallery) mode
    private val fujiRemoteAccess = 6        // CameraState: full remote access
    private val fujiRemoteMode = 5          // ClientState: plain remote (no live-view streaming)
    private val fujiLiveViewMode = 22       // ClientState: the modern XApp live-view remote mode
    private val fujiRemoteVersion = 0x2000C
    // In its limited state the X-T50 exposes only a handful of properties (~6); full remote carries
    // the whole set (~27). This threshold separates the two and is the real "full remote" signal.
    private val FULL_REMOTE_MIN_PROPS = 15

    /**
     * Connects, runs the init handshake and opens a session. When [registerRemote] is true it also
     * drives the full remote-control promotion (for reading/writing settings); image import passes
     * false and uses the plain image-transfer session the camera is already in.
     */
    suspend fun open(registerRemote: Boolean = true, connectTimeoutMs: Int = 8_000) = withContext(Dispatchers.IO) {
        val s = socketFactory.createSocket()
        s.connect(InetSocketAddress(host, port), connectTimeoutMs)
        s.tcpNoDelay = true
        // Fail a stalled read in a few seconds instead of blocking until the camera drops the
        // whole connection (which would then break every later request with "broken pipe").
        s.soTimeout = 12_000
        socket = s
        input = DataInputStream(s.getInputStream())
        output = s.getOutputStream()
        ConnectionLog.add("camera PTP: connected, sending init")

        write(PtpPackets.initCommand(clientName))
        val initReply = readPacket()
        if (PtpPackets.isInitFail(initReply)) throw PtpException("camera refused the PTP init")
        ConnectionLog.add("camera PTP: init accepted")

        delay(80) // the camera needs a moment before it listens for OpenSession
        // OpenSession must use transaction id 1; operations then continue 2, 3, 4…
        val resp = sendCommandExpectResponse(PtpPackets.OP_OPEN_SESSION, 1, intArrayOf(1))
        if (PtpPackets.code(resp) != PtpPackets.RC_OK) {
            throw PtpException("OpenSession failed (0x%04x)".format(PtpPackets.code(resp)))
        }
        tid = 2
        ConnectionLog.add("camera PTP: session open")

        if (registerRemote) registerAsRemote()
    }

    /**
     * Enters full remote mode the way the modern Fujifilm app does over a wireless link. The
     * X-T50 stays in a limited state (and won't expose the recipe or the look settings) until it
     * is driven through the whole sequence: wait for access, enter the XApp gallery mode
     * (ClientState 0xDF01 = 20) and echo DF28, then switch gallery -> live view (write CameraState
     * 0xDF00 = 6, ClientState 0xDF01 = 22, echo DF2A). It is that switch that promotes the camera
     * to remote access. Finally InitiateOpenCapture and the event channel start the remote
     * sockets. Best-effort — a failure still leaves the always-available basics readable.
     */
    private suspend fun registerAsRemote() {
        val t0 = System.currentTimeMillis()
        fun since() = System.currentTimeMillis() - t0

        // The camera starts in a non-zero state (limited transfer), so the first read normally
        // reports access at once; this poll only matters if the camera is still waiting for the
        // user to accept the connection.
        val deadline = System.currentTimeMillis() + 8_000
        var granted = false
        while (System.currentTimeMillis() < deadline) {
            // The first read here carries the full current state; keep it rather than discard it.
            runCatching { refreshEvents() }
            val state = liveValues[dpcCameraState]
            if (state != null && state != 0) { granted = true; break }
            ConnectionLog.add("camera PTP: waiting for the camera to accept the connection")
            delay(300)
        }
        if (!granted) ConnectionLog.add("camera PTP: proceeding without an explicit accept")
        val tAccept = since()

        // Full remote = the camera exposes its whole property set (~27), not just the ~6 it shows
        // while limited. CameraState 0xDF00 reports remote access (6) almost immediately, but it is
        // not sufficient — the camera only publishes the full set once driven through XApp's exact
        // sequence, including the DF28 (gallery) and DF2A (live-view) read+echo steps. Removing those
        // reads (0.8.33–0.8.35) left the camera stuck at ~6 properties no matter how long we waited;
        // the one run that reached 27 (0.8.32) did them. So size is the real "full remote" signal.
        fun reachedFullRemote() = liveValues.size >= FULL_REMOTE_MIN_PROPS

        // Drive XApp's exact promotion sequence — this is what actually makes the camera publish its
        // full property set, so the read+echo steps are kept even though DF2A does not answer until
        // the camera has finished promoting (that read stalls to the socket timeout ~12 s, which is
        // also roughly how long the fill takes). Enter the gallery (DF01=20, echo DF28), switch to
        // live view (DF00=6, DF01=22, echo DF2A), set the remote version (DF24). Staying in live-view
        // mode (22) also matters for writes: plain remote mode (5) accepted SetDevicePropValue but
        // ignored it. The camera blanks its own screen in this mode.
        runCatching {
            setPropValue(dpcClientState, PtpPackets.valueBytes16(fujiGalleryMode))  // DF01 -> gallery
            refreshEvents()
            val df28 = getPropValue(dpcGalleryExVersion)                            // read DF28…
            if (df28.isNotEmpty()) setPropValue(dpcGalleryExVersion, df28)          // …and echo it back
            setPropValue(dpcCameraState, PtpPackets.valueBytes16(fujiRemoteAccess)) // DF00 -> remote access
            setPropValue(dpcClientState, PtpPackets.valueBytes16(fujiLiveViewMode)) // DF01 -> live-view remote
            val df2a = getPropValue(dpcUnknownDf2a)                                 // read DF2A (stalls until promoted)…
            if (df2a.isNotEmpty()) setPropValue(dpcUnknownDf2a, df2a)               // …and echo it back
            setPropValue(dpcRemoteVersion, PtpPackets.valueBytes32(fujiRemoteVersion)) // DF24 remote version
        }

        // The sequence above may abort partway (the DF2A read throws on timeout), and the full set
        // often finishes filling just after, so confirm with a short, gentle poll of the event list.
        val promoteDeadline = System.currentTimeMillis() + 6_000
        var polls = 0
        while (!reachedFullRemote() && System.currentTimeMillis() < promoteDeadline) {
            polls++
            runCatching { refreshEvents() }
            if (!reachedFullRemote()) delay(1_000)
        }
        val state = liveValues[dpcCameraState]
        if (reachedFullRemote()) {
            ConnectionLog.add(
                "camera PTP: entered remote mode (state=$state, ${liveValues.size} props) in ${since()}ms " +
                    "[accept ${tAccept}ms, $polls polls]",
            )
        } else {
            ConnectionLog.add(
                "camera PTP: did not reach full remote mode (state=$state, ${liveValues.size} props) after " +
                    "${since()}ms, $polls polls; only the basic settings will be available",
            )
        }
    }

    /**
     * Opens the camera's event channel (a second TCP connection on port 55741). Fujifilm does
     * not send an init packet on it — the bare connection is enough. We keep it open but do not
     * read it; the camera needs it connected to treat us as a full remote.
     */
    private fun openEventChannel() {
        val s = socketFactory.createSocket()
        s.connect(InetSocketAddress(host, eventPort), 4_000)
        s.tcpNoDelay = true
        eventSocket = s
        ConnectionLog.add("camera PTP: event channel connected")
    }

    // ---- Image import (plain PTP object transfer) -------------------------------

    /** Storage IDs on the camera (usually one SD card). */
    suspend fun getStorageIds(): List<Int> =
        PtpPackets.parseUInt32Array(readDataOp(PtpPackets.OP_GET_STORAGE_IDS, IntArray(0)))

    /** Object handles for every object on [storageId] (format 0 = all, association 0 = all objects). */
    suspend fun getObjectHandles(storageId: Int): List<Int> =
        PtpPackets.parseUInt32Array(readDataOp(PtpPackets.OP_GET_OBJECT_HANDLES, intArrayOf(storageId, 0, 0)))

    /** Metadata (format, size, filename) for one object. */
    suspend fun getObjectInfo(handle: Int): PtpPackets.ObjectInfo =
        PtpPackets.parseObjectInfo(readDataOp(PtpPackets.OP_GET_OBJECT_INFO, intArrayOf(handle)))

    /**
     * Streams one object's bytes straight to [out] without holding the whole file in memory: reads
     * each data packet's header, copies its body to the stream in chunks, and stops at the response.
     * Returns the number of bytes written.
     */
    suspend fun streamObject(handle: Int, out: java.io.OutputStream): Long = withContext(Dispatchers.IO) {
        val ins = input ?: throw PtpException("not connected")
        write(PtpPackets.command(PtpPackets.OP_GET_OBJECT, nextTid(), intArrayOf(handle)))
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val head = readFully(ins, 12) // u32 length, u16 type, u16 code, u32 tid
            val len = (head[0].toInt() and 0xFF) or ((head[1].toInt() and 0xFF) shl 8) or
                ((head[2].toInt() and 0xFF) shl 16) or ((head[3].toInt() and 0xFF) shl 24)
            val type = (head[4].toInt() and 0xFF) or ((head[5].toInt() and 0xFF) shl 8)
            val code = (head[6].toInt() and 0xFF) or ((head[7].toInt() and 0xFF) shl 8)
            if (len < 12 || len > 0x7FFF_FFF0) throw PtpException("bad PTP packet length $len")
            var remaining = len - 12
            if (type == PtpPackets.TYPE_DATA) {
                while (remaining > 0) {
                    val n = ins.read(buf, 0, minOf(buf.size, remaining))
                    if (n < 0) throw PtpException("the camera closed the connection during transfer")
                    out.write(buf, 0, n)
                    total += n
                    remaining -= n
                }
            } else {
                if (remaining > 0) readFully(ins, remaining) // drain any response params
                if (type == PtpPackets.TYPE_RESPONSE) {
                    if (code != PtpPackets.RC_OK) throw PtpException("GetObject failed (0x%04x)".format(code))
                    break
                }
            }
        }
        total
    }

    /** Reads a device property's raw value bytes. */
    suspend fun getPropValue(propCode: Int): ByteArray =
        readDataOp(PtpPackets.OP_GET_PROP_VALUE, intArrayOf(propCode))

    /** Reads a property as a little-endian unsigned integer, or null if it could not be read. */
    suspend fun getPropUInt(propCode: Int): Int? =
        runCatching { PtpPackets.readUInt(getPropValue(propCode)) }.getOrNull()

    /** Reads the 0xD212 event list and merges any changes into the accumulated current values. */
    private suspend fun refreshEvents() {
        liveValues.putAll(PtpPackets.parseEvents(readDataOp(PtpPackets.OP_GET_PROP_VALUE, intArrayOf(dpcEvents))))
    }

    /**
     * The camera's current property values (code -> value), accumulated from the 0xD212 event
     * list since the session opened. Refreshes once more to fold in any recent changes.
     */
    suspend fun getEvents(): Map<Int, Int> {
        runCatching { refreshEvents() }
        return LinkedHashMap(liveValues)
    }

    /**
     * Fujifilm's property descriptors (op 0x902B): supported codes, current values and allowed
     * values. NOTE: the X-T50 does not answer this and drops the connection — use [getEvents]
     * for current values instead. Kept for other bodies / future use.
     */
    suspend fun getPropDescriptors(): List<PtpPackets.Descriptor> =
        PtpPackets.parseDescriptors(readDataOp(PtpPackets.OP_FUJI_PROP_DESCRIPTORS, IntArray(0)))

    /** Sets a device property. The value bytes form the data phase; command and data share one tid. */
    suspend fun setPropValue(propCode: Int, value: ByteArray): Unit = withContext(Dispatchers.IO) {
        val t = nextTid()
        write(PtpPackets.command(PtpPackets.OP_SET_PROP_VALUE, t, intArrayOf(propCode)))
        write(PtpPackets.data(PtpPackets.OP_SET_PROP_VALUE, t, value))
        var pkt = readPacket()
        if (PtpPackets.type(pkt) == PtpPackets.TYPE_DATA) pkt = readPacket()
        if (PtpPackets.code(pkt) != PtpPackets.RC_OK) {
            throw PtpException("SetDevicePropValue 0x%04x failed (0x%04x)".format(propCode, PtpPackets.code(pkt)))
        }
    }

    /** Runs an operation that returns a data phase and the raw payload bytes (empty if none). */
    private suspend fun readDataOp(opCode: Int, params: IntArray): ByteArray = withContext(Dispatchers.IO) {
        write(PtpPackets.command(opCode, nextTid(), params))
        var payload = ByteArray(0)
        var pkt = readPacket()
        // A data phase may arrive as more than one packet; collect them until the response.
        while (PtpPackets.type(pkt) == PtpPackets.TYPE_DATA) {
            payload += PtpPackets.payload(pkt)
            pkt = readPacket()
        }
        if (PtpPackets.code(pkt) != PtpPackets.RC_OK) {
            throw PtpException("operation 0x%04x failed (0x%04x)".format(opCode, PtpPackets.code(pkt)))
        }
        payload
    }

    /** Post-increment transaction id: returns the current value, then advances. */
    private fun nextTid(): Int = tid.also { tid++ }

    private suspend fun sendCommandExpectResponse(code: Int, transactionId: Int, params: IntArray): ByteArray {
        write(PtpPackets.command(code, transactionId, params))
        var pkt = readPacket()
        // Skip a data phase if the camera sends one before the response.
        if (PtpPackets.type(pkt) == PtpPackets.TYPE_DATA) pkt = readPacket()
        return pkt
    }

    private fun write(bytes: ByteArray) {
        val out = output ?: throw PtpException("not connected")
        out.write(bytes)
        out.flush()
    }

    /** Reads one packet: a 4-byte little-endian length, then the rest of that length. */
    private fun readPacket(): ByteArray {
        val ins = input ?: throw PtpException("not connected")
        val head = readFully(ins, 4)
        val len = (head[0].toInt() and 0xFF) or ((head[1].toInt() and 0xFF) shl 8) or
            ((head[2].toInt() and 0xFF) shl 16) or ((head[3].toInt() and 0xFF) shl 24)
        if (len < 4 || len > 8_000_000) throw PtpException("bad PTP packet length $len")
        val rest = readFully(ins, len - 4)
        return head + rest
    }

    private fun readFully(ins: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = ins.read(buf, read, count - read)
            if (n < 0) throw PtpException("the camera closed the connection")
            read += n
        }
        return buf
    }

    /**
     * True while the socket is connected and usable, so a single shared client can be reused by
     * the next operation instead of tearing down and re-doing the whole Wi-Fi hand-off. This is a
     * cheap liveness check, not a guarantee: a request may still fail on a half-dead socket, in
     * which case the caller rebuilds the transport.
     */
    fun isHealthy(): Boolean {
        val s = socket ?: return false
        return s.isConnected && !s.isClosed && !s.isInputShutdown && !s.isOutputShutdown
    }

    fun close() {
        runCatching { eventSocket?.close() }
        runCatching { socket?.close() }
        socket = null
        eventSocket = null
        input = null
        output = null
    }
}
