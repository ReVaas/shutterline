package dev.revaas.shutterline.ui

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import dev.revaas.shutterline.CameraController
import dev.revaas.shutterline.ImportState
import dev.revaas.shutterline.storage.PhotoLoader
import dev.revaas.shutterline.storage.PhotoType
import dev.revaas.shutterline.storage.SafFolder
import dev.revaas.shutterline.usb.UsbPhotos
import java.io.IOException

/** The photos in the import folder, whatever their file type, and the import itself. */
@Composable
fun PhotosTab(controller: CameraController) {
    val context = LocalContext.current
    val loader = remember { PhotoLoader(context.applicationContext) }
    val folder by controller.settings.importFolder.collectAsState()
    val import by controller.importState.collectAsState()
    var photos by remember { mutableStateOf<List<SafFolder.Entry>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf<Int?>(null) }

    val usbCopy by controller.usbPhotos.copy.collectAsState()
    LaunchedEffect(folder, import is ImportState.Running, usbCopy is UsbPhotos.Copy.Finished) {
        val tree = folder?.toUri() ?: return@LaunchedEffect
        runCatching { SafFolder.photos(context, tree) }
            .onSuccess { photos = it; problem = null }
            .onFailure { photos = null; problem = "Couldn't open the folder. Choose it again above." }
    }

    var browsing by rememberSaveable { mutableStateOf(false) }
    if (browsing) {
        UsbBrowser(controller.usbPhotos, folder) {
            browsing = false
        }
        return
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(110.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) { ImportCard(controller, onBrowseUsb = { browsing = true }) }
        item(span = { GridItemSpan(maxLineSpan) }) {
            val text = problem ?: photos?.let { if (it.isEmpty()) "No photos in this folder yet." else "${it.size} photos and videos" }
            text?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
        itemsIndexed(photos.orEmpty(), key = { _, photo -> photo.uri.toString() }) { index, photo ->
            Thumbnail(loader, photo) { open = index }
        }
    }

    val shown = photos
    val start = open
    if (shown != null && start != null && start in shown.indices) {
        PhotoViewer(
            count = shown.size, start = start, title = { shown[it].name }, onClose = { open = null },
            action = { index ->
                val photo = shown[index]
                TextButton(onClick = {
                    val view = Intent(Intent.ACTION_VIEW).setDataAndType(photo.uri, photo.mimeType)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    runCatching { context.startActivity(Intent.createChooser(view, photo.name)) }
                }) { Text(if (photo.type == PhotoType.VIDEO) "Play" else "Open with", color = Color.White) }
            },
        ) { index, active, onZoom ->
            val photo = shown[index]
            ZoomablePhoto(photo.name, photo.uri, active, onZoom) {
                loader.load(photo, PhotoLoader.FULL_SIDE)
                    ?: throw IOException("Shutterline can't show this ${photo.type.label} file. Try \"Open with\".")
            }
        }
    }
}

@Composable
private fun Thumbnail(loader: PhotoLoader, photo: SafFolder.Entry, onClick: () -> Unit) {
    var bitmap by remember(photo.uri) { mutableStateOf(loader.cachedThumbnail(photo.uri)) }
    LaunchedEffect(photo.uri) { if (bitmap == null) bitmap = loader.thumbnail(photo) }
    Column(Modifier.clickable(onClick = onClick)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val image = bitmap
            if (image != null) {
                Image(image.asImageBitmap(), photo.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Text(photo.type.label, style = MaterialTheme.typography.labelLarge)
            }
        }
        Text(photo.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
