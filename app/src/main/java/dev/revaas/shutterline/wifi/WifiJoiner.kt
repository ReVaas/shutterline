package dev.revaas.shutterline.wifi

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import dev.revaas.shutterline.ConnectionLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Joins the camera's Wi-Fi access point for the life of this object, without giving up the
 * phone's normal internet. We request a specific Wi-Fi network by SSID and passphrase and
 * bind this app's traffic to it, so sockets to the camera go over Wi-Fi while everything
 * else keeps using mobile data. The first join shows a one-time system prompt to approve
 * connecting to that device Wi-Fi.
 */
class WifiJoiner(context: Context) {

    /** The Fujifilm access point and its PTP/IP command port. */
    companion object {
        const val CAMERA_HOST = "192.168.0.1"
        const val COMMAND_PORT = 55740
    }

    private val appContext = context.applicationContext
    private val cm = appContext.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Volatile var network: Network? = null
        private set

    /** True if the phone's location is on (some Android versions need it to join a Wi-Fi by name). */
    fun locationEnabled(): Boolean {
        val lm = appContext.getSystemService(android.location.LocationManager::class.java) ?: return false
        return runCatching { lm.isLocationEnabled }.getOrDefault(false)
    }

    /** Joins the camera Wi-Fi and binds this app to it. Throws with a clear reason on failure. */
    suspend fun join(ssid: String, passphrase: String, timeoutMs: Int = 40_000): Network {
        if (!locationEnabled()) {
            ConnectionLog.add("Wi-Fi join needs the phone's Location switched on")
            throw IllegalStateException("Turn on Location (phone Quick Settings) so Android can join the camera's Wi-Fi")
        }
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .setWpa2Passphrase(passphrase)
            .build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            // The camera access point has no internet; don't let the OS reject it for that.
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        return suspendCancellableCoroutine { cont ->
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(net: Network) {
                    cm.bindProcessToNetwork(net)
                    network = net
                    ConnectionLog.add("joined the camera Wi-Fi")
                    if (cont.isActive) cont.resume(net)
                }

                override fun onUnavailable() {
                    ConnectionLog.add("Android did not join the camera Wi-Fi (prompt declined, or timed out)")
                    if (cont.isActive) {
                        cont.resumeWithException(
                            IllegalStateException("Android did not join the camera Wi-Fi. Approve the \"connect to device\" prompt and stay near the camera."),
                        )
                    }
                }

                override fun onLost(net: Network) {
                    ConnectionLog.add("left the camera Wi-Fi")
                }
            }
            callback = cb
            ConnectionLog.add("asking Android to join the camera Wi-Fi (approve the prompt if it appears)")
            try {
                cm.requestNetwork(request, cb, timeoutMs)
            } catch (e: Exception) {
                ConnectionLog.add("Wi-Fi join request refused: ${e.message}")
                if (cont.isActive) cont.resumeWithException(e)
            }
            cont.invokeOnCancellation { release() }
        }
    }

    /** Opens a TCP connection to the camera's command port, to prove the link works. */
    suspend fun canReachCamera(timeoutMs: Int = 8_000): Boolean = withContext(Dispatchers.IO) {
        val net = network ?: return@withContext false
        val ok = runCatching {
            net.socketFactory.createSocket().use { s: Socket ->
                s.connect(InetSocketAddress(CAMERA_HOST, COMMAND_PORT), timeoutMs)
                true
            }
        }.getOrElse { ConnectionLog.add("camera not reachable yet: ${it.message}"); false }
        if (ok) ConnectionLog.add("camera reachable at $CAMERA_HOST:$COMMAND_PORT")
        ok
    }

    /** Leaves the camera Wi-Fi and restores normal networking. */
    fun release() {
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        runCatching { cm.bindProcessToNetwork(null) }
        callback = null
        network = null
    }
}
