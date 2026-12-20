package dev.revaas.shutterline.profiles

import java.util.UUID

/**
 * A named set of camera settings. [values] maps a setting id to its chosen value; any setting
 * not present falls back to the catalogue default. Unknown ids and out-of-range values are
 * ignored when reading, so a profile stays usable as the schema grows.
 */
data class Profile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val note: String = "",
    val values: Map<String, Int> = emptyMap(),
) {
    /** The value for [settingId], validated, or the catalogue default. */
    fun valueOf(settingId: String): Int {
        val setting = CameraSettings.byId[settingId] ?: return 0
        val v = values[settingId]
        return if (v != null && setting.isValid(v)) v else when (setting) {
            is EnumSetting -> setting.default
            is RangeSetting -> setting.defaultValue
            is RawSetting -> 0
        }
    }

    /** Human-readable "Label: value" lines for the whole profile. */
    fun describe(): List<String> = CameraSettings.all.map { s -> "${s.label}: ${s.describe(valueOf(s.id))}" }

    /** A short one-line summary of the most telling settings. */
    fun summary(): String = listOf(
        CameraSettings.filmSimulation, CameraSettings.dynamicRange, CameraSettings.whiteBalance,
    ).joinToString(" · ") { it.describe(valueOf(it.id)) }

    /** A copy with one setting changed (ignored if invalid). */
    fun with(settingId: String, value: Int): Profile {
        val setting = CameraSettings.byId[settingId] ?: return this
        if (!setting.isValid(value)) return this
        return copy(values = values + (settingId to value))
    }

    companion object {
        fun new(name: String): Profile = Profile(name = name, values = CameraSettings.defaults())
    }
}
