package cn.suishen.workshop.motion

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.File
import java.util.Locale

internal fun stamp(t: Long): String =
    String.format(Locale.ROOT, "%02d:%02d.%03d", t / 60000, t / 1000 % 60, t % 1000)

private fun range(j: Judgment) =
    if (j.start != null && j.end != null) "${stamp(j.start)} – ${stamp(j.end)}" else "未定位"

@Composable
internal fun MotionResults(
    session: MotionSession,
    update: (MotionSession) -> Unit,
    save: () -> Unit,
    retake: () -> Unit,
) {
    val a = session.analysis ?: return
    val completed = a.rows.count { (it.manual ?: it.auto).status == Status.DONE }
    Text("逐步分析", style = MaterialTheme.typography.headlineSmall)
    Text(
        "$completed / ${a.rows.size} 步完成 · ${if(a.source=="demo") "示例时间轴" else "本机视频"} · ${stamp(a.duration)}",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (a.decodedCount > 0)
        Text(
            "已读取 ${a.decodedCount} / ${a.sampleCount} 个采样画面",
            style = MaterialTheme.typography.bodySmall,
        )
    a.rows.forEachIndexed { index, row ->
        val j = row.manual ?: row.auto
        OutlinedCard(
            onClick = { update(session.copy(stage = "replay", selected = index)) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        "${index+1}. ${row.label}",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        j.status.label,
                        color =
                            if (j.status == Status.DONE) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.tertiary,
                    )
                }
                Text(
                    "${if(row.manual!=null) "人工复核" else row.auto.trace?.engine ?: "原始判断"} · ${if(j.start != null) range(j) else if (!row.auto.trace?.windows.isNullOrEmpty()) "查看已检查画面" else range(j)}",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (row.auto.trace != null)
                    Text(
                        j.evidence.lineSequence().first(),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 3,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
            }
        }
    }
    OutlinedTextField(
        value = session.title,
        onValueChange = { update(session.copy(title = it)) },
        label = { Text("排练名称") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Button(onClick = save, modifier = Modifier.fillMaxWidth()) { Text("保存排练") }
    if (a.rows.any { it.auto.trace != null } && a.source != "demo")
        TextButton(onClick = { update(session.copy(stage = "source")) }) { Text("重新分析这条录像") }
    OutlinedButton(onClick = retake, modifier = Modifier.fillMaxWidth()) { Text("沿用清单再拍一条") }
}

@Composable
internal fun StepReplay(session: MotionSession, update: (MotionSession) -> Unit) {
    val a = session.analysis ?: return
    val index = session.selected.coerceIn(0, a.rows.lastIndex)
    val row = a.rows[index]
    val j = row.manual ?: row.auto
    var full by rememberSaveable(index, session.path) { mutableStateOf(false) }
    var edit by rememberSaveable(index) { mutableStateOf(false) }
    val inspected = row.auto.trace?.windows.orEmpty().filter { it.frames.isNotEmpty() }
    val defaultWindow =
        inspected.indexOfFirst { w -> j.start?.let { it in w.frames } == true }.coerceAtLeast(0)
    var selectedWindow by
        rememberSaveable(row.stepId, session.path) { mutableIntStateOf(defaultWindow) }
    var showWindow by rememberSaveable(row.stepId, session.path) { mutableStateOf(false) }
    val window = inspected.getOrNull(selectedWindow)
    val reviewedRange = j.start != null && j.end != null && !showWindow
    val start = if (reviewedRange) j.start else window?.frames?.firstOrNull()
    val end =
        if (reviewedRange) j.end
        else
            window?.frames?.lastOrNull()?.let {
                if (it == start) (it + 500).coerceAtMost(a.duration) else it
            }
    val clipped = !full && start != null && end != null && end > start
    Text("第 ${index+1} 步 · ${row.label}", style = MaterialTheme.typography.headlineSmall)
    session.path
        ?.takeIf { File(it).isFile }
        ?.let {
            // Media3's end is exclusive. Include the final evidence frame and enough context to see
            // a quick gesture.
            val playStart = if (clipped) (start!! - 350L).coerceAtLeast(0) else null
            val playEnd = if (clipped) (end!! + 350L).coerceAtMost(a.duration) else null
            key(row.stepId) { VideoPlayer(it, playStart, playEnd, autoPlay = clipped) }
        } ?: Text("本机录像文件已移除。已保存的时间与判断仍可查看。", color = MaterialTheme.colorScheme.error)
    Text(
        if (clipped)
            "${if (reviewedRange) "步骤范围" else "已检查片段"}  ${stamp(start!!)} – ${stamp(end!!)}"
        else "全片  00:00.000 – ${stamp(a.duration)}"
    )
    if (clipped) Text("回放前后各保留最多 0.35 秒。", style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            enabled = index > 0,
            onClick = { update(session.copy(selected = index - 1)) },
        ) {
            Text("上一步")
        }
        OutlinedButton(
            enabled = index < a.rows.lastIndex,
            onClick = { update(session.copy(selected = index + 1)) },
        ) {
            Text("下一步")
        }
        if (start != null && end != null)
            TextButton(onClick = { full = !full }) { Text(if (clipped) "看全片" else "看此步") }
    }
    if (inspected.isNotEmpty()) {
        Text("${row.auto.trace!!.engine} · 已检查片段", style = MaterialTheme.typography.titleSmall)
        androidx.compose.foundation.lazy.LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(inspected.size) { i ->
                val w = inspected[i]
                FilterChip(
                    !full && i == selectedWindow,
                    {
                        selectedWindow = i
                        showWindow = true
                        full = false
                    },
                    { Text(stamp(w.frames.first())) },
                )
            }
        }
        if (showWindow || !reviewedRange)
            window?.let { Text(it.detail, style = MaterialTheme.typography.bodyMedium) }
        if (showWindow && j.start != null)
            TextButton(
                onClick = {
                    showWindow = false
                    full = false
                    selectedWindow = defaultWindow
                }
            ) {
                Text("回到动作片段")
            }
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text("画面依据", style = MaterialTheme.typography.titleMedium)
            Text(row.auto.evidence)
            Text(
                "原始判断 · ${row.auto.status.label} · ${range(row.auto)}",
                style = MaterialTheme.typography.bodySmall,
            )
            row.manual?.let {
                Text(
                    "人工复核 · ${it.status.label} · ${range(it)}",
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
    Button(onClick = { edit = true }, modifier = Modifier.fillMaxWidth()) { Text("修改判断与时间") }
    TextButton(onClick = { update(session.copy(stage = "review")) }) { Text("返回分析结果") }
    if (edit)
        ReviewDialog(row, a.duration, { edit = false }) { newRow ->
            val rows = a.rows.toMutableList().apply { this[index] = newRow }
            update(session.copy(analysis = a.copy(rows = rows)))
            edit = false
        }
}

@Composable
private fun ReviewDialog(row: Step, duration: Long, close: () -> Unit, apply: (Step) -> Unit) {
    val current = row.manual ?: row.auto
    var selected by rememberSaveable { mutableStateOf(current.status.name) }
    var start by rememberSaveable { mutableStateOf(current.start?.toString().orEmpty()) }
    var end by rememberSaveable { mutableStateOf(current.end?.toString().orEmpty()) }
    val lo = start.toLongOrNull()
    val hi = end.toLongOrNull()
    val valid =
        (start.isBlank() && end.isBlank()) ||
            (lo != null && hi != null && lo >= 0 && hi > lo && hi <= duration)
    AlertDialog(
        onDismissRequest = close,
        title = { Text("复核 · ${row.label}") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Status.entries.chunked(2).forEach { options ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        options.forEach { s ->
                            FilterChip(selected == s.name, { selected = s.name }, { Text(s.label) })
                        }
                    }
                }
                OutlinedTextField(
                    start,
                    { start = it },
                    label = { Text("开始时间（毫秒）") },
                    singleLine = true,
                    keyboardOptions =
                        androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Number
                        ),
                )
                OutlinedTextField(
                    end,
                    { end = it },
                    label = { Text("结束时间（毫秒）") },
                    singleLine = true,
                    keyboardOptions =
                        androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Number
                        ),
                )
                Text(
                    if (valid) "录像总长 ${duration} 毫秒；时间可同时留空。"
                    else "请输入 0 至 ${duration} 的整数，结束时间须晚于开始时间。",
                    color =
                        if (valid) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = { apply(row.reviewed(Status.valueOf(selected), lo, hi, duration)) },
            ) {
                Text("应用复核")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun VideoPlayer(path: String, start: Long?, end: Long?, autoPlay: Boolean = false) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val player = remember(context) { ExoPlayer.Builder(context).build() }
    var rendered by remember(path, start, end) { mutableStateOf(false) }
    var error by remember(path, start, end) { mutableStateOf<String?>(null) }
    var savedPosition by rememberSaveable(path, start, end) { mutableLongStateOf(0L) }
    DisposableEffect(player) { onDispose { player.release() } }
    DisposableEffect(player, owner, path, start, end, autoPlay) {
        val item =
            MediaItem.Builder()
                .setUri(Uri.fromFile(File(path)))
                .apply {
                    if (start != null && end != null)
                        setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(start)
                                .setEndPositionMs(end)
                                .build()
                        )
                }
                .build()
        val listener =
            object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    rendered = true
                }

                override fun onPlayerError(e: PlaybackException) {
                    error = "当前设备无法播放这段录像（${e.errorCodeName}）。"
                }
            }
        player.addListener(listener)
        player.playWhenReady =
            autoPlay && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        player.setMediaItem(item, savedPosition)
        player.prepare()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                savedPosition = player.currentPosition.coerceAtLeast(0)
                player.pause()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            player.removeListener(listener)
        }
    }
    AndroidView(
        factory = {
            (android.view.LayoutInflater.from(it)
                    .inflate(cn.suishen.workshop.R.layout.rehearsal_player, null) as PlayerView)
                .apply {
                    this.player = player
                    setKeepContentOnPlayerReset(true)
                    setShowPreviousButton(false)
                    setShowNextButton(false)
                    setShowSubtitleButton(false)
                    controllerShowTimeoutMs = 3000
                }
        },
        modifier =
            Modifier.fillMaxWidth().aspectRatio(16f / 9).semantics {
                stateDescription = if (rendered) "录像画面已显示" else "正在载入录像画面"
            },
    )
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}
