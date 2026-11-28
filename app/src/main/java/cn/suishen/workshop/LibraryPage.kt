package cn.suishen.workshop

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import androidx.work.WorkManager
import cn.suishen.workshop.library.AssetIndex
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
fun LibraryPage(
    store: StudioStore,
    works: List<Work>,
    open: (Work) -> Unit,
    search: (String, String) -> Unit,
) {
    val assets by store.assets.collectAsState(initial = emptyList())
    val job = rememberJobUi()
    var tab by rememberSaveable { mutableStateOf("作品") }
    var group by rememberSaveable { mutableStateOf("全部") }
    var selected by rememberSaveable { mutableStateOf("") }
    var deleting by remember { mutableStateOf<StudioAsset?>(null) }
    val import =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
            if (u != null)
                job.run {
                    val a = AssetIndex.import(store, u)
                    selected = a.id
                }
        }
    ScreenColumn {
        Chips(listOf("作品", "素材"), tab) { tab = it }
        if (tab == "作品") {
            Chips(toolGroups, group) { group = it }
            val list = works.filter { group == "全部" || toolById[it.tool]?.group == group }
            Text("已保存的作品 · " + list.size, style = MaterialTheme.typography.titleMedium)
            if (list.isEmpty()) Text("这个分类还没有作品。完成工具操作后可保存到这里。")
            list.forEach { w ->
                OutlinedCard(onClick = { open(w) }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text(w.title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            (toolById[w.tool]?.name.orEmpty()) + " · " + w.summary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        } else {
            Primary("导入素材", !job.busy) {
                import.launch(arrayOf("image/*", "video/*", "text/*", "application/pdf"))
            }
            if (assets.isEmpty()) Text("导入照片、录像或文档后，可通过描述或原文查找。")
            assets.forEach { a ->
                OutlinedCard(
                    onClick = { selected = if (selected == a.id) "" else a.id },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(a.title, style = MaterialTheme.typography.titleSmall)
                        Text(a.mime, style = MaterialTheme.typography.bodySmall)
                        if (selected == a.id) {
                            val jobs by
                                remember(a.id) {
                                        WorkManager.getInstance(store.context)
                                            .getWorkInfosForUniqueWorkFlow("index-" + a.id)
                                    }
                                    .collectAsState(initial = emptyList())
                            val active = jobs.any { !it.state.isFinished }
                            val failure =
                                jobs
                                    .firstOrNull { it.state == WorkInfo.State.FAILED }
                                    ?.outputData
                                    ?.getString("error")
                            Text(
                                when {
                                    active -> "正在建立索引"
                                    File(a.indexed).isFile -> "索引已就绪"
                                    failure != null -> failure
                                    else -> "等待索引"
                                }
                            )
                            if (!active)
                                TextButton({ AssetIndex.enqueue(store, a.id) }) {
                                    Text(if (File(a.indexed).isFile) "重建索引" else "重新索引")
                                }
                            if (a.mime.startsWith("image/") || a.mime.startsWith("video/"))
                                MediaPreview(a.path, a.mime)
                            Row {
                                TextButton({
                                    search(
                                        if (
                                            a.mime.startsWith("image/") ||
                                                a.mime.startsWith("video/")
                                        )
                                            "media"
                                        else "manual",
                                        "",
                                    )
                                }) {
                                    Text("前往检索")
                                }
                                TextButton({ deleting = a }) { Text("移除素材") }
                            }
                        }
                    }
                }
            }
        }
        JobNotice(job)
    }
    deleting?.let { a ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("移除素材与索引？") },
            text = {
                Text(
                    "资料库将移除「" +
                        a.title +
                        "」。当前有 " +
                        works.count { it.mediaPath == a.path || it.outputPath == a.path } +
                        " 件已保存作品引用这份原片。"
                )
            },
            confirmButton = {
                TextButton({
                    deleting = null
                    job.run { store.removeAsset(a) }
                }) {
                    Text("移除")
                }
            },
            dismissButton = { TextButton({ deleting = null }) { Text("取消") } },
        )
    }
}

@Composable
fun ItemPage(
    store: StudioStore,
    w: Work,
    edit: () -> Unit,
    chain: (String, String) -> Unit,
    close: () -> Unit,
) {
    val job = rememberJobUi()
    val ctx = store.context
    val data = remember(w.data) { runCatching { JSONObject(w.data) }.getOrElse { JSONObject() } }
    var dialog by remember(w.id) { mutableStateOf("") }
    val target = Services.prefs(ctx).getString("ticket", "").orEmpty()
    val exp =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(w.mime)) { uri ->
            if (uri != null)
                job.run {
                    withContext(Dispatchers.IO) {
                        val out =
                            ctx.contentResolver.openOutputStream(uri, "wt") ?: error("无法打开导出位置")
                        out.use { o ->
                            val file = w.outputPath?.let(::File)
                            if (w.tool == "rehearsal")
                                o.write(
                                    cn.suishen.workshop.motion
                                        .rehearsalExport(w)
                                        .toByteArray(Charsets.UTF_8)
                                )
                            else if (file != null) {
                                require(file.isFile) { "作品文件缺失" }
                                file.inputStream().use { it.copyTo(o) }
                            } else o.write(w.data.toByteArray(Charsets.UTF_8))
                        }
                    }
                    job.report("已导出")
                }
        }
    ScreenColumn {
        PageHeading(w.title, toolById[w.tool]?.name.orEmpty() + " · " + w.summary)
        val out = w.outputPath
        when {
            w.tool == "rehearsal" -> {
                Text(data.optString("brief").ifBlank { data.optString("requirement") })
                Primary("打开逐步分析与回看") { edit() }
            }
            w.tool == "media" -> {
                w.mediaPath?.let {
                    MediaPreview(it, data.optString("sourceMime", "image/*"), data.optLong("atMs"))
                }
                Text(data.optString("sourceName") + " · " + data.optString("location"))
            }
            out != null &&
                (w.mime.startsWith("image/") ||
                    w.mime.startsWith("audio/") ||
                    w.mime.startsWith("video/")) -> MediaPreview(out, w.mime)
            w.tool == "asr" -> {
                w.mediaPath?.let { MediaPreview(it, "audio/*") }
                Text(data.optString("text").take(8000))
            }
            w.tool == "ticket" -> {
                Text(data.optString("category"), style = MaterialTheme.typography.titleMedium)
                Text(data.optString("original"))
                if (data.has("receipt")) Text("服务台回执　" + data.optString("receipt"))
            }
            data.optString("text").isNotBlank() -> Text(data.getString("text").take(8000))
            w.tool == "count" -> w.mediaPath?.let { MediaPreview(it, "image/*") }
        }
        if (w.tool != "rehearsal" && !(w.tool == "ticket" && data.optString("state") == "sent"))
            OutlinedButton(edit) { Text("打开并编辑") }
        OutlinedButton({
            val ext = w.outputPath?.let { File(it).extension }?.takeIf { it.isNotBlank() } ?: "json"
            exp.launch(w.title.replace(Regex("[\\\\/:*?\"<>|]"), "_") + "." + ext)
        }) {
            Text(if (w.tool == "rehearsal") "导出排练报告 JSON" else "导出作品")
        }
        when (w.tool) {
            "asr",
            "manual" -> TextButton({ chain("notes", "") }) { Text("用于笔记整理") }
            "notes",
            "prompt" -> TextButton({ chain("tts", "") }) { Text("用于台词试音") }
            "media" -> TextButton({ chain("sticker", "") }) { Text("用于点选贴纸") }
        }
        val brief =
            mapOf(
                "squat" to "蹲下，再起身。",
                "prompt" to "举起右手，然后向右挥手。",
                "face" to "眨眼，微笑，点头。",
                "draw" to "举起右手，在空中画圈。",
            )[w.tool]
        if (brief != null) TextButton({ chain("rehearsal", brief) }) { Text("按这个动作排练") }
        if (w.tool == "ticket" && data.optString("state") != "sent") {
            if (target.isNotBlank())
                Primary(
                    if (data.optString("state") == "pending") "重试同一份提交" else "提交到服务台",
                    !job.busy,
                ) {
                    dialog = "send"
                }
            else Text("配置服务台后，可以从这里提交本地草稿。", style = MaterialTheme.typography.bodySmall)
        }
        TextButton({ dialog = "delete" }) { Text("移除作品") }
        JobNotice(job)
    }
    if (dialog == "send")
        AlertDialog(
            onDismissRequest = { dialog = "" },
            title = { Text("提交这份工单？") },
            text = {
                Text(
                    data.optString("category") +
                        "\n" +
                        data.optString("original") +
                        "\n\n接收地址　" +
                        target
                )
            },
            confirmButton = {
                TextButton({
                    dialog = ""
                    job.run {
                        val next = JSONObject(w.data)
                        val key = next.optString("revisionKey", w.id)
                        next.put("state", "pending")
                        if (next.has("destination"))
                            require(next.getString("destination") == target) {
                                "上次提交的目标已变，请另存新版本后提交"
                            }
                        next.put("destination", target)
                        suspend fun persist(summary: String) {
                            val f = store.newFile("json")
                            withContext(Dispatchers.IO) { f.writeText(next.toString(2)) }
                            store.save(
                                w.copy(
                                    summary = summary,
                                    data = next.toString(),
                                    outputPath = f.path,
                                )
                            )
                        }
                        persist("待核对 · " + data.optString("category"))
                        val reply =
                            Services.post(
                                target,
                                Services.secret(ctx, "ticket-key"),
                                JSONObject()
                                    .put("clientId", key)
                                    .put("category", next.getString("category"))
                                    .put("description", next.getString("original")),
                                key,
                            )
                        val receipt =
                            listOf("ticketId", "id", "number", "key")
                                .map { reply.optString(it) }
                                .firstOrNull { it.isNotBlank() } ?: error("服务已接收但没有返回工单号，已保留原提交键")
                        next.put("state", "sent").put("receipt", receipt)
                        persist("已提交 · " + receipt)
                    }
                }) {
                    Text("确认提交")
                }
            },
            dismissButton = { TextButton({ dialog = "" }) { Text("返回核对") } },
        )
    if (dialog == "delete")
        AlertDialog(
            onDismissRequest = { dialog = "" },
            title = { Text("移除这件作品？") },
            text = { Text(w.title) },
            confirmButton = {
                TextButton({
                    dialog = ""
                    job.run {
                        store.removeWork(w)
                        close()
                    }
                }) {
                    Text("移除")
                }
            },
            dismissButton = { TextButton({ dialog = "" }) { Text("取消") } },
        )
}
