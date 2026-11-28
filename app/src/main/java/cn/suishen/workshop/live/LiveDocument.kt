package cn.suishen.workshop.live

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.runtime.*
import cn.suishen.workshop.StudioStore
import cn.suishen.workshop.Work
import java.io.File
import kotlin.math.round
import org.json.JSONArray
import org.json.JSONObject

internal val titles =
    mapOf("prompt" to "提词草稿", "squat" to "深蹲训练记录", "face" to "表情采样", "draw" to "指尖速写")

private fun JSONArray?.objects() =
    (0 until (this?.length() ?: 0)).mapNotNull { this?.optJSONObject(it) }

private fun weights(values: Map<String, Float>) =
    JSONObject().apply {
        values.forEach { (key, v) -> put(key, round(v.toDouble() * 100000) / 100000) }
    }

internal class LiveDocument(
    val tool: String,
    json: JSONObject,
    initialTitle: String?,
    upstream: Work?,
) {
    var title by mutableStateOf(json.optString("title", initialTitle ?: titles.getValue(tool)))
    var text by
        mutableStateOf(
            json.optString(
                "text",
                if (tool == "prompt" && upstream != null)
                    runCatching { JSONObject(upstream.data).optString("text", upstream.summary) }
                        .getOrDefault(upstream.summary)
                else "",
            )
        )
    var speed by mutableFloatStateOf(json.optDouble("speed", 38.0).toFloat().coerceIn(12f, 100f))
    var font by mutableFloatStateOf(json.optDouble("font", 32.0).toFloat().coerceIn(18f, 64f))
    var scrollPx by mutableIntStateOf(json.optInt("scrollPx", 0).coerceAtLeast(0))
    var group by mutableIntStateOf(json.optInt("group", 1).coerceAtLeast(1))
    var groupFrom by mutableLongStateOf(json.optLong("groupStartMs"))
    var count by mutableIntStateOf(json.optInt("count").coerceAtLeast(0))
    var elapsed by mutableLongStateOf(json.optLong("durationMs"))
    val events =
        mutableStateListOf<JSONObject>().apply { addAll(json.optJSONArray("events").objects()) }
    val calibrations =
        mutableStateListOf<JSONObject>().apply {
            addAll(json.optJSONArray("calibrations").objects())
        }
    var calibration by mutableIntStateOf(json.optInt("calibration", -1))
    var take by mutableIntStateOf(json.optInt("take", 0))
    var linkedMode by mutableStateOf(json.optString("captureMode") == "face_upper_hands")
    val strokes = mutableStateListOf<androidx.compose.runtime.snapshots.SnapshotStateList<Tip>>()
    private var activeLine: androidx.compose.runtime.snapshots.SnapshotStateList<Tip>? = null
    private var penSource: String? = null

    init {
        val lines = json.optJSONArray("strokes")
        for (i in 0 until (lines?.length() ?: 0)) {
            val line = lines?.optJSONArray(i) ?: continue
            val points = mutableStateListOf<Tip>()
            for (j in 0 until line.length()) {
                val p = line.optJSONArray(j) ?: continue
                points += Tip(p.getDouble(0).toFloat(), p.getDouble(1).toFloat())
            }
            if (points.isNotEmpty()) strokes.add(points)
        }
    }

    fun point(p: Tip, source: String) {
        if (source == "hand" && penSource == "touch") return
        val line =
            activeLine.takeIf { penSource == source }
                ?: mutableStateListOf<Tip>().also {
                    activeLine = it
                    penSource = source
                    strokes.add(it)
                }
        val last = line.lastOrNull()
        if (last == null || kotlin.math.abs(last.x - p.x) + kotlin.math.abs(last.y - p.y) >= .002f)
            line.add(p)
    }

    fun lift(source: String? = null) {
        if (source == null || source == penSource) {
            activeLine = null
            penSource = null
        }
    }

    fun adjust(delta: Int, from: Long, end: Long, source: String) {
        if (count + delta < 0) return
        count += delta
        events +=
            JSONObject()
                .put("startMs", from)
                .put("timeMs", end)
                .put("delta", delta)
                .put("count", count)
                .put("source", source)
                .put("group", group)
                .put("groupStartMs", groupFrom)
    }

    fun nextSet(time: Long) {
        adjust(0, time, time, "set_end")
        group++
        groupFrom = time
        count = 0
        adjust(0, time, time, "set_start")
    }

    fun trim(first: Int, last: Int) {
        require(first in events.indices && last in first..events.lastIndex)
        events.subList(last + 1, events.size).clear()
        events.subList(0, first).clear()
    }

    fun calibrate(face: Expression) {
        calibrations.add(weights(face.weights))
        calibration = calibrations.lastIndex
    }

    fun record(face: Expression, ms: Long) {
        capture(Observation("", face = face), ms)
    }

    fun capture(sample: Observation, ms: Long) {
        val face = sample.face
        if (face == null && sample.linked == null) return
        val frame =
            JSONObject()
                .put("timeMs", ms)
                .put("take", take)
                .put("calibration", calibration)
                .put("mode", if (sample.linked != null) "face_upper_hands" else "face")
                .put("facePresent", face != null)
        if (face != null)
            frame
                .put("blendshapes", weights(face.weights))
                .put("headTransform", JSONArray(face.matrix))
        else frame.put("blendshapes", JSONObject.NULL).put("headTransform", JSONObject.NULL)
        sample.linked?.let { frame.put("linked", it) }
        events += frame
    }

    fun snapshot(): JSONObject =
        JSONObject().apply {
            put("schemaVersion", 1)
            put("tool", tool)
            put("title", title)
            put("text", text)
            put("durationMs", elapsed)
            when (tool) {
                "prompt" -> {
                    put("speed", speed.toDouble())
                    put("font", font.toDouble())
                    put("scrollPx", scrollPx)
                }
                "squat" -> {
                    put("group", group)
                    put("groupStartMs", groupFrom)
                    put("count", count)
                    put("events", JSONArray(events))
                }
                "face" -> {
                    put("captureMode", if (linkedMode) "face_upper_hands" else "face")
                    put("linkedSampleIntervalMs", LINKED_INTERVAL_MS)
                    put("upperLandmarkIndices", JSONArray(upperIndices))
                    put(
                        "linkedCoordinates",
                        "upright source normalized x,y and MediaPipe landmark z; left/right use model-reported handedness",
                    )
                    put("take", take)
                    put("calibration", calibration)
                    put("calibrations", JSONArray(calibrations))
                    put("events", JSONArray(events))
                    put(
                        "calibrationMethod",
                        "subtract the referenced neutral weights from raw blendshapes",
                    )
                }
                "draw" ->
                    put(
                        "strokes",
                        JSONArray().also { lines ->
                            strokes.forEach { points ->
                                lines.put(
                                    JSONArray().also { line ->
                                        points.forEach { p ->
                                            line.put(
                                                JSONArray().put(p.x.toDouble()).put(p.y.toDouble())
                                            )
                                        }
                                    }
                                )
                            }
                        },
                    )
            }
        }
}

internal fun squatCsv(data: JSONObject) = buildString {
    append("\uFEFFstart_ms,end_ms,source,delta,total,group,group_start_ms\r\n")
    data.optJSONArray("events").objects().forEach { e ->
        append(e.getLong("startMs")).append(',').append(e.getLong("timeMs")).append(',')
        append(e.getString("source"))
            .append(',')
            .append(e.getInt("delta"))
            .append(',')
            .append(e.getInt("count"))
            .append(',')
            .append(e.optInt("group", 1))
            .append(',')
            .append(e.optLong("groupStartMs"))
            .append("\r\n")
    }
}

internal fun writeDrawing(data: JSONObject, file: File) {
    val bitmap = Bitmap.createBitmap(1080, 720, Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(bitmap)
        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(37, 103, 75)
                strokeWidth = 6f
                strokeCap = Paint.Cap.ROUND
            }
        val lines = data.getJSONArray("strokes")
        for (i in 0 until lines.length()) {
            val line = lines.getJSONArray(i)
            var lastX = 0f
            var lastY = 0f
            for (j in 0 until line.length()) {
                val p = line.getJSONArray(j)
                val x = p.getDouble(0).toFloat() * bitmap.width
                val y = p.getDouble(1).toFloat() * bitmap.height
                if (j == 0) canvas.drawCircle(x, y, 3f, paint)
                else canvas.drawLine(lastX, lastY, x, y, paint)
                lastX = x
                lastY = y
            }
        }
        file.outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "画板导出失败" }
        }
    } finally {
        bitmap.recycle()
    }
}

internal suspend fun saveLive(store: StudioStore, original: Work?, data: JSONObject): Work {
    val tool = data.getString("tool")
    val title = data.getString("title")
    require(title.isNotBlank()) { "请输入作品名称" }
    val (extension, mime) =
        when (tool) {
            "prompt" -> "txt" to "text/plain"
            "squat" -> "csv" to "text/csv"
            "face" -> "json" to "application/json"
            else -> "png" to "image/png"
        }
    val out = store.newFile(extension)
    var extra: File? = null
    try {
        val encoded = data.toString()
        val summary =
            when (tool) {
                "prompt" ->
                    data
                        .getString("text")
                        .also {
                            require(it.isNotBlank()) { "请先填写台词" }
                            out.writeText(it)
                        }
                        .take(120)
                "squat" -> {
                    out.writeText(squatCsv(data))
                    "第 ${data.optInt("group",1)} 组 · 深蹲 ${data.getInt("count")} 次"
                }
                "face" -> {
                    out.writeText(encoded)
                    "${data.getJSONArray("events").length()} 个表情采样"
                }
                else -> {
                    writeDrawing(data, out)
                    "${data.getJSONArray("strokes").length()} 笔"
                }
            }
        val recordData =
            if (encoded.toByteArray().size < 360_000) encoded
            else {
                val detail =
                    if (tool == "face") out
                    else
                        store.newFile("json").also {
                            extra = it
                            it.writeText(encoded)
                        }
                JSONObject()
                    .put("detailPath", detail.absolutePath)
                    .put("text", summary)
                    .put("durationMs", data.optLong("durationMs"))
                    .put("eventCount", data.optJSONArray("events")?.length() ?: 0)
                    .toString()
            }
        return store.save(
            (original ?: Work(tool = tool, title = title)).copy(
                title = title,
                summary = summary,
                data = recordData,
                mime = mime,
                mediaPath = if (tool == "draw") out.absolutePath else null,
                outputPath = out.absolutePath,
            )
        )
    } catch (e: Throwable) {
        out.delete()
        extra?.delete()
        throw e
    }
}
