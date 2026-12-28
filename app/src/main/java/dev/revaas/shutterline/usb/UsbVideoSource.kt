package dev.revaas.shutterline.usb

import android.media.MediaDataSource
import dev.revaas.shutterline.ptp.PtpException
import kotlinx.coroutines.runBlocking
import java.io.IOException

/**
 * Lets Android's media classes read a video straight from the camera, a block at a time. They call
 * it on their own background threads, so waiting for the cable here is fine.
 */
class UsbVideoSource(private val size: Long, private val readBlock: suspend (offset: Long, count: Int) -> ByteArray) : MediaDataSource() {
    private val blocks = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<Long, ByteArray>) = size > 8
    }

    override fun getSize(): Long = size

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
        if (position >= size) return -1
        if (count == 0) return 0
        val index = position / BLOCK
        val block = blocks.getOrPut(index) {
            val start = index * BLOCK
            try {
                runBlocking { readBlock(start, minOf(BLOCK.toLong(), size - start).toInt()) }
            } catch (e: PtpException) {
                throw IOException(e.message, e)
            }
        }
        val from = (position - index * BLOCK).toInt()
        val n = minOf(count, block.size - from)
        if (n <= 0) return -1
        block.copyInto(buffer, offset, from, from + n)
        return n
    }

    override fun close() {}

    private companion object { const val BLOCK = 1024 * 1024 }
}
