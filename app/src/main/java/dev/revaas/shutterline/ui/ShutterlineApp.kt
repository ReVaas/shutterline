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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import androidx.core.net.toUri
import kotlinx.coroutines.launch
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
        var tab by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
        var crashed by remember { mutableStateOf(dev.revaas.shutterline.report.CrashRecorder.pending(context)) }
        Scaffold { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                if (crashed) {
                    Card(Modifier.fillMaxWidth().padding(12.dp)) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Shutterline closed unexpectedly last time. Send the error to For Claude?", style = MaterialTheme.typography.bodyMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = {
                                    val msg = runCatching { dev.revaas.shutterline.report.CrashRecorder.send(context) }.getOrElse { "Not sent: ${it.message}" }
                                    android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
                                    crashed = false
                                }) { Text("Send to For Claude") }
                                TextButton(onClick = { dev.revaas.shutterline.report.CrashRecorder.clear(context); crashed = false }) { Text("Dismiss") }
                            }
                        }
                    }
                }
                androidx.compose.material3.TabRow(selectedTabIndex = tab) {
                    androidx.compose.material3.Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Camera") })
                    androidx.compose.material3.Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Photos") })
                    androidx.compose.material3.Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("Testing") })
                }
                if (tab == 1) {
                    PhotosTab(controller) // scrolls by itself
                } else Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (tab == 0) {
                        val camera by controller.settings.camera.collectAsState()
                        if (camera == null) PairScreen(controller) else CameraScreen(controller, camera!!.name)
                        LocationCard(controller)
                        StorageCard()
                        ProfilesCard(controller)
                        UpdateCard()
                        LicensesCard()
                    } else {
                        TestingTab(controller)
                    }
                }
            }
        }
    }
}

@Composable
private fun TestingTab(controller: CameraController) {
    val status by controller.status.collectAsState()
    val ready = (status as? Status.Session)?.state is SessionState.Ready
    val dumpStatus by controller.dumpStatus.collectAsState()
    val writeTest by controller.writeTest.collectAsState()

    Text("Diagnostics. Results can be sent to For Claude.", style = MaterialTheme.typography.bodySmall)

    if (!ready) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("Connect the camera over Bluetooth (Camera tab) to read its settings.", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }

    if (ready) LiveControlCard(controller)

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Diagnostics", style = MaterialTheme.typography.titleMedium)
            Text("Read every camera setting (including the ones not mapped yet) and send the report, with the recent connection log, to For Claude. Helps map the remaining settings.", style = MaterialTheme.typography.bodySmall)
            dumpStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = ready, onClick = { controller.dumpCameraSettings() }) { Text("Dump settings to For Claude") }
                if (dumpStatus != null) TextButton(onClick = { controller.clearDumpStatus() }) { Text("Clear") }
            }
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Write test", style = MaterialTheme.typography.titleMedium)
            Text("Checks that Shutterline can change a setting on the camera: it toggles the film simulation (Provia ↔ Velvia) and reads it back. This changes the camera's film simulation.", style = MaterialTheme.typography.bodySmall)
            writeTest?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = ready, onClick = { controller.writeTestSetting() }) { Text("Write a test setting") }
                if (writeTest != null) TextButton(onClick = { controller.clearWriteTest() }) { Text("Clear") }
            }
        }
    }

    LogCard()
}

@Composable
private fun LiveControlCard(controller: CameraController) {
    val live by controller.live.collectAsState()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Live control", style = MaterialTheme.typography.titleMedium)
            Text(
                "Keeps the Wi-Fi connection open so you can see and change settings without " +
                    "reconnecting each time.",
                style = MaterialTheme.typography.bodySmall,
            )
            when (val l = live) {
                dev.revaas.shutterline.LiveSession.Idle ->
                    Button(onClick = { controller.openLive() }) { Text("Start live control") }
                dev.revaas.shutterline.LiveSession.Connecting ->
                    Text("Connecting over Wi-Fi… approve the prompt if it appears.", style = MaterialTheme.typography.bodySmall)
                is dev.revaas.shutterline.LiveSession.Failed -> {
                    Text("Couldn't connect: ${l.reason}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    Button(onClick = { controller.openLive() }) { Text("Try again") }
                }
                is dev.revaas.shutterline.LiveSession.Ready -> {
                    val filmSim = dev.revaas.shutterline.profiles.CameraSettings.filmSimulation
                    val current = l.decoded[filmSim.id]
                    var expanded by remember { mutableStateOf(false) }
                    Text("Change film simulation", style = MaterialTheme.typography.labelLarge)
                    Box {
                        OutlinedButton(onClick = { expanded = true }, enabled = !l.busy) {
                            Text(current?.let { filmSim.describe(it) } ?: "Choose…")
                        }
                        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                            filmSim.options.forEach { opt ->
                                DropdownMenuItem(
                                    text = { Text(opt.label) },
                                    onClick = { expanded = false; controller.writeLive(filmSim.id, opt.code) },
                                )
                            }
                        }
                    }
                    if (l.busy) Text("Applying…", style = MaterialTheme.typography.bodySmall)
                    l.lastChange?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }

                    HorizontalDivider()
                    Text("Current settings", style = MaterialTheme.typography.labelLarge)
                    l.lines.forEach { line ->
                        Text(
                            "${line.label}: ${line.value}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (line.mapped) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { controller.refreshLive() }) { Text("Refresh") }
                        TextButton(onClick = { controller.closeLive() }) { Text("Disconnect") }
                    }
                }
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
    var staleBond by remember { mutableStateOf<FoundCamera?>(null) }
    val context = LocalContext.current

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
            staleBond?.let { cam ->
                Text(
                    "Android still remembers this camera from an earlier pairing. While the camera is in pairing " +
                        "mode that old pairing no longer works. Open Bluetooth settings, find the camera (it may be " +
                        "under \"Previously connected devices\"), tap the gear icon, then Forget. Come back and search again.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        staleBond = null
                        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
                    }) { Text("Open Bluetooth settings") }
                    TextButton(onClick = { staleBond = null; controller.pair(cam, cam.name ?: "Fujifilm camera") }) {
                        Text("Try anyway")
                    }
                }
            }
            found.forEach { cam ->
                val label = cam.name ?: "Fujifilm camera"
                val note = when (cam.advert.profile) {
                    FujiAdvert.Profile.SECURE -> "ready to pair"
                    FujiAdvert.Profile.BASIC -> "older firmware: not supported yet"
                    FujiAdvert.Profile.UNKNOWN -> "mode ${cam.advert.typeByte}: try pairing"
                }
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = cam.advert.profile != FujiAdvert.Profile.BASIC) {
                            scanning = false
                            if (cam.device.bondState == android.bluetooth.BluetoothDevice.BOND_BONDED) staleBond = cam
                            else controller.pair(cam, label)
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
                    SessionState.Bonded -> "Paired. Reconnecting…"
                    SessionState.Handshaking -> "Setting up…"
                    is SessionState.Ready -> buildString {
                        append("Connected")
                        st.info.firmware?.let { append(" · firmware ${it.trimStart('0')}") }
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
    if (ready) {
        ShutterCard(controller)
    }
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

@Composable
private fun LogCard() {
    val context = LocalContext.current
    val lines by dev.revaas.shutterline.ConnectionLog.lines.collectAsState()
    val verbose by dev.revaas.shutterline.ConnectionLog.verbose.collectAsState()
    var open by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Connection log", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { open = !open }) { Text(if (open) "Hide" else "Show (${lines.size})") }
            }
            if (open) {
                Text(
                    "No addresses or serial numbers are logged. Share it to send it to Claude.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(android.content.Intent.EXTRA_SUBJECT, "Shutterline connection log")
                            putExtra(android.content.Intent.EXTRA_TEXT, dev.revaas.shutterline.ConnectionLog.text())
                        }
                        context.startActivity(android.content.Intent.createChooser(send, "Share log"))
                    }) { Text("Share") }
                    OutlinedButton(onClick = { dev.revaas.shutterline.ConnectionLog.clear() }) { Text("Clear") }
                }
                Row(
                    Modifier.fillMaxWidth().selectable(
                        selected = verbose, role = Role.Switch,
                        onClick = { dev.revaas.shutterline.ConnectionLog.verbose.value = !verbose },
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.Switch(checked = verbose, onCheckedChange = null)
                    Text("Detailed log (every step)", Modifier.padding(start = 12.dp))
                }
                Text(
                    lines.joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                )
            }
        }
    }
}

private sealed interface UpdateUi {
    data object Idle : UpdateUi
    data object Checking : UpdateUi
    data object UpToDate : UpdateUi
    data class Available(val release: dev.revaas.shutterline.update.Updater.Release) : UpdateUi
    data class Downloading(val progress: Float) : UpdateUi
    data object NeedsPermission : UpdateUi
    data class Error(val message: String) : UpdateUi
}

@Composable
private fun UpdateCard() {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var ui by remember { mutableStateOf<UpdateUi>(UpdateUi.Idle) }
    val updater = dev.revaas.shutterline.update.Updater

    fun install(release: dev.revaas.shutterline.update.Updater.Release) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            ui = UpdateUi.NeedsPermission
            context.startActivity(
                android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    "package:${context.packageName}".toUri(),
                ),
            )
            return
        }
        scope.launch {
            ui = UpdateUi.Downloading(0f)
            ui = try {
                val apk = updater.download(context, release) { p -> ui = UpdateUi.Downloading(p) }
                updater.install(context, apk)
                UpdateUi.Available(release)
            } catch (e: Exception) {
                UpdateUi.Error(e.message ?: "Download failed")
            }
        }
    }

    fun check() {
        scope.launch {
            ui = UpdateUi.Checking
            ui = try {
                val latest = updater.latest()
                if (latest != null && updater.isNewer(latest)) UpdateUi.Available(latest) else UpdateUi.UpToDate
            } catch (e: java.net.UnknownHostException) {
                UpdateUi.Error(
                    "No internet for Shutterline. On GrapheneOS: Settings › Apps › Shutterline › " +
                        "Permissions › Network › Allow. Then try again.",
                )
            } catch (e: Exception) {
                UpdateUi.Error(e.message ?: "Could not reach GitHub")
            }
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Updates", style = MaterialTheme.typography.titleMedium)
            Text("Installed: ${dev.revaas.shutterline.BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
            when (val u = ui) {
                UpdateUi.Idle -> {}
                UpdateUi.Checking -> Text("Checking GitHub…")
                UpdateUi.UpToDate -> Text("You have the latest version.")
                is UpdateUi.Available -> Text("${u.release.tag} is available.")
                is UpdateUi.Downloading -> Text("Downloading… ${(u.progress * 100).toInt()}%")
                UpdateUi.NeedsPermission -> Text("Allow Shutterline to install updates, then come back and tap Install again.")
                is UpdateUi.Error -> Text("Problem: ${u.message}")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val available = (ui as? UpdateUi.Available)?.release
                if (available != null) Button(onClick = { install(available) }) { Text("Install ${available.tag}") }
                else if (ui is UpdateUi.NeedsPermission) Button(onClick = { check() }) { Text("Check again") }
                OutlinedButton(
                    onClick = { check() },
                    enabled = ui !is UpdateUi.Checking && ui !is UpdateUi.Downloading,
                ) { Text("Check for updates") }
            }
        }
    }
}



