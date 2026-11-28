package cn.suishen.workshop.library

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Base64
import androidx.work.*
import cn.suishen.workshop.*
import cn.suishen.workshop.vision.ImageEngine
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

data class Hit(
    val asset: StudioAsset,
    val row: Int,
    val excerpt: String,
    val unit: String,
    val time: Long,
    val score: Float = 0f,
)

object AssetIndex {
    private fun rawVector(values: FloatArray): String {
        val bytes = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asFloatBuffer().put(values)
        return Base64.encodeToString(bytes.array(), Base64.NO_WRAP)
    }

    private fun vector(s: String): FloatArray {
        val buf =
            ByteBuffer.wrap(Base64.decode(s, Base64.NO_WRAP))
                .order(ByteOrder.LITTLE_ENDIAN)
                .asFloatBuffer()
        return FloatArray(buf.remaining()).also(buf::get)
    }

    private fun index(asset: StudioAsset): JSONArray {
        val f = File(asset.indexed)
        if (!f.isFile) return JSONArray()
        val doc = JSONObject(f.readText())
        if (
            doc.optString("version") != ClipEncoder.revision &&
                doc.optString("version") != "text-bm25-1"
        )
            return JSONArray()
        return doc.getJSONArray("rows")
    }

    fun enqueue(store: StudioStore, id: String) {
        val work =
            OneTimeWorkRequestBuilder<IndexWorker>().setInputData(workDataOf("id" to id)).build()
        WorkManager.getInstance(store.context)
            .enqueueUniqueWork("index-" + id, ExistingWorkPolicy.KEEP, work)
    }

    suspend fun import(store: StudioStore, uri: Uri): StudioAsset =
        withContext(Dispatchers.IO) {
            val ctx = store.context
            val title = displayName(ctx, uri)
            val ext = title.substringAfterLast('.', "bin").lowercase()
            val mime =
                ctx.contentResolver.getType(uri)
                    ?: when (ext) {
                        "pdf" -> "application/pdf"
                        "txt",
                        "md" -> "text/plain"
                        "jpg",
                        "jpeg",
                        "png",
                        "webp" -> "image/" + ext
                        "mp4",
                        "webm" -> "video/" + ext
                        else -> "application/octet-stream"
                    }
            val f = store.importFile(uri, ext)
            val asset = StudioAsset(title = title, mime = mime, path = f.path)
            try {
                store.dao.put(asset)
            } catch (t: Throwable) {
                f.delete()
                throw t
            }
            enqueue(store, asset.id)
            asset
        }

    suspend fun addFile(store: StudioStore, a: StudioAsset): StudioAsset =
        withContext(Dispatchers.IO) {
            store.dao.put(a)
            try {
                build(store, a)
            } catch (e: Throwable) {
                withContext(NonCancellable) { store.removeAsset(a) }
                throw e
            }
        }

    internal suspend fun build(store: StudioStore, a: StudioAsset): StudioAsset =
        withContext(Dispatchers.IO) {
            val rows = JSONArray()
            val file = File(a.path)
            fun paragraph(text: String, page: Int) {
                for (part in
                    text.split(Regex("\\n\\s*\\n|\\n")).flatMap { it.trim().chunked(650) }) {
                    if (part.isNotBlank())
                        rows.put(
                            JSONObject()
                                .put("text", part)
                                .put("page", page)
                                .put("number", rows.length() + 1)
                        )
                }
            }
            when {
                a.mime == "application/pdf" || file.extension.equals("pdf", true) -> {
                    PDFBoxResourceLoader.init(store.context)
                    PDDocument.load(file).use { pdf ->
                        require(!pdf.isEncrypted) { "PDF 已加密，请导入可读取的副本" }
                        val stripper = PDFTextStripper()
                        for (page in 1..pdf.numberOfPages) {
                            currentCoroutineContext().ensureActive()
                            stripper.startPage = page
                            stripper.endPage = page
                            paragraph(stripper.getText(pdf), page)
                        }
                    }
                    require(rows.length() > 0) { "PDF 没有可提取的文字，可导入文本版" }
                }
                a.mime.startsWith("text/") || file.extension.lowercase() in listOf("txt", "md") -> {
                    file.bufferedReader().useLines { lines -> lines.forEach { paragraph(it, 0) } }
                    require(rows.length() > 0) { "文档为空" }
                }
                a.mime.startsWith("image/") -> {
                    val b = ImageEngine.read(file, 900)
                    try {
                        val row =
                            JSONObject()
                                .put("time", 0)
                                .put(
                                    "vec",
                                    rawVector(ClipEncoder.images(store.context) { it.encode(b) }),
                                )
                        if (
                            Models.list(store.context)
                                .filter { it.id in setOf("classifier", "image-embedder", "object") }
                                .all { it.bundled || Models.installed(store.context, it) }
                        ) {
                            val extra = ImageEngine.describe(store.context, b)
                            row.put("tags", extra.text).put("appearance", rawVector(extra.vector))
                        }
                        rows.put(row)
                    } finally {
                        b.recycle()
                    }
                }
                a.mime.startsWith("video/") -> {
                    val retr = MediaMetadataRetriever()
                    try {
                        retr.setDataSource(file.path)
                        val duration =
                            retr
                                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                                ?.toLongOrNull() ?: 0
                        require(duration > 0) { "缺少视频时长" }
                        val stride = max(1800L, (duration + 35) / 36)
                        val w =
                            retr
                                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                                ?.toIntOrNull() ?: 384
                        val h =
                            retr
                                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                                ?.toIntOrNull() ?: 384
                        val rotation =
                            retr
                                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                                ?.toIntOrNull() ?: 0
                        val scale = 384f / max(w, h).coerceAtLeast(1)
                        val swap = rotation % 180 != 0
                        val width = ((if (swap) h else w) * scale).roundToInt().coerceAtLeast(1)
                        val height = ((if (swap) w else h) * scale).roundToInt().coerceAtLeast(1)
                        val timeline = VideoFrames.from(file)
                        ClipEncoder.images(store.context) { encoder ->
                            var previous = -1L
                            var ms = 0L
                            while (ms < duration) {
                                currentCoroutineContext().ensureActive()
                                val actual = timeline.closestUs(ms * 1000)
                                ms += stride
                                if (actual == previous) continue
                                previous = actual
                                val b =
                                    retr.getScaledFrameAtTime(
                                        actual,
                                        MediaMetadataRetriever.OPTION_CLOSEST,
                                        width,
                                        height,
                                    )
                                if (b != null) {
                                    try {
                                        rows.put(
                                            JSONObject()
                                                .put("time", actual / 1000)
                                                .put("vec", rawVector(encoder.encode(b)))
                                        )
                                    } finally {
                                        b.recycle()
                                    }
                                }
                            }
                        }
                    } finally {
                        retr.release()
                    }
                    require(rows.length() > 0) { "没有可索引的视频帧" }
                }
                else -> throw IllegalArgumentException("支持照片、视频、TXT、Markdown 和可提取文字的 PDF")
            }
            if (rows.getJSONObject(0).has("text")) {
                ClipEncoder.texts(store.context) { encoder ->
                    for (i in 0 until rows.length()) {
                        currentCoroutineContext().ensureActive()
                        val row = rows.getJSONObject(i)
                        val sum = FloatArray(512)
                        for (part in row.getString("text").chunked(68)) {
                            val embedding = encoder.encode(part)
                            for (k in sum.indices) sum[k] += embedding[k]
                        }
                        val norm = sqrt(ClipEncoder.dot(sum, sum)).coerceAtLeast(1e-12f)
                        for (k in sum.indices) sum[k] /= norm
                        row.put("semantic", rawVector(sum))
                    }
                }
            }
            val indexFile = store.newFile("index")
            try {
                indexFile.writeText(
                    JSONObject().put("version", ClipEncoder.revision).put("rows", rows).toString()
                )
                store.attachIndex(a, indexFile)
            } catch (t: Throwable) {
                indexFile.delete()
                throw t
            }
        }

    suspend fun documents(ctx: Context, assets: List<StudioAsset>, query: String): List<Hit> =
        withContext(Dispatchers.Default) {
            val all = mutableListOf<Hit>()
            val embeddings = mutableListOf<String>()
            for (a in
                assets.filter { it.mime.startsWith("text/") || it.mime == "application/pdf" }) {
                val rows = index(a)
                for (i in 0 until rows.length()) {
                    val r = rows.getJSONObject(i)
                    val pg = r.optInt("page")
                    all +=
                        Hit(
                            a,
                            i,
                            r.getString("text"),
                            if (pg > 0) "第 " + pg + " 页" else "第 " + (i + 1) + " 段",
                            0,
                        )
                    embeddings += r.optString("semantic")
                }
            }
            val lexical =
                TextTools.rank(query, all.map { it.excerpt }).withIndex().associate {
                    it.value to it.index
                }
            val q = if (embeddings.any { it.isNotEmpty() }) ClipEncoder.text(ctx, query) else null
            all.mapIndexedNotNull { i, hit ->
                    val rank = lexical[i]
                    val sim =
                        if (q != null && embeddings[i].isNotEmpty())
                            ClipEncoder.dot(q, vector(embeddings[i]))
                        else 0f
                    if (rank == null && sim < .30f) null
                    else
                        hit.copy(score = sim + (if (rank == null) 0f else .55f / (1 + rank * .18f)))
                }
                .sortedByDescending { it.score }
                .take(30)
        }

    suspend fun visual(
        ctx: android.content.Context,
        assets: List<StudioAsset>,
        query: String,
        ref: File?,
    ): List<Hit> =
        withContext(Dispatchers.Default) {
            val targets =
                assets.filter { it.mime.startsWith("image/") || it.mime.startsWith("video/") }
            if (targets.isEmpty()) return@withContext emptyList()
            var appearance: FloatArray? = null
            val q =
                if (ref != null) {
                    val b = ImageEngine.read(ref, 720)
                    try {
                        val pack = Models.list(ctx).first { it.id == "image-embedder" }
                        if (pack.bundled || Models.installed(ctx, pack))
                            appearance = ImageEngine.appearance(ctx, b)
                        ClipEncoder.images(ctx) { it.encode(b) }
                    } finally {
                        b.recycle()
                    }
                } else ClipEncoder.text(ctx, query)
            val result = mutableListOf<Hit>()
            for (a in targets) {
                val rows = index(a)
                var best: Hit? = null
                for (i in 0 until rows.length()) {
                    val r = rows.getJSONObject(i)
                    val semantic = ClipEncoder.dot(q, vector(r.getString("vec")))
                    val queryAppearance = appearance
                    val score =
                        if (queryAppearance != null && r.has("appearance"))
                            .85f * semantic +
                                .15f *
                                    ClipEncoder.dot(
                                        queryAppearance,
                                        vector(r.getString("appearance")),
                                    )
                        else semantic
                    val time = r.optLong("time")
                    if (best == null || score > best.score)
                        best =
                            Hit(
                                a,
                                i,
                                r.optString("tags").ifBlank { a.title },
                                if (a.mime.startsWith("video/")) clockText(time) else "原图",
                                time,
                                score,
                            )
                }
                if (best != null && best.score > (if (ref != null) .25f else .12f)) result += best
            }
            result.sortedByDescending { it.score }.take(20)
        }
}

class IndexWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val store = StudioStore.get(applicationContext)
        val asset =
            inputData.getString("id")?.let { store.dao.asset(it) } ?: return Result.success()
        return try {
            AssetIndex.build(store, asset)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(workDataOf("error" to (e.localizedMessage ?: "索引失败").take(200)))
        }
    }
}
