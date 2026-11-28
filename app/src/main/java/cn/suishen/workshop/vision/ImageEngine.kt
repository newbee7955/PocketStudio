package cn.suishen.workshop.vision

import android.content.Context
import android.graphics.*
import cn.suishen.workshop.Models
import cn.suishen.workshop.TextTools
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.components.containers.NormalizedKeypoint
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.imageclassifier.ImageClassifier
import com.google.mediapipe.tasks.vision.imageembedder.ImageEmbedder
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import com.google.mediapipe.tasks.vision.interactivesegmenter.InteractiveSegmenter
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import java.io.File
import kotlin.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class Mark(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val name: String,
    val active: Boolean = true,
    val spec: String = "",
    val quantity: Int = 1,
)

data class Brush(
    val x: Float,
    val y: Float,
    val radius: Float,
    val keep: Boolean,
    val stroke: Int = 0,
)

data class VisualIndex(val text: String, val vector: FloatArray)

object ImageEngine {
    // MPImage.close() recycles the Bitmap it owns. The editor also needs the source pixels.
    private fun modelImage(source: Bitmap) =
        BitmapImageBuilder(source.copy(Bitmap.Config.ARGB_8888, false)).build()

    fun read(file: File, limit: Int = 1440): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val scale = min(1.0, limit.toDouble() / max(info.size.width, info.size.height))
                decoder.setTargetSize(
                    max(1, (info.size.width * scale).roundToInt()),
                    max(1, (info.size.height * scale).roundToInt()),
                )
            }
            .let {
                if (it.config == Bitmap.Config.ARGB_8888) it
                else it.copy(Bitmap.Config.ARGB_8888, false)
            }

    suspend fun options(ctx: Context, id: String) =
        BaseOptions.builder().setModelAssetPath(Models.ensure(ctx, id).absolutePath).build()

    suspend fun detect(ctx: Context, b: Bitmap): List<Mark> =
        withContext(Dispatchers.Default) {
            val opts =
                ObjectDetector.ObjectDetectorOptions.builder()
                    .setBaseOptions(options(ctx, "object"))
                    .setScoreThreshold(.30f)
                    .setMaxResults(60)
                    .build()
            ObjectDetector.createFromOptions(ctx, opts).use { detector ->
                modelImage(b).use { img ->
                    detector.detect(img).detections().map { d ->
                        val r = d.boundingBox()
                        Mark(
                            (r.centerX() / b.width).coerceIn(0f, 1f),
                            (r.centerY() / b.height).coerceIn(0f, 1f),
                            r.width() / b.width,
                            r.height() / b.height,
                            TextTools.objectLabel(
                                    d.categories().firstOrNull()?.categoryName() ?: "物件"
                                )
                                .substringBefore(' '),
                        )
                    }
                }
            }
        }

    suspend fun mask(ctx: Context, b: Bitmap, point: PointF?): Bitmap =
        withContext(Dispatchers.Default) {
            fun alpha(mask: com.google.mediapipe.framework.image.MPImage): Bitmap {
                val buf = ByteBufferExtractor.extract(mask).duplicate()
                buf.rewind()
                val pixels =
                    IntArray(mask.width * mask.height) {
                        if (buf.get().toInt() and 255 != 0) android.graphics.Color.WHITE
                        else android.graphics.Color.TRANSPARENT
                    }
                return Bitmap.createBitmap(pixels, mask.width, mask.height, Bitmap.Config.ARGB_8888)
            }
            modelImage(b).use { img ->
                if (point == null) {
                    val opts =
                        ImageSegmenter.ImageSegmenterOptions.builder()
                            .setBaseOptions(options(ctx, "selfie"))
                            .setOutputCategoryMask(true)
                            .setOutputConfidenceMasks(false)
                            .build()
                    ImageSegmenter.createFromOptions(ctx, opts).use { model ->
                        model.segment(img).categoryMask().get().use { alpha(it) }
                    }
                } else {
                    val opts =
                        InteractiveSegmenter.InteractiveSegmenterOptions.builder()
                            .setBaseOptions(options(ctx, "sticker"))
                            .setOutputCategoryMask(true)
                            .setOutputConfidenceMasks(false)
                            .build()
                    val roi =
                        InteractiveSegmenter.RegionOfInterest.create(
                            NormalizedKeypoint.create(point.x, point.y)
                        )
                    InteractiveSegmenter.createFromOptions(ctx, opts).use { model ->
                        model.segment(img, roi).categoryMask().get().use { alpha(it) }
                    }
                }
            }
        }

    suspend fun faceCenter(ctx: Context, b: Bitmap): PointF? =
        withContext(Dispatchers.Default) {
            val opts =
                FaceLandmarker.FaceLandmarkerOptions.builder()
                    .setBaseOptions(options(ctx, "face"))
                    .setNumFaces(1)
                    .build()
            FaceLandmarker.createFromOptions(ctx, opts).use { model ->
                modelImage(b).use { mp ->
                    model.detect(mp).faceLandmarks().firstOrNull()?.let { l ->
                        PointF(
                            (l.minOf { it.x() } + l.maxOf { it.x() }) / 2,
                            (l.minOf { it.y() } + l.maxOf { it.y() }) / 2,
                        )
                    }
                }
            }
        }

    fun cut(b: Bitmap, mask: Bitmap, brushes: List<Brush>): Bitmap {
        val blend = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        val mx = Canvas(blend)
        val area = Rect(0, 0, b.width, b.height)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        mx.drawBitmap(mask, null, area, paint)
        for (p in brushes) {
            paint.xfermode =
                PorterDuffXfermode(if (p.keep) PorterDuff.Mode.SRC else PorterDuff.Mode.CLEAR)
            paint.color = android.graphics.Color.WHITE
            mx.drawCircle(p.x * b.width, p.y * b.height, p.radius * min(b.width, b.height), paint)
        }
        val out = b.copy(Bitmap.Config.ARGB_8888, true)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        Canvas(out).drawBitmap(blend, null, area, paint)
        blend.recycle()
        return out
    }

    fun portrait(cut: Bitmap, face: PointF?, large: Boolean, bg: Int): Bitmap {
        val w = if (large) 413 else 295
        val h = if (large) 579 else 413
        val scale = min(cut.width.toFloat() / w, cut.height.toFloat() / h)
        val cw = w * scale
        val ch = h * scale
        val left = ((face?.x ?: .5f) * cut.width - cw / 2).coerceIn(0f, max(0f, cut.width - cw))
        val top =
            ((face?.y ?: .38f) * cut.height - ch * .38f).coerceIn(0f, max(0f, cut.height - ch))
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            val c = Canvas(it)
            c.drawColor(bg)
            c.drawBitmap(
                cut,
                Rect(left.toInt(), top.toInt(), (left + cw).toInt(), (top + ch).toInt()),
                Rect(0, 0, w, h),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
        }
    }

    suspend fun describe(ctx: Context, b: Bitmap): VisualIndex =
        withContext(Dispatchers.Default) {
            val objects = detect(ctx, b).joinToString(" ") { it.name }
            val classOptions =
                ImageClassifier.ImageClassifierOptions.builder()
                    .setBaseOptions(options(ctx, "classifier"))
                    .setMaxResults(3)
                    .setScoreThreshold(.10f)
                    .build()
            val auto =
                ImageClassifier.createFromOptions(ctx, classOptions).use { model ->
                    modelImage(b).use { mp ->
                        model
                            .classify(mp)
                            .classificationResult()
                            .classifications()
                            .flatMap { it.categories() }
                            .joinToString(" ") { TextTools.objectLabel(it.categoryName()) }
                    }
                }
            VisualIndex("$objects $auto", appearance(ctx, b))
        }

    suspend fun appearance(ctx: Context, b: Bitmap): FloatArray {
        val embedder =
            ImageEmbedder.ImageEmbedderOptions.builder()
                .setBaseOptions(options(ctx, "image-embedder"))
                .setL2Normalize(true)
                .build()
        return ImageEmbedder.createFromOptions(ctx, embedder).use { model ->
            modelImage(b).use { mp ->
                model.embed(mp).embeddingResult().embeddings().first().floatEmbedding().copyOf()
            }
        }
    }
}
