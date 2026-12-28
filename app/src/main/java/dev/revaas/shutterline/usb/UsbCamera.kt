package dev.revaas.shutterline.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.SystemClock
import dev.revaas.shutterline.ptp.PtpException
import dev.revaas.shutterline.ptp.UsbPipe
import dev.revaas.shutterline.ptp.UsbPtpSession
import dev.revaas.shutterline.ptp.UsbRecipeReader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Finds a Fujifilm camera on the phone's USB port, asks for access and connects to it. */
class UsbCamera(private val context: Context) {

    /** An open connection. Close it so other apps can use the camera again. */
    class Link internal constructor(
        val pipe: UsbPipe,
        private val connection: UsbDeviceConnection,
        private val still: UsbInterface,
    ) {
        /** [endSession] only while the connection works; it waits for the camera's answer. */
        fun close(endSession: Boolean = false) {
            if (endSession) UsbPtpSession(pipe).close()
            connection.releaseInterface(still)
            connection.close()
        }
    }

    private val manager = context.getSystemService(UsbManager::class.java)

    /** True if a camera with photos or settings is plugged in and Android already allows access to it. */
    fun isReady(): Boolean = manager?.deviceList?.values?.any { device ->
        device.vendorId == FUJIFILM && manager.hasPermission(device) &&
            (0 until device.interfaceCount).any { device.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE }
    } == true

    suspend fun readRecipe(): UsbRecipeReader.Recipe {
        val link = connect(RECIPE_TIMEOUT_MS)
        return withContext(Dispatchers.IO) {
            try { UsbRecipeReader(link.pipe).read() } finally { link.close() }
        }
    }

    /** [totalTimeoutMs] limits the whole connection; without it, each transfer has its own limit. */
    suspend fun connect(totalTimeoutMs: Long? = null): Link {
        val device = manager?.deviceList?.values?.firstOrNull { it.vendorId == FUJIFILM }
            ?: throw PtpException("No Fujifilm camera found on USB. Check the cable and that the camera is on")
        val still = (0 until device.interfaceCount).map(device::getInterface)
            .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE }
            ?: throw PtpException("The camera is in a USB mode without photos or settings. Unplug it and change its USB connection mode")
        if (!manager.hasPermission(device)) requestAccess(device)
        return withContext(Dispatchers.IO) { open(device, still, totalTimeoutMs) }
    }

    private suspend fun requestAccess(device: UsbDevice) {
        val answered = CompletableDeferred<Unit>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { answered.complete(Unit) }
        }
        context.registerReceiver(receiver, IntentFilter(ACTION_ACCESS), Context.RECEIVER_NOT_EXPORTED)
        try {
            // Mutable because Android adds the answer to it; limited to this app by the package name.
            val reply = PendingIntent.getBroadcast(
                context, 0, Intent(ACTION_ACCESS).setPackage(context.packageName), PendingIntent.FLAG_MUTABLE,
            )
            manager.requestPermission(device, reply)
            withTimeoutOrNull(ACCESS_TIMEOUT_MS) { answered.await() }
        } finally {
            context.unregisterReceiver(receiver)
        }
        if (!manager.hasPermission(device)) throw PtpException("Shutterline wasn't given access to the camera")
    }

    private fun open(device: UsbDevice, still: UsbInterface, totalTimeoutMs: Long?): Link {
        fun endpoint(direction: Int) = (0 until still.endpointCount).map(still::getEndpoint)
            .firstOrNull { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK && it.direction == direction }
            ?: throw PtpException("The camera's USB connection isn't supported")
        val input = endpoint(UsbConstants.USB_DIR_IN)
        val output = endpoint(UsbConstants.USB_DIR_OUT)
        val connection = manager.openDevice(device) ?: throw PtpException("Android couldn't open the camera")
        if (!connection.claimInterface(still, true)) {
            connection.close()
            throw PtpException("Another app is using the camera. Close it and try again")
        }
        return Link(BulkPipe(connection, input, output, totalTimeoutMs), connection, still)
    }

    private class BulkPipe(
        private val connection: UsbDeviceConnection,
        private val input: UsbEndpoint,
        private val output: UsbEndpoint,
        totalTimeoutMs: Long?,
    ) : UsbPipe {
        private val deadline = totalTimeoutMs?.let { SystemClock.elapsedRealtime() + it }
        private val buffer = ByteArray(128 * 1024) // a multiple of every USB packet size

        /** Never 0, which Android takes as "wait forever". */
        private fun remaining(): Int {
            val left = (deadline ?: return TRANSFER_TIMEOUT_MS) - SystemClock.elapsedRealtime()
            if (left <= 0) throw PtpException("The camera took too long to answer over USB")
            return left.toInt()
        }

        override fun write(bytes: ByteArray) {
            if (connection.bulkTransfer(output, bytes, bytes.size, remaining()) != bytes.size) throw PtpException(LOST)
        }

        override fun read(): ByteArray {
            val count = connection.bulkTransfer(input, buffer, buffer.size, remaining())
            if (count < 0) throw PtpException(LOST)
            return buffer.copyOf(count)
        }
    }

    companion object {
        const val FUJIFILM = 0x04CB
        private const val ACTION_ACCESS = "dev.revaas.shutterline.USB_ACCESS"
        private const val ACCESS_TIMEOUT_MS = 60_000L
        private const val RECIPE_TIMEOUT_MS = 15_000L
        private const val TRANSFER_TIMEOUT_MS = 15_000
        private const val LOST = "The camera stopped answering over USB. Unplug it, plug it back in and try again"
    }
}
