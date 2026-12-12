package dev.revaas.shutterline.storage

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStream

/**
 * Shutterline's own photo album, `Pictures/Shutterline`, managed through Android's
 * media store. The app owns every file it writes here: it can list and delete them
 * with no storage permission (scoped storage, Android 10+). The folder is visible in
 * the Gallery and Files, and survives uninstalling the app.
 *
 * Only files Shutterline created are touched; nothing else on the device is read.
 */
class MediaGallery(private val context: Context) {

    /** The album as the media store records it, e.g. "Pictures/Shutterline/". */
    val relativePath: String = "${Environment.DIRECTORY_PICTURES}/$ALBUM/"

    /** A human-readable path for the UI. */
    val displayPath: String = "${Environment.DIRECTORY_PICTURES}/$ALBUM"

    data class Entry(
        val uri: Uri,
        val name: String,
        val sizeBytes: Long,
        val dateAddedEpochSeconds: Long,
    )

    private val collection: Uri =
        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    /**
     * Writes an image into the album and returns its content URI. [write] receives the
     * open output stream. The entry is marked pending until the write finishes, so other
     * apps never see a half-written file.
     */
    suspend fun writeImage(
        displayName: String,
        mimeType: String,
        write: (OutputStream) -> Unit,
    ): Uri = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values)
            ?: throw IllegalStateException("The media store rejected a new file in $displayPath")
        try {
            resolver.openOutputStream(uri).use { out ->
                checkNotNull(out) { "No output stream for $uri" }
                write(out)
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } catch (e: Exception) {
            // Roll back the half-written entry so the album stays clean.
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    /** Every file Shutterline has written to the album, newest first. */
    suspend fun list(): List<Entry> = withContext(Dispatchers.IO) {
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.DATE_ADDED,
        )
        // RELATIVE_PATH is stored with a trailing slash; match exactly this album.
        val selection = "${MediaStore.Images.Media.RELATIVE_PATH} = ?"
        val args = arrayOf(relativePath)
        val sort = "${MediaStore.Images.Media.DATE_ADDED} DESC"
        val out = mutableListOf<Entry>()
        context.contentResolver.query(collection, projection, selection, args, sort)?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val dateCol = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                out.add(
                    Entry(
                        uri = ContentUris.withAppendedId(collection, id),
                        name = c.getString(nameCol) ?: "(unnamed)",
                        sizeBytes = c.getLong(sizeCol),
                        dateAddedEpochSeconds = c.getLong(dateCol),
                    ),
                )
            }
        }
        out
    }

    /** Deletes one file the app created. Returns true if a row was removed. */
    suspend fun delete(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        context.contentResolver.delete(uri, null, null) > 0
    }

    /** Deletes every file in the album. Returns how many were removed. */
    suspend fun deleteAll(): Int = withContext(Dispatchers.IO) {
        context.contentResolver.delete(
            collection,
            "${MediaStore.Images.Media.RELATIVE_PATH} = ?",
            arrayOf(relativePath),
        )
    }

    companion object {
        const val ALBUM = "Shutterline"
    }
}
