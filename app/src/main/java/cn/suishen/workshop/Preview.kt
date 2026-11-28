package cn.suishen.workshop

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import cn.suishen.workshop.vision.ImageEngine
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun MediaPreview(path: String, mime: String, startMs: Long = 0) {
    val file = remember(path) { File(path) }
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    if (!file.isFile) {
        Text("本机原文件不可用")
        return
    }
    if (mime.startsWith("image/")) {
        val b by
            produceState<Bitmap?>(null, path) {
                value =
                    withContext(Dispatchers.IO) {
                        runCatching { ImageEngine.read(file, 1000) }.getOrNull()
                    }
            }
        b?.let {
            Image(
                it.asImageBitmap(),
                "作品预览",
                Modifier.fillMaxWidth()
                    .heightIn(max = 310.dp)
                    .aspectRatio((it.width.toFloat() / it.height).coerceIn(.8f, 2f)),
                contentScale = ContentScale.Fit,
            )
        }
    } else if (mime.startsWith("video/") || mime.startsWith("audio/")) {
        val player =
            remember(path) {
                ExoPlayer.Builder(ctx).build().apply {
                    setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                    prepare()
                }
            }
        LaunchedEffect(player, startMs) { player.seekTo(startMs) }
        DisposableEffect(player, lifecycle) {
            val obs = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) player.pause()
            }
            lifecycle.lifecycle.addObserver(obs)
            onDispose {
                lifecycle.lifecycle.removeObserver(obs)
                player.release()
            }
        }
        AndroidView(
            factory = {
                PlayerView(it).apply {
                    this.player = player
                    controllerShowTimeoutMs = if (mime.startsWith("audio/")) 0 else 3500
                    showController()
                }
            },
            update = { it.player = player },
            modifier =
                Modifier.fillMaxWidth().height(if (mime.startsWith("audio/")) 85.dp else 225.dp),
        )
    }
}
