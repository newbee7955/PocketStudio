package cn.suishen.workshop.library

import ai.onnxruntime.*
import android.content.Context
import android.graphics.*
import cn.suishen.workshop.HeavyInference
import cn.suishen.workshop.Models
import java.io.File
import java.nio.*
import kotlin.math.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class WordPiece(private val vocab: Map<String, Int>) {
    fun encode(query: String): LongArray {
        val words = mutableListOf<String>()
        val current = StringBuilder()
        fun flush() {
            if (current.isNotEmpty()) {
                words += current.toString()
                current.setLength(0)
            }
        }
        query.codePoints().forEach { cp ->
            val t = Character.getType(cp)
            val punct =
                t in listOf(20, 21, 22, 23, 24, 29, 30) ||
                    cp in 33..47 ||
                    cp in 58..64 ||
                    cp in 91..96 ||
                    cp in 123..126
            when {
                Character.isWhitespace(cp) -> flush()
                Character.isISOControl(cp) || cp == 0xfffd || t == Character.FORMAT.toInt() -> Unit
                Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN || punct -> {
                    flush()
                    words += String(Character.toChars(cp))
                }
                else -> current.appendCodePoint(cp)
            }
        }
        flush()
        val ids = mutableListOf(101L)
        for (w in words) {
            val cp = w.codePoints().toArray()
            val pieces = mutableListOf<Long>()
            var start = 0
            if (cp.size <= 100)
                while (start < cp.size) {
                    var end = cp.size
                    var found: Int? = null
                    while (end > start && found == null) {
                        found =
                            vocab[(if (start == 0) "" else "##") + String(cp, start, end - start)]
                        if (found == null) end--
                    }
                    if (found == null) {
                        pieces.clear()
                        break
                    }
                    pieces += found.toLong()
                    start = end
                }
            if (pieces.isEmpty()) pieces += 100L
            ids += pieces.take(76 - ids.size)
            if (ids.size >= 76) break
        }
        ids += 102L
        return ids.toLongArray()
    }
}

object ClipEncoder {
    const val revision = "clip-vit-b32+multilingual-distilbert/q8-v1"
    private val env
        get() = OrtEnvironment.getEnvironment()

    private fun session(file: File) =
        OrtSession.SessionOptions().use { o ->
            o.setIntraOpNumThreads(2)
            o.setInterOpNumThreads(1)
            env.createSession(file.absolutePath, o)
        }

    private fun normalized(a: FloatArray): FloatArray {
        val norm = sqrt(a.fold(0.0) { s, x -> s + x * x }).toFloat().coerceAtLeast(1e-12f)
        for (i in a.indices) a[i] /= norm
        return a
    }

    fun dot(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return -1f
        var sum = 0f
        for (i in a.indices) sum += a[i] * b[i]
        return sum
    }

    class Texts internal constructor(private val s: OrtSession, dir: File) : AutoCloseable {
        private val tokenizer =
            WordPiece(File(dir, "vocab.txt").readLines().mapIndexed { n, w -> w to n }.toMap())
        private val projection =
            ByteBuffer.wrap(File(dir, "text_projection_512x768_f32le.bin").readBytes())
                .order(ByteOrder.LITTLE_ENDIAN)
                .asFloatBuffer()

        fun encode(text: String): FloatArray {
            val ids = tokenizer.encode(text)
            val shape = longArrayOf(1, ids.size.toLong())
            return OnnxTensor.createTensor(env, LongBuffer.wrap(ids), shape).use { input ->
                OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(ids.size) { 1 }), shape)
                    .use { attention ->
                        s.run(mapOf("input_ids" to input, "attention_mask" to attention)).use { out
                            ->
                            val buffer = (out[0] as OnnxTensor).floatBuffer
                            val mean = FloatArray(768)
                            repeat(ids.size) {
                                for (i in mean.indices) mean[i] += buffer.get() / ids.size
                            }
                            val weights = projection.duplicate()
                            normalized(
                                FloatArray(512) {
                                    var sum = 0f
                                    for (v in mean) sum += weights.get() * v
                                    sum
                                }
                            )
                        }
                    }
            }
        }

        override fun close() = s.close()
    }

    suspend fun <T> texts(ctx: Context, block: suspend (Texts) -> T): T =
        withContext(Dispatchers.Default) {
            HeavyInference.run {
                val dir = Models.ensure(ctx, "clip")
                Texts(session(File(dir, "clip_multilingual_text_q8.onnx")), dir).use { block(it) }
            }
        }

    suspend fun text(ctx: Context, text: String): FloatArray = texts(ctx) { it.encode(text) }

    class Images internal constructor(private val session: OrtSession) : AutoCloseable {
        fun encode(b: Bitmap): FloatArray {
            val length = min(b.width, b.height)
            val x = (b.width - length) / 2
            val y = (b.height - length) / 2
            val rgb = Bitmap.createBitmap(224, 224, Bitmap.Config.ARGB_8888)
            Canvas(rgb)
                .drawBitmap(
                    b,
                    Rect(x, y, x + length, y + length),
                    Rect(0, 0, 224, 224),
                    Paint(Paint.FILTER_BITMAP_FLAG),
                )
            val pixels = IntArray(224 * 224)
            rgb.getPixels(pixels, 0, 224, 0, 0, 224, 224)
            rgb.recycle()
            val mean = floatArrayOf(.48145466f, .4578275f, .40821073f)
            val sd = floatArrayOf(.26862954f, .26130258f, .27577711f)
            val values = FloatArray(3 * pixels.size)
            for (i in pixels.indices) for (c in 0..2) {
                values[c * pixels.size + i] =
                    (((pixels[i] shr ((2 - c) * 8)) and 255) / 255f - mean[c]) / sd[c]
            }
            return OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(values),
                    longArrayOf(1, 3, 224, 224),
                )
                .use { input ->
                    session.run(mapOf("pixel_values" to input)).use { out ->
                        normalized(
                            FloatArray(512).also { (out[0] as OnnxTensor).floatBuffer.get(it) }
                        )
                    }
                }
        }

        override fun close() = session.close()
    }

    suspend fun <T> images(ctx: Context, block: suspend (Images) -> T): T =
        withContext(Dispatchers.Default) {
            HeavyInference.run {
                val path = File(Models.ensure(ctx, "clip"), "clip_vision_q8.onnx")
                Images(session(path)).use { block(it) }
            }
        }
}
