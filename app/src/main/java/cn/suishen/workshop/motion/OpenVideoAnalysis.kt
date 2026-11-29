package cn.suishen.workshop.motion

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import cn.suishen.workshop.AssistantEngine
import cn.suishen.workshop.HeavyInference
import cn.suishen.workshop.Models
import cn.suishen.workshop.Services
import cn.suishen.workshop.VideoFrames
import cn.suishen.workshop.motion.posequery.measurePoseSteps
import cn.suishen.workshop.motion.posequery.poseStepKey
import cn.suishen.workshop.motion.visionlocal.LocalVerdict
import cn.suishen.workshop.motion.visionlocal.LocalVideoModel
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal suspend fun analyzeVideo(
    context: Context,
    file: File,
    source: String,
    labels: List<String>,
    remote: VisionEndpoint? = null,
    progress: suspend (Int, String) -> Unit,
): Analysis {
    require(source in listOf("camera", "import", "demo", "sample") && labels.isNotEmpty()) {
        "请先准备录像和动作清单。"
    }
    val openSteps =
        labels.indices.filter { kindOf(labels[it]) == Kind.OTHER }.associateWith { labels[it] }
    val duration = videoDuration(file)
    val desk =
        when {
            source == "demo" -> {
                val events = demoEvents()
                val coverage = Coverage(1.0, 1.0)
                Analysis(
                    source,
                    duration,
                    events,
                    coverage,
                    align(labels, events, duration, coverage),
                    emptyMap(),
                    0,
                    0,
                )
            }
            openSteps.size < labels.size ->
                analyzeDeskVideo(context, file, source, labels) { pct, msg ->
                    progress(if (openSteps.isEmpty()) pct else pct / 3, msg)
                }
            else -> {
                val c = Coverage(0.0, 0.0)
                Analysis(
                    source,
                    duration,
                    emptyList(),
                    c,
                    align(labels, emptyList(), duration, c),
                    emptyMap(),
                    0,
                    0,
                )
            }
        }
    if (openSteps.isEmpty()) return desk
    progress(if (desk.sampleCount == 0) 0 else 33, "正在检查动作涉及的身体关键点")
    var poseRequested = 0
    var poseDecoded = 0
    val measured =
        measurePoseSteps(context, file, openSteps, duration) { asked, read ->
            poseRequested = asked
            poseDecoded = read
        }
    val base =
        if (measured.isEmpty()) desk
        else {
            val pose = Models.list(context).single { it.id == "pose" }.parts.single()
            desk.copy(
                rows = desk.rows.mapIndexed { i, r -> measured[i]?.let { r.copy(auto = it) } ?: r },
                models = desk.models + ("pose/${pose.file}" to pose.sha),
                sampleCount = desk.sampleCount + poseRequested,
                decodedCount = desk.decodedCount + poseDecoded,
                frameTiming = "source-pts",
            )
        }
    val custom =
        openSteps.filterKeys { it !in measured || measured[it]?.status == Status.UNCERTAIN }
    if (custom.isEmpty()) return base.copy(rows = reconcileRows(base, base.rows))
    val update: suspend (Int, String) -> Unit = { pct, msg ->
        progress(if (base.sampleCount == 0) pct else 33 + pct * 67 / 100, msg)
    }
    val engine = remote?.let { "视觉服务 · ${it.model}" } ?: "本机视觉 · SmolVLM2"
    return try {
        runOpenModel(context, file, base, custom, remote, update)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val reason = e.localizedMessage?.take(160).orEmpty()
        base.copy(
            rows =
                reconcileRows(
                    base,
                    base.rows.mapIndexed { index, r ->
                        if (index !in custom) r
                        else {
                            val evidence = measured[index]?.takeIf { it.trace != null }
                            val hint = "通用视觉分析未完成。${reason}。可重新分析这条录像。"
                            r.copy(
                                auto =
                                    evidence?.copy(evidence = evidence.evidence + "\n" + hint)
                                        ?: Judgment(
                                            Status.UNCERTAIN,
                                            null,
                                            null,
                                            hint,
                                            VisualTrace(engine, emptyList()),
                                        )
                            )
                        }
                    },
                )
        )
    }
}

private suspend fun runOpenModel(
    context: Context,
    file: File,
    base: Analysis,
    custom: Map<Int, String>,
    remote: VisionEndpoint?,
    update: suspend (Int, String) -> Unit,
): Analysis {
    if (remote != null) {
        val reviewer =
            RemoteInspector(remote.model) { body ->
                require(remote == VisionEndpoint.configured(context)) { "视觉服务配置已改变，请重新确认本次分析。" }
                Services.post(
                    remote.address,
                    Services.secret(context, "vision-key"),
                    body,
                    readTimeoutMs = 240000,
                )
            }
        return inspectVideoWindows(file, base, custom, "视觉服务 · ${remote.model}", reviewer, update)
    }
    update(0, "正在准备本机视觉模型和动作要求")
    val directory = Models.ensure(context, "video-vlm")
    val english = AssistantEngine.visualQueries(context, custom.values.toList())
    val queries = custom.keys.zip(english).toMap()
    val packIds =
        if (custom.values.any { s -> s.any { it.code > 127 && it.isLetter() } })
            setOf("language-zh", "video-vlm")
        else setOf("video-vlm")
    val hashes =
        Models.list(context)
            .filter { it.id in packIds }
            .flatMap { pack -> pack.parts.map { "${pack.id}/${it.file}" to it.sha } }
            .toMap()
    return withContext(Dispatchers.Default) {
        HeavyInference.run {
            LocalVideoModel.open(directory).use { model ->
                val inspector = WindowInspector { frames, times, steps ->
                    val readable = steps.keys.mapNotNull { i -> queries[i]?.let { i to it } }
                    val distinctQueries = readable.map { it.second }.distinct()
                    val coroutine = currentCoroutineContext()
                    val observations =
                        if (distinctQueries.isEmpty()) emptyMap()
                        else
                            distinctQueries
                                .zip(
                                    model.inspect(frames, distinctQueries, times) {
                                        coroutine.ensureActive()
                                    }
                                )
                                .toMap()
                    steps.mapValues { (i, _) ->
                        val q = queries[i]
                        val o = observations[q]
                        val sight =
                            when (o?.verdict) {
                                LocalVerdict.YES -> Sight.YES
                                LocalVerdict.NO -> Sight.NO
                                else -> Sight.UNSURE
                            }
                        val detail =
                            if (o == null) "本机模型未能完整理解这条要求，请复核原片。" else "${o.detail}\n模型核对的要求 · $q"
                        SeenWindow(
                            times,
                            sight,
                            detail,
                            0.takeIf { sight == Sight.YES },
                            times.lastIndex.takeIf { sight == Sight.YES },
                        )
                    }
                }
                inspectVideoWindows(
                    file,
                    base.copy(models = base.models + hashes),
                    custom,
                    "本机视觉 · SmolVLM2",
                    inspector,
                    update,
                )
            }
        }
    }
}

internal suspend fun inspectVideoWindows(
    file: File,
    base: Analysis,
    custom: Map<Int, String>,
    engine: String,
    inspector: WindowInspector,
    progress: suspend (Int, String) -> Unit,
): Analysis =
    withContext(Dispatchers.IO) {
        val index = VideoFrames.from(file)
        val windows = visualWindows(base.duration, index::closestUs)
        val records = custom.keys.associateWith { mutableListOf<SeenWindow>() }
        var requested = 0
        var decoded = 0
        var interrupted: String? = null
        val reader = MediaMetadataRetriever()
        val thumbnails = mutableMapOf<Long, Thumbnail>()
        try {
            reader.setDataSource(file.absolutePath)
            for ((n, window) in windows.withIndex()) {
                currentCoroutineContext().ensureActive()
                progress(100 * n / windows.size, "$engine · 正在核对第 ${n+1} / ${windows.size} 段画面")
                val frames = mutableListOf<Bitmap>()
                val times = mutableListOf<Long>()
                try {
                    val candidates =
                        window.mapNotNull { pts ->
                            currentCoroutineContext().ensureActive()
                            var signature = thumbnails[pts]
                            if (signature == null) {
                                val small =
                                    reader.getScaledFrameAtTime(
                                        pts,
                                        MediaMetadataRetriever.OPTION_CLOSEST,
                                        48,
                                        48,
                                    )
                                if (small != null) {
                                    try {
                                        val normalized =
                                            Bitmap.createScaledBitmap(small, 32, 32, true)
                                        try {
                                            val pixels = IntArray(1024)
                                            normalized.getPixels(pixels, 0, 32, 0, 0, 32, 32)
                                            signature = Thumbnail(pixels)
                                            thumbnails[pts] = signature
                                        } finally {
                                            if (normalized !== small) normalized.recycle()
                                        }
                                    } finally {
                                        small.recycle()
                                    }
                                }
                            }
                            signature?.let { pts to it }
                        }
                    val chosen = selectFrames(candidates)
                    requested += chosen.size
                    for (pts in chosen) {
                        val bitmap =
                            reader.getScaledFrameAtTime(
                                pts,
                                MediaMetadataRetriever.OPTION_CLOSEST,
                                640,
                                640,
                            ) ?: continue
                        times += pts / 1000
                        frames += bitmap
                    }
                    decoded += frames.size
                    val ratings =
                        try {
                            if (times.size < 2) emptyMap()
                            else inspector.inspect(frames, times, custom)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            interrupted =
                                "这段及后续画面未完成核对。${e.localizedMessage.orEmpty().take(140)}。可重新分析这条录像。"
                            emptyMap()
                        }
                    custom.forEach { (i, label) ->
                        val limit = visualLimit(label)
                        val rating = ratings[i]
                        records.getValue(i) +=
                            when {
                                interrupted != null ->
                                    SeenWindow(emptyList(), Sight.UNSURE, interrupted.orEmpty())
                                limit != null -> SeenWindow(times, Sight.UNSURE, limit)
                                rating == null -> SeenWindow(times, Sight.UNSURE, "这段录像的可用画面不足。")
                                else -> rating
                            }
                    }
                } finally {
                    frames.forEach(Bitmap::recycle)
                }
                if (interrupted != null) break
            }
        } finally {
            reader.release()
        }
        require(decoded > 0) { "没有解码到可供模型检查的画面。" }
        val judgments = judgeVisual(base.rows.map { it.label }, records, base.duration, engine)
        val rows =
            reconcileRows(
                base,
                base.rows.mapIndexed { i, row -> judgments[i]?.let { row.copy(auto = it) } ?: row },
            )
        progress(100, "已核对 ${custom.size} 项自定义要求")
        base.copy(
            rows = rows,
            sampleCount = base.sampleCount + requested,
            decodedCount = base.decodedCount + decoded,
            frameTiming = "source-pts",
        )
    }

internal fun reconcileRows(base: Analysis, rows: List<Step>): List<Step> {
    val kinds = rows.map { kindOf(it.label) }
    val clearEvents =
        base.events
            .filter { !it.uncertain && it.hi <= base.duration && it.hi > it.lo }
            .sortedBy { it.lo }
            .groupBy { it.kind }
    val deskCandidates =
        rows
            .mapIndexedNotNull { i, row ->
                if (row.auto.status in listOf(Status.DONE, Status.ORDER, Status.REPEATED))
                    clearEvents[kinds[i]]?.let { i to it }
                else null
            }
            .toMap()
    val traces = rows.mapIndexedNotNull { i, r -> r.auto.trace?.let { i to it } }.toMap()
    val anchors =
        rows.mapIndexedNotNull { i, r -> if (r.auto.trace == null) i to r.auto else null }.toMap()
    // Keep the original judgment for missing or uncertain steps, including their coverage evidence.
    val positive = traces.filterValues { t -> t.windows.any { it.occurrence() != null } }
    val identities =
        rows
            .mapIndexedNotNull { i, r ->
                if (i in deskCandidates) i to "desk/${kinds[i]}"
                else poseStepKey(r.label)?.let { i to it }
            }
            .toMap()
    val aligned =
        judgeVisual(
            rows.map { it.label },
            positive.mapValues { it.value.windows },
            0,
            "",
            anchors,
            identities,
            deskCandidates,
        )
    val usedDesk =
        deskCandidates.keys
            .groupBy { kinds[it] }
            .mapValues { (_, ids) -> ids.mapNotNull { aligned[it]?.start }.toSet() }
    var lastStart = -1L
    return rows.mapIndexed { i, row ->
        val j = aligned[i]?.copy(trace = traces[i]) ?: row.auto
        val inverted = j.status == Status.DONE && j.end != null && j.end < lastStart
        val auto =
            if (inverted) j.copy(status = Status.ORDER, evidence = "动作出现在前一步之前。" + j.evidence)
            else if (j.status == Status.DONE && i in deskCandidates) {
                val extra =
                    deskCandidates.getValue(i).filterNot { it.lo in usedDesk[kinds[i]].orEmpty() }
                if (extra.isEmpty()) j
                else
                    j.copy(
                        status = Status.REPEATED,
                        evidence = j.evidence + "清单之外还有 ${extra.size} 次同类动作。",
                    )
            } else j
        if (j.status == Status.DONE || j.status == Status.ORDER)
            lastStart = maxOf(lastStart, j.start ?: -1L)
        row.copy(auto = auto)
    }
}
