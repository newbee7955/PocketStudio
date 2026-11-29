package cn.suishen.workshop

import android.content.Context
import androidx.work.*
import java.io.File
import java.io.IOException
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

data class ModelPart(val file: String, val bytes: Long, val sha: String, val url: String, val mirror: String = "")

data class ModelPack(
    val id: String,
    val title: String,
    val use: String,
    val parts: List<ModelPart>,
    val bundled: Boolean,
) {
    val size
        get() = parts.sumOf { it.bytes }
}

object Models {
    private val locks = ConcurrentHashMap<String, Mutex>()
    @Volatile private var registry: List<ModelPack>? = null

    fun list(ctx: Context): List<ModelPack> =
        registry
            ?: synchronized(this) {
                registry
                    ?: run {
                        val arr =
                            JSONObject(
                                    ctx.assets.open("model-lock.json").bufferedReader().use {
                                        it.readText()
                                    }
                                )
                                .getJSONArray("packs")
                        List(arr.length()) { i ->
                                val p = arr.getJSONObject(i)
                                val files = p.getJSONArray("files")
                                val id = p.getString("id")
                                val included = ctx.assets.list("models/" + id).orEmpty().toSet()
                                ModelPack(
                                    id,
                                    p.getString("title"),
                                    p.getString("use"),
                                    List(files.length()) { j ->
                                        val f = files.getJSONObject(j)
                                        ModelPart(
                                            f.getString("file"),
                                            f.getLong("bytes"),
                                            f.getString("sha256"),
                                            f.optString("url"),
                                            f.optString("mirror"),
                                        )
                                    },
                                    (0 until files.length()).all {
                                        files.getJSONObject(it).getString("file") in included
                                    },
                                )
                            }
                            .also { registry = it }
                    }
            }

    private fun folder(ctx: Context, p: ModelPack): File {
        val revision =
            if (p.parts.size == 1) p.parts.first().sha
            else
                MessageDigest.getInstance("SHA-256")
                    .digest(p.parts.joinToString("|") { it.sha }.toByteArray())
                    .joinToString("") { "%02x".format(it) }
        return File(ctx.noBackupFilesDir, "models/" + p.id + "/" + revision.take(12))
    }

    fun installed(ctx: Context, p: ModelPack): Boolean {
        val d = folder(ctx, p)
        val marker = File(d, ".verified")
        return marker.isFile &&
            marker.readText() == p.parts.joinToString("\n") { it.sha } &&
            p.parts.all { File(d, it.file).length() == it.bytes }
    }

    suspend fun remove(ctx: Context, p: ModelPack) =
        withContext(Dispatchers.IO) {
            locks.getOrPut(p.id) { Mutex() }.withLock { folder(ctx, p).deleteRecursively() }
        }

    suspend fun installPinnedFile(ctx: Context, id: String, temp: File): Boolean =
        withContext(Dispatchers.IO) {
            val pack = list(ctx).first { it.id == id }
            val part = pack.parts.single()
            if (temp.length() != part.bytes || hash(temp) != part.sha) return@withContext false
            locks
                .getOrPut(id) { Mutex() }
                .withLock {
                    val dest = folder(ctx, pack).apply { mkdirs() }
                    java.nio.file.Files.move(
                        temp.toPath(),
                        File(dest, part.file).toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    )
                    File(dest, ".verified").writeText(part.sha)
                }
            true
        }

    suspend fun ensure(ctx: Context, id: String): File =
        withContext(Dispatchers.IO) {
            val p = list(ctx).firstOrNull { it.id == id } ?: error("未知模型包 " + id)
            locks
                .getOrPut(id) { Mutex() }
                .withLock {
                    val dir = folder(ctx, p)
                    if (!installed(ctx, p)) {
                        dir.mkdirs()
                        val required =
                            p.parts.sumOf {
                                (it.bytes -
                                        maxOf(
                                            File(dir, it.file).length(),
                                            File(dir, it.file + ".part").length(),
                                        ))
                                    .coerceAtLeast(0)
                            }
                        require(dir.usableSpace > required + 4 * 1024 * 1024) {
                            "内部存储空间不足，还需要约 " + (required / 1000000 + 4) + " MB"
                        }
                        val included = ctx.assets.list("models/" + id).orEmpty().toSet()
                        var preferMirror = false
                        for (part in p.parts) {
                            val out = File(dir, part.file)
                            out.parentFile?.mkdirs()
                            val tmp = File(dir, part.file + ".part")
                            if (out.isFile && out.length() == part.bytes && hash(out) == part.sha)
                                continue
                            if (part.file in included) {
                                ctx.assets.open("models/" + p.id + "/" + part.file).use { input ->
                                    tmp.outputStream().use { input.copyTo(it) }
                                }
                                verifyPart(tmp, part)
                            } else {
                                preferMirror = downloadPart(part, tmp, preferMirror)
                            }
                            java.nio.file.Files.move(
                                tmp.toPath(),
                                out.toPath(),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            )
                        }
                        File(dir, ".verified").writeText(p.parts.joinToString("\n") { it.sha })
                    }
                    if (p.parts.size == 1) File(dir, p.parts.first().file) else dir
                }
        }

    private fun verifyPart(tmp: File, part: ModelPart) {
        if (tmp.length() != part.bytes || hash(tmp) != part.sha) {
            tmp.delete()
            throw IOException("模型文件校验失败：" + part.file)
        }
    }

    private suspend fun downloadPart(part: ModelPart, tmp: File, preferMirror: Boolean): Boolean {
        val urls = listOf(part.url, part.mirror).filter { it.isNotBlank() }.distinct()
        require(urls.isNotEmpty() && urls.all { it.startsWith("https://") }) { "缺少模型 HTTPS 下载地址" }
        val ordered = if (preferMirror) urls.asReversed() else urls
        for ((index, url) in ordered.withIndex()) {
            currentCoroutineContext().ensureActive()
            try {
                fetch(url, tmp, part.bytes)
                verifyPart(tmp, part)
                return url == part.mirror
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (index == ordered.lastIndex) throw e
            }
        }
        error("缺少模型下载地址")
    }

    private suspend fun fetch(url: String, tmp: File, bytes: Long) {
        val conn = URL(url).openConnection() as HttpsURLConnection
        try {
            conn.connectTimeout = 15000
            conn.readTimeout = 45000
            val start = tmp.length().takeIf { it in 1 until bytes } ?: 0L
            if (start > 0) conn.setRequestProperty("Range", "bytes=$start-")
            val status = conn.responseCode
            if (status != 200 && status != 206) throw IOException("下载未成功，HTTP $status")
            if (status == 206 && conn.getHeaderField("Content-Range")?.startsWith("bytes $start-") != true) {
                throw IOException("下载位置不一致")
            }
            conn.inputStream.use { input ->
                java.io.FileOutputStream(tmp, status == 206 && start > 0).use { output ->
                    val buf = ByteArray(65536)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                    }
                }
            }
        } finally { conn.disconnect() }
    }

    private fun hash(f: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        f.inputStream().buffered().use { src ->
            val b = ByteArray(65536)
            while (true) {
                val n = src.read(b)
                if (n < 0) break
                digest.update(b, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun enqueue(ctx: Context, id: String) {
        WorkManager.getInstance(ctx)
            .enqueueUniqueWork(
                "model-" + id,
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<ModelWorker>()
                    .setInputData(workDataOf("id" to id))
                    .build(),
            )
    }
}

class ModelWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString("id") ?: return Result.failure()
        return try {
            Models.ensure(applicationContext, id)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(workDataOf("error" to (e.message ?: "模型准备失败").take(250)))
        }
    }
}
