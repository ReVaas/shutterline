package dev.revaas.shutterline.ptp

import dev.revaas.shutterline.profiles.CameraSettings
import dev.revaas.shutterline.profiles.Setting

/** The USB cable: whole transfers in and out. [read] returns an empty array for a zero-length packet. */
interface UsbPipe {
    val inPacketSize: Int
    fun write(bytes: ByteArray)
    fun read(): ByteArray
}

/**
 * Reads the camera's base recipe over USB (docs/PROTOCOL.md, "Recipe settings over USB").
 *
 * Read only: it can send just the four operations below, none of which change a setting. The
 * container layout is the same as over Wi-Fi, so [PtpPackets] builds and reads the packets.
 * Design informed by FujiKit's public example (MIT); our own code.
 */
class UsbRecipeReader(private val pipe: UsbPipe) {

    data class Recipe(val model: String, val firmware: String, val reading: LiveSettings.Reading)

    private class DeviceInfo(val properties: Set<Int>, val model: String, val firmware: String)
    private class Reply(val code: Int, val data: ByteArray)

    private var transaction = 0
    private var zeroPacketAllowed = false

    fun read(): Recipe {
        openSession()
        val info = parseDeviceInfo(request(PtpPackets.OP_GET_DEVICE_INFO).also { check(it, "GetDeviceInfo") }.data)
        val mode = if (USB_MODE in info.properties) readProperty(USB_MODE) else null
        if (mode != RAW_CONVERSION) {
            closeSession()
            throw PtpException(WRONG_MODE)
        }
        val entries = recipeSettings.map { setting ->
            val raw = if (setting.ptpCode in info.properties) readProperty(setting.ptpCode) else null
            LiveSettings.Entry(
                setting,
                hex = raw?.let { "0x%04X".format(it) } ?: "(not available)",
                available = raw != null,
                decoded = raw?.let { CameraCodec.fromCamera(setting, it) },
            )
        }
        closeSession()
        if (entries.none { it.available }) throw PtpException("The camera sent no recipe settings")
        return Recipe(info.model, info.firmware, LiveSettings.Reading(entries))
    }

    private fun openSession() {
        transaction = 0 // OpenSession is always transaction 0 over USB
        var reply = request(PtpPackets.OP_OPEN_SESSION, 1)
        if (reply.code == RC_SESSION_ALREADY_OPEN) {
            // Left over from an earlier connection. We hold the interface alone, so it is ours to close.
            request(OP_CLOSE_SESSION)
            transaction = 0
            reply = request(PtpPackets.OP_OPEN_SESSION, 1)
        }
        check(reply, "OpenSession")
    }

    /** Best effort: the reading is already complete, and unplugging ends the session anyway. */
    private fun closeSession() { runCatching { request(OP_CLOSE_SESSION) } }

    /** An unsigned 16-bit property, or null when the camera has no value for it. */
    private fun readProperty(code: Int): Int? {
        val reply = request(PtpPackets.OP_GET_PROP_VALUE, code)
        if (reply.code == RC_NOT_SUPPORTED || reply.code == RC_GENERAL_ERROR) return null
        check(reply, "Reading 0x%04X".format(code))
        if (reply.data.size != 2) throw PtpException("Reading 0x%04X returned %d bytes".format(code, reply.data.size))
        return PtpPackets.readUInt(reply.data)
    }

    private fun check(reply: Reply, what: String) {
        if (reply.code != PtpPackets.RC_OK) throw PtpException("%s failed (0x%04X)".format(what, reply.code))
    }

    private fun request(operation: Int, vararg params: Int): Reply {
        require(operation in READ_ONLY_OPERATIONS) { "Operation 0x%04X is not allowed".format(operation) }
        val id = transaction++
        pipe.write(PtpPackets.command(operation, id, params))
        var packet = readContainer(id)
        var data = ByteArray(0)
        if (PtpPackets.type(packet) == PtpPackets.TYPE_DATA) {
            if (PtpPackets.code(packet) != operation) throw PtpException("The camera answered a different request")
            data = PtpPackets.payload(packet)
            packet = readContainer(id)
        }
        if (PtpPackets.type(packet) != PtpPackets.TYPE_RESPONSE) throw PtpException("Unexpected USB reply from the camera")
        return Reply(PtpPackets.code(packet), data)
    }

    /** One container, which can span several transfers and be followed by a zero-length packet. */
    private fun readContainer(id: Int): ByteArray {
        var bytes = pipe.read()
        if (bytes.isEmpty() && zeroPacketAllowed) bytes = pipe.read()
        if (bytes.size < HEADER) throw PtpException("The camera sent an incomplete USB reply")
        val length = PtpPackets.readUInt(bytes)
        if (length !in HEADER..MAX_CONTAINER) throw PtpException("Bad USB reply length $length")
        while (bytes.size < length) {
            val more = pipe.read()
            if (more.isEmpty()) throw PtpException("The camera stopped in the middle of a reply")
            bytes += more
        }
        if (bytes.size != length) throw PtpException("The camera sent more data than expected")
        if (PtpPackets.tid(bytes) != id) throw PtpException("USB replies are out of step. Unplug the camera, plug it back in and try again")
        zeroPacketAllowed = length % pipe.inPacketSize == 0
        return bytes
    }

    /** Skips to the property list, then model and firmware. The serial number after them is not read. */
    private fun parseDeviceInfo(data: ByteArray): DeviceInfo {
        var at = 0
        fun take(count: Int): Int {
            if (count < 0 || count > data.size - at) throw PtpException("The camera sent incomplete device information")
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
        val READ_ONLY_OPERATIONS = setOf(
            PtpPackets.OP_GET_DEVICE_INFO, PtpPackets.OP_OPEN_SESSION, OP_CLOSE_SESSION, PtpPackets.OP_GET_PROP_VALUE,
        )

        /** Reads 6 in USB RAW CONV./BACKUP RESTORE mode; the card reader mode doesn't list it. */
        const val USB_MODE = 0xD16E
        const val RAW_CONVERSION = 6

        const val WRONG_MODE = "Unplug the camera and set its USB connection mode to USB RAW CONV./BACKUP RESTORE, " +
            "then plug it back in and try again"

        private const val RC_GENERAL_ERROR = 0x2002
        private const val RC_NOT_SUPPORTED = 0x200A
        private const val RC_SESSION_ALREADY_OPEN = 0x201E
        private const val HEADER = 12
        private const val MAX_CONTAINER = 64 * 1024

        /** Everything except exposure, which the camera doesn't offer over USB. */
        val recipeSettings: List<Setting> =
            CameraSettings.all.filter { it.group != CameraSettings.exposureCompensation.group }
    }
}
