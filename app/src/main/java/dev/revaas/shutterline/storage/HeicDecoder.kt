package dev.revaas.shutterline.storage

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Opens the camera's HEIC photos. They are 10-bit 4:2:2, which phones' own decoders generally
 * can't open, so the app brings libheif and libde265 (see app/src/main/cpp).
 */
object HeicDecoder {
    private const val JPEG_QUALITY = 97

    private val available: Boolean by lazy {
        try {
            System.loadLibrary("shutterline_heic")
            true
        } catch (_: UnsatisfiedLinkError) {
            false // not built for this phone's processor
        }
    }

    /** The upright photo; its longer side is at most [maxSide] if that is above 0. Throws if it can't be decoded. */
    fun decode(file: ByteArray, maxSide: Int = 0): Bitmap {
        if (!available) throw IOException("HEIC photos aren't supported on this phone")
        return decodeNative(file, maxSide) ?: throw IOException("the photo couldn't be decoded")
    }

    /** Writes a full-size JPEG with the photo's date, camera and location details. Nothing is written on failure. */
    fun writeJpeg(file: ByteArray, out: OutputStream) {
        val bitmap = decode(file)
        val jpeg = ByteArrayOutputStream()
        try {
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, jpeg)) throw IOException("the JPEG couldn't be made")
        } finally {
            bitmap.recycle()
        }
        JpegExif.write(jpeg.toByteArray(), exifNative(file), out)
    }

    /** The photo's EXIF block, also from just the start of a file. Null if there is none. */
    fun exif(file: ByteArray): ByteArray? = if (available) exifNative(file) else null

    /** Called from native code. */
    private fun newBitmap(width: Int, height: Int): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)

    private external fun decodeNative(file: ByteArray, maxSide: Int): Bitmap?
    private external fun exifNative(file: ByteArray): ByteArray?
}
