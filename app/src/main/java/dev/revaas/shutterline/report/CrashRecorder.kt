package dev.revaas.shutterline.report

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.LocalDateTime

/**
 * Records an uncaught crash so it can be sent to For Claude on the next start. Stores only the
 * error, stack trace and phone model — no identifiers, no user data.
 */
object CrashRecorder {
    private const val CRASH = "crash.txt"

    fun install(context: Context, appVersion: String) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }
                File(app.filesDir, CRASH).writeText(
                    "Shutterline $appVersion closed unexpectedly at ${LocalDateTime.now()}\n" +
                        "phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})\n" +
                        "thread: ${thread.name}\n\n$trace",
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** True if a crash from a previous run is waiting to be sent. */
    fun pending(context: Context): Boolean = File(context.filesDir, CRASH).exists()

    /** Sends the recorded crash to For Claude and clears it. */
    fun send(context: Context): String {
        val crash = File(context.filesDir, CRASH)
        if (!crash.exists()) return "Nothing to send."
        val report = ForClaude.writeReport(
            context,
            "shutterline-crash-${System.currentTimeMillis()}.txt",
            crash.readText(),
        )
        val status = ForClaude.send(context, report)
        crash.delete()
        return status
    }

    fun clear(context: Context) {
        File(context.filesDir, CRASH).delete()
    }
}
