package cn.suishen.workshop.sound

import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import cn.suishen.workshop.*
import kotlinx.coroutines.*
import java.io.File
import java.util.Locale

@Composable
fun SoundScreen(id: String, store: StudioStore, existing: Work?, upstream: Work?, onBack: () -> Unit, onSaved: (Work) -> Unit) {
    val key = "sound/$id/" + (existing?.id ?: upstream?.id ?: "new")
    key(key) { SoundEditor(id, key, store, existing, upstream, onSaved) }
}

@Composable
private fun SoundEditor(id: String, draftKey: String, store: StudioStore, existing: Work?, upstream: Work?, onSaved: (Work) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val session = remember { SoundSession(ctx, scope) }
    val ambient by AmbientMonitor.status.collectAsState()
    var continuous by rememberSaveable { mutableStateOf(false) }
    var notificationSettings by rememberSaveable { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var draft by remember { mutableStateOf(SoundDraft.restore(id, store.draft(draftKey), existing, upstream)) }
    fun update(next: SoundDraft) {
        draft = next
        store.setDraft(draftKey, next.json(id))
    }
    fun editSpeech(next: SoundDraft) {
        if (session.playing) session.stopPlayback()
        update(next)
    }
    var editIndex by remember { mutableIntStateOf(-1) }
    var page by remember { mutableIntStateOf(0) }
    var elapsed by remember { mutableLongStateOf(0) }
    val busy = session.activity.isNotEmpty()
    val micLabel = if (id == "env") "监听中" else "录音中"
    val recording = session.activity == micLabel
    DisposableEffect(lifecycle, session) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) session.background() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); session.cancel() }
    }
    LaunchedEffect(recording) {
        if (recording) {
            val start = SystemClock.elapsedRealtime()
            while (isActive) { elapsed = SystemClock.elapsedRealtime() - start; delay(250) }
        } else elapsed = 0
    }
    fun acceptFile(file: File, name: String) {
        update(draft.copy(path = file.absolutePath, sourceName = name, duration = 0, cues = emptyList(),
            events = emptyList(), analyzed = false, upstreamId = "", upstreamVersion = 0, originalAudioPath = ""))
        page = 0
    }
    suspend fun processFile() {
        val file = File(draft.path)
        if (id == "asr") {
            val result = transcribe(ctx, file)
            update(draft.copy(cues = result.cues, duration = result.duration, analyzed = true))
            if (result.cues.isEmpty()) session.message = "这段音轨里没有识别到可转写的语音。"
        } else {
            val events = mutableListOf<SoundEvent>()
            val duration = classifyFile(ctx, file, draft.filter) { events.add(it) }
            update(draft.copy(events = events.toList(), duration = duration, analyzed = true))
            if (events.isEmpty()) session.message = "已分析完整音轨，没有检测到所选声音。"
        }
        page = 0
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) session.run("导入音轨") {
            val name = withContext(Dispatchers.IO) { displayName(ctx, uri) }
            val file = store.importFile(uri, name.substringAfterLast('.', "bin"))
            acceptFile(file, name)
        }
    }
    fun beginMic() {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        session.run(micLabel) {
            session.startMic()
            if (id == "asr") {
                val file = store.newFile("wav")
                val ms = recordWave(file, checkpoint = { elapsedMs ->
                    withContext(Dispatchers.Main.immediate) {
                        if (draft.path != file.absolutePath) acceptFile(file, "麦克风录音")
                        update(draft.copy(duration = elapsedMs))
                    }
                }, keep = session.activeMic::get)
                update(draft.copy(duration = ms))
                session.message = "录音已保存在本机，可开始转写。"
            } else {
                update(draft.copy(events = emptyList(), path = "", sourceName = "麦克风", duration = 0, analyzed = false,
                    upstreamId = "", upstreamVersion = 0, originalAudioPath = ""))
                page = 0
                val ms = listen(ctx, draft.filter, session.activeMic::get) { event ->
                    withContext(Dispatchers.Main.immediate) {
                        update(draft.copy(events = draft.events + event, duration = event.ms, analyzed = true))
                        if (draft.vibrate) {
                            val vibrator = ctx.getSystemService(Vibrator::class.java)
                            if (vibrator.hasVibrator()) vibrator.vibrate(VibrationEffect.createOneShot(100, VibrationEffect.DEFAULT_AMPLITUDE))
                        }
                    }
                }
                update(draft.copy(duration = ms, analyzed = true))
            }
        }
    }
    fun startBackground() {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            session.message = "请返回工具页后重新开始后台监听。"
            return
        }
        if (!AmbientMonitor.notificationsVisible(ctx)) {
            notificationSettings = true
            session.message = "请允许显示环境声监听通知，以便在通知栏停止。也可以选择仅前台监听。"
            return
        }
        try {
            session.stopPlayback()
            AmbientMonitor.start(ctx, draft, existing, draftKey)
            notificationSettings = false
            session.message = ""
        } catch (e: Exception) { session.message = e.localizedMessage ?: "无法启动后台监听" }
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startBackground() else {
            notificationSettings = true
            session.message = "通知权限未开启。可到通知设置开启，或选择仅前台监听。"
        }
    }
    fun afterMicPermission() {
        if (id != "env" || !continuous) { beginMic(); return }
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        else startBackground()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) afterMicPermission() else session.message = "麦克风权限未开启，可导入本机音频或使用朗读示例。"
    }
    fun askMic() {
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) afterMicPermission()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }
    fun save() = session.run("保存作品") {
        val snap = draft
        val mime = when (id) { "tts" -> "audio/wav"; "asr" -> "application/x-subrip"; else -> "text/csv" }
        val out = withContext(Dispatchers.IO) {
            when (id) {
                "tts" -> File(snap.path).also { check(it.isFile) { "请重新生成试音" } }
                "asr" -> store.newFile("srt").apply { writeText(SoundRules.srt(snap.cues)) }
                else -> store.newFile("csv").apply { writeText(eventsCsv(snap.events)) }
            }
        }
        val summary = when (id) {
            "tts" -> snap.recordedVoiceLabel + " · " + snap.speed + " 倍速 · " + snap.rate + " Hz"
            "asr" -> "中英转写 · " + snap.cues.size + " 段 · " + clockText(snap.duration)
            else -> snap.events.size.toString() + " 个声音事件 · " + clockText(snap.duration)
        }
        val base = existing ?: Work(tool = id, title = snap.title)
        val work = store.save(base.copy(title = snap.title, summary = summary, data = snap.json(id),
            mediaPath = snap.path.ifBlank { null }, mime = mime, outputPath = out.absolutePath))
        store.setDraft(draftKey, null)
        onSaved(work)
    }
    LaunchedEffect(ambient.work?.updatedAt) {
        ambient.work?.takeIf { id == "env" && existing?.id == it.id }?.let {
            draft = SoundDraft.restore(id, null, it, null)
        }
    }
    if (id == "env" && ambient.token.isNotEmpty()) {
        ScreenColumn {
            PageHeading(ambient.message, "已记录 " + ambient.count + " 个事件")
            if (ambient.latest.isNotBlank()) Text("最近事件 · " + ambient.latest)
            Text("离开此页后将继续监听，通知栏也可停止并保存。")
            Primary("停止并保存", !ambient.stopping) { AmbientMonitor.stop(ambient.token) }
        }
        return
    }
    ScreenColumn {
        if (id == "env" && ambient.message.isNotBlank()) {
            Text(ambient.message)
            ambient.work?.let { work -> OutlinedButton({ onSaved(work) }) { Text("查看监听作品") } }
        }
        FormField("作品名称", draft.title, { update(draft.copy(title = it)) })
        if (id == "tts") {
            FormField("台词", draft.text, { if (!busy) editSpeech(draft.forSynthesis(text = it)) }, 4)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = !busy, onClick = { editSpeech(draft.forSynthesis(text = "镜头准备好了。等风声停下来，我们就开拍。")) }) { Text("填入示例台词") }
            }
            TtsVoicePicker(draft.synthesisVoice, !busy) { editSpeech(draft.forSynthesis(speaker = it)) }
            val pack = remember { Models.list(ctx).first { it.id == "tts" } }
            val needsDownload = remember(pack, busy, draft.path) { !pack.bundled && !Models.installed(ctx, pack) }
            if (needsDownload) Text("首次合成需下载约 ${pack.size / 1_000_000} MB，之后可离线使用。", style = MaterialTheme.typography.bodySmall)
            Text("语速")
            Chips(listOf("0.8", "1.0", "1.2", "1.5"), draft.speed) {
                if (!busy && it != draft.speed) editSpeech(draft.forSynthesis(speed = it))
            }
            Primary("生成试音", !busy && draft.text.isNotBlank()) {
                session.run("合成台词") {
                    val input = draft.forSynthesis()
                    val out = store.newFile("wav")
                    val rate = synthesize(ctx, input.text, input.synthesisVoice, input.speed.toFloat(), out)
                    update(input.copy(title = draft.title, path = out.absolutePath, rate = rate, analyzed = true))
                }
            }
            if (draft.path.isNotBlank()) Text("已生成 WAV · " + draft.recordedVoiceLabel + " · " + draft.rate + " Hz")
        } else {
            if (id == "asr") {
                Text("素材语种")
                Chips(listOf("普通话", "英语", "中英混合"), draft.language) { if (!busy) update(draft.copy(language = it)) }
                Text("中英双语模型自动识别，所选语种随作品保存。", style = MaterialTheme.typography.bodySmall)
            }
            if (id == "env") {
                Text("监听模式")
                Chips(listOf("仅前台", "后台持续"), if (continuous) "后台持续" else "仅前台") {
                    if (!busy) { continuous = it == "后台持续"; session.message = ""; notificationSettings = false }
                }
                if (continuous) Text("开始后可切到其他应用，作品库将持续保存事件。通知栏提供停止入口。", style = MaterialTheme.typography.bodySmall)
                if (continuous && notificationSettings) OutlinedButton({
                    val manager = ctx.getSystemService(android.app.NotificationManager::class.java)
                    val action = if (manager.areNotificationsEnabled()) Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS else Settings.ACTION_APP_NOTIFICATION_SETTINGS
                    ctx.startActivity(Intent(action)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName).putExtra(Settings.EXTRA_CHANNEL_ID, AmbientMonitor.channel))
                }) { Text("打开监听通知设置") }
                Text("监听目标")
                Chips(targets, draft.filter) {
                    if (!busy && it != draft.filter) update(draft.copy(filter = it, events = emptyList(), analyzed = false))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Switch(draft.vibrate, { update(draft.copy(vibrate = it)) }, enabled = !busy)
                    Text("检测到目标时振动")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ picker.launch(arrayOf("audio/*", "video/*")) }, enabled = !busy) { Text("导入音频或视频") }
                OutlinedButton({ session.run("分析朗读示例") {
                    acceptFile(store.sample("demo/read.wav", "wav"), "内置朗读示例")
                    processFile()
                } }, enabled = !busy) { Text("使用朗读示例") }
            }
            if (recording) {
                Primary("停止" + (if (id == "env") "监听" else "录音") + " · " + clockText(elapsed)) { session.stopMic() }
            } else {
                val micAction = if (id != "env") "麦克风录音" else if (continuous) "开始后台监听" else "开始监听"
                Primary(micAction, !busy && ambient.token.isEmpty() && (!continuous || draft.title.isNotBlank())) { askMic() }
                if (id == "asr" && ambient.token.isNotEmpty()) Text("后台环境声监听正在使用麦克风，可从通知栏停止。")
            }
            if (draft.sourceName.isNotBlank()) Text("来源 · " + draft.sourceName)
            if (draft.path.isNotBlank()) {
                Primary(if (id == "asr") "开始转写" else "分析音轨", !busy) { session.run("分析音轨") { processFile() } }
            }
        }
        if (busy && !recording) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(session.activity)
            TextButton({ session.cancel() }) { Text("取消处理") }
        }
        if (session.message.isNotBlank()) Text(session.message, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (draft.path.isNotBlank() || session.playing) {
            OutlinedButton({ if (session.playing) session.stopPlayback() else session.preview(File(draft.path)) }, enabled = !busy) {
                Text(if (session.playing) "停止试听" else if (id == "tts") "试听台词" else "试听原音")
            }
        }
        if (id == "asr" && draft.cues.isNotEmpty()) {
            Text("字幕 · " + draft.cues.size + " 段", style = MaterialTheme.typography.titleMedium)
            val start = page.coerceIn(0, (draft.cues.size - 1) / 12) * 12
            draft.cues.drop(start).take(12).forEachIndexed { offset, cue ->
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text((start + offset + 1).toString() + "   " + clockText(cue.start) + " – " + clockText(cue.end))
                        Text(cue.text)
                        Row {
                            TextButton({ session.preview(File(draft.path), cue.start, cue.end) }, enabled = !busy) { Text("试听此段") }
                            TextButton({ editIndex = start + offset }, enabled = !busy) { Text("修订字幕") }
                        }
                    }
                }
            }
            Pager(page, draft.cues.size) { page = it }
        } else if (id == "env" && draft.analyzed) {
            Text("事件记录 · " + draft.events.size + " 条", style = MaterialTheme.typography.titleMedium)
            if (draft.events.isEmpty()) Text("未检测到目标声音")
            val items = draft.events.asReversed()
            items.drop(page * 12).take(12).forEach {
                Text(clockText(it.ms) + "   " + localLabel(it.label) + "   " + String.format(Locale.ROOT, "%.0f%%", it.score * 100))
            }
            Pager(page, items.size) { page = it }
        }
        val canSave = when (id) { "asr" -> draft.cues.isNotEmpty(); "env" -> draft.analyzed; else -> draft.path.isNotEmpty() }
        Primary("保存作品", canSave && !busy && draft.title.isNotBlank()) { save() }
    }
    if (editIndex in draft.cues.indices) {
        val cue = draft.cues[editIndex]
        var words by remember(editIndex) { mutableStateOf(cue.text) }
        var from by remember(editIndex) { mutableStateOf(cue.start.toString()) }
        var to by remember(editIndex) { mutableStateOf(cue.end.toString()) }
        val start = from.toLongOrNull() ?: -1
        val end = to.toLongOrNull() ?: -1
        val valid = SoundRules.canEdit(draft.cues, editIndex, start, end, draft.duration, words)
        AlertDialog(onDismissRequest = { editIndex = -1 }, title = { Text("修订第 " + (editIndex + 1) + " 段") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FormField("字幕文字", words, { words = it }, 2)
                FormField("开始时间（毫秒）", from, { from = it })
                FormField("结束时间（毫秒）", to, { to = it })
                if (!valid) Text("请填写字幕并将起止时间设在相邻片段之间。", color = MaterialTheme.colorScheme.error)
            } },
            confirmButton = { TextButton({
                val updated = draft.cues.toMutableList()
                updated[editIndex] = SoundRules.Cue(start, end, words.trim())
                update(draft.copy(cues = updated))
                editIndex = -1
            }, enabled = valid) { Text("应用") } },
            dismissButton = { TextButton({ editIndex = -1 }) { Text("取消") } })
    }
}

@Composable
private fun TtsVoicePicker(speaker: Int, enabled: Boolean, select: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val isMale = speaker in KokoroVoices.male
    val range = if (isMale) KokoroVoices.male else KokoroVoices.female
    Text("Kokoro 中文 · 24 kHz")
    Chips(listOf("女声", "男声"), if (isMale) "男声" else "女声") { group ->
        if (enabled && (group == "男声") != isMale) {
            select(if (group == "男声") KokoroVoices.male.first else KokoroVoices.female.first)
        }
    }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = enabled) {
            Text("选择音色 · " + KokoroVoices.label(speaker))
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }, modifier = Modifier.heightIn(max = 300.dp)) {
            range.forEach { id ->
                DropdownMenuItem(text = { Text(KokoroVoices.label(id)) }, onClick = {
                    expanded = false
                    if (id != speaker) select(id)
                })
            }
        }
    }
}

@Composable
private fun Pager(page: Int, count: Int, change: (Int) -> Unit) {
    if (count <= 12) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton({ change(page - 1) }, enabled = page > 0) { Text("上一页") }
        TextButton({ change(page + 1) }, enabled = (page + 1) * 12 < count) { Text("下一页") }
    }
}
