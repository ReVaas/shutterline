package dev.revaas.shutterline

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.Intent
import dev.revaas.shutterline.ConnectionLog
import dev.revaas.shutterline.ble.CameraScanner
import dev.revaas.shutterline.ble.FoundCamera
import dev.revaas.shutterline.ble.CameraSession
import dev.revaas.shutterline.ble.SessionState
import dev.revaas.shutterline.data.SavedCamera
import dev.revaas.shutterline.data.Settings
import dev.revaas.shutterline.location.PhoneLocation
import dev.revaas.shutterline.service.CameraService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Overall connection status shown in the UI and the notification. */
sealed interface Status {
    data object Idle : Status
    data object Searching : Status
    data class Session(val state: SessionState) : Status
}

/**
 * Owns the single camera connection for the whole app. The foreground service
 * keeps the process alive while this is active; the UI only observes it.
 */
@SuppressLint("MissingPermission")
class CameraController(private val app: Context) {

    val settings = Settings(app)
    val appVisible = MutableStateFlow(false)
    private val location = PhoneLocation(app, settings.locationMode, appVisible)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val session = MutableStateFlow<CameraSession?>(null)
    private val searching = MutableStateFlow(false)
    private var runJob: Job? = null
    /** True while the user wants to be connected; drives automatic reconnection. */
    private var wanted = false

    @OptIn(ExperimentalCoroutinesApi::class)
    val status: StateFlow<Status> = session.flatMapLatest { s ->
        if (s == null) searching.flatMapLatest { flowOf(if (it) Status.Searching else Status.Idle) }
        else s.state.flatMapLatest { flowOf(Status.Session(it)) }
    }.stateIn(scope, SharingStarted.Eagerly, Status.Idle)

    val scanner = CameraScanner(app)

    /** First-time pairing with a camera found by the scanner. */
    fun pair(found: FoundCamera, name: String) {
        ConnectionLog.clear()
        ConnectionLog.add("pairing: advert type=${found.advert.typeByte} length=${found.advert.length} rssi=${found.rssi}")
        settings.saveCamera(SavedCamera(found.device.address, name, found.advert.tag))
        connect()
    }

    /** Connects to the saved camera and keeps reconnecting until [disconnect]. */
    fun connect() {
        if (settings.camera.value == null) return
        wanted = true
        app.startForegroundService(Intent(app, CameraService::class.java))
        runJob?.cancel()
        runJob = scope.launch {
            while (wanted) {
                val saved = settings.camera.value ?: break
                val device = findCamera(saved) ?: continue
                val s = CameraSession(app, device, scope, location)
                session.value = s
                s.start()
                if (s.state.value is SessionState.Ready && device.address != saved.address) {
                    // The camera can use a different address once bonded; remember the new one.
                    settings.saveCamera(saved.copy(address = device.address))
                }
                // Stay here until the link ends, then look for the camera again.
                val end = s.state.first {
                    it is SessionState.Disconnected || it is SessionState.Failed || it is SessionState.Bonded
                }
                // The Wi-Fi transport is tied to this Bluetooth link (the AP and its credentials
                // live with it); tear it down so the next link starts a fresh one.
                teardownWifi()
                s.close()
                session.value = null
                if (wanted && end !is SessionState.Bonded) delay(3_000)
            }
        }
    }

    /**
     * A bonded secure camera only accepts a connection after it has been seen
     * advertising, so scan for it first (up to a minute at a time).
     */
    private suspend fun findCamera(saved: SavedCamera): BluetoothDevice? {
        searching.value = true
        ConnectionLog.detail("scanning for the camera")
        try {
            val found = withTimeoutOrNull(60_000) {
                scanner.scan().first {
                    it.device.address == saved.address || (saved.tag != null && it.advert.tag == saved.tag)
                }
            }
            ConnectionLog.onChange("scan", if (found == null) "camera not found yet (still looking)" else "camera found")
            return found?.device
        } catch (e: Exception) {
            ConnectionLog.onChange("scanError", "scan error: ${e.message}")
            delay(5_000)
            return null
        } finally {
            searching.value = false
        }
    }

    fun disconnect() {
        wanted = false
        runJob?.cancel()
        scope.launch { teardownWifi() }
        session.value?.close()
        session.value = null
        searching.value = false
        app.stopService(Intent(app, CameraService::class.java))
    }

    /** Forgets the camera in Shutterline. The Android bond is removed in system settings. */
    fun forget() {
        disconnect()
        settings.saveCamera(null)
    }

    // ---- Shared Wi-Fi/PTP transport ---------------------------------------------
    //
    // Every Wi-Fi operation (read, dump, write test, live control) shares ONE camera
    // connection, serialized by [wifiMutex]. This matters because binding the app to the
    // camera's Wi-Fi is process-global: two independent joins would stomp on each other
    // (one's teardown unbinds the other's socket -> ECONNABORTED / broken pipe). Sharing one
    // transport also means a second action skips the whole hand-off (no re-join, no mode
    // select) and runs instantly while the connection is already up.

    private var ptp: dev.revaas.shutterline.ptp.PtpClient? = null
    private var wifiJoiner: dev.revaas.shutterline.wifi.WifiJoiner? = null
    private var transportSession: CameraSession? = null
    /** Which Wi-Fi function the open transport was launched for (remote-shooting vs image import). */
    private var transportFunction: Int? = null
    private val wifiMutex = Mutex()
    /** True while the live-control session wants the transport kept open between actions. */
    private var keepTransport = false

    private val remoteShooting = dev.revaas.shutterline.ble.FujiPackets.FUNCTION_REMOTE_SHOOTING
    private val imageViewing = dev.revaas.shutterline.ble.FujiPackets.FUNCTION_IN_CAMERA_VIEWING

    /**
     * Returns a healthy, open PTP client for the current camera, reusing the shared one when it is
     * still alive, tied to the same Bluetooth session, and launched for the same Wi-Fi function
     * ([functionCode]); otherwise it does the Wi-Fi hand-off (with a few retries — the camera can
     * refuse the first connect right after a mode select). [registerRemote] drives the full
     * remote-control promotion; image import passes false. Must hold [wifiMutex].
     */
    private suspend fun ensureTransport(
        s: CameraSession,
        functionCode: Int,
        registerRemote: Boolean,
    ): dev.revaas.shutterline.ptp.PtpClient {
        ptp?.let { if (it.isHealthy() && transportSession === s && transportFunction == functionCode) return it }
        cleanupTransport()
        var last: Exception? = null
        for (attempt in 1..3) {
            val joiner = dev.revaas.shutterline.wifi.WifiJoiner(app)
            try {
                val creds = s.launchWifi(functionCode)
                val network = joiner.join(creds.ssid, creds.passphrase)
                val client = dev.revaas.shutterline.ptp.PtpClient(network.socketFactory)
                client.open(registerRemote = registerRemote)
                wifiJoiner = joiner
                ptp = client
                transportSession = s
                transportFunction = functionCode
                return client
            } catch (e: Exception) {
                last = e
                runCatching { joiner.release() }
                ConnectionLog.add("Wi-Fi connect attempt $attempt failed: ${e.message}")
                if (attempt < 3) delay(2_500)
            }
        }
        throw last ?: IllegalStateException("could not connect to the camera over Wi-Fi")
    }

    /**
     * Runs [block] on the shared transport, holding [wifiMutex] for the whole operation so no two
     * Wi-Fi actions overlap. Tears the transport down afterwards unless the live session wants it
     * kept open, or if the socket died during the operation (so the next action rebuilds it).
     */
    private suspend fun <T> withTransport(
        functionCode: Int = remoteShooting,
        registerRemote: Boolean = true,
        block: suspend (dev.revaas.shutterline.ptp.PtpClient) -> T,
    ): T {
        val s = session.value
        if (s == null || s.state.value !is SessionState.Ready) {
            throw IllegalStateException("Connect the camera over Bluetooth first")
        }
        return wifiMutex.withLock {
            val client = ensureTransport(s, functionCode, registerRemote)
            val result = runCatching { block(client) }
            if (result.isFailure && ptp?.isHealthy() != true) cleanupTransport()
            else if (!keepTransport) cleanupTransport()
            result.getOrThrow()
        }
    }

    private fun cleanupTransport() {
        runCatching { ptp?.close() }
        wifiJoiner?.release()
        ptp = null
        wifiJoiner = null
        transportSession = null
        transportFunction = null
    }

    /** Tears down the Wi-Fi transport and ends any live session. Call when the BLE link ends. */
    private suspend fun teardownWifi() {
        liveHeartbeat?.cancel()
        liveHeartbeat = null
        keepTransport = false
        wifiMutex.withLock { cleanupTransport() }
        if (_live.value !is LiveSession.Idle) _live.value = LiveSession.Idle
    }

    // ---- Read live settings over Wi-Fi ------------------------------------------

    private val _liveRead = MutableStateFlow<LiveRead>(LiveRead.Idle)
    val liveRead: StateFlow<LiveRead> = _liveRead
    private val liveReadRunning = java.util.concurrent.atomic.AtomicBoolean(false)

    fun readLiveSettings() {
        if (!liveReadRunning.compareAndSet(false, true)) return
        scope.launch {
            try {
                _liveRead.value = LiveRead.Connecting
                val reading = withTransport { client ->
                    _liveRead.value = LiveRead.Reading
                    dev.revaas.shutterline.ptp.LiveSettings.read(client)
                }
                val lines = readLines(reading)
                val unavailable = reading.entries.count { !it.available }
                ConnectionLog.add("read ${reading.decoded.size} settings from the camera (${lines.size - reading.decoded.size} reported but not labelled)")
                _liveRead.value = LiveRead.Done(reading.decoded, lines, unavailable)
            } catch (e: Exception) {
                ConnectionLog.add("read live settings failed: ${e.message}")
                _liveRead.value = LiveRead.Failed(e.message ?: e.javaClass.simpleName)
            } finally {
                liveReadRunning.set(false)
            }
        }
    }

    val usbPhotos = dev.revaas.shutterline.usb.UsbPhotos(app, scope)

    fun closeUsbPhotos() { scope.launch { usbPhotos.close() } }

    /** Reads the base recipe over a USB cable. Independent of Bluetooth and Wi-Fi, and read only. */
    fun readUsbRecipe() {
        if (!liveReadRunning.compareAndSet(false, true)) return
        scope.launch {
            try {
                _liveRead.value = LiveRead.ConnectingUsb
                usbPhotos.close() // only one of them can use the cable
                val recipe = dev.revaas.shutterline.usb.UsbCamera(app).readRecipe()
                val reading = recipe.reading
                val missing = reading.entries.filter { it.decoded == null }.map { it.setting.label }
                ConnectionLog.add("USB recipe read: ${recipe.model} ${recipe.firmware}, ${reading.decoded.size} of ${reading.entries.size} settings")
                val note = buildString {
                    append("These are the camera's base settings, not those of a custom slot (C1, C2…). ")
                    append("Exposure settings aren't sent over USB, so a saved profile uses the app's defaults for them")
                    if (missing.isNotEmpty()) append(", and for: ${missing.joinToString(", ")}")
                    append(". WB shift hasn't been checked against the camera yet.")
                }
                _liveRead.value = LiveRead.Done(reading.decoded, readLines(reading), unavailable = 0, note = note)
            } catch (e: Exception) {
                ConnectionLog.add("USB recipe read failed: ${e.message}")
                _liveRead.value = LiveRead.Failed(e.message ?: e.javaClass.simpleName)
            } finally {
                liveReadRunning.set(false)
            }
        }
    }

    private fun readLines(reading: dev.revaas.shutterline.ptp.LiveSettings.Reading) =
        reading.entries.filter { it.available }.map { e ->
            LiveRead.Line(
                label = e.setting.label,
                value = e.decoded?.let { e.setting.describe(it) } ?: "${e.hex} (not labelled yet)",
                mapped = e.decoded != null,
            )
        }

    fun clearLiveRead() { _liveRead.value = LiveRead.Idle }

    // ---- Diagnostics: dump raw camera settings to For Claude --------------------

    private val _dumpStatus = MutableStateFlow<String?>(null)
    val dumpStatus: StateFlow<String?> = _dumpStatus
    private val dumpRunning = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Reads every setting over Wi-Fi (decoded and raw) and sends a report to For Claude. */
    fun dumpCameraSettings() {
        if (!dumpRunning.compareAndSet(false, true)) return
        scope.launch {
            try {
                _dumpStatus.value = "Connecting over Wi-Fi…"
                val report = withTransport { client ->
                    _dumpStatus.value = "Reading settings…"
                    // Read the bulk event list first (the camera's current values for many
                    // properties at once); it is the reliable source. We deliberately do NOT call
                    // 0x902B here — the X-T50 hangs on it and drops the connection.
                    val events = runCatching { client.getEvents() }.getOrDefault(emptyMap())
                    val recipe = runCatching { client.getPropValue(dev.revaas.shutterline.ptp.PtpPackets.DPC_RECIPE_BLOB) }.getOrDefault(ByteArray(0))
                    val reading = dev.revaas.shutterline.ptp.LiveSettings.read(client)
                    buildString {
                        appendLine("Shutterline ${BuildConfig.VERSION_NAME} camera settings dump")
                        appendLine("firmware ${(session.value?.state?.value as? SessionState.Ready)?.info?.firmware}")
                        reading.firstError?.let { appendLine("first read error: $it") }
                        appendLine()

                        appendLine("== Recipe blob (prop 0xD185): ${recipe.size} bytes ==")
                        if (recipe.isEmpty()) {
                            appendLine("(camera returned no recipe blob)")
                        } else {
                            appendLine("format: [index] name = value (hex)")
                            for (f in dev.revaas.shutterline.ptp.PtpPackets.parseRecipe(recipe)) {
                                appendLine("[%2d] %-20s = %d (0x%08X)".format(f.index, f.name, f.value, f.value))
                            }
                            appendLine("-- raw bytes (first ${minOf(recipe.size, 640)}) --")
                            appendLine(recipe.take(640).joinToString(" ") { "%02x".format(it) })
                        }
                        appendLine()

                        appendLine("== Event values (prop 0xD212): ${events.size} entries ==")
                        appendLine("format: code = value (hex)")
                        for ((code, value) in events) appendLine("0x%04X = %d (0x%08X)".format(code, value, value))
                        appendLine()

                        appendLine("== Our schema settings (GetDevicePropValue per code) ==")
                        appendLine("format: id [ptpCode] label: <raw bytes> -> meaning")
                        for (entry in reading.entries) {
                            val setting = entry.setting
                            val code = "0x%04X".format(setting.ptpCode)
                            val meaning = when {
                                entry.decoded != null -> "${setting.describe(entry.decoded)} (value ${entry.decoded})"
                                entry.available -> "reported but not mapped to a known value"
                                else -> "unavailable (camera returned no value)"
                            }
                            appendLine("${setting.id} [$code] ${setting.label}: ${entry.hex} -> $meaning")
                        }
                        appendLine()

                        appendLine("== Connection log (recent) ==")
                        for (line in ConnectionLog.lines.value.takeLast(40)) appendLine(line)
                    }
                }
                val file = dev.revaas.shutterline.report.ForClaude.writeReport(
                    app, dev.revaas.shutterline.report.ForClaude.reportName("test", "settings"), report,
                )
                _dumpStatus.value = dev.revaas.shutterline.report.ForClaude.send(app, file)
            } catch (e: Exception) {
                ConnectionLog.add("settings dump failed: ${e.message}")
                _dumpStatus.value = "Failed: ${e.message}"
            } finally {
                dumpRunning.set(false)
            }
        }
    }

    fun clearDumpStatus() { _dumpStatus.value = null }

    // ---- Diagnostics: write a setting to the camera and read it back ------------

    private val _writeTest = MutableStateFlow<String?>(null)
    val writeTest: StateFlow<String?> = _writeTest
    private val writeTestRunning = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Proof of the write path: toggles the camera's film simulation (Provia <-> Velvia) over
     * Wi-Fi and reads it back to confirm the camera accepted the change. Film simulation is one
     * of the settings the camera exposes in the current mode, so it is a safe, reversible test.
     */
    fun writeTestSetting() {
        if (!writeTestRunning.compareAndSet(false, true)) return
        scope.launch {
            try {
                _writeTest.value = "Connecting over Wi-Fi…"
                val result = withTransport { client ->
                    val setting = dev.revaas.shutterline.profiles.CameraSettings.filmSimulation
                    val before = dev.revaas.shutterline.ptp.PtpPackets.readUInt(client.getPropValue(setting.ptpCode))
                    val target = if (before == 1) 2 else 1 // toggle Provia <-> Velvia
                    _writeTest.value = "Setting film simulation to ${setting.describe(target)}…"
                    client.setPropValue(setting.ptpCode, dev.revaas.shutterline.ptp.PtpPackets.valueBytes16(target))
                    kotlinx.coroutines.delay(400)
                    val after = dev.revaas.shutterline.ptp.PtpPackets.readUInt(client.getPropValue(setting.ptpCode))
                    val ok = after == target
                    val msg = if (ok) {
                        "Write OK: film simulation is now ${setting.describe(after)} (was ${setting.describe(before)})."
                    } else {
                        "Write not applied: asked for ${setting.describe(target)}, camera still reports ${setting.describe(after)}."
                    }
                    ConnectionLog.add("write test: $msg")
                    val report = buildString {
                        appendLine("Shutterline ${BuildConfig.VERSION_NAME} write test")
                        appendLine("firmware ${(session.value?.state?.value as? SessionState.Ready)?.info?.firmware}")
                        appendLine(msg)
                        appendLine("film simulation ${setting.ptpCode.let { "0x%04X".format(it) }}: before=$before, asked=$target, after=$after")
                        appendLine()
                        appendLine("== Connection log (recent) ==")
                        for (line in ConnectionLog.lines.value.takeLast(40)) appendLine(line)
                    }
                    msg to report
                }
                val (msg, report) = result
                val file = dev.revaas.shutterline.report.ForClaude.writeReport(
                    app, dev.revaas.shutterline.report.ForClaude.reportName("test", "write"), report,
                )
                _writeTest.value = "$msg\n${dev.revaas.shutterline.report.ForClaude.send(app, file)}"
            } catch (e: Exception) {
                ConnectionLog.add("write test failed: ${e.message}")
                _writeTest.value = "Failed: ${e.message}"
            } finally {
                writeTestRunning.set(false)
            }
        }
    }

    fun clearWriteTest() { _writeTest.value = null }

    // ---- Photo import over Wi-Fi ------------------------------------------------

    private val _import = MutableStateFlow<ImportState>(ImportState.Idle)
    val importState: StateFlow<ImportState> = _import
    private val importRunning = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Imports photos from the camera into the user-chosen folder [tree] (a persisted SAF tree URI).
     * Uses the plain image-transfer Wi-Fi mode — no full remote-control promotion — then lists the
     * camera's objects and streams each image that is not already in the folder. Skips files whose
     * name is already present, so it is safe to run repeatedly.
     */
    fun importPhotos(tree: android.net.Uri) {
        if (!importRunning.compareAndSet(false, true)) return
        // Import is exclusive with live control: drop any kept-open remote transport so we rebuild
        // in image-transfer mode and release the Wi-Fi afterwards.
        liveHeartbeat?.cancel()
        liveHeartbeat = null
        keepTransport = false
        scope.launch {
            try {
                _import.value = ImportState.Running(0, 0, "Connecting over Wi-Fi…")
                val existing = dev.revaas.shutterline.storage.SafFolder.existingNames(app, tree)
                val result = withTransport(functionCode = imageViewing, registerRemote = false) { client ->
                    val storages = client.getStorageIds().ifEmpty { listOf(0xFFFFFFFF.toInt()) }
                    val handles = storages.flatMap { client.getObjectHandles(it) }
                    // Fetch info, keep images only, oldest handle last so we import newest first.
                    val images = handles.mapNotNull { h ->
                        runCatching { h to client.getObjectInfo(h) }.getOrNull()
                    }.filter { it.second.isPhoto }.reversed()
                    val total = images.size
                    var imported = 0
                    var skipped = 0
                    var failed = 0
                    _import.value = ImportState.Running(0, total, null)
                    for ((index, pair) in images.withIndex()) {
                        val (handle, info) = pair
                        if (info.name in existing || dev.revaas.shutterline.storage.PhotoSaver.savedName(info.name) in existing) {
                            skipped++
                            _import.value = ImportState.Running(index + 1, total, null)
                            continue
                        }
                        _import.value = ImportState.Running(index, total, info.name)
                        val wrote = runCatching {
                            dev.revaas.shutterline.storage.PhotoSaver.save(app, tree, info.name) { out ->
                                client.streamObject(handle, out)
                            }
                        }
                        if (wrote.isSuccess) imported++ else {
                            failed++
                            ConnectionLog.add("import ${info.name} failed: ${wrote.exceptionOrNull()?.message}")
                        }
                        _import.value = ImportState.Running(index + 1, total, info.name)
                    }
                    Triple(imported, skipped, failed)
                }
                ConnectionLog.add("import done: ${result.first} new, ${result.second} already there, ${result.third} failed")
                _import.value = ImportState.Done(result.first, result.second, result.third)
            } catch (e: Exception) {
                ConnectionLog.add("import failed: ${e.message}")
                _import.value = ImportState.Failed(e.message ?: e.javaClass.simpleName)
            } finally {
                importRunning.set(false)
            }
        }
    }

    fun clearImport() { _import.value = ImportState.Idle }

    // ---- Live control: a persistent Wi-Fi/PTP session for reading and changing settings --------

    private var liveHeartbeat: Job? = null
    private val _live = MutableStateFlow<LiveSession>(LiveSession.Idle)
    val live: StateFlow<LiveSession> = _live

    /** Opens the Wi-Fi/PTP session once and keeps it open, so settings can be read and changed. */
    fun openLive() {
        if (_live.value == LiveSession.Connecting) return
        scope.launch {
            val s = session.value
            if (s == null || s.state.value !is SessionState.Ready) {
                _live.value = LiveSession.Failed("Connect the camera over Bluetooth first")
                return@launch
            }
            _live.value = LiveSession.Connecting
            val connected = wifiMutex.withLock {
                try {
                    val client = ensureTransport(s, remoteShooting, registerRemote = true)
                    keepTransport = true
                    _live.value = buildLive(client)
                    true
                } catch (e: Exception) {
                    ConnectionLog.add("live control failed: ${e.message}")
                    keepTransport = false
                    cleanupTransport()
                    _live.value = LiveSession.Failed(e.message ?: e.javaClass.simpleName)
                    false
                }
            }
            if (connected) startLiveHeartbeat()
        }
    }

    /** Re-reads the camera on a timer so the session stays alive and the display stays current. */
    private fun startLiveHeartbeat() {
        liveHeartbeat?.cancel()
        liveHeartbeat = scope.launch {
            while (true) {
                delay(10_000)
                val alive = wifiMutex.withLock {
                    val p = ptp ?: return@withLock false
                    try {
                        if (_live.value is LiveSession.Ready) _live.value = buildLive(p)
                        true
                    } catch (e: Exception) {
                        ConnectionLog.add("live control lost: ${e.message}")
                        keepTransport = false
                        cleanupTransport()
                        _live.value = LiveSession.Failed("Lost the connection to the camera.")
                        false
                    }
                }
                if (!alive) break
            }
        }
    }

    fun refreshLive() = scope.launch {
        wifiMutex.withLock {
            val p = ptp ?: return@withLock
            runCatching { _live.value = buildLive(p) }
        }
    }

    /** Changes one setting on the camera over the open session, then re-reads to confirm. */
    fun writeLive(settingId: String, value: Int) = scope.launch {
        wifiMutex.withLock {
            val p = ptp ?: return@withLock
            val setting = dev.revaas.shutterline.profiles.CameraSettings.byId[settingId] ?: return@withLock
            (_live.value as? LiveSession.Ready)?.let { _live.value = it.copy(busy = true) }
            val target = setting.describe(value)
            try {
                val code = dev.revaas.shutterline.ptp.CameraCodec.toCamera(setting, value)
                p.setPropValue(setting.ptpCode, dev.revaas.shutterline.ptp.PtpPackets.valueBytes16(code))
                delay(300)
                val after = buildLive(p)
                val confirmed = after.decoded[settingId] == value
                val note = if (confirmed) "${setting.label} is now $target ✓"
                    else "Asked for ${setting.label} $target; camera reports ${after.decoded[settingId]?.let { setting.describe(it) } ?: "no change"}"
                ConnectionLog.add("live change: $note")
                _live.value = after.copy(lastChange = note)
            } catch (e: Exception) {
                ConnectionLog.add("live change failed: ${e.message}")
                runCatching { _live.value = buildLive(p).copy(lastChange = "Couldn't change ${setting.label}: ${e.message}") }
            }
        }
    }

    fun closeLive() {
        liveHeartbeat?.cancel()
        liveHeartbeat = null
        keepTransport = false
        scope.launch { wifiMutex.withLock { cleanupTransport(); _live.value = LiveSession.Idle } }
    }

    private suspend fun buildLive(p: dev.revaas.shutterline.ptp.PtpClient): LiveSession.Ready {
        val reading = dev.revaas.shutterline.ptp.LiveSettings.read(p)
        val lines = reading.entries.filter { it.available }.map { e ->
            LiveRead.Line(
                label = e.setting.label,
                value = e.decoded?.let { e.setting.describe(it) } ?: "${e.hex} (not labelled yet)",
                mapped = e.decoded != null,
            )
        }
        return LiveSession.Ready(lines, reading.decoded)
    }

    fun takePhoto() = scope.launch { runCatching { session.value?.takePhoto() } }
    fun halfPress(down: Boolean) = scope.launch {
        runCatching {
            session.value?.shutter(if (down) CameraSession.ShutterAction.HALF_PRESS else CameraSession.ShutterAction.RELEASE)
        }
    }
    fun syncClockNow() = scope.launch { runCatching { session.value?.syncClockNow() } }
}

/** Progress of a photo import over Wi-Fi. */
sealed interface ImportState {
    data object Idle : ImportState
    data class Running(val done: Int, val total: Int, val current: String?) : ImportState
    data class Done(val imported: Int, val skipped: Int, val failed: Int) : ImportState
    data class Failed(val reason: String) : ImportState
}

sealed interface LiveRead {
    data object Idle : LiveRead
    data object Connecting : LiveRead
    data object ConnectingUsb : LiveRead
    data object Reading : LiveRead
    data class Done(
        val decoded: Map<String, Int>,
        val lines: List<Line>,
        val unavailable: Int,
        /** What to know before saving this reading as a profile. */
        val note: String? = null,
    ) : LiveRead
    data class Failed(val reason: String) : LiveRead

    /** One line for the current-settings display: a label, its value, and whether it's labelled. */
    data class Line(val label: String, val value: String, val mapped: Boolean)
}

/** State of the persistent live-control session (kept-open Wi-Fi/PTP). */
sealed interface LiveSession {
    data object Idle : LiveSession
    data object Connecting : LiveSession
    data class Ready(
        val lines: List<LiveRead.Line>,
        val decoded: Map<String, Int>,
        val busy: Boolean = false,
        val lastChange: String? = null,
    ) : LiveSession
    data class Failed(val reason: String) : LiveSession
}
