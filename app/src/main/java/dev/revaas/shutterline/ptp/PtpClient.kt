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

class PtpException(message: String) : Exception(message)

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
    private var tid = 1

    /** Connects, runs the init handshake and opens a session. Throws [PtpException] on failure. */
    suspend fun open(connectTimeoutMs: Int = 8_000) = withContext(Dispatchers.IO) {
        val s = socketFactory.createSocket()
        s.connect(InetSocketAddress(host, port), connectTimeoutMs)
        s.tcpNoDelay = true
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
    }

    /** Reads a device property's raw value bytes. */
    suspend fun getPropValue(propCode: Int): ByteArray = withContext(Dispatchers.IO) {
        write(PtpPackets.command(PtpPackets.OP_GET_PROP_VALUE, nextTid(), intArrayOf(propCode)))
        var payload = ByteArray(0)
        var pkt = readPacket()
        if (PtpPackets.type(pkt) == PtpPackets.TYPE_DATA) {
            payload = PtpPackets.payload(pkt)
            pkt = readPacket() // the response that follows the data
        }
        if (PtpPackets.code(pkt) != PtpPackets.RC_OK) {
            throw PtpException("GetDevicePropValue 0x%04x failed (0x%04x)".format(propCode, PtpPackets.code(pkt)))
        }
        payload
    }

    /** Reads a property as a little-endian unsigned integer, or null if it could not be read. */
    suspend fun getPropUInt(propCode: Int): Int? =
        runCatching { PtpPackets.readUInt(getPropValue(propCode)) }.getOrNull()

    /** Reads the raw GetDeviceInfo payload (used to confirm the link). */
    suspend fun getDeviceInfo(): ByteArray = withContext(Dispatchers.IO) {
        write(PtpPackets.command(PtpPackets.OP_GET_DEVICE_INFO, nextTid()))
        var payload = ByteArray(0)
        var pkt = readPacket()
        if (PtpPackets.type(pkt) == PtpPackets.TYPE_DATA) {
            payload = PtpPackets.payload(pkt)
            pkt = readPacket()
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

    fun close() {
        runCatching { socket?.close() }
        socket = null
        input = null
        output = null
    }
}
