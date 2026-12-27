package dev.revaas.shutterline.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.revaas.shutterline.storage.PhotoType
import dev.revaas.shutterline.storage.StorageFormat
import dev.revaas.shutterline.usb.UsbPhotos

/** Browse the camera's card over USB, search by name, and copy the chosen photos to [folder]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UsbBrowser(usb: UsbPhotos, folder: String?, onClose: () -> Unit) {
    val state by usb.state.collectAsState()
    val copy by usb.copy.collectAsState()
    var search by remember { mutableStateOf("") }
    var type by remember { mutableStateOf<PhotoType?>(null) }
    var chosen by remember { mutableStateOf<Map<Int, UsbPhotos.Photo>>(emptyMap()) }

    BackHandler(onBack = onClose)
    // Also covers reopening while the last connection is still closing.
    LaunchedEffect(state is UsbPhotos.State.Closed) { if (state is UsbPhotos.State.Closed) usb.open() }
    LaunchedEffect(state is UsbPhotos.State.Open) { if (state !is UsbPhotos.State.Open) chosen = emptyMap() }
    val view = LocalView.current
    val busy = copy is UsbPhotos.Copy.Running
    DisposableEffect(busy) {
        view.keepScreenOn = busy
        onDispose { view.keepScreenOn = false }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Photos on the camera", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = onClose) { Text(if (busy) "Stop and close" else "Close") }
        }
        CopyStatus(copy, usb)
        when (val s = state) {
            is UsbPhotos.State.Closed, is UsbPhotos.State.Connecting ->
                Text("Connecting… allow access to the camera if Android asks.", style = MaterialTheme.typography.bodyMedium)
            is UsbPhotos.State.Failed -> {
                Text(s.reason, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                Button(onClick = { usb.open() }) { Text("Try again") }
            }
            is UsbPhotos.State.Open -> {
                val shown = remember(s.photos, search, type) {
                    val text = search.trim()
                    s.photos.filter { (type == null || it.type == type) && it.name.contains(text, ignoreCase = true) }
                }
                OutlinedTextField(
                    search, { search = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Search by name or number, e.g. 7091") },
                )
                val types = remember(s.photos) { s.photos.map { it.type }.distinct().sorted() }
                if (types.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    types.forEach { t -> FilterChip(type == t, { type = if (type == t) null else t }, { Text(t.label) }) }
                }
                val reading = if (s.checked < s.total) " · still reading older photos (${s.checked} of ${s.total})" else ""
                Text("${shown.size} shown$reading", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        enabled = chosen.isNotEmpty() && folder != null && !busy,
                        onClick = {
                            folder?.let { usb.copy(chosen.values.toList(), it.toUri()) }
                            chosen = emptyMap()
                        },
                    ) {
                        val size = if (chosen.isEmpty()) "" else " ${chosen.size} (${StorageFormat.fileSize(chosen.values.sumOf { it.sizeBytes })})"
                        Text("Copy$size")
                    }
                    if (search.isNotBlank() && shown.isNotEmpty()) {
                        TextButton(onClick = { chosen = chosen + shown.associateBy { it.handle } }) { Text("Select all shown") }
                    }
                    if (chosen.isNotEmpty()) TextButton(onClick = { chosen = emptyMap() }) { Text("Clear") }
                }
                if (folder == null) Text("Close this and choose a folder first.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(110.dp),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(shown, key = { it.handle }) { photo ->
                        CameraPhoto(usb, photo, photo.handle in chosen) { on ->
                            chosen = if (on) chosen + (photo.handle to photo) else chosen - photo.handle
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CopyStatus(copy: UsbPhotos.Copy?, usb: UsbPhotos) {
    when (copy) {
        is UsbPhotos.Copy.Running -> Row(verticalAlignment = Alignment.CenterVertically) {
            val text = if (copy.stopping) "Stopping after ${copy.name}" else "Copying ${copy.name}"
            Text("$text · ${copy.percent}% (${copy.number} of ${copy.total})", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            if (!copy.stopping) TextButton(onClick = { usb.stopCopying() }) { Text("Stop") }
        }
        is UsbPhotos.Copy.Finished -> Text(copy.message, style = MaterialTheme.typography.bodyMedium)
        null -> {}
    }
}

@Composable
private fun CameraPhoto(usb: UsbPhotos, photo: UsbPhotos.Photo, selected: Boolean, onSelect: (Boolean) -> Unit) {
    var bitmap by remember(photo.handle) { mutableStateOf(usb.cachedThumbnail(photo)) }
    LaunchedEffect(photo.handle) { if (bitmap == null) bitmap = usb.thumbnail(photo) }
    Column(Modifier.toggleable(selected, onValueChange = onSelect)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant)
                .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            val image = bitmap
            if (image != null) {
                Image(image.asImageBitmap(), photo.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            } else {
                Text(photo.type.label, style = MaterialTheme.typography.labelLarge)
            }
            if (selected) Checkbox(true, onCheckedChange = null, Modifier.align(Alignment.TopEnd).padding(6.dp))
        }
        Text(photo.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(StorageFormat.fileSize(photo.sizeBytes), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
    }
}
