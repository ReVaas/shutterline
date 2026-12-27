package dev.revaas.shutterline.storage

import dev.revaas.shutterline.ptp.PtpPackets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoTypeTest {
    @Test fun recognisesEveryCameraFile() {
        assertEquals(PhotoType.HEIF, PhotoType.of("DSCF7091.HEIC"))
        assertEquals(PhotoType.HEIF, PhotoType.of("DSCF7091.HIF"))
        assertEquals(PhotoType.RAW, PhotoType.of("DSCF7092.RAF"))
        assertEquals(PhotoType.JPEG, PhotoType.of("DSCF0001.JPG"))
        assertEquals(PhotoType.VIDEO, PhotoType.of("DSCF0002.MOV"))
        assertNull(PhotoType.of("100_FUJI"))
        assertNull(PhotoType.of("notes.txt"))
    }

    @Test fun importsHeicButNotFolders() {
        assertTrue(PtpPackets.ObjectInfo(0, 1, "DSCF7091.HEIC").isPhoto)
        assertFalse(PtpPackets.ObjectInfo(0x3001, 0, "100_FUJI").isPhoto)
    }

    @Test fun findsTheRafPreview() {
        val header = ByteArray(RafPreview.HEADER_SIZE)
        "FUJIFILMCCD-RAW ".toByteArray().copyInto(header)
        byteArrayOf(0, 0, 0, 0x94.toByte(), 0, 0x3C, 0x12, 0x34).copyInto(header, 84)
        assertEquals(RafPreview.Range(0x94, 0x3C1234), RafPreview.locate(header))
    }

    @Test fun rejectsBrokenRafHeaders() {
        assertNull(RafPreview.locate(ByteArray(10)))
        assertNull(RafPreview.locate(ByteArray(RafPreview.HEADER_SIZE)))
        val negative = ByteArray(RafPreview.HEADER_SIZE) { 0xFF.toByte() }
        "FUJIFILM".toByteArray().copyInto(negative)
        assertNull(RafPreview.locate(negative))
    }
}
