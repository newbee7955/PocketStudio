package cn.suishen.workshop.motion

import android.annotation.SuppressLint
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File

@SuppressLint("MissingPermission")
@Composable
internal fun RehearsalCamera(
    newFile: () -> File,
    onPending: (File) -> Unit,
    onReady: (File) -> Unit,
    onDiscard: (File) -> Unit,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val executor = remember(context) { ContextCompat.getMainExecutor(context) }
    val view =
        remember(context) {
            PreviewView(context).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            }
        }
    var capture by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var active by remember { mutableStateOf<Recording?>(null) }
    var finishing by remember { mutableStateOf(false) }
    var elapsed by remember { mutableLongStateOf(0L) }
    val report by rememberUpdatedState(onMessage)
    val ready by rememberUpdatedState(onReady)
    val discard by rememberUpdatedState(onDiscard)
    var writing by remember { mutableStateOf<File?>(null) }
    DisposableEffect(owner, view) {
        val future = ProcessCameraProvider.getInstance(context)
        var open = true
        var provider: ProcessCameraProvider? = null
        var preview: Preview? = null
        var recordingUseCase: VideoCapture<Recorder>? = null
        future.addListener(
            {
                if (open)
                    runCatching {
                            val cameras = future.get()
                            provider = cameras
                            val finder =
                                if (cameras.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA))
                                    CameraSelector.DEFAULT_BACK_CAMERA
                                else CameraSelector.DEFAULT_FRONT_CAMERA
                            val live =
                                Preview.Builder().build().also {
                                    it.setSurfaceProvider(view.surfaceProvider)
                                }
                            val recorder =
                                Recorder.Builder()
                                    .setQualitySelector(
                                        QualitySelector.fromOrderedList(
                                            listOf(Quality.HD, Quality.SD),
                                            FallbackStrategy.higherQualityOrLowerThan(Quality.SD),
                                        )
                                    )
                                    .build()
                            val video = VideoCapture.withOutput(recorder)
                            cameras.bindToLifecycle(owner, finder, live, video)
                            preview = live
                            recordingUseCase = video
                            capture = video
                        }
                        .onFailure { report("相机预览无法启动，可返回选用系统相机或导入录像。") }
            },
            executor,
        )
        onDispose {
            open = false
            writing?.let(discard)
            writing = null
            active?.stop()
            preview?.let { provider?.unbind(it) }
            recordingUseCase?.let { provider?.unbind(it) }
        }
    }
    AndroidView(factory = { view }, modifier = Modifier.fillMaxWidth().height(240.dp))
    Text(if (active != null) "正在录制  ${stamp(elapsed)}" else "固定手机，让一个人的全身、桌面和杯子同时入镜。")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            enabled = capture != null && !finishing,
            onClick = {
                val running = active
                if (running != null) {
                    finishing = true
                    running.stop()
                } else {
                    var file: File? = null
                    try {
                        val output = newFile()
                        file = output
                        writing = output
                        onPending(output)
                        val options = FileOutputOptions.Builder(output).build()
                        val recording =
                            capture!!.output.prepareRecording(context, options).start(executor) { e
                                ->
                                when (e) {
                                    is VideoRecordEvent.Status ->
                                        elapsed =
                                            e.recordingStats.recordedDurationNanos / 1_000_000L
                                    is VideoRecordEvent.Finalize -> {
                                        if (writing == output) {
                                            writing = null
                                            active = null
                                            finishing = false
                                            if (!e.hasError()) ready(output)
                                            else {
                                                discard(output)
                                                report("录像未完成，请重拍或导入本机视频。")
                                            }
                                        }
                                    }
                                }
                            }
                        active = recording
                        elapsed = 0
                    } catch (e: Exception) {
                        file?.let(discard)
                        writing = null
                        report("无法开始录制：${e.localizedMessage.orEmpty()}")
                    }
                }
            },
        ) {
            Text(if (finishing) "正在保存录像" else if (active == null) "开始录制" else "结束录制")
        }
        if (active == null) TextButton(onClick = onDismiss) { Text("返回选片") }
    }
}
