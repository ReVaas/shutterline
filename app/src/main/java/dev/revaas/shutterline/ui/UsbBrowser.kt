package dev.revaas.shutterline.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.revaas.shutterline.storage.PhotoType
import dev.revaas.shutterline.storage.StorageFormat
import dev.revaas.shutterline.usb.CameraPhoto
import dev.revaas.shutterline.usb.UsbPhotos

/** Browse the camera's card, search by name, preview, and copy the chosen photos to [folder]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UsbBrowser(usb: UsbPhotos, folder: String?, onClose: () -> Unit) {
    val status by usb.status.collectAsState()
    val photos by usb.photos.collectAsState()
    val copy by usb.copy.collectAsState()
    var search by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf<PhotoType?>(null) }
    var chosen by remember { mutableStateOf<Map<Int, CameraPhoto>>(emptyMap()) }
    var preview by remember { mutableStateOf<Pair<List<CameraPhoto>, Int>?>(null) }

    BackHandler(onBack = onClose)
    LaunchedEffect(Unit) { usb.connect() }
    val view = LocalView.current
    val online = status is UsbPhotos.Status.Online
    val busy = copy is UsbPhotos.Copy.Running
    DisposableEffect(busy) {
        view.keepScreenOn = busy
        onDispose { view.keepScreenOn = false }
    }
    val shown = remember(photos, search, type) {
        val text = search.trim()
        photos.filter { (type == null || it.type == type) && it.name.contains(text, ignoreCase = true) }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Photos on the camera", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = onClose) { Text("Close") }
        }
        when (val s = status) {
            is UsbPhotos.Status.Connecting ->
                Text("Connecting… allow access to the camera if Android asks.", style = MaterialTheme.typography.bodySmall)
            is UsbPhotos.Status.Online -> s.task?.let { Text("$it. You can use other apps meanwhile.", style = MaterialTheme.typography.bodySmall) }
            is UsbPhotos.Status.Offline -> Row(verticalAlignment = Alignment.CenterVertically) {
                val saved = if (photos.isEmpty()) "" else " You can still search the saved list."
                Text(
                    (s.reason ?: "The camera isn't connected").removeSuffix(".") + "." + saved, Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                )
                TextButton(onClick = { usb.connect() }) { Text("Connect") }
            }
        }
        CopyStatus(copy, usb)
        if (photos.isNotEmpty()) {
            OutlinedTextField(
                search, { search = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Search by name or number, e.g. 7091") },
            )
            val types = remember(photos) { photos.map { it.type }.distinct().sorted() }
            if (types.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                types.forEach { t -> FilterChip(type == t, { type = if (type == t) null else t }, { Text(t.label) }) }
            }
            Text("${shown.size} shown · tap to select, hold to preview", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(enabled = chosen.isNotEmpty() && online, onClick = { preview = chosen.values.toList() to 0 }) { Text("Preview") }
                Button(
                    enabled = chosen.isNotEmpty() && folder != null && !busy && online,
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
            if (folder == null) Text("To copy, close this and choose a folder first.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            LazyVerticalGrid(
                columns = GridCells.Adaptive(110.dp),
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(shown, key = { _, photo -> photo.handle }) { index, photo ->
                    PhotoTile(
                        usb, photo, photo.handle in chosen, online,
                        onSelect = { chosen = if (photo.handle in chosen) chosen - photo.handle else chosen + (photo.handle to photo) },
                        onPreview = { if (online) preview = shown to index },
                    )
                }
            }
        }
    }

    preview?.let { (list, start) ->
        PhotoViewer(
            count = list.size, start = start, title = { list[it].name }, onClose = { preview = null },
            action = { index ->
                val photo = list[index]
                val selected = photo.handle in chosen
                TextButton(onClick = { chosen = if (selected) chosen - photo.handle else chosen + (photo.handle to photo) }) {
                    Text(if (selected) "Unselect" else "Select", color = Color.White)
                }
            },
        ) { index, active, onZoom ->
            val photo = list[index]
            if (photo.type == PhotoType.VIDEO) CameraVideo({ usb.videoSource(photo) }, active)
            else ZoomablePhoto(photo.name, photo.key, active, onZoom) { usb.preview(photo) }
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhotoTile(
    usb: UsbPhotos, photo: CameraPhoto, selected: Boolean, online: Boolean, onSelect: () -> Unit, onPreview: () -> Unit,
) {
    var bitmap by remember(photo.key) { mutableStateOf(usb.cachedThumbnail(photo)) }
    LaunchedEffect(photo.key, online) { if (bitmap == null) bitmap = usb.thumbnail(photo) }
    Column(
        Modifier.semantics { this.selected = selected }
            .combinedClickable(onLongClickLabel = "Preview", onLongClick = onPreview, onClickLabel = "Select", onClick = onSelect),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant)
                .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            val image = bitmap
            if (image != null) Image(image.asImageBitmap(), photo.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            if (image == null || photo.type == PhotoType.VIDEO) Text(
                photo.type.label, style = MaterialTheme.typography.labelMedium,
                modifier = if (image == null) Modifier else
                    Modifier.align(Alignment.BottomStart).background(MaterialTheme.colorScheme.surface).padding(horizontal = 4.dp),
            )
            if (selected) Checkbox(true, onCheckedChange = null, Modifier.align(Alignment.TopEnd).padding(6.dp))
        }
        Text(photo.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(StorageFormat.fileSize(photo.sizeBytes), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
    }
}
