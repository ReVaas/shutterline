package dev.revaas.shutterline.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import dev.revaas.shutterline.ConnectionLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.UUID

class GattException(message: String, val status: Int = -1) : Exception(message)

/**
 * Coroutine wrapper around [BluetoothGatt]. Android allows one outstanding GATT
 * operation at a time, so every operation goes through [opLock].
 *
 * Callers must hold BLUETOOTH_CONNECT; the service checks it before connecting.
 */
@SuppressLint("MissingPermission")
class GattClient(private val context: Context, private val device: BluetoothDevice) {

    data class Notification(val characteristic: UUID, val value: ByteArray)

    private val opLock = Mutex()
    private var gatt: BluetoothGatt? = null
    private var pending: CompletableDeferred<Pair<Int, ByteArray?>>? = null
    private var connectResult: CompletableDeferred<Unit>? = null

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    private val _notifications = MutableSharedFlow<Notification>(
        extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val notifications: SharedFlow<Notification> = _notifications

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when {
                newState == BluetoothProfile.STATE_CONNECTED -> ConnectionLog.detail("link up")
                status == 19 -> ConnectionLog.add("link closed by the camera (asleep, off or refused)")
                else -> ConnectionLog.add("link down: status=$status bond=${device.bondState}")
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                _connected.value = true
                // Ask for a large MTU first (as fuji-bridge does on Android), then discover.
                if (!g.requestMtu(517)) startDiscovery(g)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                _connected.value = false
                connectResult?.completeExceptionally(GattException("disconnected during connect", status))
                pending?.completeExceptionally(GattException("disconnected", status))
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) ConnectionLog.detail("services discovered: ${g.services.size}")
            else ConnectionLog.add("service discovery failed: status=$status")
            if (status == BluetoothGatt.GATT_SUCCESS) connectResult?.complete(Unit)
            else connectResult?.completeExceptionally(GattException("service discovery failed", status))
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int,
        ) { pending?.complete(status to value) }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            pending?.complete(status to null)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            pending?.complete(status to null)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            ConnectionLog.detail("mtu: $mtu (status $status)")
            if (connectResult != null) startDiscovery(g) else pending?.complete(status to null)
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray,
        ) { _notifications.tryEmit(Notification(c.uuid, value)) }
    }

    @Volatile private var discoveryStarted = false

    private fun startDiscovery(g: BluetoothGatt) {
        // Android can report the MTU change twice; discover only once.
        if (discoveryStarted) return
        discoveryStarted = true
        g.discoverServices()
    }

    /**
     * Connects and discovers services. Transient BLE connect failures (e.g. status 133/147,
     * common on Android) are retried in place: a fresh GATT connection is cheaper and far faster
     * than failing the whole session and rescanning for the camera. A failed GATT must be closed
     * before the next attempt, or the next connectGatt tends to fail too.
     */
    suspend fun connect(timeoutMs: Long = 20_000, attempts: Int = 3) {
        var last: Exception? = null
        for (attempt in 1..attempts) {
            val done = CompletableDeferred<Unit>()
            connectResult = done
            discoveryStarted = false
            val g = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
                ?: throw GattException("connectGatt returned null")
            gatt = g
            try {
                withTimeout(timeoutMs) { done.await() }
                return
            } catch (e: Exception) {
                last = e
                runCatching { g.disconnect() }
                runCatching { g.close() }
                gatt = null
                _connected.value = false
                if (attempt < attempts) {
                    ConnectionLog.add("reconnecting to the camera (attempt ${attempt + 1})")
                    delay(1_200)
                }
            } finally {
                connectResult = null
            }
        }
        throw last ?: GattException("could not connect to the camera")
    }

    fun close() {
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        _connected.value = false
        pending?.completeExceptionally(GattException("closed"))
    }

    data class CharInfo(val service: UUID, val uuid: UUID, val properties: Int)

    /** Characteristics of the given services, for diagnostics. */
    fun characteristics(services: Set<UUID>): List<CharInfo> =
        gatt?.services.orEmpty().filter { it.uuid in services }
            .flatMap { s -> s.characteristics.map { CharInfo(s.uuid, it.uuid, it.properties) } }

    /** Finds a characteristic in whichever service holds it. */
    fun find(characteristic: UUID): CharInfo? =
        gatt?.services.orEmpty().firstNotNullOfOrNull { s ->
            s.getCharacteristic(characteristic)?.let { CharInfo(s.uuid, it.uuid, it.properties) }
        }

    fun hasCharacteristic(service: UUID, characteristic: UUID): Boolean =
        gatt?.getService(service)?.getCharacteristic(characteristic) != null

    private fun characteristic(service: UUID, characteristic: UUID): BluetoothGattCharacteristic {
        val g = gatt ?: throw GattException("not connected")
        return g.getService(service)?.getCharacteristic(characteristic)
            ?: throw GattException("missing characteristic $characteristic")
    }

    private suspend fun op(timeoutMs: Long = 10_000, start: (BluetoothGatt) -> Boolean): ByteArray? =
        opLock.withLock {
            val g = gatt ?: throw GattException("not connected")
            val d = CompletableDeferred<Pair<Int, ByteArray?>>()
            pending = d
            try {
                if (!start(g)) throw GattException("operation was not started")
                val (status, value) = withTimeout(timeoutMs) { d.await() }
                if (status != BluetoothGatt.GATT_SUCCESS) throw GattException("GATT status $status", status)
                value
            } finally {
                pending = null
            }
        }

    suspend fun read(service: UUID, characteristic: UUID): ByteArray {
        val c = characteristic(service, characteristic)
        return op { it.readCharacteristic(c) } ?: ByteArray(0)
    }

    suspend fun write(service: UUID, characteristic: UUID, value: ByteArray, withResponse: Boolean = true) {
        val c = characteristic(service, characteristic)
        val type = if (withResponse) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        op { it.writeCharacteristic(c, value, type) == BluetoothStatusCodes.SUCCESS }
    }

    /** Enables notifications (or indications) and waits for the camera to confirm. */
    suspend fun subscribe(service: UUID, characteristic: UUID) {
        val c = characteristic(service, characteristic)
        val g = gatt ?: throw GattException("not connected")
        if (!g.setCharacteristicNotification(c, true)) throw GattException("setCharacteristicNotification failed")
        val ccc = c.getDescriptor(FujiGatt.DESC_CCC) ?: throw GattException("no CCC descriptor on $characteristic")
        val value = if (c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0)
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        op { it.writeDescriptor(ccc, value) == BluetoothStatusCodes.SUCCESS }
    }
}
