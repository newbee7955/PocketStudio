package cn.suishen.workshop.motion.posequery

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import cn.suishen.workshop.HeavyInference
import cn.suishen.workshop.Models
import cn.suishen.workshop.VideoFrames
import cn.suishen.workshop.motion.Judgment
import cn.suishen.workshop.motion.SeenWindow
import cn.suishen.workshop.motion.Sight
import cn.suishen.workshop.motion.judgeVisual
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import java.io.File
import java.nio.channels.FileChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun poseStepKey(label: String): String? = PoseQuery.parse(label)?.key()

/**
 * Unmatched instructions, or unavailable model files, remain eligible for the general visual
 * engine.
 */
internal suspend fun measurePoseSteps(
    ctx: Context,
    file: File,
    labels: Map<Int, String>,
    duration: Long,
    onSampled: (Int, Int) -> Unit = { _, _ -> },
): Map<Int, Judgment> {
    val queries =
        labels.toSortedMap().mapNotNull { (index, label) ->
            PoseQuery.parse(label)?.let { Triple(index, label, it) }
        }
    if (queries.isEmpty() || duration <= 0) return emptyMap()
    return try {
        val model = Models.ensure(ctx, "pose")
        HeavyInference.run {
            withContext(Dispatchers.Default) {
                val index = VideoFrames.from(file)
                val times = poseTimes(duration, index::closestUs)
                val frames = readPoseFrames(ctx, file, model, times, onSampled)
                val records =
                    queries
                        .mapIndexed { i, (_, _, query) ->
                            val result = query.evaluate(frames, duration)
                            val windows =
                                if (result.hits.isNotEmpty()) {
                                    result.hits.map { witness ->
                                        val inspected =
                                            frames
                                                .filter {
                                                    it.decoded &&
                                                        it.time in witness.first()..witness.last()
                                                }
                                                .map { it.time }
                                        SeenWindow(
                                            inspected,
                                            Sight.YES,
                                            query.describe(witness),
                                            0,
                                            inspected.lastIndex,
                                        )
                                    }
                                } else {
                                    val sight = if (result.absent) Sight.NO else Sight.UNSURE
                                    val detail =
                                        if (result.absent) {
                                            "连续可见的身体关键点未出现这一步必需的姿态。"
                                        } else {
                                            "这些采样画面未能连续看清这一步所需的全部关节和姿态变化。"
                                        }
                                    frames
                                        .filter { it.decoded }
                                        .map { it.time }
                                        .chunked(24)
                                        .map { SeenWindow(it, sight, detail) }
                                }
                            i to windows
                        }
                        .toMap()
                val judgments =
                    judgeVisual(
                        queries.map { it.second },
                        records,
                        duration,
                        "本机视觉 · MediaPipe Pose Landmarker",
                    )
                judgments.mapKeys { (i, _) -> queries[i].first }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        emptyMap()
    }
}

private fun poseTimes(durationMs: Long, closestUs: (Long) -> Long): List<Long> {
    val last = durationMs - 1
    val sections =
        if (last <= 47_000L) listOf(0L..last)
        else
            (0L..14L).map { i ->
                val start = (last - 2800) * i / 14
                start..(start + 2800)
            }
    return sections
        .flatMap { range -> (range.step(140).toList() + range.last).map { closestUs(it * 1000) } }
        .filter { it >= 0 && it / 1000 < durationMs }
        .distinctBy { it / 1000 }
        .sorted()
}

private suspend fun readPoseFrames(
    context: Context,
    video: File,
    model: File,
    times: List<Long>,
    onSampled: (Int, Int) -> Unit,
): List<PoseFrame> {
    val mapped =
        model.inputStream().use {
            it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.channel.size())
        }
    val options =
        PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetBuffer(mapped).build())
            .setRunningMode(RunningMode.VIDEO)
            .setNumPoses(2)
            .build()
    val reader = MediaMetadataRetriever()
    var requested = 0
    var decoded = 0
    try {
        reader.setDataSource(video.absolutePath)
        return PoseLandmarker.createFromOptions(context, options).use { pose ->
            times.map { pts ->
                currentCoroutineContext().ensureActive()
                val t = pts / 1000
                requested++
                val raw =
                    reader.getScaledFrameAtTime(
                        pts,
                        MediaMetadataRetriever.OPTION_CLOSEST,
                        640,
                        640,
                    ) ?: return@map PoseFrame(t, null, false)
                decoded++
                try {
                    val rgba =
                        if (raw.config == Bitmap.Config.ARGB_8888) raw
                        else raw.copy(Bitmap.Config.ARGB_8888, false)
                    try {
                        BitmapImageBuilder(rgba).build().use { image ->
                            val person = pose.detectForVideo(image, t).landmarks().singleOrNull()
                            val aspect = rgba.width.toDouble() / rgba.height
                            val points =
                                person
                                    ?.map { p ->
                                        if (
                                            p.visibility().orElse(0f) >= .45f &&
                                                p.presence().orElse(0f) >= .6f &&
                                                p.x() in 0f..1f &&
                                                p.y() in 0f..1f
                                        )
                                            doubleArrayOf(p.x() * aspect, p.y().toDouble())
                                        else null
                                    }
                                    ?.toTypedArray()
                            val background = if (points == null) null else backgroundPixels(rgba)
                            PoseFrame(t, points, true, background)
                        }
                    } finally {
                        if (rgba !== raw) rgba.recycle()
                    }
                } finally {
                    raw.recycle()
                }
            }
        }
    } finally {
        try {
            reader.release()
        } finally {
            onSampled(requested, decoded)
        }
    }
}

private fun backgroundPixels(bitmap: Bitmap): IntArray {
    val preview = Bitmap.createScaledBitmap(bitmap, 16, 10, true)
    try {
        return IntArray(160).also { preview.getPixels(it, 0, 16, 0, 0, 16, 10) }
    } finally {
        if (preview !== bitmap) preview.recycle()
    }
}
