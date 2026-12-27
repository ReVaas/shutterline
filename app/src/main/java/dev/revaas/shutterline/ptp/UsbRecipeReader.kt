package dev.revaas.shutterline.ptp

import dev.revaas.shutterline.profiles.CameraSettings
import dev.revaas.shutterline.profiles.Setting

/** Reads the camera's base recipe over USB (docs/PROTOCOL.md, "Recipe settings over USB"). Read only. */
class UsbRecipeReader(pipe: UsbPipe) {

    data class Recipe(val model: String, val firmware: String, val reading: LiveSettings.Reading)

    private val session = UsbPtpSession(pipe)

    fun read(): Recipe {
        session.open()
        val info = session.deviceInfo()
        val mode = if (USB_MODE in info.properties) readProperty(USB_MODE) else null
        if (mode != RAW_CONVERSION) {
            session.close()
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
        session.close()
        if (entries.none { it.available }) throw PtpException("The camera sent no recipe settings")
        return Recipe(info.model, info.firmware, LiveSettings.Reading(entries))
    }

    /** An unsigned 16-bit property, or null when the camera has no value for it. */
    private fun readProperty(code: Int): Int? {
        val data = try {
            session.request(PtpPackets.OP_GET_PROP_VALUE, code)
        } catch (e: PtpResponseException) {
            if (e.code == RC_NOT_SUPPORTED || e.code == RC_GENERAL_ERROR) return null
            throw e
        }
        if (data.size != 2) throw PtpException("Reading 0x%04X returned %d bytes".format(code, data.size))
        return PtpPackets.readUInt(data)
    }

    companion object {
        /** Reads 6 in USB RAW CONV./BACKUP RESTORE mode; the card reader mode doesn't list it. */
        const val USB_MODE = 0xD16E
        const val RAW_CONVERSION = 6

        const val WRONG_MODE = "Unplug the camera and set its USB connection mode to USB RAW CONV./BACKUP RESTORE, " +
            "then plug it back in and try again"

        private const val RC_GENERAL_ERROR = 0x2002
        private const val RC_NOT_SUPPORTED = 0x200A

        /** Everything except exposure, which the camera doesn't offer over USB. */
        val recipeSettings: List<Setting> =
            CameraSettings.all.filter { it.group != CameraSettings.exposureCompensation.group }
    }
}
