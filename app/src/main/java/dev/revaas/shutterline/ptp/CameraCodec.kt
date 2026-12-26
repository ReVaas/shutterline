package dev.revaas.shutterline.ptp

import dev.revaas.shutterline.profiles.CameraSettings
import dev.revaas.shutterline.profiles.EnumSetting
import dev.revaas.shutterline.profiles.RangeSetting
import dev.revaas.shutterline.profiles.RawSetting
import dev.revaas.shutterline.profiles.Setting

/**
 * Translates between the values a profile stores and the codes the camera uses. Saved profiles
 * keep their own values, so correcting a camera code here never changes a saved profile.
 *
 * Codes marked "read" were matched to the X-T50's own menus over USB (firmware 1.32,
 * docs/PROTOCOL.md). The others come from public documentation and still need a check.
 */
object CameraCodec {

    /** Settings the camera sends as ten times the menu number, as a signed 16-bit value. */
    private val timesTen = setOf(
        CameraSettings.highlightTone.id, CameraSettings.shadowTone.id, CameraSettings.color.id,
        CameraSettings.sharpness.id, CameraSettings.clarity.id,
    )

    /** Sent as the menu number itself, signed 16-bit (documented, not read yet). */
    private val signed = setOf(CameraSettings.wbShiftRed.id, CameraSettings.wbShiftBlue.id)

    /** Profile value to camera code. */
    private val tables: Map<String, Map<Int, Int>> = mapOf(
        // Strength and size share one code. Read: off = 6, weak/large = 4.
        CameraSettings.grain.id to mapOf(0 to 6, 1 to 2, 2 to 3, 3 to 4, 4 to 5),
        // Read: off = 1, strong = 3, for both.
        CameraSettings.colorChrome.id to mapOf(0 to 1, 1 to 2, 2 to 3),
        CameraSettings.colorChromeFxBlue.id to mapOf(0 to 1, 1 to 2, 2 to 3),
        // Read: 0 = 0x2000, -2 = 0x4000. The order is irregular, so it can't be calculated.
        CameraSettings.highIsoNr.id to mapOf(
            4 to 0x5000, 3 to 0x6000, 2 to 0x0000, 1 to 0x1000, 0 to 0x2000,
            -1 to 0x3000, -2 to 0x4000, -3 to 0x7000, -4 to 0x8000,
        ),
    )

    /** Other camera codes with the same meaning: grain off can differ by the last size used. */
    private val aliases: Map<String, Map<Int, Int>> = mapOf(
        CameraSettings.grain.id to mapOf(1 to 0, 7 to 0),
    )

    private val reversed = tables.mapValues { (id, table) ->
        table.entries.associate { (value, code) -> code to value } + aliases[id].orEmpty()
    }

    /** The profile value for a camera code, or null if we can't represent it (e.g. half steps). */
    fun fromCamera(setting: Setting, raw: Int): Int? {
        reversed[setting.id]?.let { return it[raw and 0xFFFF] }
        val value = when (setting.id) {
            in timesTen -> raw.toShort().toInt().let { if (it % 10 == 0) it / 10 else return null }
            in signed -> raw.toShort().toInt()
            else -> raw
        }
        return when (setting) {
            is EnumSetting, is RangeSetting -> value.takeIf(setting::isValid)
            is RawSetting -> value
        }
    }

    /** The camera code for a profile value. */
    fun toCamera(setting: Setting, value: Int): Int {
        tables[setting.id]?.let { return requireNotNull(it[value]) { "No camera code for ${setting.label} $value" } }
        return if (setting.id in timesTen) value * 10 else value
    }
}
