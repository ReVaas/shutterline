package dev.revaas.shutterline.ptp

import dev.revaas.shutterline.profiles.CameraSettings
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PtpPacketsTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun initCommandLayout() {
        val p = PtpPackets.initCommand("AB")
        assertEquals(82, p.size)
        assertArrayEquals(bytes(0x52, 0, 0, 0), p.copyOfRange(0, 4))   // length 82
        assertArrayEquals(bytes(1, 0, 0, 0), p.copyOfRange(4, 8))      // type/command word
        assertArrayEquals(bytes(0xF2, 0xE4, 0x53, 0x8F), p.copyOfRange(8, 12)) // version LE
        // name "AB" as UTF-16LE at offset 28
        assertArrayEquals(bytes('A'.code, 0, 'B'.code, 0), p.copyOfRange(28, 32))
    }

    @Test fun commandLayout() {
        val p = PtpPackets.command(PtpPackets.OP_GET_PROP_VALUE, 7, intArrayOf(0xD001))
        assertEquals(16, p.size)
        assertArrayEquals(bytes(16, 0, 0, 0), p.copyOfRange(0, 4))
        assertArrayEquals(bytes(1, 0), p.copyOfRange(4, 6))            // command type
        assertArrayEquals(bytes(0x15, 0x10), p.copyOfRange(6, 8))      // op 0x1015 LE
        assertArrayEquals(bytes(7, 0, 0, 0), p.copyOfRange(8, 12))     // tid
        assertArrayEquals(bytes(0x01, 0xD0, 0, 0), p.copyOfRange(12, 16)) // param 0xD001 LE
    }

    @Test fun parseTypeCodeTidPayload() {
        val pkt = PtpPackets.data(PtpPackets.OP_GET_PROP_VALUE, 9, bytes(0x11, 0x00))
        assertEquals(PtpPackets.TYPE_DATA, PtpPackets.type(pkt))
        assertEquals(PtpPackets.OP_GET_PROP_VALUE, PtpPackets.code(pkt))
        assertEquals(9, PtpPackets.tid(pkt))
        assertArrayEquals(bytes(0x11, 0x00), PtpPackets.payload(pkt))
    }

    @Test fun readUIntSizes() {
        assertEquals(0x11, PtpPackets.readUInt(bytes(0x11)))
        assertEquals(0x2211, PtpPackets.readUInt(bytes(0x11, 0x22)))
        assertEquals(0x44332211, PtpPackets.readUInt(bytes(0x11, 0x22, 0x33, 0x44)))
        assertEquals(-1, PtpPackets.readUInt(ByteArray(0)))
    }

    @Test fun initFailDetection() {
        assertTrue(PtpPackets.isInitFail(bytes(8, 0, 0, 0, 5, 0, 0, 0)))
        assertFalse(PtpPackets.isInitFail(bytes(8, 0, 0, 0, 2, 0, 0, 0)))
    }

    @Test fun decodeMapsEnumsAndRejectsUnmappedRanges() {
        // Film simulation 20 (Reala Ace) is a valid option code -> decoded.
        assertEquals(20, LiveSettings.decode(CameraSettings.filmSimulation, 20))
        assertNull(LiveSettings.decode(CameraSettings.filmSimulation, 999))
        // Dynamic range 0xFFFF (Auto) is valid.
        assertEquals(0xFFFF, LiveSettings.decode(CameraSettings.dynamicRange, 0xFFFF))
        // A scaled tone code (e.g. 0x2000) is out of the friendly range -> not decoded yet.
        assertNull(LiveSettings.decode(CameraSettings.highlightTone, 0x2000))
        assertEquals(2, LiveSettings.decode(CameraSettings.highlightTone, 20))
    }
}
