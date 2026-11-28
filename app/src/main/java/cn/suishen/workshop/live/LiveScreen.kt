package cn.suishen.workshop.live

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.AtomicFile
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import cn.suishen.workshop.*
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlinx.coroutines.*
import org.json.JSONObject

private object LiveDrafts {
    private val writer = Executors.newSingleThreadExecutor()
    private val pending = mutableMapOf<File, JSONObject?>()

    @Synchronized
    fun update(file: File, data: JSONObject?): Future<*> {
        pending[file] = data
        return writer.submit {
            val atomic = AtomicFile(file)
            try {
                if (data == null) atomic.delete()
                else {
                    val out = atomic.startWrite()
                    try {
                        out.write(data.toString().toByteArray())
                        atomic.finishWrite(out)
                    } catch (e: Throwable) {
                        atomic.failWrite(out)
                        throw e
                    }
                }
            } finally {
                synchronized(this) { if (pending[file] === data) pending.remove(file) }
            }
        }
    }

    fun read(file: File): JSONObject? {
        synchronized(this) { if (pending.containsKey(file)) return pending[file] }
        return if (file.exists()) JSONObject(AtomicFile(file).readFully().toString(Charsets.UTF_8))
        else null
    }
}

@Composable
fun LiveScreen(
    id: String,
    store: StudioStore,
    existing: Work?,
    upstream: Work?,
    onBack: () -> Unit,
    onSaved: (Work) -> Unit,
) {
    val file =
        remember(id, existing?.id, upstream?.id) {
            File(store.context.filesDir, "live-drafts")
                .apply { mkdirs() }
                .resolve("${id}-${existing?.id ?: upstream?.id ?: "new"}.json")
        }
    var document by remember(file) { mutableStateOf<LiveDocument?>(null) }
    var loadError by remember(file) { mutableStateOf("") }
    LaunchedEffect(file) {
        try {
            val data =
                withContext(Dispatchers.IO) {
                    LiveDrafts.read(file)
                        ?: existing?.let { work ->
                            val compact = JSONObject(work.data)
                            compact
                                .optString("detailPath")
                                .takeIf { it.isNotEmpty() }
                                ?.let { JSONObject(File(it).readText()) } ?: compact
                        }
                        ?: JSONObject()
                }
            document = LiveDocument(id, data, existing?.title, upstream)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            loadError = "无法读取作品：${e.localizedMessage}"
        }
    }
    val doc = document
    if (doc == null) {
        ScreenColumn {
            if (loadError.isEmpty()) CircularProgressIndicator()
            else {
                Text(loadError)
                TextButton(onBack) { Text("返回") }
            }
        }
        return
    }
    key(doc) { LiveEditor(doc, file, store, existing, onSaved) }
}

@Composable
private fun LiveEditor(
    doc: LiveDocument,
    draftFile: File,
    store: StudioStore,
    existing: Work?,
    onSaved: (Work) -> Unit,
) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val job = rememberJobUi()
    val tool = doc.tool
    val hold = remember { LiveRules.Hold() }
    val squat = remember { LiveRules.Squat() }
    var source by remember { mutableStateOf("") }
    var generation by remember { mutableIntStateOf(0) }
    var uri by remember { mutableStateOf<Uri?>(null) }
    var front by remember { mutableStateOf(tool != "squat") }
    var playing by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf(false) }
    var recordingStart by remember { mutableLongStateOf(0) }
    var latest by remember { mutableStateOf<Expression?>(null) }
    var lastTime by remember { mutableLongStateOf(0) }
    var offset by remember { mutableLongStateOf(0) }
    var pinched by remember { mutableStateOf(false) }
    var aim by remember { mutableStateOf<Tip?>(null) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var info by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(false) }
    val manualStart = remember { SystemClock.elapsedRealtime() }
    val initialElapsed = remember { doc.elapsed }
    fun closeSource() {
        source = ""
        recording = false
        pinched = false
        playing = false
        aim = null
        hold.reset()
        squat.reset()
        doc.lift()
    }
    fun start(mode: String, video: Uri? = null) {
        closeSource()
        uri = video
        lastTime = 0
        offset = doc.elapsed
        latest = null
        preview = null
        info = "正在准备素材与模型…"
        status = ""
        generation++
        source = mode
        if (tool == "face" && mode != "camera") {
            doc.take++
            recording = true
            recordingStart = 0
        }
    }
    fun receive(observation: Observation, time: Long) {
        info = observation.message
        val previous = lastTime
        lastTime = time
        doc.elapsed = offset + time
        when (tool) {
            "prompt" ->
                hold.step(observation.gesture, time)?.let { playing = it && doc.text.isNotBlank() }
            "squat" ->
                if (squat.step(observation.knee, time))
                    doc.adjust(1, offset + squat.completedFrom, offset + time, "pose")
            "face" -> {
                latest = observation.face
                if (recording) doc.capture(observation, (time - recordingStart).coerceAtLeast(0))
            }
            "draw" -> {
                aim = observation.tip
                if (time - previous > 600) {
                    pinched = false
                    doc.lift("hand")
                }
                pinched = observation.pinchRatio?.let { LiveRules.pinched(pinched, it) } ?: false
                if (pinched && observation.tip != null) doc.point(observation.tip, "hand")
                else doc.lift("hand")
                if (observation.tip != null) info = if (pinched) "捏合 · 正在绘制" else "松开 · 已提笔"
            }
        }
    }
    val cameraPermission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) start("camera") else status = "未获得相机权限，可以导入视频或使用手动操作。"
        }
    val select =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { video ->
            if (video != null) start("import", video)
        }
    DisposableEffect(lifecycle, doc) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                closeSource()
                if (!saved) LiveDrafts.update(draftFile, doc.snapshot())
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (!saved) LiveDrafts.update(draftFile, doc.snapshot())
        }
    }
    LaunchedEffect(source, generation) {
        if (source == "import" || source == "sample") {
            val expected = generation
            try {
                analyzeClip(ctx, tool, uri, doc.linkedMode) { observation, time, image ->
                    if (expected == generation && source.isNotEmpty()) {
                        receive(observation, time)
                        if (image != null) preview = image
                    }
                }
                status = "素材识别结束"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = e.localizedMessage ?: "无法读取视频"
            } catch (e: LinkageError) {
                status = "设备无法加载本机模型"
            }
            closeSource()
        }
    }
    ScreenColumn {
        FormField("作品名称", doc.title, { doc.title = it })
        if (tool == "face") {
            val options = listOf("轻量 · 面部", "高阶 · 面部、上身和双手")
            Chips(options, options[if (doc.linkedMode) 1 else 0]) { choice ->
                val enabled = choice == options[1]
                if (enabled != doc.linkedMode) {
                    closeSource()
                    latest = null
                    preview = null
                    info = ""
                    doc.linkedMode = enabled
                    status = "已切换采集模式，可以重新打开相机或选择素材。"
                }
            }
            if (doc.linkedMode) Text("单人入镜。上身和双手最多每秒采样 4 次。")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton({
                if (source == "camera") closeSource()
                else if (
                    ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED
                )
                    start("camera")
                else cameraPermission.launch(Manifest.permission.CAMERA)
            }) {
                Text(if (source == "camera") "关闭相机" else "打开相机")
            }
            TextButton({
                front = !front
                if (source == "camera") start("camera")
            }) {
                Text(if (front) "前置 · 切换" else "后置 · 切换")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton({
                closeSource()
                select.launch(arrayOf("video/*"))
            }) {
                Text("本机视频")
            }
            OutlinedButton({ start("sample") }) { Text("运行示例") }
            if (source == "import" || source == "sample")
                TextButton({
                    closeSource()
                    status = "已停止识别"
                }) {
                    Text("停止")
                }
        }
        if (source == "camera")
            key(generation) {
                val expected = generation
                LiveCamera(
                    tool,
                    front,
                    doc.linkedMode,
                    { sample, time ->
                        if (source == "camera" && generation == expected) receive(sample, time)
                    },
                ) { message ->
                    if (source == "camera" && generation == expected) {
                        closeSource()
                        status = message
                    }
                }
            }
        else
            preview?.let {
                Image(it.asImageBitmap(), "素材识别画面", Modifier.fillMaxWidth().height(165.dp))
            }
        if (info.isNotEmpty()) Text(info)
        if (status.isNotEmpty()) Text(status, color = MaterialTheme.colorScheme.primary)
        when (tool) {
            "prompt" -> PromptControl(doc, playing) { playing = it }
            "squat" -> {
                Text("固定手机，让髋、膝、踝入镜。站稳后下蹲，再站稳计为一次。")
                Text("第 ${doc.group} 组 · ${clockText(doc.groupFrom)} 起")
                Text("${doc.count} 次", style = MaterialTheme.typography.displayMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    fun adjust(delta: Int) {
                        val end =
                            if (source.isNotEmpty()) doc.elapsed
                            else
                                maxOf(
                                    doc.elapsed,
                                    initialElapsed + SystemClock.elapsedRealtime() - manualStart,
                                )
                        doc.elapsed = end
                        doc.adjust(delta, end, end, "manual")
                    }
                    OutlinedButton({ adjust(-1) }, enabled = doc.count > 0) { Text("减一次") }
                    OutlinedButton({ adjust(1) }) { Text("加一次") }
                    TextButton({
                        val end =
                            if (source.isNotEmpty()) doc.elapsed
                            else
                                maxOf(
                                    doc.elapsed,
                                    initialElapsed + SystemClock.elapsedRealtime() - manualStart,
                                )
                        doc.elapsed = end
                        squat.reset()
                        doc.nextSet(end)
                    }) {
                        Text("下一组")
                    }
                }
            }
            "face" ->
                FaceReview(doc, latest, recording, source.isNotEmpty()) {
                    if (recording) recording = false
                    else {
                        doc.take++
                        recordingStart = lastTime
                        recording = true
                    }
                }
            "draw" -> DrawingControl(doc, aim)
        }
        JobNotice(job)
        TextButton(
            {
                job.run {
                    val write = LiveDrafts.update(draftFile, doc.snapshot())
                    withContext(Dispatchers.IO) { write.get() }
                    status = "草稿已保存"
                }
            },
            enabled = !job.busy,
        ) {
            Text("保存草稿")
        }
        Primary(
            "保存作品",
            enabled =
                !job.busy && doc.title.isNotBlank() && (tool != "prompt" || doc.text.isNotBlank()),
        ) {
            closeSource()
            job.run {
                val snapshot = doc.snapshot()
                val work = withContext(Dispatchers.IO) { saveLive(store, existing, snapshot) }
                saved = true
                LiveDrafts.update(draftFile, null)
                onSaved(work)
            }
        }
    }
}
