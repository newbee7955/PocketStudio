package cn.suishen.workshop.live

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import cn.suishen.workshop.Models
import cn.suishen.workshop.VideoFrames
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*

@SuppressLint("MissingPermission")
@Composable
internal fun LiveCamera(
    tool: String,
    front: Boolean,
    linkedMode: Boolean,
    receive: (Observation, Long) -> Unit,
    failed: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val onFrame by rememberUpdatedState(receive)
    val onError by rememberUpdatedState(failed)
    val view =
        remember(ctx) {
            PreviewView(ctx).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FIT_CENTER
            }
        }
    AndroidView(factory = { view }, modifier = Modifier.fillMaxWidth().height(212.dp))
    val model by
        produceState<Pair<java.io.File, LinkedModelFiles?>?>(null, tool, linkedMode) {
            try {
                value =
                    Models.ensure(ctx, modelFor(tool)) to
                        linkedModelFiles(ctx, tool == "face" && linkedMode)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onError(e.localizedMessage ?: "无法准备模型")
            }
        }
    val (file, linkedFiles) =
        model
            ?: run {
                Text("正在准备本机模型…")
                return
            }
    DisposableEffect(view, owner, tool, front, file) {
        val alive = AtomicBoolean(true)
        val worker = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(ctx)
        val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
        val analysis =
            ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setTargetResolution(android.util.Size(640, 480))
                .build()
        val providerFuture = ProcessCameraProvider.getInstance(ctx)
        var provider: ProcessCameraProvider? = null
        var camera: androidx.camera.core.Camera? = null
        var tracker: LiveInference? = null
        var last = -200L
        val start = SystemClock.elapsedRealtime()
        fun fail(message: String) {
            main.execute { if (alive.get()) onError(message) }
        }
        val observer =
            Observer<CameraState> { state ->
                state.error?.let { fail("相机暂时不可用（${it.code}），可以重新打开或导入视频。") }
            }
        analysis.setAnalyzer(worker) { frame ->
            try {
                val time = SystemClock.elapsedRealtime() - start
                if (alive.get() && time - last >= 90) {
                    last = time
                    val engine =
                        tracker ?: LiveInference(ctx, file, tool, linkedFiles).also { tracker = it }
                    val raw = frame.toBitmap()
                    try {
                        val degrees = frame.imageInfo.rotationDegrees
                        val upright =
                            if (degrees == 0) raw
                            else
                                Bitmap.createBitmap(
                                    raw,
                                    0,
                                    0,
                                    raw.width,
                                    raw.height,
                                    Matrix().apply { postRotate(degrees.toFloat()) },
                                    true,
                                )
                        val observation =
                            try {
                                engine.observe(upright, time, front)
                            } finally {
                                if (upright !== raw) upright.recycle()
                            }
                        main.execute { if (alive.get()) onFrame(observation, time) }
                    } finally {
                        raw.recycle()
                    }
                }
            } catch (e: Exception) {
                fail(e.localizedMessage ?: "相机帧识别失败")
            } catch (e: LinkageError) {
                fail("设备无法加载动作模型")
            } finally {
                frame.close()
            }
        }
        providerFuture.addListener(
            {
                if (alive.get())
                    try {
                        val cameras = providerFuture.get().also { provider = it }
                        val lens =
                            if (front) CameraSelector.DEFAULT_FRONT_CAMERA
                            else CameraSelector.DEFAULT_BACK_CAMERA
                        require(cameras.hasCamera(lens)) { "设备没有所选镜头，请切换前后摄像头。" }
                        camera =
                            cameras.bindToLifecycle(owner, lens, preview, analysis).also {
                                it.cameraInfo.cameraState.observe(owner, observer)
                            }
                    } catch (e: Exception) {
                        fail(e.localizedMessage ?: "无法打开摄像头")
                    }
            },
            main,
        )
        onDispose {
            alive.set(false)
            camera?.cameraInfo?.cameraState?.removeObserver(observer)
            analysis.clearAnalyzer()
            provider?.unbind(preview, analysis)
            worker.execute { tracker?.close() }
            worker.shutdown()
        }
    }
}

internal suspend fun analyzeClip(
    ctx: Context,
    tool: String,
    uri: Uri?,
    linkedMode: Boolean = false,
    receive: (Observation, Long, Bitmap?) -> Unit,
) =
    withContext(Dispatchers.IO) {
        val model = Models.ensure(ctx, modelFor(tool))
        LiveInference(ctx, model, tool, linkedModelFiles(ctx, tool == "face" && linkedMode)).use {
            engine ->
            if (uri == null && tool == "face") {
                val image =
                    ctx.assets.open("demo/astronaut.png").use { BitmapFactory.decodeStream(it) }
                try {
                    val observation = engine.observe(image, 0)
                    val preview = Bitmap.createScaledBitmap(image, 240, 240, true)
                    withContext(Dispatchers.Main) { receive(observation, 0, preview) }
                } finally {
                    image.recycle()
                }
                return@use
            }
            val reader = MediaMetadataRetriever()
            try {
                if (uri == null)
                    ctx.assets.openFd("demo/desk.webm").use {
                        reader.setDataSource(it.fileDescriptor, it.startOffset, it.length)
                    }
                else reader.setDataSource(ctx, uri)
                val duration =
                    reader
                        .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull() ?: 0L
                require(
                    duration > 0 &&
                        reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) ==
                            "yes"
                ) {
                    "素材没有可解码的视频轨道"
                }
                val timeline =
                    if (uri == null) VideoFrames.fromAsset(ctx, "demo/desk.webm")
                    else VideoFrames.from(ctx, uri)
                val w =
                    reader
                        .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                        ?.toIntOrNull() ?: 640
                val h =
                    reader
                        .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                        ?.toIntOrNull() ?: 640
                val rotation =
                    reader
                        .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                        ?.toIntOrNull() ?: 0
                val scale = 640.0 / maxOf(w, h, 1)
                val sw = ((if (rotation % 180 == 0) w else h) * scale).toInt().coerceAtLeast(1)
                val sh = ((if (rotation % 180 == 0) h else w) * scale).toInt().coerceAtLeast(1)
                var decoded = 0
                var previous = -1L
                for (requested in 0L until duration step 150L) {
                    currentCoroutineContext().ensureActive()
                    val pts = timeline.closestUs(requested * 1000)
                    val t = pts / 1000
                    if (t <= previous) continue
                    previous = t
                    val started = SystemClock.elapsedRealtime()
                    val bitmap =
                        reader.getScaledFrameAtTime(
                            pts,
                            MediaMetadataRetriever.OPTION_CLOSEST,
                            sw,
                            sh,
                        )
                    if (bitmap == null)
                        withContext(Dispatchers.Main) { receive(Observation("无法读取本帧"), t, null) }
                    else
                        try {
                            val rgba =
                                if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap
                                else bitmap.copy(Bitmap.Config.ARGB_8888, false)
                            val result =
                                try {
                                    engine.observe(rgba, t)
                                } finally {
                                    if (rgba !== bitmap) rgba.recycle()
                                }
                            val preview =
                                if (decoded++ % 3 == 0) {
                                    val scale =
                                        minOf(1.0, 320.0 / maxOf(bitmap.width, bitmap.height))
                                    Bitmap.createScaledBitmap(
                                            bitmap,
                                            (bitmap.width * scale).toInt().coerceAtLeast(1),
                                            (bitmap.height * scale).toInt().coerceAtLeast(1),
                                            true,
                                        )
                                        .let {
                                            if (it === bitmap)
                                                it.copy(Bitmap.Config.ARGB_8888, false)
                                            else it
                                        }
                                } else null
                            withContext(Dispatchers.Main) { receive(result, t, preview) }
                        } finally {
                            bitmap.recycle()
                        }
                    delay((150 - (SystemClock.elapsedRealtime() - started)).coerceAtLeast(0))
                }
                require(decoded > 0) { "未能解码视频画面" }
            } finally {
                reader.release()
            }
        }
    }
