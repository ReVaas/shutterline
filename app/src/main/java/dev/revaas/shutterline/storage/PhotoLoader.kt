package dev.revaas.shutterline.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import kotlin.math.max

/** Turns any [PhotoType] into a bitmap to show. */
class PhotoLoader(private val context: Context) {

    /** [reduced] is true when only the small preview inside the file could be shown. */
    data class Picture(val bitmap: Bitmap, val reduced: Boolean = false)

    // A few at a time: full-size photos need a lot of memory while decoding.
    private val worker = Dispatchers.IO.limitedParallelism(2)
    private val thumbnails = object : LruCache<Uri, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: Uri, value: Bitmap) = value.allocationByteCount
    }

    fun cachedThumbnail(uri: Uri): Bitmap? = thumbnails[uri]

    suspend fun thumbnail(photo: SafFolder.Entry): Bitmap? =
        thumbnails[photo.uri] ?: load(photo, THUMBNAIL_SIDE)?.bitmap?.also { thumbnails.put(photo.uri, it) }

    /** The picture with its longer side near [maxSide], or null if this phone can't show the file. */
    suspend fun load(photo: SafFolder.Entry, maxSide: Int): Picture? = withContext(worker) {
        try {
            when (photo.type) {
                PhotoType.JPEG -> Picture(decode(ImageDecoder.createSource(context.contentResolver, photo.uri), maxSide))
                PhotoType.HEIF -> heif(photo.uri, maxSide)
                PhotoType.RAW -> raw(photo.uri, maxSide)?.let { Picture(it) }
                PhotoType.VIDEO -> videoFrame(photo.uri, maxSide)?.let { Picture(it) }
                PhotoType.TIFF -> null // Android has no TIFF decoder
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    /** Also applies the photo's rotation. */
    private fun decode(source: ImageDecoder.Source, maxSide: Int): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.setTargetSampleSize(max(1, max(info.size.width, info.size.height) / maxSide))
        }

    /** The phone's decoder is quicker, so try it first; most can't open the camera's 10-bit HEIC. */
    private fun heif(uri: Uri, maxSide: Int): Picture? {
        runCatching { decode(ImageDecoder.createSource(context.contentResolver, uri), maxSide) }
            .onSuccess { return Picture(it) }
        val file = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        runCatching { HeicDecoder.decode(file, maxSide) }.onSuccess { return Picture(it) }
        val preview = ExifInterface(file.inputStream()).thumbnailBytes ?: return null
        return BitmapFactory.decodeByteArray(preview, 0, preview.size)?.let { Picture(it, reduced = true) }
    }

    private fun raw(uri: Uri, maxSide: Int): Bitmap? {
        val jpeg = context.contentResolver.openInputStream(uri)?.use { input ->
            val range = RafPreview.locate(input.readNBytes(RafPreview.HEADER_SIZE)) ?: return null
            var skip = (range.offset - RafPreview.HEADER_SIZE).toLong()
            while (skip > 0) {
                val skipped = input.skip(skip)
                if (skipped <= 0) return null
                skip -= skipped
            }
            input.readNBytes(range.length)
        } ?: return null
        return decode(ImageDecoder.createSource(ByteBuffer.wrap(jpeg)), maxSide)
    }

    private fun videoFrame(uri: Uri, maxSide: Int): Bitmap? = MediaMetadataRetriever().use { video ->
        video.setDataSource(context, uri)
        video.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxSide, maxSide)
    }

    companion object {
        const val THUMBNAIL_SIDE = 400
        const val FULL_SIDE = 3000
    }
}
