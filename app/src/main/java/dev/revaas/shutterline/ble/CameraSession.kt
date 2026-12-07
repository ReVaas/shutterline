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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.time.LocalDateTime
import java.time.ZoneOffset

/** A fix to send to the camera, or null if location sync is off or no fix is available. */
fun interface LocationProvider {
    suspend fun currentFix(): Fix?

    data class Fix(val latitude: Double, val longitude: Double, val altitudeMetres: Double, val timeMillis: Long)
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
            log("connecting (bond=${bondName(device.bondState)})")
            val client = GattClient(context, device).also { gatt = it }
            client.connect()
            log("connected")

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
            log("ready: model=${info.model} firmware=${info.firmware}")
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
        log("identification read: ${status.size} bytes, flags=%02x %02x".format(
            status.getOrElse(2) { 0 }.toInt() and 0xFF, status.getOrElse(3) { 0 }.toInt() and 0xFF))
        log("writing identification acknowledgement")
        try {
            client.write(FujiGatt.SVC_PAIRING, FujiGatt.CHR_IDENTIFICATION, FujiPackets.identificationAck(status))
        } catch (e: GattException) {
            throw GattException(
                "The camera hung up during the handshake. Usually Android and the camera disagree about " +
                    "the pairing: forget the camera in Android's Bluetooth settings and on the camera, then pair again",
                e.status,
            )
        }
        log("identification acknowledged")
        client.write(FujiGatt.SVC_PAIRING, FujiGatt.CHR_CLIENT_NAME, FujiPackets.clientName(clientName))
        log("client name sent")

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
                .onFailure { log("subscribe ${chr.toString().take(8)} failed: ${it.message}") }
        }
        log("subscribed to $ok of ${subscriptions.size}")

        runCatching {
            client.subscribe(FujiGatt.SVC_SETTINGS, FujiGatt.CHR_LOCATION_INTERVAL)
            client.write(FujiGatt.SVC_SETTINGS, FujiGatt.CHR_LOCATION_INTERVAL, FujiPackets.locationInterval())
            log("location interval set")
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
                FujiGatt.CHR_TIME_REQUEST -> { ConnectionLog.add("camera asked for the time"); syncClock(client) }
                FujiGatt.CHR_LOCATION_REQUEST -> if (FujiPackets.isLocationRequest(n.value)) sendLocation(client)
            }
        } catch (e: Exception) {
            Log.w(TAG, "request from camera failed", e)
        }
    }

    private suspend fun syncClock(client: GattClient) {
        // Local wall-clock time; time-zone sync is not documented yet (see docs/PROTOCOL.md).
        val now = LocalDateTime.now()
        client.write(FujiGatt.SVC_TIME, FujiGatt.CHR_DATE_TIME, FujiPackets.dateTime(now))
        _state.update { if (it is SessionState.Ready) it.copy(lastClockSync = now) else it }
    }

    private suspend fun sendLocation(client: GattClient) {
        val fix = location.currentFix()
        if (fix == null) { ConnectionLog.add("camera asked for location: not sent (off or no fix)"); return }
        ConnectionLog.add("camera asked for location: sending")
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

    fun close() {
        notificationJob?.cancel()
        gatt?.close()
        gatt = null
        _state.value = SessionState.Disconnected
    }

    enum class ShutterAction { HALF_PRESS, PRESS, RELEASE }

    private companion object { const val TAG = "CameraSession" }
}
