package dev.revaas.shutterline.ptp

import java.io.OutputStream

/** Lists and copies the photos on the camera's card. Works in USB CARD READER mode. */
class UsbPhotoReader(private val session: UsbPtpSession) {

    /**
     * Every object on the card, newest first. This one request is quick; it is asking for each
     * photo's name that takes time, so callers do that from the start of this list.
     */
    fun handlesNewestFirst(): List<Int> {
        val handles = PtpPackets.parseUInt32Array(session.request(PtpPackets.OP_GET_STORAGE_IDS))
            .flatMap { PtpPackets.parseUInt32Array(session.request(PtpPackets.OP_GET_OBJECT_HANDLES, it, 0, 0)) }
        // Cameras normally list the oldest first. Compare both ends rather than rely on it.
        val first = handles.take(PROBE).firstNotNullOfOrNull(::photo)
        val last = handles.takeLast(PROBE).asReversed().firstNotNullOfOrNull(::photo)
        val newestIsFirst = first != null && last != null && first.captured > last.captured
        return if (newestIsFirst) handles else handles.asReversed()
    }

    /** The photo's details, or null for a folder, another kind of file, or one that can't be read. */
    fun photo(handle: Int): PtpPackets.ObjectInfo? = try {
        PtpPackets.parseObjectInfo(session.request(PtpPackets.OP_GET_OBJECT_INFO, handle)).takeIf { it.isPhoto }
    } catch (_: PtpResponseException) {
        null
    }

    /** The camera's small preview, or null if it has none for this file. */
    fun thumbnail(handle: Int): ByteArray? = try {
        session.request(UsbPtpSession.OP_GET_THUMB, handle).takeIf { it.isNotEmpty() }
    } catch (_: PtpResponseException) {
        null
    }

    fun copy(handle: Int, out: OutputStream, onBytes: (Long) -> Unit) =
        session.stream(PtpPackets.OP_GET_OBJECT, handle, out = out, onBytes = onBytes)

    private companion object { const val PROBE = 5 }
}
