package dev.revaas.shutterline.storage

import java.util.Locale

/** Small, testable formatting helpers for the storage screen. */
object StorageFormat {
    fun fileSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KB", "MB", "GB")
        var value = bytes.toDouble() / 1024
        var unit = 0
        while (value >= 1024 && unit < units.size - 1) {
            value /= 1024
            unit++
        }
        return String.format(Locale.US, "%.1f %s", value, units[unit])
    }

    fun summary(count: Int, totalBytes: Long): String = when (count) {
        0 -> "No photos yet"
        1 -> "1 photo · ${fileSize(totalBytes)}"
        else -> "$count photos · ${fileSize(totalBytes)}"
    }
}
