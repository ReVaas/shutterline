package dev.revaas.shutterline.ptp

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Fujifilm PTP/IP wire format over Wi-Fi (port 55740). All little-endian. A packet is a
 * u32 total length, a u16 type, a u16 operation code, a u32 transaction id, then params or
 * payload. The first packet is Fujifilm's own 82-byte init, not standard PTP/IP.
 *
 * Reimplemented from public documentation (libfuji, fuji-bridge; both MIT); our own code.
 */
object PtpPackets {
    /** Fujifilm Wi-Fi init version word, written before the client GUID. */
    const val VERSION = 0x8F53E4F2.toInt()

    // Packet types.
    const val TYPE_COMMAND = 1
    const val TYPE_DATA = 2
    const val TYPE_RESPONSE = 3

    // Operation codes.
    const val OP_GET_DEVICE_INFO = 0x1001
    const val OP_OPEN_SESSION = 0x1002
    const val OP_GET_PROP_VALUE = 0x1015
    const val OP_SET_PROP_VALUE = 0x1016

    /** Response code meaning success. */
    const val RC_OK = 0x2001

    private fun le(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    /** The 82-byte Fujifilm init command carrying a fixed client GUID and a UTF-16 name. */
    fun initCommand(name: String): ByteArray = le(82).apply {
        putInt(0x52)          // total length (82)
        putInt(1)             // packet type (command)
        putInt(VERSION)       // Fujifilm version word
        putInt(0x5D48A5AD)    // fixed client GUID (constant, not device-specific)
        putInt(0x0B7FB287)
        putInt(0xD0DED5D3.toInt())
        putInt(0)
        // name as UTF-16LE from offset 28, truncated to fit.
        var offset = 28
        for (ch in name) {
            if (offset + 4 > 82) break
            putShort(offset, ch.code.toShort())
            offset += 2
        }
    }.array()

    /** A command packet: type 1, with optional u32 params. */
    fun command(code: Int, tid: Int, params: IntArray = IntArray(0)): ByteArray {
        val len = 12 + params.size * 4
        return le(len).apply {
            putInt(len)
            putShort(TYPE_COMMAND.toShort())
            putShort(code.toShort())
            putInt(tid)
            params.forEach { putInt(it) }
        }.array()
    }

    /** A data packet: type 2, carrying a payload. */
    fun data(code: Int, tid: Int, payload: ByteArray): ByteArray {
        val len = 12 + payload.size
        return le(len).apply {
            putInt(len)
            putShort(TYPE_DATA.toShort())
            putShort(code.toShort())
            putInt(tid)
            put(payload)
        }.array()
    }

    private fun u16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, at: Int) =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or
            ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)

    fun type(packet: ByteArray): Int = if (packet.size >= 6) u16(packet, 4) else 0
    fun code(packet: ByteArray): Int = if (packet.size >= 8) u16(packet, 6) else 0
    fun tid(packet: ByteArray): Int = if (packet.size >= 12) u32(packet, 8) else 0
    fun payload(packet: ByteArray): ByteArray = if (packet.size > 12) packet.copyOfRange(12, packet.size) else ByteArray(0)

    /** The init reply is a failure when its type word (u32 at offset 4) is 5. */
    fun isInitFail(reply: ByteArray): Boolean = reply.size >= 8 && u32(reply, 4) == 5

    /** Reads a little-endian unsigned value of 1, 2 or 4 bytes from the start of a payload. */
    fun readUInt(payload: ByteArray): Int = when {
        payload.size >= 4 -> u32(payload, 0)
        payload.size >= 2 -> u16(payload, 0)
        payload.size >= 1 -> payload[0].toInt() and 0xFF
        else -> -1
    }
}
