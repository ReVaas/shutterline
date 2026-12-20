package dev.revaas.shutterline.ptp

import dev.revaas.shutterline.ConnectionLog
import dev.revaas.shutterline.profiles.CameraSettings
import dev.revaas.shutterline.profiles.EnumSetting
import dev.revaas.shutterline.profiles.RangeSetting
import dev.revaas.shutterline.profiles.RawSetting
import dev.revaas.shutterline.profiles.Setting

/**
 * Reads the camera's current settings over PTP and maps them to our schema.
 *
 * A setting is "decoded" when the camera's raw value matches an allowed value in our schema
 * (true for film simulation, white balance, exposure compensation and the like). The camera
 * returns an all-0xFF value for settings it won't report in the current mode (and for some
 * "Auto" states); those are treated as unavailable rather than guessed at. Each setting's raw
 * bytes are kept so the remaining encodings can be worked out.
 */
object LiveSettings {

    data class Entry(
        val setting: Setting,
        val hex: String,
        val available: Boolean,
        val decoded: Int?,
    )

    data class Reading(val entries: List<Entry>, val firstError: String? = null) {
        /** Setting id -> value, for settings decoded into the schema. */
        val decoded: Map<String, Int> get() = entries.mapNotNull { e -> e.decoded?.let { e.setting.id to it } }.toMap()
    }

    /** Decides whether a raw PTP value fits a setting directly. */
    fun decode(setting: Setting, rawValue: Int): Int? = when (setting) {
        is EnumSetting -> if (setting.options.any { it.code == rawValue }) rawValue else null
        is RangeSetting -> if (rawValue in setting.min..setting.max) rawValue else null
        is RawSetting -> rawValue
    }

    private fun hex(bytes: ByteArray): String =
        if (bytes.isEmpty()) "(empty)" else bytes.joinToString(" ") { "%02x".format(it) }

    /**
     * Reads every schema setting from the camera. Each setting is read directly
     * (GetDevicePropValue); when the camera returns no bytes for it, we fall back to its value in
     * the bulk event snapshot (0xD212), where the "look" settings that aren't individually
     * readable do appear. An empty direct read with no event value means the setting is
     * unavailable; a value is decoded only when it matches an allowed value in our schema.
     */
    suspend fun read(client: PtpClient): Reading {
        val events = runCatching { client.getEvents() }.getOrDefault(emptyMap())
        val entries = mutableListOf<Entry>()
        var firstError: String? = null
        for (setting in CameraSettings.all) {
            val bytes = try {
                client.getPropValue(setting.ptpCode)
            } catch (e: Exception) {
                if (firstError == null) firstError = "%s 0x%04X: %s".format(setting.id, setting.ptpCode, e.message)
                null
            }
            val entry = when {
                bytes != null && bytes.isNotEmpty() -> {
                    val value = PtpPackets.readUInt(bytes)
                    Entry(setting, hex(bytes), available = true, decoded = decode(setting, value))
                }
                events.containsKey(setting.ptpCode) -> {
                    val value = events.getValue(setting.ptpCode)
                    Entry(setting, "event 0x%08X".format(value), available = true, decoded = decode(setting, value))
                }
                else -> Entry(setting, if (bytes == null) "(error)" else "(empty)", available = false, decoded = null)
            }
            entries.add(entry)
        }
        if (entries.all { it.decoded == null } && firstError != null) {
            ConnectionLog.add("no settings read; first error: $firstError")
        }
        return Reading(entries, firstError)
    }
}
