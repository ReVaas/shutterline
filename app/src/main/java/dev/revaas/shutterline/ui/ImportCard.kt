package dev.revaas.shutterline.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.revaas.shutterline.CameraController
import dev.revaas.shutterline.ImportState
import dev.revaas.shutterline.Status
import dev.revaas.shutterline.ble.SessionState
import dev.revaas.shutterline.storage.SafFolder

/**
 * Imports photos from the camera over Wi-Fi into a folder the user picks with the system folder
 * picker. The camera must be connected over Bluetooth first (the import launches its Wi-Fi).
 */
@Composable
fun ImportCard(controller: CameraController, onBrowseUsb: () -> Unit) {
    val context = LocalContext.current
    val status by controller.status.collectAsState()
    val ready = (status as? Status.Session)?.state is SessionState.Ready
    val folderUri by controller.settings.importFolder.collectAsState()
    val import by controller.importState.collectAsState()

    var folderName by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(folderUri) {
        folderName = folderUri?.let { runCatching { SafFolder.displayName(context, it.toUri()) }.getOrNull() }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            controller.settings.setImportFolder(uri.toString())
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Import photos", style = MaterialTheme.typography.titleMedium)
            Text(
                "Choose a folder, then plug the camera in with its USB connection mode set to USB CARD READER " +
                    "to browse, search and copy photos. HEIC photos are saved as full-size JPEG. Over Wi-Fi, everything not already in the folder is copied.",
                style = MaterialTheme.typography.bodySmall,
            )

            Text(
                folderUri?.let { "Folder: ${folderName ?: "selected"}" } ?: "No folder chosen yet.",
                style = MaterialTheme.typography.bodyMedium,
            )

            when (val s = import) {
                is ImportState.Running -> {
                    val label = s.current?.let { "Importing $it" } ?: "Preparing…"
                    val count = if (s.total > 0) " (${s.done}/${s.total})" else ""
                    Text("$label$count", style = MaterialTheme.typography.bodySmall)
                }
                is ImportState.Done -> Text(
                    "Done: ${s.imported} new, ${s.skipped} already there" +
                        if (s.failed > 0) ", ${s.failed} failed" else "",
                    style = MaterialTheme.typography.bodyMedium,
                )
                is ImportState.Failed -> Text(
                    "Import failed: ${s.reason}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                ImportState.Idle -> {}
            }

            val running = import is ImportState.Running
            Button(enabled = folderUri != null && !running, onClick = onBrowseUsb) { Text("Browse camera over USB") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = !running, onClick = { picker.launch(null) }) {
                    Text(if (folderUri == null) "Choose folder" else "Change folder")
                }
                OutlinedButton(
                    enabled = ready && folderUri != null && !running,
                    onClick = { folderUri?.let { controller.importPhotos(it.toUri()) } },
                ) { Text("Import all over Wi-Fi") }
                if (import is ImportState.Done || import is ImportState.Failed) {
                    TextButton(onClick = { controller.clearImport() }) { Text("Clear") }
                }
            }

            if (!ready) {
                Text(
                    "For Wi-Fi, connect the camera on the Camera tab first.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
