package dev.revaas.shutterline.usb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import dev.revaas.shutterline.ConnectionLog
import dev.revaas.shutterline.ptp.PtpException
import dev.revaas.shutterline.ptp.PtpResponseException
import dev.revaas.shutterline.ptp.UsbPhotoReader
import dev.revaas.shutterline.ptp.UsbPtpSession
import dev.revaas.shutterline.service.UsbLoadService
import dev.revaas.shutterline.storage.ExifThumbnail
import dev.revaas.shutterline.storage.HeicDecoder
import dev.revaas.shutterline.storage.PhotoLoader
import dev.revaas.shutterline.storage.PhotoSaver
import dev.revaas.shutterline.storage.PhotoType
import dev.revaas.shutterline.storage.RafPreview
import dev.revaas.shutterline.storage.SafFolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max

/**
 * The photos on the card of a camera plugged in by USB. The list and thumbnails are kept on the
 * phone, so they show at once, also without the camera; a new connection only reads what is new.
 */
class UsbPhotos(private val context: Context, private val scope: CoroutineScope, appVisible: StateFlow<Boolean>) {

    sealed interface Status {
        /** Not connected; [reason] says why, if something went wrong. */
        data class Offline(val reason: String? = null) : Status
        data object Connecting : Status
        /** [task] is what is still being loaded, or null when everything is. */
        data class Online(val task: String?) : Status
    }

    sealed interface Copy {
        data class Running(val number: Int, val total: Int, val name: String, val percent: Int, val stopping: Boolean = false) : Copy
        data class Finished(val message: String) : Copy
    }

    private val _photos = MutableStateFlow<List<CameraPhoto>>(emptyList())
    /** Newest first. */
    val photos: StateFlow<List<CameraPhoto>> = _photos
    private val _status = MutableStateFlow<Status>(Status.Offline())
    val status: StateFlow<Status> = _status
    private val _copy = MutableStateFlow<Copy?>(null)
    val copy: StateFlow<Copy?> = _copy

    /** What is being done with the camera, for the notification, or null when nothing is. */
    val activity: Flow<String?> = combine(_status, _copy) { status, copy ->
        when {
            copy is Copy.Running -> "Copying ${copy.number} of ${copy.total}"
            status is Status.Connecting -> "Connecting to the camera"
            else -> (status as? Status.Online)?.task
        }
    }.distinctUntilChanged()

    /** One request at a time, whether for names, thumbnails, previews or files. */
    private val cable = Mutex()
    private var link: UsbCamera.Link? = null
    private var reader: UsbPhotoReader? = null
    private var loading: Job? = null
    private var copying: Job? = null
    @Volatile private var stopRequested = false

    private val folder = File(context.noBackupFilesDir, "usb-photos")
    private val listFile = File(folder, "list.txt")
    private val thumbnailFolder = File(folder, "thumbnails")
    private val inMemory = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    /** Photos no thumbnail could be made for, so they aren't tried again until the app restarts. */
    private val hopeless = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val decoder = Dispatchers.IO.limitedParallelism(2)

    private val restored = scope.launch(Dispatchers.IO) {
        thumbnailFolder.mkdirs()
        runCatching { CameraCatalog.decode(listFile.readText()) }.onSuccess { _photos.value = it }
    }

    init {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                if (device?.vendorId != UsbCamera.FUJIFILM) return
                if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) connectIfAllowed()
                else scope.launch { drop("The camera was unplugged") }
            }
        }
        val events = IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply { addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        context.registerReceiver(receiver, events, Context.RECEIVER_NOT_EXPORTED)
        // Only on coming back to the app, not after a failure: that would retry forever.
        scope.launch { appVisible.collect { visible -> if (visible) connectIfAllowed() } }
        scope.launch {
            combine(appVisible, activity.map { it != null }.distinctUntilChanged(), ::Pair).collectLatest { (visible, busy) ->
                if (!visible && !busy) {
                    delay(IDLE_MS)
                    close() // everything is loaded, so let other apps have the camera
                }
            }
        }
    }

    // ---- Connection -------------------------------------------------------------

    /** Connects without bothering the user, if the camera is plugged in and access was given before. */
    private fun connectIfAllowed() {
        if (_status.value is Status.Offline && UsbCamera(context).isReady()) connect()
    }

    /** Connects, asking for access if needed, and loads whatever isn't on the phone yet. */
    @Synchronized
    fun connect() {
        if (_status.value !is Status.Offline) return
        _status.value = Status.Connecting
        val previous = loading
        loading = scope.launch(Dispatchers.IO) {
            try {
                previous?.cancelAndJoin()
                restored.join()
                val opened = UsbCamera(context).connect()
                cable.withLock {
                    link = opened
                    reader = UsbPhotoReader(UsbPtpSession(opened.pipe).also { it.open() })
                }
                if (use { it.isRecipeMode() }) throw PtpException(WRONG_MODE)
                runCatching { context.startForegroundService(Intent(context, UsbLoadService::class.java)) }
                loadList()
                if (_photos.value.isEmpty()) throw PtpException(WRONG_MODE)
                loadThumbnails()
                online(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                drop(e.message ?: "The USB connection failed")
            }
        }
    }

    /** Lets go of the camera, after any file being copied. */
    suspend fun close() {
        stopRequested = true
        copying?.join()
        loading?.cancelAndJoin()
        disconnect(null, endSession = true)
    }

    private suspend fun drop(reason: String) {
        if (_status.value is Status.Offline) return // keep the first reason; the rest only follow from it
        ConnectionLog.add("USB photos: $reason")
        disconnect(reason, endSession = false)
    }

    private suspend fun disconnect(reason: String?, endSession: Boolean) = withContext(Dispatchers.IO) {
        cable.withLock {
            reader = null
            link?.close(endSession)
            link = null
            _status.value = Status.Offline(reason)
        }
    }

    /** Shows progress, unless the connection was lost in the meantime. */
    private suspend fun online(task: String?) = cable.withLock { if (reader != null) _status.value = Status.Online(task) }

    /** Runs one request. A lost connection ends the session; a refusal by the camera doesn't. */
    private suspend fun <T> use(block: (UsbPhotoReader) -> T): T = try {
        cable.withLock { block(reader ?: throw PtpException("The camera isn't connected")) }
    } catch (e: PtpResponseException) {
        throw e
    } catch (e: PtpException) {
        drop(e.message ?: "The USB connection was lost")
        throw e
    }

    // ---- List and thumbnails ----------------------------------------------------

    private suspend fun loadList() {
        val started = System.nanoTime()
        online("Checking for new photos")
        val handles = use { it.handlesNewestFirst() }
        if (handles.isEmpty()) throw PtpException(WRONG_MODE) // and keep the saved list
        val saved = _photos.value
        val present = handles.toHashSet()
        val samples = CameraCatalog.samples(saved).filter { it.handle in present }
        val sameCard = samples.isNotEmpty() && samples.all { isUnchanged(it) }
        val known = if (sameCard) saved.associateBy { it.handle } else emptyMap()

        val found = Array(handles.size) { known[handles[it]] }
        fun publish() { _photos.value = found.filterNotNull() }
        publish()
        val unread = found.indices.filter { found[it] == null }
        unread.forEachIndexed { count, index ->
            currentJob().ensureActive()
            found[index] = use { it.photo(handles[index]) }?.let { CameraPhoto.of(handles[index], it) }
            // Show the newest quickly, then update less often: each update copies the list.
            if (count < 60 && count % 10 == 9 || count % 100 == 99) {
                publish()
                online("Reading photo names: ${count + 1} of ${unread.size}")
            }
            if (count % 500 == 499) save(_photos.value)
        }
        publish()
        save(_photos.value)
        val keys = _photos.value.mapTo(HashSet()) { it.key }
        thumbnailFolder.list()?.filter { it !in keys }?.forEach { File(thumbnailFolder, it).delete() }
        ConnectionLog.add("USB photos: ${_photos.value.size}, read ${unread.size} in ${(System.nanoTime() - started) / 1_000_000_000} s")
    }

    private fun save(photos: List<CameraPhoto>) = writeSafely(listFile, CameraCatalog.encode(photos).toByteArray())

    /** Losing one of these files only costs time, so a full phone isn't reported here. */
    private fun writeSafely(file: File, bytes: ByteArray) {
        runCatching {
            val next = File(folder, "${file.name}.new")
            next.writeBytes(bytes)
            next.renameTo(file)
        }
    }

    private suspend fun isUnchanged(photo: CameraPhoto): Boolean =
        use { it.photo(photo.handle) }?.let { CameraPhoto.of(photo.handle, it) } == photo

    /** The camera could have renumbered its photos, so never copy or show one by number alone. */
    private suspend fun confirm(photo: CameraPhoto) {
        if (isUnchanged(photo)) return
        _photos.value = emptyList()
        save(emptyList())
        val reason = "The photos on the card have changed. Tap Connect to read them again"
        loading?.cancel()
        drop(reason)
        throw PtpException(reason)
    }

    /** First every thumbnail that is quick to get, then the newest of the others, which need the file itself. */
    private suspend fun loadThumbnails() {
        fun missing() = _photos.value.filter { it.key !in hopeless && !File(thumbnailFolder, it.key).exists() }
        for (whole in listOf(false, true)) {
            val todo = if (whole) missing().take(WHOLE_FILE_LIMIT) else missing()
            todo.forEachIndexed { index, photo ->
                currentJob().ensureActive()
                if (index % 10 == 0) online("Loading thumbnails: $index of ${todo.size}")
                if (!File(thumbnailFolder, photo.key).exists()) makeThumbnail(photo, whole)
            }
        }
    }

    fun cachedThumbnail(photo: CameraPhoto): Bitmap? = inMemory[photo.key]

    /** From memory, the phone's storage or the camera, whichever has it first. */
    suspend fun thumbnail(photo: CameraPhoto): Bitmap? = inMemory[photo.key] ?: withContext(Dispatchers.IO) {
        val saved = File(thumbnailFolder, photo.key)
        val bitmap = if (saved.exists()) runCatching { decode(saved.readBytes(), THUMBNAIL_SIDE) }.getOrNull() else null
        when {
            bitmap != null -> bitmap.also { inMemory.put(photo.key, it) }
            _status.value !is Status.Online || photo.key in hopeless -> null
            else -> try {
                makeThumbnail(photo, wholeFile = true)?.also { inMemory.put(photo.key, it) }
            } catch (_: PtpException) {
                null // the status already says the connection was lost
            }
        }
    }

    private suspend fun makeThumbnail(photo: CameraPhoto, wholeFile: Boolean): Bitmap? {
        val target = File(thumbnailFolder, photo.key)
        val ready = use { it.thumbnail(photo.handle) } ?: exifThumbnail(photo)
        ready?.let { bytes ->
            runCatching { decode(bytes, THUMBNAIL_SIDE) }.getOrNull()?.let { bitmap ->
                writeSafely(target, bytes)
                return bitmap
            }
        }
        if (!wholeFile) return null
        val made = when (photo.type) {
            PhotoType.VIDEO -> videoFrame(photo)
            else -> try {
                picture(photo, THUMBNAIL_SIDE)
            } catch (_: IOException) {
                null
            } catch (_: PtpResponseException) {
                null // the camera won't send this one; the rest can still load
            }
        }
        if (made == null) hopeless += photo.key
        else writeSafely(target, ByteArrayOutputStream().also { made.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray())
        return made
    }

    /** HEIC files can hold a small preview near the start, which saves reading and decoding all of it. */
    private suspend fun exifThumbnail(photo: CameraPhoto): ByteArray? {
        if (photo.type != PhotoType.HEIF) return null
        val start = try {
            use { it.part(photo.handle, 0, minOf(photo.sizeBytes, 256L * 1024).toInt()) }
        } catch (_: PtpResponseException) {
            return null
        }
        return HeicDecoder.exif(start)?.let(ExifThumbnail::find)
    }

    private suspend fun videoFrame(photo: CameraPhoto): Bitmap? = withContext(decoder) {
        val source = videoSource(photo) ?: return@withContext null
        runCatching {
            MediaMetadataRetriever().use { video ->
                video.setDataSource(source)
                video.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, THUMBNAIL_SIDE, THUMBNAIL_SIDE)
            }
        }.getOrNull()
    }

    // ---- Preview ----------------------------------------------------------------

    /** The photo for full-screen viewing. Nothing is saved. Throws, with a reason to show, if it can't be. */
    suspend fun preview(photo: CameraPhoto): PhotoLoader.Picture = withContext(Dispatchers.IO) {
        confirm(photo)
        PhotoLoader.Picture(picture(photo, PhotoLoader.FULL_SIDE))
    }

    /** Reads a video directly from the camera, or null if it is too large for that. */
    fun videoSource(photo: CameraPhoto): UsbVideoSource? =
        if (photo.sizeBytes > 0xFFFFFFF0L) null
        else UsbVideoSource(photo.sizeBytes) { offset, count -> use { it.part(photo.handle, offset, count) } }

    private suspend fun picture(photo: CameraPhoto, maxSide: Int): Bitmap {
        val file = when (photo.type) {
            PhotoType.TIFF, PhotoType.VIDEO -> throw IOException("Shutterline can't show ${photo.type.label} files")
            PhotoType.RAW -> rawPreview(photo)
            else -> ByteArrayOutputStream(photo.sizeBytes.toInt()).also { out -> use { it.copy(photo.handle, out) {} } }.toByteArray()
        }
        return withContext(decoder) {
            try {
                if (photo.type == PhotoType.HEIF) HeicDecoder.decode(file, maxSide) else decode(file, maxSide)
            } catch (_: OutOfMemoryError) {
                throw IOException("There isn't enough memory to show this photo")
            }
        }
    }

    /** Only the JPEG inside a RAF, which is far smaller than the whole file. */
    private suspend fun rawPreview(photo: CameraPhoto): ByteArray {
        val range = RafPreview.locate(use { it.part(photo.handle, 0, RafPreview.HEADER_SIZE) })
            ?: throw IOException("This RAF has no preview")
        val out = ByteArrayOutputStream(range.length)
        while (out.size() < range.length) {
            val part = use { it.part(photo.handle, range.offset.toLong() + out.size(), minOf(PART, range.length - out.size())) }
            if (part.isEmpty()) throw IOException("The preview in this RAF is incomplete")
            out.write(part)
        }
        return out.toByteArray()
    }

    private fun decode(bytes: ByteArray, maxSide: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            decoder.setTargetSampleSize(max(1, max(info.size.width, info.size.height) / maxSide))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }

    // ---- Copying ----------------------------------------------------------------

    /** Copies [photos] into [folder] (HEIC as JPEG), skipping any already there with the same name and size. */
    fun copy(photos: List<CameraPhoto>, folder: Uri) {
        if (photos.isEmpty() || copying?.isActive == true) return
        stopRequested = false
        _copy.value = Copy.Running(1, photos.size, photos.first().name, 0)
        runCatching { context.startForegroundService(Intent(context, UsbLoadService::class.java)) }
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
                        confirm(photo)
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
                        ended = "${e.message}. "
                        break
                    } catch (e: IOException) {
                        ended = "Couldn't save ${photo.name}: ${e.message}. "
                        break
                    }
                }
            } catch (e: CancellationException) {
                throw e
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

    private suspend fun currentJob() = kotlinx.coroutines.currentCoroutineContext()

    private companion object {
        const val WRONG_MODE = "No photos found on the camera. Unplug it, set its USB connection mode to USB CARD READER, " +
            "then plug it back in"
        const val THUMBNAIL_SIDE = 320
        const val PART = 2 * 1024 * 1024
        /** Each of these takes seconds; older ones are made when you scroll to them. */
        const val WHOLE_FILE_LIMIT = 300
        const val IDLE_MS = 60_000L
    }
}
