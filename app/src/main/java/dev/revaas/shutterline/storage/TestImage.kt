package dev.revaas.shutterline.storage

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Makes a small, visible JPEG so a test write produces a real photo in the album. */
object TestImage {
    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

    fun fileName(now: LocalDateTime = LocalDateTime.now()): String =
        "shutterline-test-${now.format(stamp)}.jpg"

    const val MIME = "image/jpeg"

    fun write(out: OutputStream, now: LocalDateTime = LocalDateTime.now()) {
        val bitmap = androidx.core.graphics.createBitmap(1200, 800)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(0x1F, 0x29, 0x33))
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 96f
            textAlign = Paint.Align.CENTER
        }
        val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0xE4, 0x57, 0x2E)
            textSize = 52f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("Shutterline", 600f, 360f, title)
        canvas.drawText(now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")), 600f, 460f, sub)
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bitmap.recycle()
    }
}
