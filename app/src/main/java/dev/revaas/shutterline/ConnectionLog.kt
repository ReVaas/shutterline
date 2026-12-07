package dev.revaas.shutterline

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * A short, human-readable log of what the connection did, shown in the app and
 * shareable for debugging. Never log Bluetooth addresses, serials or the
 * camera's advert tag: this text is meant to be shared.
 */
object ConnectionLog {
    private const val MAX = 200
    private val fmt = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines

    /** When false, routine lines for features already confirmed on the X-T50 are muted. */
    val verbose = MutableStateFlow(false)
    private val lastByKey = mutableMapOf<String, String>()

    /** Routine detail: only logged in detailed mode. */
    fun detail(message: String) { if (verbose.value) add(message) else Log.d("Shutterline", message) }

    /** Logs only when the message for [key] differs from the previous one (or in detailed mode). */
    @Synchronized
    fun onChange(key: String, message: String) {
        if (verbose.value || lastByKey[key] != message) {
            lastByKey[key] = message
            add(message)
        }
    }

    fun add(message: String) {
        Log.i("Shutterline", message)
        val line = "${LocalTime.now().format(fmt)}  $message"
        _lines.update { (it + line).takeLast(MAX) }
    }

    @Synchronized
    fun clear() {
        _lines.value = emptyList()
        lastByKey.clear()
    }

    fun text(): String = buildString {
        appendLine("Shutterline ${BuildConfig.VERSION_NAME} connection log")
        _lines.value.forEach { appendLine(it) }
    }
}
