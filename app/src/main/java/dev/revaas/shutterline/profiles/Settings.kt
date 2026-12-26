package dev.revaas.shutterline.profiles

/**
 * The catalogue of X-T50 look and exposure settings a profile can hold, and their allowed
 * values. Each setting carries the live PTP property code it maps to, so applying a profile
 * over Wi-Fi later is a direct lookup. Codes and value tables come from public documentation
 * (FujiKit, libgphoto2); our own encoding.
 *
 * Values in a profile are integers: for an [EnumSetting] the chosen option's [Option.code],
 * for a [RangeSetting] the integer step. The X-T50 confirms or refines these when we can read
 * its properties over PTP; until then they are the documented defaults.
 */
sealed interface Setting {
    val id: String
    val label: String
    val group: String
    /** PTP "live" device-property code (hex), for applying over Wi-Fi later. */
    val ptpCode: Int
    fun isValid(value: Int): Boolean
    fun describe(value: Int): String
}

data class Option(val code: Int, val label: String)

data class EnumSetting(
    override val id: String,
    override val label: String,
    override val group: String,
    override val ptpCode: Int,
    val options: List<Option>,
) : Setting {
    override fun isValid(value: Int) = options.any { it.code == value }
    override fun describe(value: Int) = options.firstOrNull { it.code == value }?.label ?: "?"
    val default: Int get() = options.first().code
}

data class RangeSetting(
    override val id: String,
    override val label: String,
    override val group: String,
    override val ptpCode: Int,
    val min: Int,
    val max: Int,
    val defaultValue: Int = 0,
    val suffix: String = "",
) : Setting {
    override fun isValid(value: Int) = value in min..max
    override fun describe(value: Int) = (if (value > 0) "+$value" else "$value") + suffix
}

/**
 * A setting whose value encoding we have not mapped yet (e.g. shutter speed, aperture): it reads
 * and reports the camera's raw value so the encoding can be worked out, and accepts any value.
 */
data class RawSetting(
    override val id: String,
    override val label: String,
    override val group: String,
    override val ptpCode: Int,
    /** Optional friendly formatter for the raw value; defaults to decimal + hex. */
    val format: ((Int) -> String)? = null,
) : Setting {
    override fun isValid(value: Int) = true
    override fun describe(value: Int) = format?.invoke(value) ?: "%d (0x%X)".format(value, value)
}

object CameraSettings {

    private fun offWeakStrong(id: String, label: String, group: String, ptp: Int) = EnumSetting(
        id, label, group, ptp,
        listOf(Option(0, "Off"), Option(1, "Weak"), Option(2, "Strong")),
    )

    val filmSimulation = EnumSetting(
        "filmSimulation", "Film simulation", "Film & colour", 0xD001,
        listOf(
            Option(1, "Provia / Standard"), Option(2, "Velvia / Vivid"), Option(3, "Astia / Soft"),
            Option(4, "Pro Neg Hi"), Option(5, "Pro Neg Std"), Option(11, "Classic Chrome"),
            Option(17, "Classic Neg"), Option(19, "Nostalgic Neg"), Option(20, "Reala Ace"),
            Option(16, "Eterna / Cinema"), Option(18, "Eterna Bleach Bypass"),
            Option(6, "Monochrome"), Option(7, "Monochrome + Ye"), Option(8, "Monochrome + R"),
            Option(9, "Monochrome + G"), Option(12, "Acros"), Option(13, "Acros + Ye"),
            Option(14, "Acros + R"), Option(15, "Acros + G"), Option(10, "Sepia"),
        ),
    )

    // Strength and size are one setting on the camera. 0-2 are the original values, kept so saved
    // profiles still read the same; the large sizes were added after them.
    val grain = EnumSetting(
        "grain", "Grain effect", "Film & colour", 0xD023,
        listOf(
            Option(0, "Off"), Option(1, "Weak, small"), Option(3, "Weak, large"),
            Option(2, "Strong, small"), Option(4, "Strong, large"),
        ),
    )
    val colorChrome = offWeakStrong("colorChrome", "Color chrome effect", "Film & colour", 0xD029)
    val colorChromeFxBlue = offWeakStrong("colorChromeFxBlue", "Color chrome FX blue", "Film & colour", 0xD030)

    val dynamicRange = EnumSetting(
        "dynamicRange", "Dynamic range", "Tone", 0xD007,
        listOf(Option(0xFFFF, "Auto"), Option(100, "DR100"), Option(200, "DR200"), Option(400, "DR400")),
    )
    val highlightTone = RangeSetting("highlightTone", "Highlight tone", "Tone", 0xD320, -2, 4)
    val shadowTone = RangeSetting("shadowTone", "Shadow tone", "Tone", 0xD321, -2, 4)
    val color = RangeSetting("color", "Color (saturation)", "Tone", 0xD008, -4, 4)
    val sharpness = RangeSetting("sharpness", "Sharpness", "Detail", 0x5015, -4, 4)
    val highIsoNr = RangeSetting("highIsoNr", "High ISO NR", "Detail", 0xD01C, -4, 4)
    val clarity = RangeSetting("clarity", "Clarity", "Detail", 0xD032, -5, 5)

    val whiteBalance = EnumSetting(
        "whiteBalance", "White balance", "White balance", 0x5005,
        listOf(
            Option(0x0002, "Auto"), Option(0x8020, "Auto white priority"), Option(0x8021, "Auto ambience"),
            Option(0x0004, "Daylight"), Option(0x8006, "Shade"),
            Option(0x8001, "Fluorescent 1"), Option(0x8002, "Fluorescent 2"), Option(0x8003, "Fluorescent 3"),
            Option(0x0006, "Incandescent"), Option(0x0008, "Underwater"), Option(0x8007, "Kelvin"),
            Option(0x8008, "Custom 1"), Option(0x8009, "Custom 2"), Option(0x800A, "Custom 3"),
        ),
    )
    val wbShiftRed = RangeSetting("wbShiftRed", "WB shift (red–cyan)", "White balance", 0xD00B, -9, 9)
    val wbShiftBlue = RangeSetting("wbShiftBlue", "WB shift (blue–amber)", "White balance", 0xD00C, -9, 9)

    val exposureCompensation = RangeSetting(
        "exposureCompensation", "Exposure compensation", "Exposure", 0x5010, -9, 9,
        suffix = "/3 EV",
    )

    val iso = EnumSetting(
        // Fujifilm exposes live ISO under its own code 0xD02A (ExposureIndex), not the standard 0x500F.
        "iso", "ISO", "Exposure", 0xD02A,
        (listOf(Option(-1, "Auto")) + listOf(125, 160, 200, 250, 320, 400, 500, 640, 800, 1000,
            1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800).map { Option(it, "$it") }),
    )

    // Core exposure controls, read from the event list in full remote mode. Aperture is the
    // standard FNumber (0x5007), reported as the f-number times 100. Shutter speed (0xD240) is a
    // 32-bit value whose low 31 bits are the exposure time in microseconds (the top bit is a flag
    // for a normal, i.e. non-bulb, exposure): e.g. 0x8007A120 -> 500000 us -> 1/2 s.
    val shutterSpeed = RawSetting("shutterSpeed", "Shutter speed", "Exposure", 0xD240) { raw ->
        val micros = raw.toLong() and 0x7FFFFFFFL
        if (micros <= 0L) {
            "%d (0x%X)".format(raw, raw)
        } else {
            val seconds = micros / 1_000_000.0
            when {
                seconds >= 1.0 && seconds % 1.0 == 0.0 -> "%d\"".format(seconds.toLong())
                seconds >= 1.0 -> "%.1f\"".format(seconds)
                else -> "1/%d".format(Math.round(1.0 / seconds))
            }
        }
    }
    val aperture = RawSetting("aperture", "Aperture", "Exposure", 0x5007) { "f/%.1f".format(it / 100.0) }

    /** Every setting, in display order. */
    val all: List<Setting> = listOf(
        filmSimulation, grain, colorChrome, colorChromeFxBlue,
        dynamicRange, highlightTone, shadowTone, color,
        sharpness, highIsoNr, clarity,
        whiteBalance, wbShiftRed, wbShiftBlue,
        exposureCompensation, iso, shutterSpeed, aperture,
    )

    val byId: Map<String, Setting> = all.associateBy { it.id }

    val groups: List<String> = all.map { it.group }.distinct()

    /** A reasonable starting point for a new profile. */
    fun defaults(): Map<String, Int> = all.associate { setting ->
        setting.id to when (setting) {
            is EnumSetting -> setting.default
            is RangeSetting -> setting.defaultValue
            is RawSetting -> 0
        }
    }
}
