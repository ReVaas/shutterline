package dev.revaas.shutterline.ui

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import dev.revaas.shutterline.CameraController
import dev.revaas.shutterline.ImportState
import dev.revaas.shutterline.storage.PhotoLoader
import dev.revaas.shutterline.storage.PhotoType
import dev.revaas.shutterline.storage.SafFolder
import dev.revaas.shutterline.usb.UsbPhotos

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

    var browsing by remember { mutableStateOf(false) }
    if (browsing) {
        UsbBrowser(controller.usbPhotos, folder) {
            controller.closeUsbPhotos()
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
    if (shown != null && start != null && start in shown.indices) PhotoViewer(loader, shown, start) { open = null }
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

@Composable
private fun PhotoViewer(loader: PhotoLoader, photos: List<SafFolder.Entry>, start: Int, onClose: () -> Unit) {
    val context = LocalContext.current
    val pager = rememberPagerState(initialPage = start) { photos.size }
    var zoomed by remember { mutableStateOf(false) }
    LaunchedEffect(pager.settledPage) { zoomed = false }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            val current = photos[pager.currentPage]
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose) { Text("Close", color = Color.White) }
                Text(
                    current.name, Modifier.weight(1f), color = Color.White, textAlign = TextAlign.Center,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(onClick = {
                    val view = Intent(Intent.ACTION_VIEW).setDataAndType(current.uri, current.mimeType)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    runCatching { context.startActivity(Intent.createChooser(view, current.name)) }
                }) { Text(if (current.type == PhotoType.VIDEO) "Play" else "Open with", color = Color.White) }
            }
            HorizontalPager(pager, Modifier.weight(1f), userScrollEnabled = !zoomed) { page ->
                PhotoPage(loader, photos[page], active = page == pager.settledPage) { zoomed = it }
            }
        }
    }
}

@Composable
private fun PhotoPage(loader: PhotoLoader, photo: SafFolder.Entry, active: Boolean, onZoom: (Boolean) -> Unit) {
    var picture by remember(photo.uri) { mutableStateOf<PhotoLoader.Picture?>(null) }
    var loaded by remember(photo.uri) { mutableStateOf(false) }
    LaunchedEffect(photo.uri) {
        picture = loader.load(photo, PhotoLoader.FULL_SIDE)
        loaded = true
    }

    var size by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(active) { if (!active) { scale = 1f; offset = Offset.Zero } }
    val transform = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 8f)
        val x = size.width * (scale - 1) / 2
        val y = size.height * (scale - 1) / 2
        offset = Offset((offset.x + pan.x).coerceIn(-x, x), (offset.y + pan.y).coerceIn(-y, y))
        onZoom(scale > 1f)
    }

    Box(
        Modifier.fillMaxSize().onSizeChanged { size = it }.transformable(transform, canPan = { scale > 1f }),
        contentAlignment = Alignment.Center,
    ) {
        val shown = picture
        when {
            shown != null -> {
                Image(
                    shown.bitmap.asImageBitmap(), photo.name, contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
                    },
                )
                if (shown.reduced) Message("Small preview only: this phone can't open the full HEIC.", Modifier.align(Alignment.BottomCenter))
            }
            loaded -> Message("Shutterline can't show this ${photo.type.label} file. Try \"Open with\".")
            else -> Message("Loading…")
        }
    }
}

@Composable
private fun Message(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(16.dp), color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
}
