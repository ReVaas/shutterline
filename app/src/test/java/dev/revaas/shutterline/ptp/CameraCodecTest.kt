package dev.revaas.shutterline.ptp

import dev.revaas.shutterline.profiles.CameraSettings
import dev.revaas.shutterline.profiles.EnumSetting
import dev.revaas.shutterline.profiles.RangeSetting
import dev.revaas.shutterline.profiles.RawSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CameraCodecTest {

    /** Values read from an X-T50 over USB while its menus showed the named setting. */
    @Test fun decodesValuesReadFromTheCamera() {
        assertEquals("Off", describe(CameraSettings.grain, 6))
        assertEquals("Weak, large", describe(CameraSettings.grain, 4))
        assertEquals("Off", describe(CameraSettings.colorChrome, 1))
        assertEquals("Strong", describe(CameraSettings.colorChrome, 3))
        assertEquals("Strong", describe(CameraSettings.colorChromeFxBlue, 3))
        assertEquals("+1", describe(CameraSettings.highlightTone, 10))
        assertEquals("-1", describe(CameraSettings.shadowTone, 0xFFF6))
        assertEquals("+2", describe(CameraSettings.color, 20))
        assertEquals("+2", describe(CameraSettings.sharpness, 20))
        assertEquals("+2", describe(CameraSettings.clarity, 20))
        assertEquals("0", describe(CameraSettings.highIsoNr, 0x2000))
        assertEquals("-2", describe(CameraSettings.highIsoNr, 0x4000))
    }

    @Test fun leavesUnknownValuesUndecoded() {
        assertNull(CameraCodec.fromCamera(CameraSettings.highlightTone, 5)) // half step
        assertNull(CameraCodec.fromCamera(CameraSettings.highlightTone, 0xFFFF))
        assertNull(CameraCodec.fromCamera(CameraSettings.colorChrome, 0))
        assertNull(CameraCodec.fromCamera(CameraSettings.highIsoNr, 0xFFFF))
    }

    @Test fun everyProfileValueSurvivesARoundTrip() {
        for (setting in CameraSettings.all) {
            val values = when (setting) {
                is EnumSetting -> setting.options.map { it.code }
                is RangeSetting -> (setting.min..setting.max).toList()
                is RawSetting -> continue
            }
            for (v in values) {
                assertEquals("${setting.id} $v", v, CameraCodec.fromCamera(setting, CameraCodec.toCamera(setting, v)))
            }
        }
    }

    private fun describe(setting: dev.revaas.shutterline.profiles.Setting, raw: Int) =
        CameraCodec.fromCamera(setting, raw)?.let(setting::describe)
}
