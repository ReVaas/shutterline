package dev.revaas.shutterline.ui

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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.revaas.shutterline.storage.MediaGallery
import dev.revaas.shutterline.storage.StorageFormat
import dev.revaas.shutterline.storage.TestImage
import kotlinx.coroutines.launch

/**
 * The app's own photo album. Proves Shutterline can create, see and delete files in
 * `Pictures/Shutterline` before the Wi-Fi import writes real photos into it.
 */
@Composable
fun StorageCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gallery = remember { MediaGallery(context) }

    var entries by remember { mutableStateOf<List<MediaGallery.Entry>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        entries = runCatching { gallery.list() }.getOrElse {
            message = "Couldn't read the album: ${it.message}"
            emptyList()
        }
    }

    LaunchedEffect(Unit) { refresh() }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Photo storage", style = MaterialTheme.typography.titleMedium)
            Text(
                "Shutterline saves photos to its own album, ${gallery.displayPath}. It shows in your " +
                    "Gallery and Files. The app fully controls this folder.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                StorageFormat.summary(entries.size, entries.sumOf { it.sizeBytes }),
                style = MaterialTheme.typography.bodyMedium,
            )
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            message = null
                            runCatching {
                                gallery.writeImage(TestImage.fileName(), TestImage.MIME) { TestImage.write(it) }
                            }.onSuccess {
                                message = "Wrote a test photo. Check your Gallery for the Shutterline album."
                                refresh()
                            }.onFailure { message = "Write failed: ${it.message}" }
                            busy = false
                        }
                    },
                ) { Text("Write a test photo") }

                if (entries.isNotEmpty()) {
                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                message = null
                                runCatching { gallery.deleteAll() }
                                    .onSuccess { n ->
                                        message = "Deleted $n file${if (n == 1) "" else "s"}."
                                        refresh()
                                    }
                                    .onFailure { message = "Delete failed: ${it.message}" }
                                busy = false
                            }
                        },
                    ) { Text("Delete all") }
                }
            }

            entries.take(5).forEach { e ->
                Text(
                    "• ${e.name} · ${StorageFormat.fileSize(e.sizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (entries.size > 5) {
                Text("…and ${entries.size - 5} more", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
