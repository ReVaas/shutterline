package dev.revaas.shutterline.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import android.os.SystemClock
import dev.revaas.shutterline.ble.LocationProvider
import dev.revaas.shutterline.data.LocationMode
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Location for the camera, from Android's own LocationManager (no Google Play
 * services). Honours the user's mode: OFF never reads location; WHILE_OPEN only
 * while Shutterline is on screen; ALWAYS while the camera is connected.
 */
class PhoneLocation(
    private val context: Context,
    private val mode: StateFlow<LocationMode>,
    private val appVisible: StateFlow<Boolean>,
) : LocationProvider {

    private val manager = context.getSystemService(LocationManager::class.java)

    override suspend fun currentFix(): LocationProvider.Fix? {
        val allowed = when (mode.value) {
            LocationMode.OFF -> false
            LocationMode.WHILE_OPEN -> appVisible.value
            LocationMode.ALWAYS -> true
        }
        if (!allowed || !hasPermission()) return null
        val location = recent() ?: fresh() ?: return null
        return LocationProvider.Fix(location.latitude, location.longitude, location.altitude, location.time)
    }

    private fun hasPermission() =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun providers(): List<String> =
        listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }

    @SuppressLint("MissingPermission")
    private fun recent(maxAgeMs: Long = 30_000): Location? =
        providers().mapNotNull { manager.getLastKnownLocation(it) }
            .filter { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < maxAgeMs * 1_000_000 }
            .minByOrNull { it.accuracy }

    @SuppressLint("MissingPermission")
    private suspend fun fresh(): Location? {
        val provider = providers().firstOrNull() ?: return null
        return withTimeoutOrNull(20_000) {
            suspendCancellableCoroutine { cont ->
                val cancel = CancellationSignal()
                cont.invokeOnCancellation { cancel.cancel() }
                manager.getCurrentLocation(provider, cancel, context.mainExecutor) { cont.resume(it) }
            }
        }
    }
}
