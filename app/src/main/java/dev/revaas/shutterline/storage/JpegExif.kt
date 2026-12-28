package dev.revaas.shutterline.storage

import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Carries a HEIC's EXIF data over to its JPEG unchanged, apart from the rotation. */
object JpegExif {
    private const val ORIENTATION = 0x0112
    private const val SHORT = 3
    private val MARKER = "Exif\u0000\u0000".toByteArray()
    private const val MAX_SEGMENT = 0xFFFF

    /** [heicExif] is the block as HEIC stores it: a 4-byte offset, then TIFF data. If unusable, it is left out. */
    fun write(jpeg: ByteArray, heicExif: ByteArray?, out: OutputStream) {
        val tiff = heicExif?.let(::uprightTiff)
        out.write(jpeg, 0, 2) // start of image; EXIF comes straight after it
        if (tiff != null) {
            val length = 2 + MARKER.size + tiff.size
            out.write(byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (length shr 8).toByte(), length.toByte()))
            out.write(MARKER)
            out.write(tiff)
        }
        out.write(jpeg, 2, jpeg.size - 2)
    }

    /** The TIFF data, marked as needing no rotation, because the decoder has already turned the picture. */
    internal fun uprightTiff(block: ByteArray): ByteArray? {
        if (block.size < 12) return null
        val start = 4L + (ByteBuffer.wrap(block).int.toLong() and 0xFFFFFFFFL)
        if (start > block.size - 8) return null
        val tiff = block.copyOfRange(start.toInt(), block.size)
        if (2 + MARKER.size + tiff.size > MAX_SEGMENT) return null
        val order = when (String(tiff, 0, 2, Charsets.US_ASCII)) {
            "II" -> ByteOrder.LITTLE_ENDIAN
            "MM" -> ByteOrder.BIG_ENDIAN
            else -> return null
        }
        val data = ByteBuffer.wrap(tiff).order(order)
        val directory = data.getInt(4)
        if (directory < 8 || directory > tiff.size - 2) return null
        for (i in 0 until (data.getShort(directory).toInt() and 0xFFFF)) {
            val entry = directory + 2 + i * 12
            if (entry > tiff.size - 12) return null
            if ((data.getShort(entry).toInt() and 0xFFFF) == ORIENTATION) {
                data.putShort(entry + 2, SHORT.toShort()).putInt(entry + 4, 1).putInt(entry + 8, 0).putShort(entry + 8, 1)
            }
        }
        return tiff
    }
}
