package dev.revaas.shutterline.usb

import dev.revaas.shutterline.ptp.PtpException
import dev.revaas.shutterline.storage.ExifThumbnail
import dev.revaas.shutterline.storage.PhotoType
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CameraCatalogTest {
    private fun photo(n: Int, name: String = "DSCF$n.HEIC") =
        CameraPhoto(n, name, checkNotNull(PhotoType.of(name)), 4_000_000L + n, "20261226T1200$n")

    @Test fun theListSurvivesSaving() {
        val photos = listOf(photo(-5), photo(11, "odd\tname 1.MOV"), photo(12))
        assertEquals(photos, CameraCatalog.decode(CameraCatalog.encode(photos)))
        assertEquals(emptyList<CameraPhoto>(), CameraCatalog.decode(CameraCatalog.encode(emptyList())))
    }

    @Test fun rejectsOtherFiles() {
        for (text in listOf("", "something else", CameraCatalog.encode(listOf(photo(1))).dropLast(12))) {
            assertThrows(RuntimeException::class.java) { CameraCatalog.decode(text) }
        }
    }

    @Test fun samplesCoverBothEnds() {
        val photos = (1..4642).map { photo(it) }
        val samples = CameraCatalog.samples(photos)
        assertEquals(12, samples.distinct().size)
        assertEquals(photos.first(), samples.first())
        assertEquals(photos.last(), samples.last())
        assertEquals(photos.take(3), CameraCatalog.samples(photos.take(3)))
    }

    @Test fun keysFollowThePhotoNotItsNumber() {
        assertEquals(photo(1).key, photo(1).copy(handle = 99).key)
        assertNotEquals(photo(1).key, photo(1).copy(sizeBytes = 5).key)
        assertEquals("a_b.JPG-1-", CameraPhoto(1, "a/b.JPG", PhotoType.JPEG, 1, "").key)
    }

    @Test fun videoReadsMatchTheFile() {
        val file = ByteArray(2_500_000) { (it * 7).toByte() }
        val asked = mutableListOf<Long>()
        val source = UsbVideoSource(file.size.toLong()) { offset, count ->
            asked += offset
            file.copyOfRange(offset.toInt(), offset.toInt() + count)
        }
        for (start in listOf(0, 1_048_570, 2_499_990, 5)) {
            val out = ByteArray(100)
            var got = 0
            while (got < 100) { val n = source.readAt((start + got).toLong(), out, got, 100 - got); if (n < 0) break; got += n }
            assertArrayEquals(file.copyOfRange(start, minOf(start + 100, file.size)), out.copyOf(got))
        }
        assertEquals(listOf(0L, 1_048_576L, 2_097_152L), asked) // each block is read once
        assertEquals(-1, source.readAt(file.size.toLong(), ByteArray(1), 0, 1))
        val broken = UsbVideoSource(10) { _, _ -> throw PtpException("unplugged") }
        assertThrows(IOException::class.java) { broken.readAt(0, ByteArray(1), 0, 1) }
    }

    @Test fun findsTheExifPreview() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 4)
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val tiff = ByteBuffer.allocate(8 + 6 + 30 + jpeg.size).order(order)
            tiff.put((if (order == ByteOrder.BIG_ENDIAN) "MM" else "II").toByteArray()).putShort(42).putInt(8)
            tiff.putShort(0).putInt(14) // an empty first directory, then the second at 14
            tiff.putShort(2)
            tiff.putShort(0x0201).putShort(4).putInt(1).putInt(44)
            tiff.putShort(0x0202).putShort(4).putInt(1).putInt(jpeg.size)
            tiff.putInt(0).put(jpeg)
            val block = ByteBuffer.allocate(4 + tiff.capacity()).putInt(0).put(tiff.array()).array()
            assertArrayEquals(jpeg, ExifThumbnail.find(block))
            assertNull(ExifThumbnail.find(block.copyOf(block.size - 1)))
        }
        for (bad in listOf(ByteArray(0), ByteArray(30), ByteArray(30) { -1 })) assertNull(ExifThumbnail.find(bad))
    }
}
