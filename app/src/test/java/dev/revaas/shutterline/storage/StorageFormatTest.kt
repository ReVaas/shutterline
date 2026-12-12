package dev.revaas.shutterline.storage

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime

class StorageFormatTest {
    @Test fun fileSizes() {
        assertEquals("512 B", StorageFormat.fileSize(512))
        assertEquals("1.0 KB", StorageFormat.fileSize(1024))
        assertEquals("1.5 KB", StorageFormat.fileSize(1536))
        assertEquals("2.0 MB", StorageFormat.fileSize(2L * 1024 * 1024))
        assertEquals("1.0 GB", StorageFormat.fileSize(1024L * 1024 * 1024))
    }

    @Test fun summaries() {
        assertEquals("No photos yet", StorageFormat.summary(0, 0))
        assertEquals("1 photo · 1.0 KB", StorageFormat.summary(1, 1024))
        assertEquals("3 photos · 3.0 KB", StorageFormat.summary(3, 3072))
    }

    @Test fun testImageName() {
        val name = TestImage.fileName(LocalDateTime.of(2026, 12, 13, 1, 2, 3))
        assertEquals("shutterline-test-20261213-010203.jpg", name)
    }
}
