package dev.revaas.shutterline.storage

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Finds the small JPEG that cameras store in a photo's EXIF data. */
object ExifThumbnail {
    private const val OFFSET = 0x0201
    private const val LENGTH = 0x0202

    /** [block] is EXIF as HEIC stores it: a 4-byte offset, then TIFF data. Null if there is no preview in it. */
    fun find(block: ByteArray): ByteArray? = try {
        val start = 4 + ByteBuffer.wrap(block).int
        val tiff = ByteBuffer.wrap(block, start, block.size - start).slice()
        tiff.order(if (tiff.get(0) == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        fun entries(directory: Int) = tiff.getShort(directory).toInt() and 0xFFFF
        val first = tiff.getInt(4)
        val second = tiff.getInt(first + 2 + entries(first) * 12)
        var offset = 0
        var length = 0
        if (second > 0) for (i in 0 until entries(second)) {
            val entry = second + 2 + i * 12
            when (tiff.getShort(entry).toInt() and 0xFFFF) {
                OFFSET -> offset = tiff.getInt(entry + 8)
                LENGTH -> length = tiff.getInt(entry + 8)
            }
        }
        val isJpeg = offset > 0 && length > 4 && tiff.get(offset) == 0xFF.toByte() && tiff.get(offset + 1) == 0xD8.toByte()
        if (isJpeg && offset + length <= tiff.limit()) ByteArray(length) { tiff.get(offset + it) } else null
    } catch (_: RuntimeException) {
        null // damaged or cut-off data
    }
}
