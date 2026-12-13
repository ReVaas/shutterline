package dev.revaas.shutterline.report

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Sends a report file to Relay's "Save to For Claude" screen, which uploads it to Drive so it
 * reaches this session. Falls back to the normal share sheet when Relay isn't installed.
 *
 * (Approach shared with the other ReVaas apps; this is Shutterline's own implementation.)
 */
object ForClaude {
    private const val RELAY_PACKAGE = "dev.revaas.folderbackup"
    private const val RELAY_SHARE = "$RELAY_PACKAGE.ShareActivity"

    /** The cache folder report files are written to (must match file_paths.xml). */
    fun dir(context: Context): File = File(context.cacheDir, "reports").apply { mkdirs() }

    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    /** A report file name in the shared ReVaas form: shutterline-<kind>-<id>-<time>.txt. */
    fun reportName(kind: String, id: String): String =
        "shutterline-$kind-$id-${LocalDateTime.now().format(stamp)}.txt"

    /** Writes [text] to a named report file in the cache and returns it. */
    fun writeReport(context: Context, name: String, text: String): File =
        File(dir(context), name).apply { writeText(text) }

    /** Sends a file to For Claude (via Relay), or the share sheet. Returns a short status. */
    fun send(context: Context, file: File): String {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            clipData = ClipData.newUri(context.contentResolver, file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(Intent(intent).setClassName(RELAY_PACKAGE, RELAY_SHARE))
            "Sent to For Claude (${file.name})."
        } catch (_: ActivityNotFoundException) {
            context.startActivity(Intent.createChooser(intent, "Save ${file.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "Relay not found: choose where to save ${file.name}."
        } catch (e: SecurityException) {
            context.startActivity(Intent.createChooser(intent, "Save ${file.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "Couldn't reach Relay (${e.message}); choose where to save it."
        }
    }
}
