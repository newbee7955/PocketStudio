package cn.suishen.workshop.live

import android.content.Context
import cn.suishen.workshop.Models
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import java.io.Closeable
import java.io.File
import java.nio.channels.FileChannel
import org.json.JSONArray
import org.json.JSONObject

internal const val LINKED_INTERVAL_MS = 250L
internal val upperIndices = listOf(0, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24)

internal data class LinkedModelFiles(val pose: File, val hands: File)

internal suspend fun linkedModelFiles(ctx: Context, enabled: Boolean) =
    if (!enabled) null else LinkedModelFiles(Models.ensure(ctx, "pose"), Models.ensure(ctx, "hand"))

internal fun baseModel(file: File): BaseOptions =
    file.inputStream().use {
        BaseOptions.builder()
            .setModelAssetBuffer(
                it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.channel.size())
            )
            .build()
    }

private fun coordinates(p: NormalizedLandmark?): Any {
    if (
        p == null ||
            !p.x().isFinite() ||
            !p.y().isFinite() ||
            !p.z().isFinite() ||
            p.x() !in 0f..1f ||
            p.y() !in 0f..1f ||
            p.visibility().orElse(1f) < .55f ||
            p.presence().orElse(1f) < .5f
    ) {
        return JSONObject.NULL
    }
    return JSONArray(listOf(p.x(), p.y(), p.z()))
}

private fun points(indices: List<Int>, landmarks: List<NormalizedLandmark>?) =
    JSONArray().apply { indices.forEach { put(coordinates(landmarks?.getOrNull(it))) } }

/**
 * All trackers run sequentially on the same upright camera/video frame. No cross-person stitching.
 */
internal class LinkedCapture(context: Context, models: LinkedModelFiles) : Closeable {
    private val pose =
        PoseLandmarker.createFromOptions(
            context,
            PoseLandmarker.PoseLandmarkerOptions.builder()
                .setBaseOptions(baseModel(models.pose))
                .setRunningMode(RunningMode.VIDEO)
                .setNumPoses(2)
                .build(),
        )
    private val hands =
        try {
            HandLandmarker.createFromOptions(
                context,
                HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(baseModel(models.hands))
                    .setRunningMode(RunningMode.VIDEO)
                    .setNumHands(2)
                    .build(),
            )
        } catch (e: Throwable) {
            pose.close()
            throw e
        }
    private var last = -LINKED_INTERVAL_MS

    fun measure(image: MPImage, ms: Long, multipleFaces: Boolean): JSONObject {
        if (ms - last < LINKED_INTERVAL_MS) return JSONObject().put("sampled", false)
        last = ms
        val poses = pose.detectForVideo(image, ms).landmarks()
        val result = hands.detectForVideo(image, ms)
        val ambiguous = multipleFaces || poses.size > 1
        val upper = points(upperIndices, poses.singleOrNull().takeUnless { ambiguous })
        val names =
            result.handedness().map { categories ->
                categories.maxByOrNull { it.score() }?.takeIf { it.score() >= .6f }?.categoryName()
            }
        val handIndices = (0..20).toList()
        fun hand(label: String): JSONArray {
            val slot = names.indices.singleOrNull { names[it] == label }
            return points(
                handIndices,
                if (slot == null || ambiguous) null else result.landmarks().getOrNull(slot),
            )
        }
        val left = hand("Left")
        val right = hand("Right")
        fun present(list: JSONArray) = (0 until list.length()).any { !list.isNull(it) }
        return JSONObject()
            .put("sampled", true)
            .put("ambiguous", ambiguous)
            .put("upperPresent", present(upper))
            .put("upper", upper)
            .put("leftPresent", present(left))
            .put("leftHand", left)
            .put("rightPresent", present(right))
            .put("rightHand", right)
    }

    override fun close() {
        try {
            hands.close()
        } finally {
            pose.close()
        }
    }
}
