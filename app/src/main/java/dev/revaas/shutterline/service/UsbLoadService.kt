package dev.revaas.shutterline.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import dev.revaas.shutterline.MainActivity
import dev.revaas.shutterline.R
import dev.revaas.shutterline.controller
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/** Lets loading and copying over USB carry on while another app is on screen. Stops when they are done. */
class UsbLoadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    @OptIn(FlowPreview::class)
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Loading photos over USB", NotificationManager.IMPORTANCE_LOW))
        try {
            startForeground(ID, notification("Connecting to the camera"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (_: RuntimeException) {
            stopSelf() // Android refused; loading still works while the app is on screen
            return START_NOT_STICKY
        }
        scope.coroutineContext.cancelChildren()
        val activity = controller.usbPhotos.activity
        scope.launch {
            activity.takeWhile { it != null }.collect {}
            stopSelf()
        }
        scope.launch { activity.sample(1_000).collect { text -> text?.let { manager.notify(ID, notification(it)) } } }
        return START_NOT_STICKY
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Photos on the camera")
            .setContentText(text)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "usb-photos"
        const val ID = 2
    }
}
