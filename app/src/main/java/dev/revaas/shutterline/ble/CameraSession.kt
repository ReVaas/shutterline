package dev.revaas.shutterline.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.content.Context
import android.util.Log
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
        try {
            _state.value = SessionState.Connecting
            var client = GattClient(context, device).also { gatt = it }
            client.connect()

            if (device.bondState != BluetoothDevice.BOND_BONDED) {
                _state.value = SessionState.AwaitingPairingConfirmation
                Bonding.ensureBonded(context, device)
                // After the codes are confirmed the camera drops the link and waits
                // for the now-bonded phone to come back.
                client.close()
                delay(1_500)
                _state.value = SessionState.Connecting
                client = GattClient(context, device).also { gatt = it }
                client.connect()
            }

            _state.value = SessionState.Handshaking
            handshake(client)
            val info = readInfo(client)
            _state.value = SessionState.Ready(info, null, null)
            watchDisconnect(client)
        } catch (e: Exception) {
            Log.w(TAG, "session failed", e)
            gatt?.close()
            _state.value = SessionState.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private suspend fun handshake(client: GattClient) {
        // Fresh read on every connection; encrypted reads can fail briefly while
        // the link is being encrypted, so retry instead of dropping the link.
        val status = retryEncrypted { client.read(FujiGatt.SVC_PAIRING, FujiGatt.CHR_IDENTIFICATION) }
        client.write(FujiGatt.SVC_PAIRING, FujiGatt.CHR_IDENTIFICATION, FujiPackets.identificationAck(status))
        client.write(FujiGatt.SVC_PAIRING, FujiGatt.CHR_CLIENT_NAME, FujiPackets.clientName(clientName))

        // Start serving requests before subscribing so no early request is missed.
        notificationJob = scope.launch {
            client.notifications.collect { n -> handleNotification(client, n) }
        }

        val required = listOf(
            FujiGatt.SVC_STATE to FujiGatt.CHR_STATE_IND_1,
            FujiGatt.SVC_STATE to FujiGatt.CHR_STATE_IND_2,
            FujiGatt.SVC_STATE to FujiGatt.CHR_TIME_REQUEST,
            FujiGatt.SVC_STATE to FujiGatt.CHR_LOCATION_REQUEST,
            FujiGatt.SVC_SETTINGS to FujiGatt.CHR_SETTINGS_NOTIFY[0],
            FujiGatt.SVC_SETTINGS to FujiGatt.CHR_SETTINGS_NOTIFY[1],
        )
        for ((svc, chr) in required) client.subscribe(svc, chr)

        val optional = listOf(FujiGatt.SVC_STATE to FujiGatt.CHR_STATE_NOT_6) +
            FujiGatt.CHR_SETTINGS_NOTIFY.drop(2).map { FujiGatt.SVC_SETTINGS to it }
        for ((svc, chr) in optional) {
            runCatching { client.subscribe(svc, chr) }.onFailure { Log.i(TAG, "optional subscribe $chr: ${it.message}") }
        }

        client.subscribe(FujiGatt.SVC_SETTINGS, FujiGatt.CHR_LOCATION_INTERVAL)
        client.write(FujiGatt.SVC_SETTINGS, FujiGatt.CHR_LOCATION_INTERVAL, FujiPackets.locationInterval())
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
                FujiGatt.CHR_TIME_REQUEST -> syncClock(client)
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
        val fix = location.currentFix() ?: return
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
