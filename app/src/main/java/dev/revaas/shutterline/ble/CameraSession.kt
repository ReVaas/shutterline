package dev.revaas.shutterline.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.content.Context
import android.util.Log
import dev.revaas.shutterline.ConnectionLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.time.LocalDateTime
import java.time.ZoneOffset

/** A fix to send to the camera, or null if location sync is off or no fix is available. */
interface LocationProvider {
    /** A fix the user's location setting allows us to send, or null (see [whyNot]). */
    suspend fun currentFix(): Fix?

    /** Why the last [currentFix] returned null, in plain words. */
    fun whyNot(): String

    data class Fix(
        val latitude: Double, val longitude: Double, val altitudeMetres: Double,
        val timeMillis: Long, val accuracyMetres: Float,
    )
}

data class CameraInfo(val model: String?, val firmware: String?)

sealed interface SessionState {
    data object Connecting : SessionState
    data object AwaitingPairingConfirmation : SessionState
    data object Handshaking : SessionState
    data class Ready(val info: CameraInfo, val lastClockSync: LocalDateTime?, val lastLocationSync: LocalDateTime?) : SessionState
    data class Failed(val reason: String) : SessionState
    /** Pairing finished; the camera drops the link and must be found again by scanning. */
    data object Bonded : SessionState
    data object Disconnected : SessionState
}

/**
 * One connection to one camera using the secure profile (firmware 1.30 and later):
 * bond, identification handshake, client name, subscriptions, then serve the
 * camera's time and location requests and send shutter commands.
 */
@SuppressLint("MissingPermission")
class CameraSession(
    private val context: Context,
    private val device: BluetoothDevice,
    private val scope: CoroutineScope,
    private val location: LocationProvider,
    private val clientName: String = "Shutterline",
) {
    private val _state = MutableStateFlow<SessionState>(SessionState.Connecting)
    val state: StateFlow<SessionState> = _state

    private var gatt: GattClient? = null
    private var notificationJob: Job? = null

    suspend fun start() {
        val log = ConnectionLog::add
        try {
            _state.value = SessionState.Connecting
            ConnectionLog.detail("connecting (bond=${bondName(device.bondState)})")
            val client = GattClient(context, device).also { gatt = it }
            client.connect()
            ConnectionLog.detail("connected")

            if (device.bondState != BluetoothDevice.BOND_BONDED) {
                _state.value = SessionState.AwaitingPairingConfirmation
                log("not bonded: asking Android to pair; confirm the code on both screens")
                Bonding.ensureBonded(context, device)
                log("bonded")
                // Keep the same link: the camera may only register the phone during the
                // connection in which pairing happened. Let encryption settle first.
                delay(1_200)
                if (!client.connected.value) {
                    log("camera dropped the link after pairing; will find it again")
                    client.close()
                    gatt = null
                    _state.value = SessionState.Bonded
                    return
                }
                log("still connected after pairing: continuing on the same link")
            }

            _state.value = SessionState.Handshaking
            handshake(client)
            val info = readInfo(client)
            log("connected and ready (firmware ${info.firmware})")
            _state.value = SessionState.Ready(info, null, null)
            watchDisconnect(client)
        } catch (e: Exception) {
            Log.w(TAG, "session failed", e)
            val status = (e as? GattException)?.status?.takeIf { it >= 0 }?.let { " (status $it)" } ?: ""
            log("FAILED: ${e.javaClass.simpleName}: ${e.message}$status")
            gatt?.close()
            gatt = null
            _state.value = SessionState.Failed((e.message ?: e.javaClass.simpleName) + status)
        }
    }

    private fun bondName(state: Int) = when (state) {
        BluetoothDevice.BOND_BONDED -> "bonded"
        BluetoothDevice.BOND_BONDING -> "bonding"
        else -> "none"
    }

    private suspend fun handshake(client: GattClient) {
        val log = ConnectionLog::add
        // Fresh read on every connection; encrypted reads can fail briefly while
        // the link is being encrypted, so retry instead of dropping the link.
        val status = retryEncrypted { client.read(FujiGatt.SVC_PAIRING, FujiGatt.CHR_IDENTIFICATION) }
        // Bytes 2 and 3 are flags; bytes 0 and 1 may identify the phone, so they stay out of the log.
        ConnectionLog.detail("identification read: ${status.size} bytes, flags=%02x %02x".format(
            status.getOrElse(2) { 0 }.toInt() and 0xFF, status.getOrElse(3) { 0 }.toInt() and 0xFF))
        ConnectionLog.detail("writing identification acknowledgement")
        try {
            client.write(FujiGatt.SVC_PAIRING, FujiGatt.CHR_IDENTIFICATION, FujiPackets.identificationAck(status))
        } catch (e: GattException) {
            throw GattException(
                "The camera hung up during the handshake. Usually Android and the camera disagree about " +
                    "the pairing: forget the camera in Android's Bluetooth settings and on the camera, then pair again",
                e.status,
            )
        }
        ConnectionLog.detail("identification acknowledged")
        client.write(FujiGatt.SVC_PAIRING, FujiGatt.CHR_CLIENT_NAME, FujiPackets.clientName(clientName))
        ConnectionLog.detail("client name sent")

        // Start serving requests before subscribing so no early request is missed.
        notificationJob = scope.launch {
            client.notifications.collect { n -> handleNotification(client, n) }
        }

        val subscriptions = listOf(
            FujiGatt.SVC_STATE to FujiGatt.CHR_STATE_IND_1,
            FujiGatt.SVC_STATE to FujiGatt.CHR_STATE_IND_2,
            FujiGatt.SVC_STATE to FujiGatt.CHR_TIME_REQUEST,
            FujiGatt.SVC_STATE to FujiGatt.CHR_LOCATION_REQUEST,
            FujiGatt.SVC_STATE to FujiGatt.CHR_STATE_NOT_6,
        ) + FujiGatt.CHR_SETTINGS_NOTIFY.map { FujiGatt.SVC_SETTINGS to it }
        var ok = 0
        for ((svc, chr) in subscriptions) {
            runCatching { client.subscribe(svc, chr) }
                .onSuccess { ok++ }
                .onFailure {
                    val line = "subscribe ${chr.toString().take(8)} failed: ${it.message}"
                    if (chr in FujiGatt.KNOWN_ABSENT_ON_XT50) ConnectionLog.detail(line) else log(line)
                }
        }
        ConnectionLog.detail("subscribed to $ok of ${subscriptions.size}")

        runCatching {
            client.subscribe(FujiGatt.SVC_SETTINGS, FujiGatt.CHR_LOCATION_INTERVAL)
            client.write(FujiGatt.SVC_SETTINGS, FujiGatt.CHR_LOCATION_INTERVAL, FujiPackets.locationInterval())
            ConnectionLog.detail("location interval set")
        }.onFailure { log("location interval failed: ${it.message}") }
    }

    private suspend fun <T> retryEncrypted(attempts: Int = 15, block: suspend () -> T): T {
        var last: Exception? = null
        repeat(attempts) {
            try {
                return block()
            } catch (e: GattException) {
                val encryptionPending = e.status == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION ||
                    e.status == BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION
                if (!encryptionPending) throw e
                ConnectionLog.add("encrypted read not ready yet (status ${e.status}), retrying")
                last = e
                delay(2_000)
            }
        }
        throw last ?: GattException("encrypted read failed")
    }

    private suspend fun readInfo(client: GattClient): CameraInfo {
        suspend fun str(chr: java.util.UUID) = runCatching {
            client.read(FujiGatt.SVC_DEVICE_INFO, chr).toString(Charsets.UTF_8).trim('\u0000', ' ')
        }.getOrNull()
        return CameraInfo(model = str(FujiGatt.CHR_MODEL), firmware = str(FujiGatt.CHR_FIRMWARE))
    }

    private suspend fun handleNotification(client: GattClient, n: GattClient.Notification) {
        try {
            when (n.characteristic) {
                FujiGatt.CHR_TIME_REQUEST -> {
                    syncClock(client)
                    ConnectionLog.detail("camera asked for the time: answered")
                }
                FujiGatt.CHR_LOCATION_REQUEST -> if (FujiPackets.isLocationRequest(n.value)) sendLocation(client)
            }
        } catch (e: Exception) {
            Log.w(TAG, "request from camera failed", e)
            ConnectionLog.add("answering the camera failed: ${e.message}")
        }
    }

    private suspend fun syncClock(client: GattClient) {
        val now = LocalDateTime.now()
        client.write(FujiGatt.SVC_TIME, FujiGatt.CHR_DATE_TIME, FujiPackets.dateTime(now))
        // Also send UTC time and the home time zone, if the camera has that characteristic.
        // The camera needs its Time Difference set to Home for this to take effect.
        if (client.hasCharacteristic(FujiGatt.SVC_TIME, FujiGatt.CHR_UTC_TIME_ZONE)) {
            val instant = java.time.Instant.now()
            val zone = java.time.ZoneId.systemDefault().rules
            val utc = LocalDateTime.ofInstant(instant, ZoneOffset.UTC)
            client.write(
                FujiGatt.SVC_TIME, FujiGatt.CHR_UTC_TIME_ZONE,
                FujiPackets.utcTimeAndZone(
                    utc,
                    zone.getStandardOffset(instant).totalSeconds,
                    zone.isDaylightSavings(instant),
                ),
            )
        }
        _state.update { if (it is SessionState.Ready) it.copy(lastClockSync = now) else it }
    }

    private suspend fun sendLocation(client: GattClient) {
        val fix = location.currentFix()
        if (fix == null) {
            ConnectionLog.onChange("location", "location requests: not answered (${location.whyNot()})")
            return
        }
        ConnectionLog.onChange("location", "location requests: answering")
        writeFix(client, fix)
    }

    private suspend fun writeFix(client: GattClient, fix: LocationProvider.Fix) {
        val utc = LocalDateTime.ofEpochSecond(fix.timeMillis / 1000, 0, ZoneOffset.UTC)
        client.write(
            FujiGatt.SVC_LOCATION, FujiGatt.CHR_LOCATION,
            FujiPackets.location(fix.latitude, fix.longitude, fix.altitudeMetres, utc),
        )
        _state.update { if (it is SessionState.Ready) it.copy(lastLocationSync = LocalDateTime.now()) else it }
    }

    private fun watchDisconnect(client: GattClient) {
        scope.launch {
            client.connected.collect { connected ->
                if (!connected && _state.value is SessionState.Ready) {
                    ConnectionLog.add("camera disconnected")
                    notificationJob?.cancel()
                    _state.value = SessionState.Disconnected
                }
            }
        }
    }

    /** Sync the clock now, without waiting for the camera to ask. */
    suspend fun syncClockNow() { gatt?.let { syncClock(it) } }

    private val shutterLock = kotlinx.coroutines.sync.Mutex()

    /** Command and parameter must reach the camera as a pair, never interleaved. */
    suspend fun shutter(action: ShutterAction) = shutterLock.withLock {
        val client = gatt ?: return@withLock
        val param = when (action) {
            ShutterAction.HALF_PRESS -> FujiPackets.SHUTTER_HALF_PRESS
            ShutterAction.PRESS -> FujiPackets.SHUTTER_PRESS
            ShutterAction.RELEASE -> FujiPackets.SHUTTER_RELEASE
        }
        client.write(FujiGatt.SVC_CONTROL, FujiGatt.CHR_SHUTTER, FujiPackets.SHUTTER_COMMAND)
        client.write(FujiGatt.SVC_CONTROL, FujiGatt.CHR_SHUTTER, param)
    }

    /** Full press and release: one photo (or the start of a burst while held). */
    suspend fun takePhoto() {
        shutter(ShutterAction.PRESS)
        delay(150)
        shutter(ShutterAction.RELEASE)
    }

    // ---- Wi-Fi hand-off ---------------------------------------------------------

    data class WifiCredentials(val ssid: String, val passphrase: String)

    /**
     * Asks the camera to launch its Wi-Fi access point and returns its credentials.
     * The passphrase is never logged. The access-point-state characteristic is already
     * subscribed as part of the handshake, so we just wait for it to report "up".
     */
    suspend fun launchWifi(
        functionCode: Int = FujiPackets.FUNCTION_IN_CAMERA_VIEWING,
        timeoutMs: Long = 30_000,
    ): WifiCredentials {
        val client = gatt ?: throw GattException("not connected")

        // Always tell the camera which function to launch, even if its Wi-Fi is already up:
        // otherwise it stays in whatever mode it was last started in (e.g. limited image transfer
        // rather than remote shooting), and the PTP session is stuck in that limited state.
        val alreadyUp = apAlreadyUp(client)
        ConnectionLog.add(if (alreadyUp) "camera Wi-Fi already on; selecting mode" else "asking the camera to start Wi-Fi")
        client.write(
            FujiGatt.SVC_CONTROL, FujiGatt.CHR_FUNCTION_LAUNCH,
            FujiPackets.functionLaunch(functionCode),
        )
        if (alreadyUp) {
            // Give the mode switch a moment; the AP stays up, so there is no "up" notification.
            delay(1_500)
        } else {
            // Wait for it to come up, watching both notifications and the readable state.
            val cameUp = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                while (true) {
                    if (apAlreadyUp(client)) break
                    val note = kotlinx.coroutines.withTimeoutOrNull(1_500) {
                        client.notifications.first {
                            it.characteristic == FujiGatt.CHR_AP_STATE && FujiPackets.isApUp(it.value)
                        }
                    }
                    if (note != null) break
                }
                true
            }
            if (cameUp != true) throw GattException("the camera did not start its Wi-Fi in time")
            ConnectionLog.add("camera Wi-Fi is up")
        }

        // SSID and passphrase are regenerated per session, so read them now.
        val ssid = client.read(FujiGatt.SVC_SETTINGS, FujiGatt.CHR_WIFI_SSID).toCString()
        val passphrase = client.read(FujiGatt.SVC_SETTINGS, FujiGatt.CHR_WIFI_PASSPHRASE).toCString()
        if (ssid.isEmpty() || passphrase.isEmpty()) {
            throw GattException("the camera did not report Wi-Fi credentials")
        }
        ConnectionLog.add("got Wi-Fi name and password from the camera")
        return WifiCredentials(ssid, passphrase)
    }

    /** Reads the access-point state characteristic and returns true if the Wi-Fi is up. */
    private suspend fun apAlreadyUp(client: GattClient): Boolean =
        runCatching { FujiPackets.isApUp(client.read(FujiGatt.SVC_STATE, FujiGatt.CHR_AP_STATE)) }
            .getOrDefault(false)

    private fun ByteArray.toCString(): String =
        toString(Charsets.UTF_8).substringBefore('\u0000').trim()

    fun close() {
        notificationJob?.cancel()
        gatt?.close()
        gatt = null
        _state.value = SessionState.Disconnected
    }

    enum class ShutterAction { HALF_PRESS, PRESS, RELEASE }

    private companion object { const val TAG = "CameraSession" }
}
