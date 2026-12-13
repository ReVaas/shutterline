package dev.revaas.shutterline.ble

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class FujiPacketsTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun dateTimeIsSevenLittleEndianBytes() {
        val p = FujiPackets.dateTime(LocalDateTime.of(2026, 12, 7, 18, 5, 9))
        assertArrayEquals(bytes(0xEA, 0x07, 12, 7, 18, 5, 9), p)
    }

    @Test fun locationLayout() {
        val p = FujiPackets.location(52.5200066, -13.404954, 34.4, LocalDateTime.of(2026, 1, 2, 3, 4, 5))
        assertEquals(23, p.size)
        // 525200066 = 0x1F4DEAC2
        assertArrayEquals(bytes(0xC2, 0xEA, 0x4D, 0x1F), p.copyOfRange(0, 4))
        // -134049540 = 0xF80290FC
        assertArrayEquals(bytes(0xFC, 0x90, 0x02, 0xF8), p.copyOfRange(4, 8))
        assertArrayEquals(bytes(34, 0, 0, 0), p.copyOfRange(8, 12))
        assertArrayEquals(bytes(0, 0, 0, 0), p.copyOfRange(12, 16))
        assertArrayEquals(bytes(0xEA, 0x07, 1, 2, 3, 4, 5), p.copyOfRange(16, 23))
    }

    @Test fun identificationAckSetsByteThree() {
        assertArrayEquals(bytes(0x07, 0x96, 0x00, 0x20), FujiPackets.identificationAck(bytes(0x07, 0x96, 0x00, 0x00)))
    }

    @Test fun clientNameIsNulTerminatedAndCapped() {
        assertArrayEquals("Shutterline".toByteArray() + 0, FujiPackets.clientName("Shutterline"))
        assertTrue(FujiPackets.clientName("x".repeat(60)).size <= 30)
        assertTrue(FujiPackets.clientName("ü".repeat(40)).size <= 30)
    }

    @Test fun locationRequest() {
        assertTrue(FujiPackets.isLocationRequest(bytes(1, 0)))
        assertFalse(FujiPackets.isLocationRequest(bytes(0, 0)))
    }

    @Test fun zoneCodes() {
        assertEquals(900, FujiPackets.zoneCode(9 * 3600))            // UTC+9
        assertEquals(550, FujiPackets.zoneCode(5 * 3600 + 30 * 60))  // UTC+5:30
        assertEquals(-350, FujiPackets.zoneCode(-(3 * 3600 + 30 * 60))) // UTC-3:30
        assertEquals(1275, FujiPackets.zoneCode(12 * 3600 + 45 * 60)) // UTC+12:45 (Chatham)
        assertEquals(0, FujiPackets.zoneCode(0))
        assertEquals(-500, FujiPackets.zoneCode(-5 * 3600))          // UTC-5
    }

    @Test fun utcTimeAndZoneLayout() {
        val p = FujiPackets.utcTimeAndZone(LocalDateTime.of(2026, 12, 13, 1, 2, 3), 9 * 3600, false)
        assertEquals(12, p.size)
        assertArrayEquals(bytes(0xEA, 0x07, 12, 13, 1, 2, 3), p.copyOfRange(0, 7))
        assertArrayEquals(bytes(900 and 0xFF, (900 shr 8) and 0xFF, 0, 0), p.copyOfRange(7, 11)) // 900 = 0x0384
        assertEquals(0, p[11].toInt())
    }

    @Test fun utcTimeAndZoneDaylightFlag() {
        val p = FujiPackets.utcTimeAndZone(LocalDateTime.of(2026, 7, 1, 0, 0, 0), -5 * 3600, true)
        assertEquals(1, p[11].toInt())
    }

    @Test fun locationIntervalIsU16() {
        assertArrayEquals(bytes(10, 0), FujiPackets.locationInterval())
    }

    @Test fun advertParsing() {
        val secure = FujiAdvert.parse(bytes(0x01, 'A'.code, 'B'.code, 'C'.code, 'D'.code, 'E'.code, 0))!!
        assertEquals(FujiAdvert.Profile.SECURE, secure.profile)
        assertEquals("ABCDE", secure.tag)
        val basic = FujiAdvert.parse(bytes(0x02, 1, 2, 3, 4))!!
        assertEquals(FujiAdvert.Profile.BASIC, basic.profile)
        assertNull(basic.tag)
        assertNull(FujiAdvert.parse(null))
    }
}

class UpdaterVersionTest {
    private val u = dev.revaas.shutterline.update.Updater
    @Test fun compares() {
        assertTrue(u.compareVersions("v0.1.2", "v0.1.1") > 0)
        assertTrue(u.compareVersions("v0.2.0", "v0.1.9") > 0)
        assertTrue(u.compareVersions("v0.1.10", "v0.1.9") > 0)
        assertEquals(0, u.compareVersions("v0.1.1", "0.1.1"))
        assertTrue(u.compareVersions("v0.1.0", "0.1.0-dev") == 0)
        assertTrue(u.compareVersions("v0.1.0", "v0.1.1") < 0)
    }
}

class WifiHandoffTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    @Test fun functionLaunchIsU16LE() {
        assertArrayEquals(bytes(3, 0), FujiPackets.functionLaunch(3))
        assertArrayEquals(bytes(4, 0), FujiPackets.functionLaunch(4))
    }
    @Test fun apUpDetection() {
        assertFalse(FujiPackets.isApUp(bytes(0x00, 0x80))) // NotLaunched
        assertTrue(FujiPackets.isApUp(bytes(0x01, 0x80)))  // Launched
        assertFalse(FujiPackets.isApUp(bytes(0x02, 0x80))) // Launching
        assertTrue(FujiPackets.isApUp(bytes(0x03, 0x80)))  // LaunchedForReservedImageTransfer
        assertFalse(FujiPackets.isApUp(bytes(0x00)))
    }
}
