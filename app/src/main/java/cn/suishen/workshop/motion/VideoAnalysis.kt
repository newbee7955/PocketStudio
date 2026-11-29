package cn.suishen.workshop.motion

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import cn.suishen.workshop.HeavyInference
import cn.suishen.workshop.Models
import cn.suishen.workshop.VideoFrames
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import java.io.File
import java.nio.channels.FileChannel
import java.security.MessageDigest
import kotlin.math.acos
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal suspend fun videoDuration(file: File): Long =
    withContext(Dispatchers.IO) {
        require(file.isFile && file.length() > 0) { "录像为空或文件已移除。" }
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(file.absolutePath)
            require(
                reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            ) {
                "所选文件没有可读取的视频轨道。"
            }
            positiveDuration(reader)
        } finally {
            reader.release()
        }
    }

internal suspend fun validateRecording(file: File) =
    withContext(Dispatchers.IO) {
        videoDuration(file)
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(file.absolutePath)
            val frame =
                reader.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST, 128, 128)
                    ?: error("新录像没有可读取的画面，原录像已保留。")
            frame.recycle()
        } finally {
            reader.release()
        }
    }

private fun positiveDuration(reader: MediaMetadataRetriever): Long =
    reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf {
        it > 0
    } ?: throw IllegalArgumentException("无法读取视频时长。")

internal suspend fun analyzeDeskVideo(
    context: Context,
    file: File,
    source: String,
    labels: List<String>,
    progress: suspend (Int, String) -> Unit,
): Analysis =
    HeavyInference.run {
        withContext(Dispatchers.IO) {
            require(source in listOf("camera", "import", "sample")) { "录像来源无效。" }
            val duration = videoDuration(file)
            progress(0, "正在打开本机模型")
            val files =
                listOf("pose", "hand", "object").associateWith { Models.ensure(context, it) }
            val versions = files.map { (id, f) -> "$id/${f.name}" to checksum(f) }.toMap()
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(file.absolutePath)
                val poseOptions =
                    PoseLandmarker.PoseLandmarkerOptions.builder()
                        .setBaseOptions(base(files.getValue("pose")))
                        .setRunningMode(RunningMode.VIDEO)
                        .setNumPoses(2)
                        .build()
                val handOptions =
                    HandLandmarker.HandLandmarkerOptions.builder()
                        .setBaseOptions(base(files.getValue("hand")))
                        .setRunningMode(RunningMode.VIDEO)
                        .setNumHands(2)
                        .build()
                val objectOptions =
                    ObjectDetector.ObjectDetectorOptions.builder()
                        .setBaseOptions(base(files.getValue("object")))
                        .setRunningMode(RunningMode.VIDEO)
                        .setCategoryAllowlist(listOf("cup"))
                        .setScoreThreshold(.32f)
                        .build()
                val frameTimes = VideoFrames.from(file)
                val observations = mutableListOf<Signal>()
                var decoded = 0
                PoseLandmarker.createFromOptions(context, poseOptions).use { pose ->
                    HandLandmarker.createFromOptions(context, handOptions).use { hand ->
                        ObjectDetector.createFromOptions(context, objectOptions).use { objects ->
                            for (pts in samplePresentationUs(duration, frameTimes::closestUs)) {
                                val t = pts / 1000
                                currentCoroutineContext().ensureActive()
                                val raw =
                                    reader.getScaledFrameAtTime(
                                        pts,
                                        MediaMetadataRetriever.OPTION_CLOSEST,
                                        640,
                                        640,
                                    )
                                if (raw == null) {
                                    observations += Signal(t, null, null, null, emptyList())
                                } else
                                    try {
                                        val rgba =
                                            if (raw.config == Bitmap.Config.ARGB_8888) raw
                                            else raw.copy(Bitmap.Config.ARGB_8888, false)
                                        try {
                                            BitmapImageBuilder(rgba).build().use { image ->
                                                observations +=
                                                    observe(image, t, pose, hand, objects)
                                                decoded++
                                            }
                                        } finally {
                                            if (rgba !== raw) rgba.recycle()
                                        }
                                    } finally {
                                        raw.recycle()
                                    }
                                val percent = (100 * t / duration).toInt()
                                if (observations.size % 3 == 1)
                                    progress(percent, "正在分析 ${t/1000} / ${duration/1000} 秒")
                            }
                        }
                    }
                }
                require(decoded > 0) { "无法解码任何画面。请更换视频，或使用系统播放器转存后再试。" }
                val coverage = visualCoverage(observations, duration)
                val events = infer(observations)
                Analysis(
                    source,
                    duration,
                    events,
                    coverage,
                    align(labels, events, duration, coverage),
                    versions,
                    observations.size,
                    decoded,
                    frameTiming = "source-pts",
                )
            } finally {
                reader.release()
            }
        }
    }

private fun base(file: File): BaseOptions =
    file.inputStream().use {
        BaseOptions.builder()
            .setModelAssetBuffer(
                it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.channel.size())
            )
            .build()
    }

private fun checksum(file: File): String {
    val hash = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val bytes = ByteArray(32768)
        while (true) {
            val n = input.read(bytes)
            if (n < 0) break
            hash.update(bytes, 0, n)
        }
    }
    return hash.digest().joinToString("") { "%02x".format(it) }
}

private fun observe(
    image: MPImage,
    t: Long,
    pose: PoseLandmarker,
    hand: HandLandmarker,
    objects: ObjectDetector,
): Signal {
    val bodies = pose.detectForVideo(image, t).landmarks()
    val detectedHands = hand.detectForVideo(image, t).landmarks()
    val cups = objects.detectForVideo(image, t).detections()
    if (bodies.size > 1) return Signal(t, null, null, null, emptyList())
    val body = bodies.singleOrNull().orEmpty()
    val knees =
        listOf(listOf(23, 25, 27), listOf(24, 26, 28)).mapNotNull { ids ->
            val joints = ids.mapNotNull { body.getOrNull(it)?.visiblePoint() }
            if (joints.size != 3) null
            else kneeAngle(joints, image.width.toDouble() / image.height)?.let { it to joints[0].y }
        }
    val hands =
        detectedHands
            .mapNotNull { points -> points.getOrNull(9)?.point() }
            .ifEmpty {
                listOfNotNull(
                    body.getOrNull(15)?.visiblePoint(),
                    body.getOrNull(16)?.visiblePoint(),
                )
            }
    val cup =
        cups.singleOrNull()?.boundingBox()?.let {
            Pt(it.centerX() / image.width.toDouble(), it.centerY() / image.height.toDouble())
        }
    return Signal(
        t,
        knees.takeIf { it.isNotEmpty() }?.map { it.first }?.average(),
        knees.takeIf { it.isNotEmpty() }?.map { it.second }?.average(),
        cup,
        hands,
    )
}

private fun NormalizedLandmark.point() = Pt(x().toDouble(), y().toDouble())

private fun NormalizedLandmark.visiblePoint() =
    point().takeIf {
        visibility().orElse(1f) >= .55f &&
            presence().orElse(1f) >= .5f &&
            it.x in 0.0..1.0 &&
            it.y in 0.0..1.0
    }

private fun kneeAngle(points: List<Pt>, aspect: Double): Double? {
    val (hip, knee, ankle) = points
    val ax = (hip.x - knee.x) * aspect
    val ay = hip.y - knee.y
    val bx = (ankle.x - knee.x) * aspect
    val by = ankle.y - knee.y
    val length = hypot(ax, ay) * hypot(bx, by)
    if (length < .0001) return null
    return Math.toDegrees(acos(((ax * bx + ay * by) / length).coerceIn(-1.0, 1.0)))
}
