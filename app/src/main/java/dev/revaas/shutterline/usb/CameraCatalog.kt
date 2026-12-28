package dev.revaas.shutterline.usb

import dev.revaas.shutterline.ptp.PtpPackets
import dev.revaas.shutterline.storage.PhotoType

/** A photo or video on the camera's card. [handle] is the camera's number for it. */
data class CameraPhoto(val handle: Int, val name: String, val type: PhotoType, val sizeBytes: Long, val captured: String) {
    /** Identifies the photo itself, even if the camera numbers it differently next time. */
    val key: String get() = "$name-$sizeBytes-$captured".replace(Regex("[^A-Za-z0-9._-]"), "_")

    companion object {
        fun of(handle: Int, info: PtpPackets.ObjectInfo): CameraPhoto? =
            PhotoType.of(info.name)?.let { CameraPhoto(handle, info.name, it, info.sizeBytes, info.captured) }
    }
}

/** The list of the card's photos that is kept on the phone, so it only has to be read once. */
object CameraCatalog {
    private const val HEADER = "shutterline-photos-1"

    fun encode(photos: List<CameraPhoto>): String =
        photos.joinToString("\n", prefix = "$HEADER\n") { "${it.handle}\t${it.sizeBytes}\t${it.captured}\t${it.name}" }

    /** Throws if the text isn't a list this version wrote. */
    fun decode(text: String): List<CameraPhoto> {
        val lines = text.lines()
        require(lines.first() == HEADER) { "Unknown list format" }
        return lines.drop(1).filter { it.isNotEmpty() }.map { line ->
            val (handle, size, captured, name) = line.split('\t', limit = 4)
            CameraPhoto(handle.toInt(), name, requireNotNull(PhotoType.of(name)), size.toLong(), captured)
        }
    }

    /** Photos to compare with the camera, spread over the list, before trusting the rest of it. */
    fun samples(photos: List<CameraPhoto>, count: Int = 12): List<CameraPhoto> =
        if (photos.size <= count) photos else List(count) { photos[(it.toLong() * (photos.size - 1) / (count - 1)).toInt()] }
}
