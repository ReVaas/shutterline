package dev.revaas.shutterline.ptp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class UsbRecipeReaderTest {

    /** The values an X-T50 (firmware 1.32) sent on 2026-12-26 with its menus set as asserted below. */
    private val measured = mapOf(
        0xD16E to 6, 0xD001 to 11, 0x5005 to 0x0002, 0xD007 to 200, 0xD023 to 4, 0xD029 to 3, 0xD030 to 3,
        0xD320 to 10, 0xD321 to 0xFFF6, 0xD008 to 20, 0x5015 to 20, 0xD032 to 20, 0xD01C to 0x4000,
        0xD00B to 0, 0xD00C to 0,
    )

    @Test fun readsTheMeasuredRecipe() {
        val recipe = UsbRecipeReader(FakeCamera(measured)).read()
        assertEquals("X-T50", recipe.model)
        assertEquals("1.32", recipe.firmware)
        val shown = recipe.reading.entries.associate { e -> e.setting.id to e.decoded?.let(e.setting::describe) }
        assertEquals("Classic Chrome", shown["filmSimulation"])
        assertEquals("Auto", shown["whiteBalance"])
        assertEquals("DR200", shown["dynamicRange"])
        assertEquals("Weak, large", shown["grain"])
        assertEquals("Strong", shown["colorChrome"])
        assertEquals("Strong", shown["colorChromeFxBlue"])
        assertEquals("+1", shown["highlightTone"])
        assertEquals("-1", shown["shadowTone"])
        assertEquals("+2", shown["color"])
        assertEquals("-2", shown["highIsoNr"])
        assertEquals(14, recipe.reading.decoded.size)
        assertFalse("iso" in shown)
    }

    @Test fun sendsOnlyReadOperationsInOneSession() {
        val camera = FakeCamera(measured)
        UsbRecipeReader(camera).read()
        assertTrue(UsbRecipeReader.READ_ONLY_OPERATIONS.containsAll(camera.operations))
        assertEquals(PtpPackets.OP_OPEN_SESSION, camera.operations.first())
        assertEquals(UsbRecipeReader.OP_CLOSE_SESSION, camera.operations.last())
    }

    @Test fun handlesSplitTransfersAndZeroLengthPackets() {
        // 14 is the size of a property reply, so each one is followed by a zero-length packet.
        assertEquals(14, UsbRecipeReader(FakeCamera(measured, packet = 14)).read().reading.decoded.size)
    }

    @Test fun takesOverALeftoverSession() {
        assertEquals(14, UsbRecipeReader(FakeCamera(measured, sessionOpen = true)).read().reading.decoded.size)
    }

    @Test fun refusesOtherUsbModes() {
        for (values in listOf(mapOf(0x5001 to 10), measured + (0xD16E to 1))) {
            val e = assertThrows(PtpException::class.java) { UsbRecipeReader(FakeCamera(values)).read() }
            assertEquals(UsbRecipeReader.WRONG_MODE, e.message)
        }
    }

    @Test fun keepsUnknownValuesVisibleButUndecoded() {
        val reading = UsbRecipeReader(FakeCamera(measured - 0xD00B + (0xD320 to 5))).read().reading
        val highlight = reading.entries.first { it.setting.id == "highlightTone" }
        assertTrue(highlight.available)
        assertFalse("highlightTone" in reading.decoded)
        assertFalse(reading.entries.first { it.setting.id == "wbShiftRed" }.available)
    }

    @Test fun rejectsRepliesOutOfStep() {
        assertThrows(PtpException::class.java) { UsbRecipeReader(FakeCamera(measured, idOffset = 1)).read() }
    }

    private class FakeCamera(
        private val values: Map<Int, Int>,
        private val packet: Int = 512,
        private var sessionOpen: Boolean = false,
        private val idOffset: Int = 0,
    ) : UsbPipe {
        val operations = mutableListOf<Int>()
        private val outgoing = ArrayDeque<ByteArray>()
        override val inPacketSize = packet

        override fun read(): ByteArray = outgoing.removeFirst()

        override fun write(bytes: ByteArray) {
            val op = PtpPackets.code(bytes)
            val id = PtpPackets.tid(bytes)
            val param = PtpPackets.readUInt(PtpPackets.payload(bytes))
            operations += op
            var code = PtpPackets.RC_OK
            when (op) {
                PtpPackets.OP_OPEN_SESSION -> {
                    assertEquals(0, id)
                    if (sessionOpen) code = 0x201E else sessionOpen = true
                }
                UsbRecipeReader.OP_CLOSE_SESSION -> sessionOpen = false
                PtpPackets.OP_GET_DEVICE_INFO -> send(PtpPackets.data(op, id + idOffset, deviceInfo()))
                PtpPackets.OP_GET_PROP_VALUE -> values[param]
                    ?.let { send(PtpPackets.data(op, id + idOffset, PtpPackets.valueBytes16(it))) } ?: run { code = 0x200A }
            }
            val response = PtpPackets.command(code, id + idOffset).also { it[4] = PtpPackets.TYPE_RESPONSE.toByte() }
            send(response)
        }

        private fun send(container: ByteArray) {
            container.toList().chunked(packet).forEach { outgoing += it.toByteArray() }
            if (container.size % packet == 0) outgoing += ByteArray(0)
        }

        private fun deviceInfo() = ByteArrayOutputStream().apply {
            fun u16(v: Int) = write(PtpPackets.valueBytes16(v))
            fun codes(list: Collection<Int>) { write(PtpPackets.valueBytes32(list.size)); list.forEach(::u16) }
            fun string(s: String) { write(s.length + 1); s.forEach { u16(it.code) }; u16(0) }
            u16(100); write(PtpPackets.valueBytes32(6)); u16(100)
            string("fujifilm.co.jp: 1.0; "); u16(0)
            codes(listOf(0x1001, 0x1002, 0x1003, 0x1015)); codes(emptyList()); codes(values.keys)
            codes(listOf(0x3801)); codes(listOf(0x3801))
            string("FUJIFILM"); string("X-T50"); string("1.32"); string("not-a-serial")
        }.toByteArray()
    }
}
