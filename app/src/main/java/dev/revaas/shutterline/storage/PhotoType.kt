package dev.revaas.shutterline.storage

/** The files a Fujifilm camera saves, recognised by extension. */
enum class PhotoType(val label: String, vararg val extensions: String) {
    JPEG("JPEG", "jpg", "jpeg"),
    HEIF("HEIC", "heic", "heif", "hif"),
    RAW("RAW", "raf"),
    TIFF("TIFF", "tif", "tiff"),
    VIDEO("Video", "mov", "mp4");

    companion object {
        fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase()

        /** Null for anything that isn't a photo or video. */
        fun of(name: String): PhotoType? = extensionOf(name).let { ext -> entries.firstOrNull { ext in it.extensions } }
    }
}

/** Finds the full JPEG preview the camera stores inside every RAF file. */
object RafPreview {
    const val HEADER_SIZE = 92
    private const val MAX_PREVIEW = 64 * 1024 * 1024

    data class Range(val offset: Int, val length: Int)

    /** Where the preview is, from the first [HEADER_SIZE] bytes, or null if this isn't a usable RAF. */
    fun locate(header: ByteArray): Range? {
        if (header.size < HEADER_SIZE || String(header, 0, 8, Charsets.US_ASCII) != "FUJIFILM") return null
        fun bigEndian(at: Int) = (0 until 4).fold(0) { value, i -> (value shl 8) or (header[at + i].toInt() and 0xFF) }
        val range = Range(offset = bigEndian(84), length = bigEndian(88))
        return range.takeIf { it.offset >= HEADER_SIZE && it.length in 1..MAX_PREVIEW }
    }
}
