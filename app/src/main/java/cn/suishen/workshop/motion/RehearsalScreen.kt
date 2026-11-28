package cn.suishen.workshop.motion

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import cn.suishen.workshop.AssistantEngine
import cn.suishen.workshop.StudioStore
import cn.suishen.workshop.Work
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun RehearsalScreen(
    store: StudioStore,
    existing: Work?,
    initialBrief: String?,
    onBack: () -> Unit,
    onSaved: (Work) -> Unit,
) {
    val key = existing?.let { "rehearsal/${it.id}" } ?: "rehearsal"
    val mediaDir = remember(store) { File(store.context.filesDir, "media") }
    val initial =
        remember(key, initialBrief) {
            val draft =
                store.draft(key)?.let { runCatching { MotionSession.decode(it) }.getOrNull() }
            val saved =
                existing?.let { w ->
                    runCatching {
                            MotionSession.decode(w.data)
                                .copy(
                                    title = w.title,
                                    path = w.mediaPath,
                                    recordId = w.id,
                                    createdAt = w.createdAt,
                                    stage = "review",
                                )
                        }
                        .getOrNull()
                }
            val recovered =
                if (draft?.pendingPath != null) {
                    draft.abandonCapture(File(draft.pendingPath), mediaDir).also {
                        store.setDraft(key, it.encode(true))
                    }
                } else draft
            startSession(recovered, saved, initialBrief)
        }
    var session by remember(key, initialBrief) { mutableStateOf(initial) }
    val scope = rememberCoroutineScope()
    val context = store.context
    var cameraOpen by remember { mutableStateOf(false) }
    var systemPath by rememberSaveable { mutableStateOf<String?>(null) }
    var cameraMode by rememberSaveable { mutableStateOf("internal") }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var task by remember { mutableStateOf<Job?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(-1) }
    var taskLabel by remember { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf<String?>(null) }
    // Keep the latest editable state on disk for process recreation and outside navigation.
    fun update(s: MotionSession) {
        session = s
        store.setDraft(key, s.encode(true))
    }
    fun begin(label: String, work: suspend () -> Unit) {
        if (busy) return
        busy = true
        taskLabel = label
        progress = -1
        message = null
        task =
            scope.launch {
                try {
                    work()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: OutOfMemoryError) {
                    message = "可用内存不足，请选取较短或较低分辨率的视频再试。"
                } catch (e: LinkageError) {
                    message = "当前设备无法加载视频识别组件，可重新选择录像或手动复核。"
                } catch (e: Exception) {
                    message = e.localizedMessage?.takeIf { it.isNotBlank() } ?: "操作未完成，请重试。"
                } finally {
                    busy = false
                    progress = -1
                }
            }
    }
    fun attach(file: File, source: String) {
        update(session.withTake(file, source))
        message = null
    }
    fun ownsCapture(file: File): Boolean =
        session.pendingPath == file.absolutePath &&
            store.draft(key)?.let { org.json.JSONObject(it).optString("pendingPath") } ==
                file.absolutePath
    fun abandonCamera(file: File) {
        if (ownsCapture(file)) update(session.abandonCapture(file, mediaDir))
    }
    fun finishCamera(file: File) {
        if (!ownsCapture(file)) return
        cameraOpen = false
        begin("正在检查录像") {
            try {
                validateRecording(file)
                if (ownsCapture(file)) update(session.acceptCapture(file))
            } finally {
                abandonCamera(file)
            }
        }
    }
    val imported =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null)
                begin("正在读取本机视频") {
                    val extension =
                        android.webkit.MimeTypeMap.getSingleton()
                            .getExtensionFromMimeType(context.contentResolver.getType(uri)) ?: "mp4"
                    val file = store.importFile(uri, extension)
                    try {
                        videoDuration(file)
                        attach(file, "import")
                    } catch (e: Throwable) {
                        file.delete()
                        throw e
                    }
                }
        }
    val capture =
        rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { ok ->
            val file = systemPath?.let(::File)
            systemPath = null
            if (ok && file != null)
                begin("正在检查录像") {
                    try {
                        validateRecording(file)
                        attach(file, "camera")
                    } catch (t: Throwable) {
                        file.delete()
                        throw t
                    }
                }
            else {
                file?.delete()
                message = "系统相机没有返回可用录像。"
            }
        }
    fun openCamera(mode: String) {
        when (mode) {
            "internal" -> cameraOpen = true
            else ->
                try {
                    val file = store.newFile("mp4")
                    systemPath = file.absolutePath
                    capture.launch(
                        FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                    )
                } catch (e: Exception) {
                    systemPath?.let { File(it).delete() }
                    systemPath = null
                    message = "系统相机无法启动，可用内置相机或导入视频。"
                }
        }
    }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) openCamera(cameraMode) else message = "相机权限未开启。可在系统设置中开启后重试，也可以导入本机视频。"
        }
    fun requestCamera(mode: String) {
        cameraMode = mode
        message = null
        if (
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
            openCamera(mode)
        else permission.launch(Manifest.permission.CAMERA)
    }
    fun back() {
        when {
            busy -> {
                task?.cancel()
                message = "本次操作已取消，排练草稿已保留。"
            }
            cameraOpen -> cameraOpen = false
            session.stage == "replay" -> update(session.copy(stage = "review"))
            session.stage == "source" ->
                update(session.copy(stage = if (session.analysis == null) "plan" else "review"))
            else -> {
                store.setDraft(key, session.encode(true))
                onBack()
            }
        }
    }
    BackHandler(onBack = ::back)
    val analysis = session.analysis
    fun analyze(demo: Boolean, manual: Boolean = false) {
        begin(if (demo) "正在读取示例标注" else "正在读取录像") {
            val source = if (demo) "demo" else session.source
            val file =
                if (demo) {
                    if (
                        session.source == "demo" &&
                            session.recordId == null &&
                            session.analysis == null &&
                            session.path?.let { File(it).isFile } == true
                    )
                        File(session.path!!)
                    else
                        withContext(Dispatchers.IO) {
                            val dest = store.newFile("webm")
                            try {
                                context.assets.open("demo/desk.webm").use { input ->
                                    dest.outputStream().use(input::copyTo)
                                }
                                dest
                            } catch (e: Throwable) {
                                dest.delete()
                                throw e
                            }
                        }
                } else File(requireNotNull(session.path) { "请先录制或选择视频。" })
            if (demo) attach(file, "demo")
            val duration = videoDuration(file)
            val report =
                when {
                    demo -> {
                        val events = demoEvents()
                        val coverage = Coverage(1.0, 1.0)
                        Analysis(
                            source,
                            duration,
                            events,
                            coverage,
                            align(session.labels, events, duration, coverage),
                            emptyMap(),
                            0,
                            0,
                        )
                    }
                    manual -> {
                        val c = Coverage(0.0, 0.0)
                        val rows =
                            align(session.labels, emptyList(), duration, c).map {
                                it.copy(auto = it.auto.copy(evidence = "本条录像选择人工复核，未运行动作识别。"))
                            }
                        Analysis(source, duration, emptyList(), c, rows, emptyMap(), 0, 0)
                    }
                    else ->
                        analyzeVideo(context, file, source, session.labels) { percent, msg ->
                            withContext(Dispatchers.Main.immediate) {
                                progress = percent
                                taskLabel = msg
                            }
                        }
                }
            update(
                session.copy(
                    source = source,
                    path = file.absolutePath,
                    stage = "review",
                    analysis = report,
                    selected = 0,
                )
            )
        }
    }
    fun save() {
        val report = session.analysis ?: return
        val done = report.rows.count { (it.manual ?: it.auto).status == Status.DONE }
        val now = System.currentTimeMillis()
        val take = session.identified()
        update(take)
        begin("正在保存排练") {
            val work =
                Work(
                    id = requireNotNull(take.recordId),
                    tool = "rehearsal",
                    title = session.title.trim().ifEmpty { "人物动作排练" },
                    summary = "$done / ${report.rows.size} 步完成 · ${stamp(report.duration)}",
                    data = session.copy(stage = "review").encode(false),
                    mediaPath = session.path,
                    mime = "application/json",
                    createdAt = requireNotNull(take.createdAt),
                    updatedAt = now,
                )
            val result = store.save(work)
            store.setDraft(key, null)
            onSaved(result)
        }
    }
    val scroll = key(session.stage) { rememberScrollState() }
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(scroll)
            .imePadding()
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = ::back) { Text("‹ 返回") }
            Text("AI 动作排练", style = MaterialTheme.typography.titleLarge)
        }
        val index = listOf("plan", "source", "review", "replay").indexOf(session.stage)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("动作要求", "拍摄识别", "逐步分析", "回看").forEachIndexed { i, label ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelMedium,
                        color =
                            if (i == index) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    Box(
                        Modifier.width(40.dp)
                            .height(3.dp)
                            .background(
                                if (i == index) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surfaceVariant
                            )
                    )
                }
            }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        when {
            busy -> {
                Text(taskLabel, style = MaterialTheme.typography.titleMedium)
                if (progress in 0..100) {
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("$progress%")
                } else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                TextButton(onClick = ::back) { Text("取消") }
            }
            session.stage == "replay" && analysis != null -> StepReplay(session, ::update)
            session.stage == "review" && analysis != null ->
                MotionResults(session, ::update, ::save) { confirm = "retake" }
            session.stage == "source" -> {
                if (cameraOpen) {
                    RehearsalCamera(
                        { store.newFile("mp4") },
                        { file -> update(session.beginCapture(file)) },
                        ::finishCamera,
                        ::abandonCamera,
                        { msg -> message = msg },
                        { cameraOpen = false },
                    )
                } else {
                    Text("选择排练录像", style = MaterialTheme.typography.headlineSmall)
                    Text("单人固定机位，全身和杯子同时入镜。录制、导入与分析均在本机完成。")
                    if (session.path != null && session.source != "demo") {
                        Text(
                            if (session.source == "camera") "已拍摄录像" else "已导入录像",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        if (File(session.path!!).isFile) VideoPlayer(session.path!!, null, null)
                        Button(onClick = { analyze(false) }, modifier = Modifier.fillMaxWidth()) {
                            Text("开始逐步分析")
                        }
                        TextButton(onClick = { analyze(false, true) }) { Text("直接按原片人工复核") }
                    }
                    OutlinedButton(
                        onClick = { requestCamera("internal") },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("用相机录制")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { imported.launch(arrayOf("video/*")) }) {
                            Text("导入本机视频")
                        }
                        TextButton(onClick = { requestCamera("system") }) { Text("用系统相机") }
                    }
                    DemoCard { analyze(true) }
                }
            }
            else ->
                PlanEditor(
                    session,
                    ::update,
                    {
                        if (AssistantEngine.configured(context)) confirm = "ai"
                        else message = "请先在模型管理中配置语言模型。"
                    },
                    AssistantEngine.configured(context),
                ) {
                    val labels = session.labels.map(String::trim).filter { it.isNotBlank() }
                    update(session.copy(labels = labels, stage = "source"))
                }
        }
        Spacer(Modifier.height(12.dp))
    }
    if (confirm == "retake")
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("沿用清单再拍一条？") },
            text = { Text("下一条录像会另存为新排练。要保留这次尚未保存的复核，请先保存排练。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirm = null
                        update(session.copy(stage = "source"))
                    }
                ) {
                    Text("再拍一条")
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("返回") } },
        )
    if (confirm == "ai")
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("用 AI 拆解动作要求？") },
            text = { Text("本次会将上面的要求文字提交给你配置的语言模型，返回的清单可以逐项调整。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirm = null
                        begin("正在拆解动作") {
                            val steps =
                                AssistantEngine.decompose(context, session.brief)
                                    .map(String::trim)
                                    .filter { it.isNotEmpty() }
                            require(steps.isNotEmpty()) { "模型未返回可用步骤，原文与清单已保留。" }
                            update(session.copy(labels = steps))
                        }
                    }
                ) {
                    Text("提交文字")
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } },
        )
}

@Composable
private fun DemoCard(use: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val poster =
        remember(context) {
            runCatching {
                    context.assets
                        .open("demo/desk.webp")
                        .use { BitmapFactory.decodeStream(it) }
                        .asImageBitmap()
                }
                .getOrNull()
        }
    OutlinedCard(Modifier.fillMaxWidth()) {
        poster?.let {
            Image(
                it,
                "演员坐在桌边的动画示例",
                Modifier.fillMaxWidth().height(135.dp),
                contentScale = ContentScale.Crop,
            )
        }
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("桌边排练 · 动画示例", style = MaterialTheme.typography.titleMedium)
            Text("使用随应用提供的原片和人工时间标注。", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = use) { Text("使用示例录像") }
        }
    }
}

@Composable
private fun PlanEditor(
    s: MotionSession,
    update: (MotionSession) -> Unit,
    ai: () -> Unit,
    hasAI: Boolean,
    next: () -> Unit,
) {
    Text("写下动作要求", style = MaterialTheme.typography.headlineSmall)
    OutlinedTextField(
        s.brief,
        { update(s.copy(brief = it)) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("动作台本") },
        placeholder = { Text("例如：坐下，然后拿起杯子，放下杯子后起身。") },
        minLines = 2,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            enabled = s.brief.isNotBlank(),
            onClick = { update(s.copy(labels = splitBrief(s.brief))) },
        ) {
            Text("按原文拆步")
        }
        if (hasAI) TextButton(enabled = s.brief.isNotBlank(), onClick = ai) { Text("用 AI 拆解") }
    }
    Text("动作清单", style = MaterialTheme.typography.titleMedium)
    s.labels.forEachIndexed { i, label ->
        Column(Modifier.fillMaxWidth()) {
            OutlinedTextField(
                label,
                { v -> update(s.copy(labels = s.labels.toMutableList().apply { this[i] = v })) },
                label = { Text("步骤 ${i+1}") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                fun move(to: Int) {
                    update(s.copy(labels = s.labels.toMutableList().apply { add(to, removeAt(i)) }))
                }
                TextButton(enabled = i > 0, onClick = { move(i - 1) }) { Text("上移") }
                TextButton(enabled = i < s.labels.lastIndex, onClick = { move(i + 1) }) {
                    Text("下移")
                }
                TextButton(
                    onClick = { update(s.copy(labels = s.labels.filterIndexed { j, _ -> j != i })) }
                ) {
                    Text("移除")
                }
            }
        }
    }
    OutlinedButton(onClick = { update(s.copy(labels = s.labels + "")) }) { Text("添加步骤") }
    Button(
        enabled = s.labels.any { it.isNotBlank() },
        onClick = next,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text("下一步 · 选择录像")
    }
}
