package dev.revaas.shutterline.ptp

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

/** The USB cable: whole transfers in and out. [read] returns an empty array for a zero-length packet. */
interface UsbPipe {
    fun write(bytes: ByteArray)
    fun read(): ByteArray
}

/** The camera answered, but not with OK. The connection is still usable. */
class PtpResponseException(val code: Int, what: String) : PtpException("%s failed (0x%04X)".format(what, code))

/**
 * One PTP session over USB. The container layout is the same as over Wi-Fi, so [PtpPackets] builds
 * and reads the headers. It can send only [READ_ONLY_OPERATIONS]: nothing that changes a setting,
 * takes a photo, or writes to or deletes from the card. Not thread-safe.
 *
 * Design informed by FujiKit's public example (MIT); our own code.
 */
class UsbPtpSession(private val pipe: UsbPipe) {

    class DeviceInfo(val properties: Set<Int>, val model: String, val firmware: String)
    private class Header(val dataLength: Long, val type: Int, val code: Int)

    private var transaction = 0
    private var received = ByteArray(0)
    private var position = 0

    fun open() {
        transaction = 0 // OpenSession is always transaction 0 over USB
        try {
            request(PtpPackets.OP_OPEN_SESSION, 1)
        } catch (e: PtpResponseException) {
            if (e.code != RC_SESSION_ALREADY_OPEN) throw e
            // Left over from an earlier connection. We hold the interface alone, so it is ours to close.
            close()
            transaction = 0
            request(PtpPackets.OP_OPEN_SESSION, 1)
        }
    }

    /** Best effort: unplugging ends the session anyway. */
    fun close() { runCatching { request(OP_CLOSE_SESSION) } }

    /** Sends [operation] and returns the data the camera sent with its OK, if any. */
    fun request(operation: Int, vararg params: Int): ByteArray =
        ByteArrayOutputStream().also { exchange(operation, params, it, MAX_IN_MEMORY) {} }.toByteArray()

    /** Like [request], for data too large for memory: writes it to [out] and reports the bytes so far. */
    fun stream(operation: Int, vararg params: Int, out: OutputStream, onBytes: (Long) -> Unit) =
        exchange(operation, params, out, Long.MAX_VALUE, onBytes)

    private fun exchange(operation: Int, params: IntArray, out: OutputStream, limit: Long, onBytes: (Long) -> Unit) {
        require(operation in READ_ONLY_OPERATIONS) { "Operation 0x%04X is not allowed".format(operation) }
        val id = transaction++
        pipe.write(PtpPackets.command(operation, id, params))
        var header = readHeader(id)
        var writeError: IOException? = null
        if (header.type == PtpPackets.TYPE_DATA) {
            if (header.code != operation) throw PtpException("The camera answered a different request")
            if (header.dataLength > limit) throw PtpException("The camera sent more data than expected")
            var left = header.dataLength
            while (left > 0) {
                fill()
                val count = minOf(left, (received.size - position).toLong()).toInt()
                // If saving fails (a full phone, say), still take the rest so the next request works.
                if (writeError == null) try { out.write(received, position, count) } catch (e: IOException) { writeError = e }
                position += count
                left -= count
                onBytes(header.dataLength - left)
            }
            header = readHeader(id)
        }
        if (header.type != PtpPackets.TYPE_RESPONSE || header.dataLength > MAX_RESPONSE) {
            throw PtpException("Unexpected USB reply from the camera")
        }
        repeat(header.dataLength.toInt()) { fill(); position++ }
        if (header.code != PtpPackets.RC_OK) throw PtpResponseException(header.code, "Camera request 0x%04X".format(operation))
        writeError?.let { throw it }
    }

    private fun readHeader(id: Int): Header {
        // A zero-length packet can follow a reply that exactly filled its last packet.
        if (position == received.size) pipe.read().let { received = if (it.isEmpty()) pipe.read() else it; position = 0 }
        val header = ByteArray(HEADER) { fill(); received[position++] }
        val length = PtpPackets.readUInt(header).toLong() and 0xFFFFFFFFL
        if (length < HEADER || length == 0xFFFFFFFFL) throw PtpException("Bad USB reply length $length")
        if (PtpPackets.tid(header) != id) throw PtpException("USB replies are out of step. Unplug the camera, plug it back in and try again")
        return Header(length - HEADER, PtpPackets.type(header), PtpPackets.code(header))
    }

    private fun fill() {
        if (position < received.size) return
        received = pipe.read()
        position = 0
        if (received.isEmpty()) throw PtpException("The camera stopped in the middle of a reply")
    }

    /** Properties, model and firmware. The serial number after them is not read. */
    fun deviceInfo(): DeviceInfo {
        val data = request(PtpPackets.OP_GET_DEVICE_INFO)
        var at = 0
        fun take(count: Int): Int {
            if (count > data.size - at) throw PtpException("The camera sent incomplete device information")
            return at.also { at += count }
        }
        fun u8() = data[take(1)].toInt() and 0xFF
        fun u16() = u8() or (u8() shl 8)
        fun u32() = u16() or (u16() shl 16)
        fun string() = String(CharArray(u8()) { u16().toChar() }).trimEnd('\u0000')
        fun codes(): List<Int> {
            val count = u32()
            if (count !in 0..(data.size - at) / 2) throw PtpException("The camera sent incomplete device information")
            return List(count) { u16() }
        }
        take(8) // standard version, vendor extension id and version
        string() // vendor extension
        take(2) // functional mode
        codes() // operations
        codes() // events
        val properties = codes().toSet()
        codes() // capture formats
        codes() // image formats
        string() // manufacturer
        return DeviceInfo(properties, model = string(), firmware = string())
    }

    companion object {
        const val OP_CLOSE_SESSION = 0x1003
        const val OP_GET_THUMB = 0x100A
        const val OP_GET_PARTIAL_OBJECT = 0x101B
        const val RC_SESSION_ALREADY_OPEN = 0x201E
        val READ_ONLY_OPERATIONS = setOf(
            PtpPackets.OP_GET_DEVICE_INFO, PtpPackets.OP_OPEN_SESSION, OP_CLOSE_SESSION, PtpPackets.OP_GET_PROP_VALUE,
            PtpPackets.OP_GET_STORAGE_IDS, PtpPackets.OP_GET_OBJECT_HANDLES, PtpPackets.OP_GET_OBJECT_INFO,
            PtpPackets.OP_GET_OBJECT, OP_GET_THUMB, OP_GET_PARTIAL_OBJECT,
        )
        private const val HEADER = 12
        private const val MAX_RESPONSE = 20
        private const val MAX_IN_MEMORY = 4L * 1024 * 1024
    }
}
