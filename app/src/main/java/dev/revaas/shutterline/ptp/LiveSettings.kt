package dev.revaas.shutterline.ptp

import dev.revaas.shutterline.ConnectionLog
import dev.revaas.shutterline.profiles.CameraSettings
import dev.revaas.shutterline.profiles.EnumSetting
import dev.revaas.shutterline.profiles.RangeSetting
import dev.revaas.shutterline.profiles.Setting

/**
 * Reads the camera's current settings over PTP and maps them to our schema.
 *
 * A setting is "decoded" when the camera's raw value matches an allowed value in our schema
 * (true for the enums whose option codes are the PTP values, such as film simulation, white
 * balance and dynamic range). Settings whose camera encoding we haven't mapped yet (several
 * tone and detail ranges use scaled codes) come back "raw" so we can map them over time
 * without blocking the ones that already work.
 */
object LiveSettings {

    data class Reading(
        /** Setting id -> value, for settings we could decode into the schema. */
        val decoded: Map<String, Int>,
        /** Setting id -> raw camera value, for settings not yet mapped. */
        val raw: Map<String, Int>,
        /** The first read error, if nothing read, for diagnostics. */
        val firstError: String? = null,
    )

    /** Decides whether a raw PTP value fits a setting directly. */
    fun decode(setting: Setting, rawValue: Int): Int? = when (setting) {
        is EnumSetting -> if (setting.options.any { it.code == rawValue }) rawValue else null
        is RangeSetting -> if (rawValue in setting.min..setting.max) rawValue else null
    }

    /** Reads every schema setting from the camera, decoding what it can. */
    suspend fun read(client: PtpClient): Reading {
        val decoded = linkedMapOf<String, Int>()
        val raw = linkedMapOf<String, Int>()
        var firstError: String? = null
        for (setting in CameraSettings.all) {
            val value = try {
                PtpPackets.readUInt(client.getPropValue(setting.ptpCode))
            } catch (e: Exception) {
                if (firstError == null) firstError = "%s 0x%04X: %s".format(setting.id, setting.ptpCode, e.message)
                continue
            }
            val mapped = decode(setting, value)
            if (mapped != null) decoded[setting.id] = mapped else raw[setting.id] = value
        }
        if (decoded.isEmpty() && raw.isEmpty() && firstError != null) {
            ConnectionLog.add("no settings read; first error: $firstError")
        }
        return Reading(decoded, raw, firstError)
    }
}
