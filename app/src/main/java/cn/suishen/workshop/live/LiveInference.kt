package cn.suishen.workshop.live

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.gesturerecognizer.GestureRecognizer
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import java.io.Closeable
import java.io.File
import kotlin.math.acos
import kotlin.math.hypot
import org.json.JSONObject

internal data class Tip(val x: Float, val y: Float)

internal data class Expression(val weights: Map<String, Float>, val matrix: List<Float>)

internal data class Observation(
    val message: String,
    val gesture: String = "",
    val knee: Double? = null,
    val tip: Tip? = null,
    val pinchRatio: Double? = null,
    val face: Expression? = null,
    val linked: JSONObject? = null,
)

internal fun modelFor(tool: String) =
    when (tool) {
        "prompt" -> "gesture"
        "squat" -> "pose"
        "face" -> "face"
        "draw" -> "hand"
        else -> error("未知动作工具")
    }

/** Each source owns one VIDEO-mode tracker and a monotonically increasing source clock. */
internal class LiveInference(
    private val context: Context,
    file: File,
    tool: String,
    private val models: LinkedModelFiles? = null,
) : Closeable {
    private val base = baseModel(file)
    private var linkedTracker: LinkedCapture? = null
    private val gesture =
        if (tool == "prompt")
            GestureRecognizer.createFromOptions(
                context,
                GestureRecognizer.GestureRecognizerOptions.builder()
                    .setBaseOptions(base)
                    .setRunningMode(RunningMode.VIDEO)
                    .setNumHands(1)
                    .build(),
            )
        else null
    private val pose =
        if (tool == "squat")
            PoseLandmarker.createFromOptions(
                context,
                PoseLandmarker.PoseLandmarkerOptions.builder()
                    .setBaseOptions(base)
                    .setRunningMode(RunningMode.VIDEO)
                    .setNumPoses(2)
                    .build(),
            )
        else null
    private val hand =
        if (tool == "draw")
            HandLandmarker.createFromOptions(
                context,
                HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(base)
                    .setRunningMode(RunningMode.VIDEO)
                    .setNumHands(1)
                    .build(),
            )
        else null
    private val face =
        if (tool == "face")
            FaceLandmarker.createFromOptions(
                context,
                FaceLandmarker.FaceLandmarkerOptions.builder()
                    .setBaseOptions(base)
                    .setRunningMode(RunningMode.VIDEO)
                    .setNumFaces(if (models == null) 1 else 2)
                    .setOutputFaceBlendshapes(true)
                    .setOutputFacialTransformationMatrixes(true)
                    .build(),
            )
        else null

    fun observe(bitmap: Bitmap, ms: Long, mirror: Boolean = false): Observation =
        BitmapImageBuilder(bitmap.copy(Bitmap.Config.ARGB_8888, false)).build().use { image ->
            val aspect = bitmap.width.toDouble() / bitmap.height
            when {
                gesture != null -> {
                    val result = gesture.recognizeForVideo(image, ms)
                    val category =
                        result
                            .gestures()
                            .firstOrNull()
                            ?.maxByOrNull { it.score() }
                            ?.takeIf { it.score() >= .6f }
                            ?.categoryName()
                            .orEmpty()
                    val hint =
                        when (category) {
                            "Open_Palm" -> "张掌"
                            "Closed_Fist" -> "握拳"
                            else -> if (result.landmarks().isEmpty()) "未检测到手掌" else "请张掌或握拳"
                        }
                    Observation(hint, gesture = category)
                }
                pose != null -> {
                    val bodies = pose.detectForVideo(image, ms).landmarks()
                    val joints = bodies.singleOrNull().orEmpty()
                    val angles =
                        listOf(23, 24).mapNotNull { side ->
                            val points =
                                listOf(side, side + 2, side + 4).mapNotNull { i ->
                                    joints.getOrNull(i)?.takeIf {
                                        it.visibility().orElse(1f) >= .55f &&
                                            it.presence().orElse(1f) >= .5f &&
                                            it.x() in 0f..1f &&
                                            it.y() in 0f..1f
                                    }
                                }
                            if (points.size == 3) kneeAngle(points, aspect) else null
                        }
                    val angle = angles.takeIf { it.isNotEmpty() }?.average()
                    val hint =
                        when {
                            bodies.size > 1 -> "画面中有多人，请一人入镜"
                            angle == null -> "请让髋、膝、踝完整入镜"
                            else -> "膝角 ${angle.toInt()}°"
                        }
                    Observation(hint, knee = angle)
                }
                hand != null -> {
                    val points = hand.detectForVideo(image, ms).landmarks().singleOrNull()
                    if (points == null || points.size < 21) return@use Observation("未检测到手掌，已提笔")
                    fun distance(i: Int, j: Int) =
                        hypot(
                            (points[i].x() - points[j].x()) * aspect,
                            (points[i].y() - points[j].y()).toDouble(),
                        )
                    val span = distance(5, 17)
                    if (span < .015) return@use Observation("请靠近镜头，已提笔")
                    val p = points[8]
                    Observation(
                        "已检测到食指",
                        tip =
                            Tip(
                                (if (mirror) 1f - p.x() else p.x()).coerceIn(0f, 1f),
                                p.y().coerceIn(0f, 1f),
                            ),
                        pinchRatio = distance(4, 8) / span,
                    )
                }
                else -> {
                    val result = checkNotNull(face).detectForVideo(image, ms)
                    val weights = result.faceBlendshapes().orElse(emptyList()).singleOrNull()
                    val matrix =
                        result.facialTransformationMatrixes().orElse(emptyList()).singleOrNull()
                    val linked =
                        models?.let { files ->
                            val tracker =
                                linkedTracker
                                    ?: LinkedCapture(context, files).also { linkedTracker = it }
                            tracker.measure(image, ms, result.faceLandmarks().size > 1)
                        }
                    val ambiguous =
                        linked?.optBoolean("ambiguous") == true || result.faceLandmarks().size > 1
                    if (ambiguous) Observation("检测到多人，请单人入镜", linked = linked)
                    else if (weights.isNullOrEmpty() || matrix?.size != 16)
                        Observation("未检测到完整面部", linked = linked)
                    else
                        Observation(
                            "已检测到面部",
                            face =
                                Expression(
                                    weights.associate { it.categoryName() to it.score() },
                                    matrix.toList(),
                                ),
                            linked = linked,
                        )
                }
            }
        }

    override fun close() {
        gesture?.close()
        pose?.close()
        hand?.close()
        face?.close()
        linkedTracker?.close()
    }
}

private fun kneeAngle(points: List<NormalizedLandmark>, aspect: Double): Double? {
    val (hip, knee, ankle) = points
    val ax = (hip.x() - knee.x()) * aspect
    val ay = (hip.y() - knee.y()).toDouble()
    val bx = (ankle.x() - knee.x()) * aspect
    val by = (ankle.y() - knee.y()).toDouble()
    val len = hypot(ax, ay) * hypot(bx, by)
    return if (len < .0001) null
    else Math.toDegrees(acos(((ax * bx + ay * by) / len).coerceIn(-1.0, 1.0)))
}
