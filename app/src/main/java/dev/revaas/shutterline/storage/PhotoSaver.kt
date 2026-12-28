package dev.revaas.shutterline.storage

import android.content.Context
import android.net.Uri
import dev.revaas.shutterline.ConnectionLog
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

/** Saves photos from the camera, turning HEIC into full-size JPEG so every app can open them. */
object PhotoSaver {

    /** The name a camera file gets on the phone. */
    fun savedName(name: String): String =
        if (PhotoType.of(name) == PhotoType.HEIF) name.substringBeforeLast('.') + ".JPG" else name

    /**
     * Saves one file, which [download] fetches. Returns false if a HEIC couldn't be converted and was
     * saved unchanged instead, so a photo is never lost.
     */
    suspend fun save(context: Context, folder: Uri, name: String, download: suspend (OutputStream) -> Unit): Boolean {
        if (PhotoType.of(name) != PhotoType.HEIF) {
            SafFolder.writeFile(context, folder, name, SafFolder.mimeTypeOf(name), download)
            return true
        }
        val heic = ByteArrayOutputStream().also { download(it) }.toByteArray()
        val jpeg = try {
            ByteArrayOutputStream().also { HeicDecoder.writeJpeg(heic, it) }
        } catch (e: IOException) {
            null.also { ConnectionLog.add("$name kept as HEIC: ${e.message}") }
        } catch (_: OutOfMemoryError) {
            null.also { ConnectionLog.add("$name kept as HEIC: not enough memory") }
        }
        if (jpeg == null) {
            SafFolder.writeFile(context, folder, name, SafFolder.mimeTypeOf(name)) { it.write(heic) }
            return false
        }
        val target = savedName(name)
        SafFolder.writeFile(context, folder, target, SafFolder.mimeTypeOf(target)) { jpeg.writeTo(it) }
        return true
    }
}
