package dev.revaas.shutterline.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.revaas.shutterline.CameraController
import dev.revaas.shutterline.Status
import dev.revaas.shutterline.ble.FoundCamera
import dev.revaas.shutterline.ble.FujiAdvert
import dev.revaas.shutterline.ble.SessionState
import dev.revaas.shutterline.data.LocationMode
import kotlinx.coroutines.withTimeoutOrNull
import java.time.format.DateTimeFormatter

private val BLUETOOTH_PERMISSIONS = arrayOf(
    Manifest.permission.BLUETOOTH_SCAN,
    Manifest.permission.BLUETOOTH_CONNECT,
    Manifest.permission.POST_NOTIFICATIONS,
)

private fun Context.granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

@Composable
fun ShutterlineApp(controller: CameraController) {
    val context = LocalContext.current
    val scheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    MaterialTheme(colorScheme = scheme) {
        Scaffold { padding ->
            Column(
                modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text("Shutterline", style = MaterialTheme.typography.headlineMedium)
                val camera by controller.settings.camera.collectAsState()
                if (camera == null) PairScreen(controller) else CameraScreen(controller, camera!!.name)
                LocationCard(controller)
            }
        }
    }
}

@Composable
private fun withBluetooth(onGranted: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.BLUETOOTH_SCAN] == true && result[Manifest.permission.BLUETOOTH_CONNECT] == true) onGranted()
    }
    return {
        if (BLUETOOTH_PERMISSIONS.all { context.granted(it) }) onGranted() else launcher.launch(BLUETOOTH_PERMISSIONS)
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun PairScreen(controller: CameraController) {
    var scanning by remember { mutableStateOf(false) }
    val found = remember { mutableStateListOf<FoundCamera>() }
    val startScan = withBluetooth { found.clear(); scanning = true }

    LaunchedEffect(scanning) {
        if (!scanning) return@LaunchedEffect
        withTimeoutOrNull(30_000) {
            runCatching {
                controller.scanner.scan().collect { cam ->
                    val i = found.indexOfFirst { it.device.address == cam.device.address }
                    if (i >= 0) found[i] = cam else found.add(cam)
                }
            }
        }
        scanning = false
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Pair your camera", style = MaterialTheme.typography.titleMedium)
            Text(
                "On the camera: MENU › Network/USB setting › Bluetooth/Smartphone setting › Pairing. " +
                    "Then search here and tap your camera. Both screens will show the same 6-digit code: confirm it on both.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(onClick = startScan, enabled = !scanning) { Text(if (scanning) "Searching…" else "Search for cameras") }
            found.forEach { cam ->
                val label = cam.name ?: "Fujifilm camera"
                val note = when (cam.advert.profile) {
                    FujiAdvert.Profile.SECURE -> "ready to pair"
                    FujiAdvert.Profile.BASIC -> "older firmware: not supported yet"
                    FujiAdvert.Profile.UNKNOWN -> "unknown mode"
                }
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = cam.advert.profile == FujiAdvert.Profile.SECURE) {
                            scanning = false
                            controller.pair(cam.device, label)
                        }
                        .padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(label, style = MaterialTheme.typography.bodyLarge)
                    Text(note, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun CameraScreen(controller: CameraController, name: String) {
    val status by controller.status.collectAsState()
    val connect = withBluetooth { controller.connect() }
    val time = DateTimeFormatter.ofPattern("HH:mm:ss")

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            val text = when (val s = status) {
                Status.Idle -> "Not connected"
                Status.Searching -> "Looking for the camera. Turn it on, or half-press the shutter to wake it."
                is Status.Session -> when (val st = s.state) {
                    SessionState.Connecting -> "Connecting…"
                    SessionState.AwaitingPairingConfirmation -> "Confirm the 6-digit code on the camera and on the phone."
                    SessionState.Handshaking -> "Setting up…"
                    is SessionState.Ready -> buildString {
                        append("Connected")
                        st.info.model?.let { append(" · $it") }
                        st.info.firmware?.let { append(" · firmware $it") }
                        st.lastClockSync?.let { append("\nClock synced at ${it.format(time)}") }
                        st.lastLocationSync?.let { append("\nLocation sent at ${it.format(time)}") }
                    }
                    is SessionState.Failed -> "Connection failed: ${st.reason}. Retrying."
                    SessionState.Disconnected -> "Camera disconnected. Looking again."
                }
            }
            Text(text, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (status == Status.Idle) Button(onClick = connect) { Text("Connect") }
                else OutlinedButton(onClick = { controller.disconnect() }) { Text("Disconnect") }
                TextButton(onClick = { controller.forget() }) { Text("Forget camera") }
            }
        }
    }

    val ready = (status as? Status.Session)?.state is SessionState.Ready
    if (ready) ShutterCard(controller)
}

@Composable
private fun ShutterCard(controller: CameraController) {
    Card(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Tap to take a photo. Press and hold to focus, release to cancel.", style = MaterialTheme.typography.bodySmall)
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(120.dp).pointerInput(Unit) {
                    var focusing = false
                    detectTapGestures(
                        onTap = { controller.takePhoto() },
                        onLongPress = { focusing = true; controller.halfPress(true) },
                        onPress = {
                            tryAwaitRelease()
                            // Only a long press started a half-press that needs releasing.
                            if (focusing) { focusing = false; controller.halfPress(false) }
                        },
                    )
                },
            ) { Box(contentAlignment = Alignment.Center) { Text("Shutter", color = MaterialTheme.colorScheme.onPrimary) } }
            OutlinedButton(onClick = { controller.syncClockNow() }) { Text("Sync clock now") }
        }
    }
}

@Composable
private fun LocationCard(controller: CameraController) {
    val context = LocalContext.current
    val mode by controller.settings.locationMode.collectAsState()
    var pending by remember { mutableStateOf<LocationMode?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true) pending?.let { controller.settings.setLocationMode(it) }
        pending = null
    }
    fun choose(m: LocationMode) {
        if (m == LocationMode.OFF || context.granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            controller.settings.setLocationMode(m)
        } else {
            pending = m
            launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("Location in photos", style = MaterialTheme.typography.titleMedium)
            Text(
                "The camera has no GPS. Shutterline can send it the phone's location so photos are geotagged. " +
                    "Location is stored inside each photo file.",
                style = MaterialTheme.typography.bodySmall,
            )
            val options = listOf(
                LocationMode.OFF to "Off",
                LocationMode.WHILE_OPEN to "Only while Shutterline is open",
                LocationMode.ALWAYS to "Always while the camera is connected",
            )
            options.forEach { (m, label) ->
                Row(
                    Modifier.fillMaxWidth().height(44.dp)
                        .selectable(selected = mode == m, role = Role.RadioButton, onClick = { choose(m) }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = mode == m, onClick = null)
                    Text(label, Modifier.padding(start = 8.dp))
                }
            }
            if (mode == LocationMode.ALWAYS) {
                Text(
                    "Takes effect the next time you connect. Uses the connection notification; no background-location permission.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
