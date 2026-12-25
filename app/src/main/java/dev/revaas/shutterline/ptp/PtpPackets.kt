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
    const val OP_GET_STORAGE_IDS = 0x1004
    const val OP_GET_OBJECT_HANDLES = 0x1007
    const val OP_GET_OBJECT_INFO = 0x1008
    const val OP_GET_OBJECT = 0x1009
    const val OP_GET_PROP_VALUE = 0x1015
    const val OP_SET_PROP_VALUE = 0x1016

    /** Standard PTP InitiateOpenCapture — Fujifilm uses it to enter full remote mode. */
    const val OP_INITIATE_OPEN_CAPTURE = 0x101C

    /** Fujifilm's own "get all property descriptors" operation (its real device info over Wi-Fi). */
    const val OP_FUJI_PROP_DESCRIPTORS = 0x902B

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

    /** Little-endian value bytes for a SetDevicePropValue data phase. */
    fun valueBytes16(value: Int): ByteArray = byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte())
    fun valueBytes32(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(), ((value shr 24) and 0xFF).toByte(),
    )

    /**
     * Fujifilm's EventList (property 0xD212) payload: a u16 count then that many
     * {u16 property code, u32 value} records. The camera's current values for many
     * properties at once, including CameraState (0xDF00).
     */
    fun parseEvents(payload: ByteArray): LinkedHashMap<Int, Int> {
        val map = LinkedHashMap<Int, Int>()
        if (payload.size < 2) return map
        val count = u16(payload, 0)
        var off = 2
        repeat(count) {
            if (off + 6 > payload.size) return map
            map[u16(payload, off)] = u32(payload, off + 2)
            off += 6
        }
        return map
    }

    /**
     * A simple PTP array payload: a u32 count followed by that many u32 values. Used by
     * GetStorageIDs and GetObjectHandles.
     */
    fun parseUInt32Array(payload: ByteArray): List<Int> {
        if (payload.size < 4) return emptyList()
        val count = u32(payload, 0)
        val out = ArrayList<Int>(count.coerceAtMost((payload.size - 4) / 4))
        var off = 4
        repeat(count) {
            if (off + 4 > payload.size) return out
            out.add(u32(payload, off)); off += 4
        }
        return out
    }

    /** The few ObjectInfo fields we need to import a photo: its format, size and filename. */
    data class ObjectInfo(val format: Int, val sizeBytes: Long, val name: String) {
        /** Fujifilm photos are JPEG or RAF; associations (folders) and other formats are skipped. */
        val isImage: Boolean
            get() = name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS

        val mimeType: String
            get() = when (name.substringAfterLast('.', "").lowercase()) {
                "jpg", "jpeg" -> "image/jpeg"
                "raf" -> "image/x-fuji-raf"
                else -> "application/octet-stream"
            }
    }

    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "raf")

    /**
     * Parses a PTP ObjectInfo dataset. The fixed header is 52 bytes (StorageID, ObjectFormat,
     * ProtectionStatus, ObjectCompressedSize, thumb and image dimensions, parent, association,
     * sequence), then the Filename as a PTP string (a u8 character count including the NUL
     * terminator, then that many UTF-16LE code units). We only read format, size and filename.
     */
    fun parseObjectInfo(payload: ByteArray): ObjectInfo {
        if (payload.size < 53) return ObjectInfo(0, 0, "")
        val format = u16(payload, 4)
        val size = u32(payload, 8).toLong() and 0xFFFFFFFFL
        val nameLen = payload[52].toInt() and 0xFF // characters, including the NUL terminator
        val sb = StringBuilder()
        var off = 53
        for (i in 0 until nameLen) {
            if (off + 2 > payload.size) break
            val ch = u16(payload, off); off += 2
            if (ch == 0) break
            sb.append(ch.toChar())
        }
        return ObjectInfo(format, size, sb.toString())
    }

    /** Fujifilm's "RawConvProfile" property — one blob holding the whole recipe. */
    const val DPC_RECIPE_BLOB = 0xD185

    /** Field names for the 0xD185 recipe blob, indexed by position (the D185Props order). */
    val RECIPE_FIELD_NAMES = arrayOf(
        "shootingCondition", "fileType", "imageSize", "imageQuality", "exposureBias",
        "dynamicRange", "wideDRange", "filmSimulation", "grainEffectAndSize", "chromeEffect",
        "wbShootCond", "whiteBalanceMode", "wbShiftRedGreen", "wbShiftBlueYellow", "wbColorTemp",
        "highlightTone", "shadowTone", "color", "sharpness", "noiseReduction",
        "lensModulationOpt", "colorSpace", "blackImageTone", "unknown23", "colorChromeBlue",
        "monochromaticColorRG", "clarity", "unknown27", "unknown28",
    )

    /** One decoded field from the recipe blob: its index, name and raw u32 value. */
    data class RecipeField(val index: Int, val name: String, val value: Int)

    /**
     * Parses the 0xD185 recipe blob: a u16 field count at offset 0, an IOPCode string and
     * padding, then a packed array of u32 field values starting at offset 0x201. Returns one
     * entry per field, in index order.
     */
    fun parseRecipe(blob: ByteArray): List<RecipeField> {
        if (blob.size < 2) return emptyList()
        val count = u16(blob, 0)
        val out = ArrayList<RecipeField>(count)
        val base = 0x201
        for (i in 0 until count) {
            val off = base + i * 4
            val value = if (off + 4 <= blob.size) u32(blob, off) else 0
            val name = RECIPE_FIELD_NAMES.getOrElse(i) { "index$i" }
            out.add(RecipeField(i, name, value))
        }
        return out
    }

    /** One property descriptor from the 0x902B list: its code, data-type tag, current value and allowed values. */
    data class Descriptor(val code: Int, val type: Int, val current: Int?, val allowed: List<Int>)

    /**
     * Parses the 0x902B GetPropertyDescriptors payload: a u32 entry count then that many
     * variable-length records. Each record is a u32 length (covering the whole record), a
     * u16 code, a u16 type, a reserved byte, then — for 16-bit types (3, 4) — a u32 current
     * value, a reserved byte, a u16 item count and that many u16 allowed values; for the
     * 32-bit type (6) two u32 words, a reserved byte, a u16 item count and that many u32
     * allowed values. Unknown types are skipped using the record length.
     */
    fun parseDescriptors(payload: ByteArray): List<Descriptor> {
        if (payload.size < 4) return emptyList()
        val count = u32(payload, 0)
        val out = ArrayList<Descriptor>()
        var off = 4
        repeat(count) {
            val start = off
            if (off + 9 > payload.size) return out
            val length = u32(payload, off)
            val code = u16(payload, off + 4)
            val type = u16(payload, off + 6)
            off += 9 // length(4) + code(2) + type(2) + reserved(1)
            var current: Int? = null
            var items = 0
            when (type) {
                3, 4 -> {
                    if (off + 7 > payload.size) return out
                    current = u32(payload, off); off += 4
                    off += 1 // reserved
                    items = u16(payload, off); off += 2
                }
                6 -> {
                    if (off + 11 > payload.size) return out
                    current = u32(payload, off); off += 8 // current + a second u32 word
                    off += 1 // reserved
                    items = u16(payload, off); off += 2
                }
                else -> {
                    out.add(Descriptor(code, type, null, emptyList()))
                    if (length < 8 || start + length > payload.size) return out
                    off = start + length
                    return@repeat
                }
            }
            val allowed = ArrayList<Int>(items)
            for (i in 0 until items) {
                if (type == 6) {
                    if (off + 4 > payload.size) break
                    allowed.add(u32(payload, off)); off += 4
                } else {
                    if (off + 2 > payload.size) break
                    allowed.add(u16(payload, off)); off += 2
                }
            }
            out.add(Descriptor(code, type, current, allowed))
            if (length < 8 || start + length > payload.size) return out
            off = start + length
        }
        return out
    }
}
