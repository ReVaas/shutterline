package dev.revaas.shutterline.profiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfilesTest {

    @Test fun defaultsAreValid() {
        val defaults = CameraSettings.defaults()
        for (s in CameraSettings.all) {
            assertTrue("${s.id} default invalid", s.isValid(defaults.getValue(s.id)))
        }
    }

    @Test fun profileFallsBackToDefaultForMissingOrInvalid() {
        val p = Profile(name = "x", values = mapOf("filmSimulation" to 999, "sharpness" to 2))
        // 999 is not a valid film sim, so fall back to default (Provia = 1).
        assertEquals(1, p.valueOf("filmSimulation"))
        assertEquals(2, p.valueOf("sharpness"))
        // highlightTone absent -> default 0
        assertEquals(0, p.valueOf("highlightTone"))
    }

    @Test fun withRejectsInvalid() {
        val p = Profile.new("x")
        assertEquals(p.values["sharpness"], p.with("sharpness", 99).values["sharpness"])
        assertEquals(3, p.with("sharpness", 3).valueOf("sharpness"))
    }

    @Test fun rangeDescribeShowsSign() {
        assertEquals("+2", CameraSettings.shadowTone.describe(2))
        assertEquals("-1", CameraSettings.shadowTone.describe(-1))
        assertEquals("0", CameraSettings.shadowTone.describe(0))
    }

    @Test fun aiParseKeepsValidDropsInvalid() {
        val reply = """
            Here is a good dusk look:
            { "filmSimulation": 17, "shadowTone": 2, "highlightTone": -1, "bogus": 5, "sharpness": 99 }
            Classic Neg lifts the mood.
        """.trimIndent()
        val r = ProfileAi.parse(reply)
        assertEquals(17, r.values["filmSimulation"])
        assertEquals(2, r.values["shadowTone"])
        assertEquals(-1, r.values["highlightTone"])
        assertFalse(r.values.containsKey("bogus"))
        assertFalse(r.values.containsKey("sharpness")) // 99 out of range
        assertEquals(2, r.ignored.size)
    }

    @Test fun aiParseHandlesNoJson() {
        assertTrue(ProfileAi.parse("sorry, no settings").values.isEmpty())
    }

    @Test fun promptListsEverySettingAndAllowedValues() {
        val prompt = ProfileAi.prompt("night street", Profile.new("base"))
        for (s in CameraSettings.all) assertTrue("${s.id} missing from prompt", prompt.contains(s.id))
        assertTrue(prompt.contains("Reala Ace"))
        assertTrue(prompt.contains("night street"))
    }

    @Test fun toJsonRoundTripsThroughParse() {
        val values = mapOf("filmSimulation" to 20, "clarity" to -3, "iso" to 3200)
        val json = ProfileAi.toJson(values)
        assertEquals(values, ProfileAi.parse(json).values)
    }
}
