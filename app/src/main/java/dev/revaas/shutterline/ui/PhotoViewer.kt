package dev.revaas.shutterline.ui

import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.revaas.shutterline.ptp.PtpException
import dev.revaas.shutterline.storage.PhotoLoader
import dev.revaas.shutterline.usb.UsbVideoSource
import kotlinx.coroutines.delay
import java.io.IOException
import kotlin.concurrent.thread

/** Full-screen pages to swipe through. [page] gets its index, whether it is the one shown, and a zoom callback. */
@Composable
fun PhotoViewer(
    count: Int,
    start: Int,
    title: (Int) -> String,
    onClose: () -> Unit,
    action: @Composable (Int) -> Unit,
    page: @Composable (index: Int, active: Boolean, onZoom: (Boolean) -> Unit) -> Unit,
) {
    val pager = rememberPagerState(initialPage = start) { count }
    var zoomed by remember { mutableStateOf(false) }
    LaunchedEffect(pager.settledPage) { zoomed = false }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose) { Text("Close", color = Color.White) }
                Text(
                    title(pager.currentPage), Modifier.weight(1f), color = Color.White, textAlign = TextAlign.Center,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                )
                action(pager.currentPage)
            }
            HorizontalPager(pager, Modifier.weight(1f), userScrollEnabled = !zoomed) { index ->
                page(index, index == pager.settledPage) { zoomed = it }
            }
        }
    }
}

/** A photo to pinch and drag. [load] throws with a reason to show if there is no picture. */
@Composable
fun ZoomablePhoto(name: String, key: Any, active: Boolean, onZoom: (Boolean) -> Unit, load: suspend () -> PhotoLoader.Picture) {
    var picture by remember(key) { mutableStateOf<PhotoLoader.Picture?>(null) }
    var message by remember(key) { mutableStateOf("Loading…") }
    LaunchedEffect(key) {
        try {
            picture = load()
        } catch (e: IOException) {
            message = e.message ?: "This photo can't be shown"
        } catch (e: PtpException) {
            message = e.message ?: "The connection to the camera was lost"
        }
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
        if (shown == null) ViewerMessage(message) else {
            Image(
                shown.bitmap.asImageBitmap(), name, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
                },
            )
            if (shown.reduced) ViewerMessage("Small preview only: this HEIC couldn't be opened in full.", Modifier.align(Alignment.BottomCenter))
        }
    }
}

/** Plays a video straight from the camera while its page is the one shown. */
@Composable
fun CameraVideo(source: () -> UsbVideoSource?, active: Boolean) {
    if (!active) return
    val view = LocalView.current
    val player = remember { MediaPlayer() }
    var message by remember { mutableStateOf<String?>("Loading…") }
    var ratio by remember { mutableFloatStateOf(16f / 9f) }
    var duration by remember { mutableIntStateOf(0) }
    var position by remember { mutableFloatStateOf(0f) }
    var playing by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        view.keepScreenOn = true
        player.setOnVideoSizeChangedListener { _, width, height -> if (width > 0 && height > 0) ratio = width.toFloat() / height }
        player.setOnPreparedListener { duration = it.duration; message = null; it.start(); playing = true }
        player.setOnCompletionListener { playing = false }
        player.setOnErrorListener { _, _, _ -> message = CANT_PLAY; true }
        val video = source()
        if (video == null) message = "This video is too large to preview. Copy it to watch it." else try {
            player.setDataSource(video)
            player.prepareAsync()
        } catch (_: Exception) {
            message = CANT_PLAY
        }
        onDispose {
            view.keepScreenOn = false
            thread { player.release() } // can wait for a read from the camera to finish
        }
    }
    LaunchedEffect(playing) { while (playing) { position = runCatching { player.currentPosition.toFloat() }.getOrDefault(0f); delay(250) } }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            AndroidView(
                modifier = Modifier.aspectRatio(ratio),
                factory = { context ->
                    TextureView(context).apply {
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                                runCatching { player.setSurface(Surface(texture)) }
                            }
                            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}
                            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture) = true
                            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
                        }
                    }
                },
            )
            message?.let { ViewerMessage(it) }
        }
        if (message == null) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {
                runCatching { if (playing) player.pause() else player.start() }
                playing = !playing
            }) { Text(if (playing) "Pause" else "Play", color = Color.White) }
            Slider(
                position, { position = it }, Modifier.weight(1f), valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
                onValueChangeFinished = { runCatching { player.seekTo(position.toLong(), MediaPlayer.SEEK_CLOSEST_SYNC) } },
            )
        }
    }
}

private const val CANT_PLAY = "Your phone can't play this video here. Copy it and try another video app."

@Composable
private fun ViewerMessage(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(16.dp), color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
}
