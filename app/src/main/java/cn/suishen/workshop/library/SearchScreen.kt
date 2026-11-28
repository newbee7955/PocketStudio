package cn.suishen.workshop.library

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cn.suishen.workshop.*
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
fun SearchScreen(
    id: String,
    store: StudioStore,
    existing: Work?,
    initialQuery: String?,
    onSaved: (Work) -> Unit,
) {
    val visual = id == "media"
    val job = rememberJobUi()
    val assets by store.assets.collectAsState(initial = emptyList())
    val old =
        remember(existing?.id) {
            runCatching { JSONObject(existing?.data ?: "{}") }.getOrElse { JSONObject() }
        }
    var q by
        rememberSaveable(id) {
            mutableStateOf(
                initialQuery ?: old.optString("query").ifBlank { store.draft(id).orEmpty() }
            )
        }
    var ref by rememberSaveable { mutableStateOf(old.optString("referenceImage")) }
    var mode by rememberSaveable { mutableStateOf(old.optString("mode", "文字描述")) }
    var hits by remember { mutableStateOf<List<Hit>>(emptyList()) }
    var hit by remember { mutableStateOf<Hit?>(null) }
    var searched by remember { mutableStateOf(false) }
    var title by
        rememberSaveable(id) { mutableStateOf(existing?.title ?: if (visual) "素材镜头" else "原文摘录") }
    fun resetResults() {
        hits = emptyList()
        hit = null
        searched = false
    }
    val import =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                job.run {
                    val asset = AssetIndex.import(store, uri)
                    job.report("已导入 " + asset.title + "，正在后台建立索引")
                    searched = false
                }
        }
    val refPick =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                job.run {
                    ref = store.importFile(uri, "image").path
                    hits = emptyList()
                    hit = null
                    searched = false
                }
        }
    val types = if (visual) arrayOf("image/*", "video/*") else arrayOf("text/*", "application/pdf")
    val relevant =
        assets.filter {
            if (visual) it.mime.startsWith("image/") || it.mime.startsWith("video/")
            else it.mime.startsWith("text/") || it.mime == "application/pdf"
        }
    val count = relevant.count { File(it.indexed).isFile }
    ScreenColumn {
        PageHeading(
            toolById.getValue(id).name,
            if (visual) "用中文描述或一张参考图，在照片和录像里找到对应画面。" else "从已索引的文档中找原文，保留页码或段落。",
        )
        Text(
            "资料库已有 " +
                count +
                " 份可检索素材" +
                (if (relevant.size > count) " · " + (relevant.size - count) + " 份待索引" else ""),
            style = MaterialTheme.typography.labelLarge,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ import.launch(types) }, enabled = !job.busy) {
                Text(if (visual) "导入照片或录像" else "导入文档")
            }
            TextButton(
                {
                    job.run {
                        val mark = if (visual) "咖啡静物" else "排练交接指南"
                        if (assets.none { it.title == mark }) {
                            val f =
                                if (visual) store.sample("demo/coffee.png", "png")
                                else
                                    store.newFile("txt").apply {
                                        writeText(
                                            "开始拍摄前，确认演员全身、手和杯子在画面内。\n每条录像交接时登记场次、镜头编号和起始时间。\n复核时在资料库打开原片，回到被遮挡的时间段。"
                                        )
                                    }
                            AssetIndex.addFile(
                                store,
                                StudioAsset(
                                    title = mark,
                                    mime = if (visual) "image/png" else "text/plain",
                                    path = f.path,
                                ),
                            )
                        }
                        q = if (visual) "桌上的一杯咖啡" else "交接时登记什么"
                        resetResults()
                        store.setDraft(id, q)
                        job.report("示例已就绪，点查找即可检索")
                    }
                },
                enabled = !job.busy,
            ) {
                Text("加入示例")
            }
        }
        if (visual)
            Chips(listOf("文字描述", "参考图"), mode) {
                mode = it
                hits = emptyList()
                hit = null
                searched = false
            }
        if (!visual || mode == "文字描述")
            FormField(
                if (visual) "描述想找的画面" else "查询原文",
                q,
                {
                    q = it
                    store.setDraft(id, it)
                    resetResults()
                },
            )
        else {
            OutlinedButton({ refPick.launch(arrayOf("image/*")) }) { Text("选择参考图") }
            if (ref.isNotEmpty()) MediaPreview(ref, "image/*")
        }
        Primary(
            "查找",
            !job.busy &&
                count > 0 &&
                (if (visual && mode == "参考图") ref.isNotBlank() else q.isNotBlank()),
        ) {
            job.run {
                val input = q
                val searchMode = mode
                val reference = ref
                val matches =
                    if (visual)
                        AssetIndex.visual(
                            store.context,
                            assets,
                            input,
                            if (searchMode == "参考图") File(reference) else null,
                        )
                    else AssetIndex.documents(store.context, assets, input)
                if (q == input && mode == searchMode && ref == reference) {
                    hits = matches
                    hit = matches.firstOrNull()
                    searched = true
                }
            }
        }
        if (searched && hits.isEmpty()) Text("没有匹配结果，换个描述或添加更相关的素材。")
        if (hits.isNotEmpty()) Text("匹配结果", style = MaterialTheme.typography.titleMedium)
        hits.forEach { h ->
            OutlinedCard(onClick = { hit = h }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        h.asset.title + " · " + h.unit,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (!visual) Text(h.excerpt.take(110))
                }
            }
        }
        hit?.let { h ->
            if (visual) MediaPreview(h.asset.path, h.asset.mime, h.time) else Text(h.excerpt)
            FormField("作品名称", title, { title = it })
            Primary("保存选中结果", !job.busy && title.isNotBlank()) {
                job.run {
                    val out =
                        if (!visual)
                            store.newFile("txt").also {
                                it.writeText(h.asset.title + " · " + h.unit + "\n" + h.excerpt)
                            }
                        else if (h.asset.mime.startsWith("image/")) File(h.asset.path)
                        else
                            withContext(Dispatchers.IO) {
                                val r = MediaMetadataRetriever()
                                try {
                                    r.setDataSource(h.asset.path)
                                    val b =
                                        r.getFrameAtTime(
                                            h.time * 1000,
                                            MediaMetadataRetriever.OPTION_CLOSEST,
                                        ) ?: error("无法读取命中画面")
                                    try {
                                        store.newFile("jpg").also { f ->
                                            f.outputStream().use {
                                                check(
                                                    b.compress(Bitmap.CompressFormat.JPEG, 92, it)
                                                )
                                            }
                                        }
                                    } finally {
                                        b.recycle()
                                    }
                                } finally {
                                    r.release()
                                }
                            }
                    val data =
                        JSONObject()
                            .put("query", q)
                            .put("text", h.excerpt)
                            .put("sourceId", h.asset.id)
                            .put("sourceName", h.asset.title)
                            .put("sourceMime", h.asset.mime)
                            .put("atMs", h.time)
                            .put("location", h.unit)
                            .put("row", h.row)
                            .put(
                                "model",
                                if (visual) ClipEncoder.revision else "bm25+" + ClipEncoder.revision,
                            )
                    if (visual) {
                        data.put("mode", mode)
                        if (mode == "参考图") data.put("referenceImage", ref).put("query", "")
                    }
                    val saved =
                        store.save(
                            (existing ?: Work(tool = id, title = title)).copy(
                                title = title,
                                summary = h.asset.title + " · " + h.unit,
                                data = data.toString(),
                                mediaPath = h.asset.path,
                                outputPath = out.path,
                                mime =
                                    if (!visual) "text/plain"
                                    else if (h.asset.mime.startsWith("image/")) h.asset.mime
                                    else "image/jpeg",
                            )
                        )
                    store.setDraft(id, null)
                    onSaved(saved)
                }
            }
        }
        JobNotice(job)
    }
}
