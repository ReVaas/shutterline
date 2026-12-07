package dev.revaas.shutterline.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

data class FoundCamera(val device: BluetoothDevice, val name: String?, val advert: FujiAdvert, val rssi: Int)

/** Scans for Fujifilm cameras by their manufacturer data. Needs BLUETOOTH_SCAN. */
@SuppressLint("MissingPermission")
class CameraScanner(private val context: Context) {

    fun scan(): Flow<FoundCamera> = callbackFlow {
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner
        if (scanner == null) {
            close(GattException("Bluetooth is off"))
            return@callbackFlow
        }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val data = result.scanRecord?.getManufacturerSpecificData(FujiGatt.COMPANY_ID)
                val advert = FujiAdvert.parse(data) ?: return
                trySend(FoundCamera(result.device, result.scanRecord?.deviceName, advert, result.rssi))
            }

            override fun onScanFailed(errorCode: Int) {
                close(GattException("Scan failed ($errorCode)"))
            }
        }
        val filters = listOf(ScanFilter.Builder().setManufacturerData(FujiGatt.COMPANY_ID, ByteArray(0)).build())
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(filters, settings, callback)
        awaitClose { runCatching { scanner.stopScan(callback) } }
    }
}
