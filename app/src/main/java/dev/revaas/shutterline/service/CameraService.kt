package dev.revaas.shutterline.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import dev.revaas.shutterline.MainActivity
import dev.revaas.shutterline.R
import dev.revaas.shutterline.Status
import dev.revaas.shutterline.ble.SessionState
import dev.revaas.shutterline.controller
import dev.revaas.shutterline.data.LocationMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the camera connection alive while Shutterline is in the background.
 * Runs only while the user has asked to be connected.
 *
 * The location type is added only in the ALWAYS mode. Because the service is
 * started while the app is on screen, Android keeps "while in use" location
 * access for it; no background-location permission is needed.
 */
class CameraService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Camera connection", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val wantsLocation = controller.settings.locationMode.value == LocationMode.ALWAYS &&
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (wantsLocation) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        startForeground(NOTIFICATION_ID, notification("Looking for your camera"), types)

        scope.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
        scope.launch {
            controller.status.collect { status ->
                getSystemService(NotificationManager::class.java)
                    .notify(NOTIFICATION_ID, notification(describe(status)))
            }
        }
        return START_NOT_STICKY
    }

    private fun describe(status: Status): String = when (status) {
        Status.Idle -> "Not connected"
        Status.Searching -> "Looking for your camera"
        is Status.Session -> when (val s = status.state) {
            SessionState.Connecting, SessionState.Handshaking -> "Connecting"
            SessionState.AwaitingPairingConfirmation -> "Confirm the pairing code"
            SessionState.Bonded -> "Paired, reconnecting"
            is SessionState.Ready -> "Connected" + (s.info.model?.let { " to $it" } ?: "")
            is SessionState.Failed -> "Connection failed, retrying"
            SessionState.Disconnected -> "Camera disconnected, looking again"
        }
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Shutterline")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "connection"
        const val NOTIFICATION_ID = 1
    }
}
