package dev.revaas.shutterline.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import dev.revaas.shutterline.ConnectionLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout

/**
 * OS-level LE bonding. The camera shows a 6-digit code and Android shows the same
 * code; the user confirms on both. The bond belongs to Android, not to us.
 */
@SuppressLint("MissingPermission")
object Bonding {

    suspend fun ensureBonded(context: Context, device: BluetoothDevice, timeoutMs: Long = 120_000) {
        if (device.bondState == BluetoothDevice.BOND_BONDED) return
        val result = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                if (d?.address != device.address) return
                val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
                ConnectionLog.add("bond state -> $state")
                when (state) {
                    BluetoothDevice.BOND_BONDED -> result.complete(true)
                    BluetoothDevice.BOND_NONE -> result.complete(false)
                }
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
        try {
            val started = device.bondState == BluetoothDevice.BOND_BONDING || device.createBond()
            ConnectionLog.add("pairing request started=$started")
            if (!started) {
                throw GattException("Android refused to start pairing")
            }
            val ok = withTimeout(timeoutMs) { result.await() }
            if (!ok) throw GattException("Pairing was cancelled or the codes did not match")
        } finally {
            context.unregisterReceiver(receiver)
        }
    }
}
