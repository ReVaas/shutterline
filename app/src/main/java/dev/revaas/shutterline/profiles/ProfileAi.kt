package dev.revaas.shutterline.profiles

/**
 * Turns a profile and a goal into a prompt the user can paste into Claude or Gemini, and turns
 * the model's JSON answer back into a validated profile. Pure logic, with no network and no
 * API key: the user copies the prompt out and pastes the answer back.
 */
object ProfileAi {

    /** The prompt to copy into Claude or Gemini. Set [withPhoto] when a photo is attached. */
    fun prompt(goal: String, basedOn: Profile?, withPhoto: Boolean = false): String = buildString {
        appendLine("You are helping choose settings for a Fujifilm X-T50 camera.")
        appendLine("Goal: ${goal.ifBlank { "a good general-purpose look" }}")
        if (withPhoto) {
            appendLine()
            appendLine("A photo is attached. Look at its exposure, colour, contrast and mood, then choose")
            appendLine("camera settings that reach the goal (or improve the look if no goal is given).")
        }
        appendLine()
        appendLine("Reply with ONLY a JSON object mapping setting id to a value from the allowed")
        appendLine("values below, then a short note per choice is welcome AFTER the JSON. Example:")
        appendLine("""{ "filmSimulation": 11, "highlightTone": -1, "shadowTone": 2 }""")
        appendLine()
        appendLine("Settings and allowed values:")
        for (s in CameraSettings.all) {
            when (s) {
                is EnumSetting -> appendLine("- ${s.id} (${s.label}): " + s.options.joinToString(", ") { "${it.code}=${it.label}" })
                is RangeSetting -> appendLine("- ${s.id} (${s.label}): whole numbers ${s.min}..${s.max}${if (s.suffix.isNotEmpty()) " (${s.suffix})" else ""}")
                is RawSetting -> appendLine("- ${s.id} (${s.label}): raw camera value (encoding not mapped yet)")
            }
        }
        if (basedOn != null) {
            appendLine()
            appendLine("Current settings to adjust (same id -> value format):")
            appendLine(toJson(basedOn.values))
        }
    }

    /** A plain JSON object of a profile's values, for the prompt and for sharing. */
    fun toJson(values: Map<String, Int>): String =
        CameraSettings.all.filter { values.containsKey(it.id) }
            .joinToString(prefix = "{ ", postfix = " }", separator = ", ") { "\"${it.id}\": ${values[it.id]}" }

    data class ParseResult(val values: Map<String, Int>, val ignored: List<String>)

    /**
     * Reads the first JSON object out of the model's reply and keeps only known settings with
     * valid values. Tolerant of surrounding prose and trailing notes.
     */
    fun parse(reply: String): ParseResult {
        val obj = firstJsonObject(reply) ?: return ParseResult(emptyMap(), listOf("No JSON object found"))
        val pairs = Regex("\"([A-Za-z0-9_]+)\"\\s*:\\s*(-?\\d+)").findAll(obj)
        val accepted = mutableMapOf<String, Int>()
        val ignored = mutableListOf<String>()
        for (m in pairs) {
            val key = m.groupValues[1]
            val value = m.groupValues[2].toIntOrNull()
            val setting = CameraSettings.byId[key]
            when {
                setting == null -> ignored.add("$key (unknown)")
                value == null || !setting.isValid(value) -> ignored.add("$key (value ${m.groupValues[2]} not allowed)")
                else -> accepted[key] = value
            }
        }
        return ParseResult(accepted, ignored)
    }

    private fun firstJsonObject(text: String): String? {
        val start = text.indexOf('{')
        if (start < 0) return null
        var depth = 0
        for (i in start until text.length) {
            when (text[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return text.substring(start, i + 1)
                }
            }
        }
        return null
    }
}
