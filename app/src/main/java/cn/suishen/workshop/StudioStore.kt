package cn.suishen.workshop

import android.content.Context
import android.net.Uri
import androidx.room.*
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Entity(tableName = "works")
data class Work(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val tool: String,
    val title: String,
    val summary: String = "",
    val data: String = "{}",
    val mediaPath: String? = null,
    val mime: String = "application/json",
    val outputPath: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
)

@Entity(tableName = "assets")
data class StudioAsset(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String,
    val mime: String,
    val path: String,
    val indexed: String = "[]",
    val createdAt: Long = System.currentTimeMillis(),
)

@Dao
interface StudioDao {
    @Query(
        "SELECT id, tool, title, summary, '{}' AS data, mediaPath, mime, outputPath, createdAt, updatedAt FROM works ORDER BY updatedAt DESC"
    )
    fun works(): Flow<List<Work>>

    @Query("SELECT * FROM works WHERE id=:id") suspend fun work(id: String): Work?

    @Query("SELECT * FROM works WHERE id=:id") fun observeWork(id: String): Flow<Work?>

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(work: Work)

    @Query("SELECT * FROM assets ORDER BY createdAt DESC") fun assets(): Flow<List<StudioAsset>>

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(asset: StudioAsset)

    @Query("SELECT * FROM assets WHERE id=:id") suspend fun asset(id: String): StudioAsset?

    @Query("DELETE FROM works WHERE id=:id") suspend fun deleteWork(id: String)

    @Query("DELETE FROM assets WHERE id=:id") suspend fun deleteAsset(id: String)

    @Query(
        "SELECT (SELECT COUNT(*) FROM works WHERE mediaPath=:path OR outputPath=:path OR instr(replace(data,'\\/','/'),:path)>0) + (SELECT COUNT(*) FROM assets WHERE path=:path OR indexed=:path)"
    )
    suspend fun fileReferences(path: String): Int

    @Query(
        "UPDATE assets SET indexed=:indexPath WHERE id=:id AND path=:source AND indexed=:previous"
    )
    suspend fun publishIndex(id: String, source: String, previous: String, indexPath: String): Int
}

@Database(entities = [Work::class, StudioAsset::class], version = 1, exportSchema = true)
abstract class StudioDb : RoomDatabase() {
    abstract fun studio(): StudioDao
}

class StudioStore private constructor(val context: Context) {
    private val database = Room.databaseBuilder(context, StudioDb::class.java, "studio.db").build()
    val dao = database.studio()
    private val prefs = context.getSharedPreferences("drafts", Context.MODE_PRIVATE)
    val works = dao.works()
    val assets = dao.assets()

    private fun embeddedPath(data: String, key: String): String? {
        if (!data.contains(key)) return null
        return runCatching { JSONObject(data).optString(key).takeIf { it.isNotBlank() } }
            .getOrNull()
    }

    private fun inflate(stored: Work): Work {
        val body = embeddedPath(stored.data, "_workshopPayload") ?: return stored
        val f = File(body)
        return if (f.isFile) stored.copy(data = f.readText()) else stored
    }

    fun watch(id: String): Flow<Work?> =
        dao.observeWork(id).map { stored -> withContext(Dispatchers.IO) { stored?.let(::inflate) } }

    fun draft(key: String): String? = prefs.getString(key, null)

    fun setDraft(key: String, value: String?) {
        prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    }

    suspend fun save(work: Work): Work {
        require(work.title.isNotBlank()) { "请输入作品名称" }
        val result =
            work.copy(
                title = work.title.trim().take(500),
                summary = work.summary.take(2000),
                updatedAt = System.currentTimeMillis(),
            )
        val payload = if (result.data.length > 120000) newFile("json") else null
        try {
            withContext(Dispatchers.IO) {
                val stored =
                    if (payload == null) result
                    else {
                        payload.writeText(result.data)
                        val pointer = JSONObject().put("_workshopPayload", payload.path)
                        embeddedPath(result.data, "detailPath")?.let {
                            pointer.put("detailPath", it)
                        }
                        embeddedPath(result.data, "referenceImage")?.let {
                            pointer.put("referenceImage", it)
                        }
                        result.copy(data = pointer.toString())
                    }
                database.withTransaction {
                    val previous = dao.work(result.id)
                    dao.put(stored)
                    if (previous != null)
                        discardUnused(
                            previous.mediaPath,
                            previous.outputPath,
                            embeddedPath(previous.data, "detailPath"),
                            embeddedPath(previous.data, "_workshopPayload"),
                            embeddedPath(previous.data, "referenceImage"),
                        )
                }
            }
        } catch (t: Throwable) {
            if (payload != null && dao.work(result.id)?.data?.contains(payload.name) != true)
                payload.delete()
            throw t
        }
        return result
    }

    private suspend fun discardUnused(vararg candidates: String?) {
        val media = File(context.filesDir, "media").canonicalFile
        for (path in candidates.filterNotNull().distinct()) {
            val f = File(path).canonicalFile
            if (f.parentFile != media || !f.isFile || dao.fileReferences(path) > 0) continue
            if (
                prefs.all.values.any {
                    it is String && (it.contains(path) || it.contains(path.replace("/", "\\/")))
                }
            )
                continue
            f.delete()
        }
    }

    suspend fun removeWork(work: Work) =
        database.withTransaction {
            val saved = dao.work(work.id) ?: return@withTransaction
            dao.deleteWork(saved.id)
            for (key in prefs.all.keys.filter { it.endsWith("/" + work.id) }) setDraft(key, null)
            discardUnused(
                saved.mediaPath,
                saved.outputPath,
                embeddedPath(saved.data, "detailPath"),
                embeddedPath(saved.data, "_workshopPayload"),
                embeddedPath(saved.data, "referenceImage"),
            )
        }

    suspend fun removeAsset(asset: StudioAsset) {
        androidx.work.WorkManager.getInstance(context).cancelUniqueWork("index-" + asset.id)
        database.withTransaction {
            val saved = dao.asset(asset.id) ?: return@withTransaction
            dao.deleteAsset(saved.id)
            discardUnused(saved.path, saved.indexed)
        }
    }

    suspend fun attachIndex(asset: StudioAsset, file: File): StudioAsset =
        database.withTransaction {
            check(dao.publishIndex(asset.id, asset.path, asset.indexed, file.path) == 1) {
                "素材已移除或索引已更新"
            }
            discardUnused(asset.indexed)
            asset.copy(indexed = file.path)
        }

    fun newFile(extension: String): File {
        val ext =
            extension.trimStart('.').lowercase().takeIf { it.matches(Regex("[a-z0-9]{1,10}")) }
                ?: "bin"
        return File(
            File(context.filesDir, "media").apply { mkdirs() },
            UUID.randomUUID().toString() + "." + ext,
        )
    }

    suspend fun importFile(uri: Uri, extension: String): File =
        withContext(Dispatchers.IO) {
            val dest = newFile(extension)
            try {
                val input =
                    context.contentResolver.openInputStream(uri) ?: throw IOException("无法打开所选文件")
                input.use { src -> dest.outputStream().use { target -> src.copyTo(target) } }
                if (dest.length() == 0L) throw IOException("所选文件为空")
                dest
            } catch (t: Throwable) {
                dest.delete()
                throw t
            }
        }

    suspend fun sample(asset: String, extension: String): File =
        withContext(Dispatchers.IO) {
            val file = newFile(extension)
            try {
                context.assets.open(asset).use { src -> file.outputStream().use { src.copyTo(it) } }
                file
            } catch (t: Throwable) {
                file.delete()
                throw t
            }
        }

    companion object {
        @Volatile private var instance: StudioStore? = null

        fun get(context: Context): StudioStore =
            instance
                ?: synchronized(this) {
                    instance ?: StudioStore(context.applicationContext).also { instance = it }
                }
    }
}
