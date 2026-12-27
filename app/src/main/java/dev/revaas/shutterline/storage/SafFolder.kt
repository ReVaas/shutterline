package dev.revaas.shutterline.storage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStream

/**
 * Writes files into a folder the user picked with the system folder picker (Storage Access
 * Framework). We hold only a persisted permission to that one tree — no broad storage permission —
 * and use the framework's [DocumentsContract] directly, so there is no extra dependency.
 */
object SafFolder {

    /** The folder's own display name, for showing the user which folder is selected. */
    suspend fun displayName(context: Context, tree: Uri): String? = withContext(Dispatchers.IO) {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return@withContext null
        val docUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
        runCatching {
            context.contentResolver.query(
                docUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null,
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
    }

    /** A photo or video in the folder. */
    data class Entry(val uri: Uri, val name: String, val type: PhotoType) {
        val mimeType: String get() = mimeTypeOf(name)
    }

    /** Android's own type for the name, so the folder doesn't add a second extension to it. */
    fun mimeTypeOf(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(PhotoType.extensionOf(name)) ?: "application/octet-stream"

    /** Every photo and video directly in the folder, highest file number first. */
    suspend fun photos(context: Context, tree: Uri): List<Entry> = withContext(Dispatchers.IO) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val out = mutableListOf<Entry>()
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val cursor = context.contentResolver.query(children, columns, null, null, null)
            ?: throw IllegalStateException("The folder didn't answer")
        cursor.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                val type = PhotoType.of(name) ?: continue
                out.add(Entry(DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)), name, type))
            }
        }
        out.sortedByDescending { it.name }
    }

    /** The display names already in the folder, so we can skip photos that were imported before. */
    suspend fun existingNames(context: Context, tree: Uri): Set<String> = withContext(Dispatchers.IO) {
        val docId = DocumentsContract.getTreeDocumentId(tree)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val out = HashSet<String>()
        context.contentResolver.query(
            childrenUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null,
        )?.use { c -> while (c.moveToNext()) c.getString(0)?.let(out::add) }
        out
    }

    /** File sizes by name, to recognise photos that were copied before. */
    suspend fun sizes(context: Context, tree: Uri): Map<String, Long> = withContext(Dispatchers.IO) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE)
        val cursor = context.contentResolver.query(children, columns, null, null, null)
            ?: throw IllegalStateException("the folder didn't answer")
        cursor.use { c -> buildMap { while (c.moveToNext()) c.getString(0)?.let { put(it, c.getLong(1)) } } }
    }

    /**
     * Creates [name] in the folder and streams into it via [write]. The partial file is deleted if
     * the write throws, so an interrupted import leaves no half-file behind.
     */
    suspend fun writeFile(
        context: Context,
        tree: Uri,
        name: String,
        mimeType: String,
        write: suspend (OutputStream) -> Unit,
    ): Uri = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val parentDocId = DocumentsContract.getTreeDocumentId(tree)
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(tree, parentDocId)
        val fileUri = DocumentsContract.createDocument(resolver, parentUri, mimeType, name)
            ?: throw IllegalStateException("Couldn't create $name in the chosen folder")
        try {
            resolver.openOutputStream(fileUri).use { out ->
                checkNotNull(out) { "No output stream for $name" }
                write(out)
            }
            fileUri
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, fileUri) }
            throw e
        }
    }
}
