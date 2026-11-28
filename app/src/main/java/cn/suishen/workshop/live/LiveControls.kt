package cn.suishen.workshop.live

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.suishen.workshop.FormField
import cn.suishen.workshop.JobNotice
import cn.suishen.workshop.clockText
import cn.suishen.workshop.rememberJobUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun PromptControl(doc: LiveDocument, playing: Boolean, play: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val job = rememberJobUi()
    val scroll = rememberScrollState(initial = doc.scrollPx)
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                job.run {
                    val imported =
                        withContext(Dispatchers.IO) {
                            val input =
                                requireNotNull(ctx.contentResolver.openInputStream(uri)) {
                                    "无法打开 TXT 文件"
                                }
                            input.bufferedReader(Charsets.UTF_8).use {
                                it.readText().removePrefix("\uFEFF")
                            }
                        }
                    require(imported.isNotBlank()) { "TXT 文件为空" }
                    play(false)
                    doc.text = imported
                    scroll.scrollTo(0)
                }
        }
    FormField("提词文本", doc.text, { doc.text = it }, 3)
    TextButton({ picker.launch(arrayOf("text/plain", "text/*")) }) { Text("导入 TXT") }
    JobNotice(job)
    LaunchedEffect(scroll) { snapshotFlow { scroll.value }.collect { doc.scrollPx = it } }
    val speed by rememberUpdatedState(doc.speed)
    val pause by rememberUpdatedState(play)
    LaunchedEffect(playing) {
        if (playing) {
            if (scroll.value >= scroll.maxValue) scroll.scrollTo(0)
            while (true) {
                delay(32)
                if (scroll.scrollBy(speed * .032f) == 0f) {
                    pause(false)
                    break
                }
            }
        }
    }
    Text("张掌保持 0.4 秒播放，握拳保持 0.4 秒暂停。")
    Box(Modifier.fillMaxWidth().height(195.dp).background(Color(0xff192d25)).padding(14.dp)) {
        Column(Modifier.verticalScroll(scroll)) {
            Text(
                doc.text.ifBlank { "在上方输入台词" },
                fontSize = doc.font.sp,
                lineHeight = (doc.font * 1.4f).sp,
                color = Color.White,
            )
            if (doc.text.isNotBlank()) Spacer(Modifier.height(150.dp))
        }
    }
    OutlinedButton({ play(!playing) }, enabled = doc.text.isNotBlank()) {
        Text(if (playing) "暂停滚动" else "播放提词")
    }
    Text("字号 ${doc.font.toInt()} sp")
    Slider(doc.font, { doc.font = it }, valueRange = 18f..64f)
    Text("速度 ${doc.speed.toInt()} 像素/秒")
    Slider(doc.speed, { doc.speed = it }, valueRange = 12f..100f)
}

@Composable
internal fun DrawingControl(doc: LiveDocument, aim: Tip?) {
    var clear by remember { mutableStateOf(false) }
    Text("拇指与食指捏合落笔，松开提笔。也可以直接在画板上绘制。")
    Canvas(
        Modifier.fillMaxWidth()
            .aspectRatio(1.5f)
            .background(Color(0xffedf2ed))
            .border(1.dp, Color.Gray)
            .semantics { contentDescription = "指尖画板" }
            .pointerInput(doc) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fun point(offset: Offset) =
                        doc.point(
                            Tip(
                                (offset.x / size.width).coerceIn(0f, 1f),
                                (offset.y / size.height).coerceIn(0f, 1f),
                            ),
                            "touch",
                        )
                    point(down.position)
                    down.consume()
                    try {
                        do {
                            val change =
                                awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                                    ?: break
                            point(change.position)
                            change.consume()
                        } while (change.pressed)
                    } finally {
                        doc.lift("touch")
                    }
                }
            }
    ) {
        val pen = Color(0xff25674b)
        val width = size.width / 180
        doc.strokes.forEach { line ->
            var previous: Offset? = null
            line.forEach { p ->
                val at = Offset(p.x * size.width, p.y * size.height)
                previous?.let { drawLine(pen, it, at, width, StrokeCap.Round) }
                    ?: drawCircle(pen, width / 2, at)
                previous = at
            }
        }
        aim?.let {
            val at = Offset(it.x * size.width, it.y * size.height)
            drawCircle(
                Color(0xffde690a),
                radius = 8.dp.toPx(),
                center = at,
                style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()),
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            {
                doc.lift()
                doc.strokes.removeAt(doc.strokes.lastIndex)
            },
            enabled = doc.strokes.isNotEmpty(),
        ) {
            Text("撤销一笔")
        }
        TextButton({ clear = true }, enabled = doc.strokes.isNotEmpty()) { Text("清空画板") }
    }
    if (clear)
        AlertDialog(
            onDismissRequest = { clear = false },
            title = { Text("清空全部笔画？") },
            text = { Text("画板上有 ${doc.strokes.size} 笔。") },
            confirmButton = {
                TextButton({
                    doc.lift()
                    doc.strokes.clear()
                    clear = false
                }) {
                    Text("清空")
                }
            },
            dismissButton = { TextButton({ clear = false }) { Text("保留") } },
        )
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun FaceReview(
    doc: LiveDocument,
    latest: Expression?,
    recording: Boolean,
    canRecord: Boolean,
    toggle: () -> Unit,
) {
    Text("正视镜头，保持表情放松后可记录中性系数。")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ latest?.let(doc::calibrate) }, enabled = latest != null && !recording) {
            Text("中性校准")
        }
        Button(toggle, enabled = recording || canRecord) { Text(if (recording) "停止录制" else "开始录制") }
    }
    Text("${if(doc.calibration < 0) "未校准" else "已校准"} · 已记录 ${doc.events.size} 帧")
    val fields =
        listOf(
            "eyeBlinkLeft" to "左眨眼",
            "eyeBlinkRight" to "右眨眼",
            "jawOpen" to "张嘴",
            "mouthSmileLeft" to "左微笑",
        )
    if (latest != null)
        Text(
            fields.joinToString("  ") { (key, name) ->
                "$name ${((latest.weights[key] ?: 0f)*100).toInt()}%"
            }
        )
    if (doc.events.isNotEmpty() && !recording) {
        var index by remember(doc.events.size) { mutableIntStateOf(doc.events.lastIndex) }
        val sample = doc.events[index]
        Text(
            "采样复核 · 第 ${sample.optInt("take",1)} 段 · ${clockText(sample.optLong("timeMs"))} · ${index+1}/${doc.events.size}"
        )
        if (doc.events.size > 1) {
            var playback by remember(doc.events.size) { mutableStateOf(false) }
            var range by
                remember(doc.events.size) { mutableStateOf(0f..doc.events.lastIndex.toFloat()) }
            var trimDialog by remember { mutableStateOf(false) }
            val channels =
                listOf(
                    "eyeBlinkLeft" to Color(0xff24744f),
                    "jawOpen" to Color(0xffa45716),
                    "mouthSmileLeft" to Color(0xff6d59b6),
                )
            var channel by remember { mutableIntStateOf(0) }
            val series =
                remember(doc.events.size, channel) {
                    val samples = minOf(240, doc.events.size)
                    List(samples) { i ->
                        val at = (i.toLong() * doc.events.lastIndex / (samples - 1)).toInt()
                        doc.events[at]
                            .optJSONObject("blendshapes")
                            ?.optDouble(channels[channel].first, 0.0)
                            ?.toFloat()
                            ?.coerceIn(0f, 1f)
                    }
                }
            cn.suishen.workshop.Chips(listOf("眨眼", "张嘴", "微笑"), listOf("眨眼", "张嘴", "微笑")[channel]) {
                channel = listOf("眨眼", "张嘴", "微笑").indexOf(it)
            }
            Canvas(
                Modifier.fillMaxWidth()
                    .height(78.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainer)
            ) {
                var previous: Offset? = null
                series.forEachIndexed { i, v ->
                    if (v == null) previous = null
                    else {
                        val at = Offset(i * size.width / (series.size - 1), size.height * (1f - v))
                        previous?.let { drawLine(channels[channel].second, it, at, 2.dp.toPx()) }
                        previous = at
                    }
                }
                val cursor = size.width * index / doc.events.lastIndex
                drawLine(Color.Gray, Offset(cursor, 0f), Offset(cursor, size.height))
            }
            LaunchedEffect(playback) {
                if (playback) {
                    if (index >= range.endInclusive.toInt() || index < range.start.toInt())
                        index = range.start.toInt()
                    while (index < range.endInclusive.toInt()) {
                        val current = doc.events[index]
                        val next = doc.events[index + 1]
                        val wait =
                            if (current.optInt("take") == next.optInt("take"))
                                next.optLong("timeMs") - current.optLong("timeMs")
                            else 150L
                        delay(wait.coerceAtLeast(1))
                        index++
                    }
                    playback = false
                }
            }
            Slider(
                index.toFloat(),
                {
                    playback = false
                    index = it.toInt()
                },
                valueRange = 0f..doc.events.lastIndex.toFloat(),
            )
            Text("选取帧范围　${range.start.toInt()+1} – ${range.endInclusive.toInt()+1}")
            RangeSlider(
                range,
                {
                    playback = false
                    range = it
                },
                valueRange = 0f..doc.events.lastIndex.toFloat(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ playback = !playback }) {
                    Text(if (playback) "暂停回放" else "回放所选区间")
                }
                TextButton(
                    {
                        playback = false
                        trimDialog = true
                    },
                    enabled =
                        range.start.toInt() > 0 || range.endInclusive.toInt() < doc.events.lastIndex,
                ) {
                    Text("截取区间")
                }
            }
            if (trimDialog)
                AlertDialog(
                    onDismissRequest = { trimDialog = false },
                    title = { Text("只保留所选区间？") },
                    confirmButton = {
                        TextButton({
                            trimDialog = false
                            doc.trim(range.start.toInt(), range.endInclusive.toInt())
                        }) {
                            Text("截取")
                        }
                    },
                    dismissButton = { TextButton({ trimDialog = false }) { Text("取消") } },
                )
        }
        val raw = sample.optJSONObject("blendshapes")
        val neutral = doc.calibrations.getOrNull(sample.optInt("calibration", -1))
        if (raw == null) Text("此帧缺少面部系数。")
        else
            fields.forEach { (key, name) ->
                val value = raw.optDouble(key, 0.0)
                Text(
                    "$name  ${"%.3f".format(value)}" +
                        (neutral?.let { "  ·  校准差值 ${"%.3f".format(value-it.optDouble(key,0.0))}" }
                            ?: "")
                )
            }
        val matrix = sample.optJSONArray("headTransform")
        if (matrix?.length() == 16)
            Text(
                "头部变换矩阵（4 × 4）\n" +
                    (0..3).joinToString("\n") { row ->
                        (0..3).joinToString("   ") { col ->
                            "%.2f".format(matrix.optDouble(col * 4 + row))
                        }
                    }
            )
        sample.optJSONObject("linked")?.let { LinkedReview(it) }
    }
}

@Composable
private fun LinkedReview(sample: JSONObject) {
    if (!sample.optBoolean("sampled")) {
        Text("本帧位于两次上身与双手采样之间。")
        return
    }
    if (sample.optBoolean("ambiguous")) {
        Text("本帧出现多人，上身与手部点位已标记为缺失。")
        return
    }
    val groups =
        listOf(
            Triple("上身", "upper", Color(0xff245f43)),
            Triple("左手", "leftHand", Color(0xff7a4cab)),
            Triple("右手", "rightHand", Color(0xff94541c)),
        )
    Text(
        groups.joinToString("　") { (label, key, _) ->
            val coords = sample.getJSONArray(key)
            val n = (0 until coords.length()).count { !coords.isNull(it) }
            if (n == 0) "$label 缺失" else "$label $n/${coords.length()}"
        }
    )
    val armEdges = listOf(1 to 2, 1 to 3, 3 to 5, 2 to 4, 4 to 6, 1 to 13, 2 to 14, 13 to 14)
    val fingerEdges =
        listOf(1, 5, 9, 13, 17).flatMap { start ->
            listOf(0 to start, start to start + 1, start + 1 to start + 2, start + 2 to start + 3)
        }
    Canvas(
        Modifier.fillMaxWidth()
            .height(165.dp)
            .background(MaterialTheme.colorScheme.surfaceContainer)
    ) {
        groups.forEach { (_, key, color) ->
            val entries = sample.getJSONArray(key)
            val points =
                List(entries.length()) { i ->
                    entries.optJSONArray(i)?.let {
                        Offset(
                            it.getDouble(0).toFloat() * size.width,
                            it.getDouble(1).toFloat() * size.height,
                        )
                    }
                }
            val edges = if (key == "upper") armEdges else fingerEdges
            edges.forEach { (a, b) ->
                points.getOrNull(a)?.let { from ->
                    points.getOrNull(b)?.let { to -> drawLine(color, from, to, 2.dp.toPx()) }
                }
            }
            points.filterNotNull().forEach { drawCircle(color, 2.dp.toPx(), it) }
        }
    }
}
