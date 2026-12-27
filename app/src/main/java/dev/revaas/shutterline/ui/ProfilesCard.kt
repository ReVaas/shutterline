package dev.revaas.shutterline.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.revaas.shutterline.profiles.CameraSettings
import dev.revaas.shutterline.profiles.EnumSetting
import dev.revaas.shutterline.profiles.Profile
import dev.revaas.shutterline.profiles.ProfileAi
import dev.revaas.shutterline.profiles.ProfileStore
import dev.revaas.shutterline.profiles.RangeSetting
import dev.revaas.shutterline.profiles.RawSetting
import kotlinx.coroutines.launch

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ProfilesCard(controller: dev.revaas.shutterline.CameraController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { ProfileStore(context) }
    val profiles by store.profiles.collectAsState()
    val problem by store.problem.collectAsState()
    val liveRead by controller.liveRead.collectAsState()

    var editing by remember { mutableStateOf<Profile?>(null) }
    var aiBase by remember { mutableStateOf<Profile?>(null) }
    var showAi by remember { mutableStateOf(false) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Setting profiles", style = MaterialTheme.typography.titleMedium)
            Text(
                "Save as many camera looks as you like, and let Claude or Gemini help pick the settings.",
                style = MaterialTheme.typography.bodySmall,
            )

            // Read the camera's current settings over Wi-Fi into a profile.
            val reading = liveRead is dev.revaas.shutterline.LiveRead.Connecting || liveRead is dev.revaas.shutterline.LiveRead.Reading ||
                liveRead is dev.revaas.shutterline.LiveRead.ConnectingUsb
            Button(enabled = !reading, onClick = { controller.readLiveSettings() }) {
                Text(if (reading) "Reading from camera…" else "Read current settings over Wi-Fi")
            }
            OutlinedButton(enabled = !reading, onClick = { controller.readUsbRecipe() }) { Text("Read recipe over USB cable") }
            when (val lr = liveRead) {
                is dev.revaas.shutterline.LiveRead.Connecting -> Text("Connecting over Wi-Fi… approve the prompt if it appears.", style = MaterialTheme.typography.bodySmall)
                is dev.revaas.shutterline.LiveRead.ConnectingUsb -> Text("Reading over USB… allow access to the camera if Android asks.", style = MaterialTheme.typography.bodySmall)
                is dev.revaas.shutterline.LiveRead.Reading -> Text("Reading settings…", style = MaterialTheme.typography.bodySmall)
                is dev.revaas.shutterline.LiveRead.Failed -> Text("Couldn't read: ${lr.reason}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                is dev.revaas.shutterline.LiveRead.Done -> {
                    Text("Current camera settings", style = MaterialTheme.typography.labelLarge)
                    if (lr.lines.isEmpty()) {
                        Text("No settings could be read.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        lr.lines.forEach { line ->
                            Text(
                                "${line.label}: ${line.value}",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (line.mapped) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                            )
                        }
                    }
                    lr.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline) }
                    if (lr.unavailable > 0) {
                        Text(
                            "The film recipe (grain, tone, colour, sharpness…) isn't sent over Wi-Fi on this camera. Use the USB cable for those.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.outline,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            scope.launch { store.add(Profile.new("From camera").copy(values = CameraSettings.defaults() + lr.decoded)) }
                            controller.clearLiveRead()
                        }) { Text("Save as profile") }
                        TextButton(onClick = { controller.clearLiveRead() }) { Text("Dismiss") }
                    }
                }
                else -> {}
            }

            problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            if (profiles.isEmpty()) {
                Text("No profiles yet.", style = MaterialTheme.typography.bodyMedium)
            }
            profiles.forEach { p ->
                HorizontalDivider()
                Text(p.name, style = MaterialTheme.typography.bodyLarge)
                Text(p.summary(), style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { editing = p }) { Text("Edit") }
                    TextButton(onClick = { aiBase = p; showAi = true }) { Text("Ask AI") }
                    TextButton(onClick = { scope.launch { store.duplicate(p.id) } }) { Text("Duplicate") }
                    TextButton(onClick = { scope.launch { store.delete(p.id) } }) { Text("Delete") }
                }
            }

            HorizontalDivider()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { editing = Profile.new("New profile") }) { Text("New profile") }
                OutlinedButton(onClick = { aiBase = null; showAi = true }) { Text("AI assist") }
            }
        }
    }

    editing?.let { profile ->
        ProfileEditorDialog(
            initial = profile,
            onSave = { saved ->
                scope.launch {
                    if (profiles.any { it.id == saved.id }) store.update(saved) else store.add(saved)
                }
                editing = null
            },
            onDismiss = { editing = null },
        )
    }

    if (showAi) {
        AiAssistDialog(
            base = aiBase,
            onCreate = { profile -> scope.launch { store.add(profile) }; showAi = false },
            onDismiss = { showAi = false },
        )
    }
}

@Composable
private fun ProfileEditorDialog(initial: Profile, onSave: (Profile) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial.name) }
    var note by remember { mutableStateOf(initial.note) }
    var values by remember { mutableStateOf(initial.values.ifEmpty { CameraSettings.defaults() }) }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(onClick = { onSave(initial.copy(name = name.ifBlank { "Profile" }, note = note, values = values)) }) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text("Edit profile") },
        text = {
            Column(
                Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(note, { note = it }, label = { Text("Note") })
                var group = ""
                CameraSettings.all.forEach { setting ->
                    if (setting.group != group) {
                        group = setting.group
                        Text(group, style = MaterialTheme.typography.labelLarge)
                    }
                    val current = values[setting.id] ?: 0
                    when (setting) {
                        is EnumSetting -> EnumRow(setting, current) { values = values + (setting.id to it) }
                        is RangeSetting -> RangeRow(setting, current) { values = values + (setting.id to it) }
                        // Not editable yet: shown read-only until its value encoding is mapped.
                        is RawSetting -> Text(
                            "${setting.label}: ${setting.describe(current)}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun EnumRow(setting: EnumSetting, value: Int, onChange: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(setting.label, style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { open = true }) { Text(setting.describe(value)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            setting.options.forEach { opt ->
                DropdownMenuItem(text = { Text(opt.label) }, onClick = { onChange(opt.code); open = false })
            }
        }
    }
}

@Composable
private fun RangeRow(setting: RangeSetting, value: Int, onChange: (Int) -> Unit) {
    Column {
        Text("${setting.label}: ${setting.describe(value)}", style = MaterialTheme.typography.bodySmall)
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.toInt()) },
            valueRange = setting.min.toFloat()..setting.max.toFloat(),
            steps = (setting.max - setting.min - 1).coerceAtLeast(0),
        )
    }
}

@Composable
private fun AiAssistDialog(base: Profile?, onCreate: (Profile) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var goal by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("AI profile") }
    var photo by remember { mutableStateOf<android.net.Uri?>(null) }
    val parsed = remember(reply) { ProfileAi.parse(reply) }
    val pickPhoto = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri -> if (uri != null) photo = uri }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(
                enabled = parsed.values.isNotEmpty(),
                onClick = {
                    val base2 = base ?: Profile.new(name)
                    onCreate(base2.copy(id = java.util.UUID.randomUUID().toString(), name = name.ifBlank { "AI profile" }, values = CameraSettings.defaults() + parsed.values))
                },
            ) { Text("Save profile") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Ask Claude or Gemini") },
        text = {
            Column(
                Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("1. Describe the look you want.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(goal, { goal = it }, label = { Text("e.g. flash photos at dusk, low light") }, modifier = Modifier.fillMaxWidth())

                Text("2. Optionally attach a photo for the AI to analyse.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        pickPhoto.launch(
                            androidx.activity.result.PickVisualMediaRequest(
                                androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly,
                            ),
                        )
                    }) { Text(if (photo == null) "Choose a photo" else "Change photo") }
                    if (photo != null) TextButton(onClick = { photo = null }) { Text("Remove") }
                }
                if (photo != null) Text("Photo attached.", style = MaterialTheme.typography.bodySmall)

                Button(onClick = {
                    val prompt = ProfileAi.prompt(goal, base, withPhoto = photo != null)
                    val send = Intent(Intent.ACTION_SEND).apply {
                        putExtra(Intent.EXTRA_TEXT, prompt)
                        val uri = photo
                        if (uri != null) {
                            type = "image/*"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            clipData = android.content.ClipData.newUri(context.contentResolver, "photo", uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        } else {
                            type = "text/plain"
                        }
                    }
                    context.startActivity(Intent.createChooser(send, "Send to Claude or Gemini"))
                }) { Text("3. Send to Claude/Gemini") }
                Text("4. Paste the AI's answer here.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(reply, { reply = it }, label = { Text("Paste the JSON answer") }, modifier = Modifier.fillMaxWidth())
                if (reply.isNotBlank()) {
                    Text(
                        if (parsed.values.isEmpty()) "No valid settings found yet."
                        else "Found ${parsed.values.size} settings" + if (parsed.ignored.isEmpty()) "" else "; ignored: ${parsed.ignored.joinToString(", ")}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
                OutlinedTextField(name, { name = it }, label = { Text("Profile name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
    )
}
