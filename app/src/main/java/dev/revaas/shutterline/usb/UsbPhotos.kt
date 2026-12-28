package dev.revaas.shutterline.usb

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.LruCache
import dev.revaas.shutterline.ConnectionLog
import dev.revaas.shutterline.ptp.PtpException
import dev.revaas.shutterline.ptp.PtpResponseException
import dev.revaas.shutterline.ptp.UsbPhotoReader
import dev.revaas.shutterline.ptp.UsbPtpSession
import dev.revaas.shutterline.storage.PhotoSaver
import dev.revaas.shutterline.storage.PhotoType
import dev.revaas.shutterline.storage.SafFolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import kotlin.math.max

/** The photos on the card of a camera plugged in by USB: browsing, and copying the chosen ones. */
class UsbPhotos(private val context: Context, private val scope: CoroutineScope) {

    data class Photo(val handle: Int, val name: String, val type: PhotoType, val sizeBytes: Long, val captured: String)

    sealed interface State {
        data object Closed : State
        data object Connecting : State
        /** [checked] of [total] files on the card have been read so far, newest first. */
        data class Open(val photos: List<Photo>, val checked: Int, val total: Int) : State
        data class Failed(val reason: String) : State
    }

    sealed interface Copy {
        data class Running(val number: Int, val total: Int, val name: String, val percent: Int, val stopping: Boolean = false) : Copy
        data class Finished(val message: String) : Copy
    }

    private val _state = MutableStateFlow<State>(State.Closed)
    val state: StateFlow<State> = _state
    private val _copy = MutableStateFlow<Copy?>(null)
    val copy: StateFlow<Copy?> = _copy

    /** One request at a time, whether for names, previews or files. */
    private val cable = Mutex()
    private var link: UsbCamera.Link? = null
    private var reader: UsbPhotoReader? = null
    private var listing: Job? = null
    private var copying: Job? = null
    @Volatile private var stopRequested = false

    private val previews = object : LruCache<Int, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap) = value.allocationByteCount
    }

    fun open() {
        if (_state.value is State.Connecting || _state.value is State.Open) return
        _state.value = State.Connecting
        _copy.value = null
        listing = scope.launch(Dispatchers.IO) {
            try {
                val opened = UsbCamera(context).connect()
                cable.withLock {
                    link = opened
                    val session = UsbPtpSession(opened.pipe).also { it.open() }
                    reader = UsbPhotoReader(session)
                }
                val started = System.nanoTime()
                val handles = use { it.handlesNewestFirst() }
                val found = ArrayList<Photo>()
                handles.forEachIndexed { index, handle ->
                    ensureActive()
                    use { it.photo(handle) }?.let { info ->
                        found += Photo(handle, info.name, checkNotNull(PhotoType.of(info.name)), info.sizeBytes, info.captured)
                    }
                    // Show the newest quickly, then update less often: each update copies the list.
                    if (index < 60 && index % 10 == 9 || index % 100 == 99) _state.value = State.Open(found.toList(), index + 1, handles.size)
                }
                if (found.isEmpty()) throw PtpException(NO_PHOTOS)
                _state.value = State.Open(found.toList(), handles.size, handles.size)
                ConnectionLog.add("USB photos: listed ${found.size} in ${(System.nanoTime() - started) / 1_000_000_000} s")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e)
            }
        }
    }

    /** Copies [photos] into [folder] (HEIC as JPEG), skipping any already there with the same name and size. */
    fun copy(photos: List<Photo>, folder: Uri) {
        if (photos.isEmpty() || copying?.isActive == true) return
        stopRequested = false
        _copy.value = Copy.Running(1, photos.size, photos.first().name, 0)
        copying = scope.launch(Dispatchers.IO) {
            var copied = 0
            var present = 0
            var kept = 0
            val failed = mutableListOf<String>()
            var ended = ""
            try {
                val existing = SafFolder.sizes(context, folder)
                for ((index, photo) in photos.withIndex()) {
                    if (stopRequested) { ended = "Stopped. "; break }
                    val savedName = PhotoSaver.savedName(photo.name)
                    // A converted photo has a different size, so its name has to be enough.
                    val here = if (savedName == photo.name) existing[savedName] == photo.sizeBytes else savedName in existing
                    if (here) { present++; continue }
                    val running = Copy.Running(index + 1, photos.size, photo.name, 0)
                    _copy.value = running
                    try {
                        val converted = PhotoSaver.save(context, folder, photo.name) { out ->
                            use { reader ->
                                reader.copy(photo.handle, out) { bytes ->
                                    val percent = if (photo.sizeBytes > 0) (bytes * 100 / photo.sizeBytes).toInt().coerceAtMost(100) else 0
                                    _copy.value = running.copy(percent = percent, stopping = stopRequested)
                                }
                            }
                        }
                        copied++
                        if (!converted) kept++
                    } catch (e: PtpResponseException) {
                        failed += photo.name
                        ConnectionLog.add("USB copy of ${photo.name}: ${e.message}")
                    } catch (e: PtpException) {
                        throw e // the cable, so the rest would fail too
                    } catch (e: java.io.IOException) {
                        ended = "Couldn't save ${photo.name}: ${e.message}. "
                        break
                    }
                }
            } catch (e: PtpException) {
                ended = "The connection was lost. "
                fail(e)
            } catch (e: Exception) {
                ended = "Couldn't save to the folder: ${e.message}. "
            }
            _copy.value = Copy.Finished(
                buildString {
                    append(ended).append("$copied copied")
                    if (present > 0) append(", $present already there")
                    if (kept > 0) append(", $kept couldn't be converted and stayed HEIC")
                    if (failed.isNotEmpty()) append(", couldn't copy ${failed.joinToString(", ")}")
                },
            )
            ConnectionLog.add("USB copy: $copied copied, $present already there, ${failed.size} failed")
        }
    }

    /** Finishes the current file first: breaking one off would leave the camera mid-reply. */
    fun stopCopying() {
        stopRequested = true
        (_copy.value as? Copy.Running)?.let { _copy.value = it.copy(stopping = true) }
    }

    fun cachedThumbnail(photo: Photo): Bitmap? = previews[photo.handle]

    suspend fun thumbnail(photo: Photo): Bitmap? = previews[photo.handle] ?: withContext(Dispatchers.IO) {
        try {
            use { it.thumbnail(photo.handle) }?.let { bytes ->
                val bitmap = runCatching {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                        decoder.setTargetSampleSize(max(1, max(info.size.width, info.size.height) / 320))
                    }
                }.getOrNull()
                bitmap?.also { previews.put(photo.handle, it) }
            }
        } catch (_: PtpException) {
            null // listing or copying reports a lost connection
        }
    }

    /** Lets go of the camera, after any file being copied. */
    suspend fun close() {
        stopRequested = true
        copying?.join()
        listing?.cancelAndJoin()
        disconnect(endSession = true)
        _state.value = State.Closed
    }

    private suspend fun <T> use(block: (UsbPhotoReader) -> T): T = cable.withLock {
        block(reader ?: throw PtpException("The camera isn't connected"))
    }

    private suspend fun fail(e: Exception) {
        if (_state.value is State.Failed) return // keep the first message; the rest only follow from it
        _state.value = State.Failed(e.message ?: "The USB connection failed")
        ConnectionLog.add("USB photos: ${e.message}")
        disconnect(endSession = false)
    }

    private suspend fun disconnect(endSession: Boolean) = withContext(Dispatchers.IO) {
        cable.withLock {
            reader = null
            link?.close(endSession)
            link = null
            previews.evictAll() // the numbers may mean other photos next time
        }
    }

    private companion object {
        const val NO_PHOTOS = "No photos found on the camera. Unplug it, set its USB connection mode to USB CARD READER, " +
            "then plug it back in and try again"
    }
}
