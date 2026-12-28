package dev.revaas.shutterline.storage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class HeicToJpegTest {
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)

    /** One directory: Make (inline "FJ"), then Orientation. */
    private fun block(order: ByteOrder, orientation: Int, prefix: Int = 6): ByteArray {
        val tiff = ByteBuffer.allocate(38).order(order)
        tiff.put((if (order == ByteOrder.BIG_ENDIAN) "MM" else "II").toByteArray()).putShort(42).putInt(8).putShort(2)
        tiff.putShort(0x010F).putShort(2).putInt(3).put(byteArrayOf(70, 74, 0, 0))
        tiff.putShort(0x0112).putShort(3).putInt(1).putShort(orientation.toShort()).putShort(0).putInt(0)
        return ByteBuffer.allocate(4 + prefix + 38).putInt(prefix).put(ByteArray(prefix)).put(tiff.array()).array()
    }

    @Test fun resetsOnlyTheRotation() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) for (prefix in listOf(0, 6)) {
            val expected = block(order, 1, prefix).let { it.copyOfRange(4 + prefix, it.size) }
            assertArrayEquals(expected, JpegExif.uprightTiff(block(order, 6, prefix)))
        }
    }

    @Test fun putsExifRightAfterTheStart() {
        val out = ByteArrayOutputStream().also { JpegExif.write(jpeg, block(ByteOrder.LITTLE_ENDIAN, 8), it) }.toByteArray()
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(), 0, 46), out.copyOf(6))
        assertEquals("Exif", String(out, 6, 4))
        assertArrayEquals(byteArrayOf(1, 2, 3), out.copyOfRange(out.size - 3, out.size))
        assertEquals(2 + 2 + 46 + 3, out.size)
    }

    @Test fun leavesOutUnusableExif() {
        val bad = listOf(
            null, ByteArray(0), ByteArray(20), ByteArray(20) { -1 },
            block(ByteOrder.LITTLE_ENDIAN, 6).copyOf(30), // cut off
            block(ByteOrder.LITTLE_ENDIAN, 6) + ByteArray(70_000), // too long for a JPEG
        )
        for (exif in bad) {
            val out = ByteArrayOutputStream().also { JpegExif.write(jpeg, exif, it) }.toByteArray()
            assertArrayEquals(jpeg, out)
        }
        assertNull(JpegExif.uprightTiff(ByteArray(20)))
    }

    @Test fun onlyHeicIsRenamed() {
        assertEquals("DSCF7091.JPG", PhotoSaver.savedName("DSCF7091.HEIC"))
        assertEquals("DSCF7091.JPG", PhotoSaver.savedName("DSCF7091.HIF"))
        assertEquals("DSCF7092.RAF", PhotoSaver.savedName("DSCF7092.RAF"))
        assertEquals("DSCF7093.MOV", PhotoSaver.savedName("DSCF7093.MOV"))
    }
}
