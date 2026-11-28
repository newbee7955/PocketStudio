package cn.suishen.workshop.library

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import cn.suishen.workshop.*
import org.json.JSONObject

@Composable
fun WritingScreen(
    id: String,
    store: StudioStore,
    existing: Work?,
    upstream: Work?,
    onSaved: (Work) -> Unit,
) {
    val ctx = store.context
    val ticket = id == "ticket"
    val job = rememberJobUi()
    val from =
        remember(upstream?.id) {
            runCatching { JSONObject(upstream!!.data).optString("text") }.getOrDefault("")
        }
    val old =
        remember(id, existing?.id) {
            runCatching {
                    JSONObject(
                        store.draft("edit/" + (existing?.id ?: id)) ?: existing?.data ?: "{}"
                    )
                }
                .getOrElse { JSONObject() }
        }
    var raw by remember(id) { mutableStateOf(from.ifBlank { old.optString("original") }) }
    var mode by rememberSaveable(id) { mutableStateOf(old.optString("mode", "摘要")) }
    var result by remember(id) { mutableStateOf(old.optString("text")) }
    var category by rememberSaveable(id) { mutableStateOf(old.optString("category", "待人工分流")) }
    var ready by
        rememberSaveable(id) {
            mutableStateOf(
                from.isBlank() && old.optBoolean("ready", old.optString("text").isNotBlank())
            )
        }
    var language by rememberSaveable(id) { mutableStateOf(old.optString("language")) }
    var title by
        rememberSaveable(id) {
            mutableStateOf(existing?.title ?: old.optString("title", if (ticket) "新工单" else "整理笔记"))
        }
    var method by rememberSaveable { mutableStateOf(old.optString("method", "本机规则")) }
    val options = listOf("报修", "权限申请", "使用咨询", "待人工分流")
    fun data() =
        JSONObject()
            .put("title", title)
            .put("original", raw)
            .put("text", result)
            .put("ready", ready)
            .put("language", language)
            .put("mode", mode)
            .put("category", category)
            .put("method", method)
            .put("upstream", upstream?.id ?: old.optString("upstream"))
    LaunchedEffect(raw, mode, category, result, title, ready) {
        store.setDraft("edit/" + (existing?.id ?: id), data().toString())
    }
    fun process(ai: Boolean) {
        job.run {
            val input = raw
            val requestedMode = mode
            val lang = TextLanguage.detect(ctx, input)
            var suggested = category
            val output: String
            if (ticket) {
                val pick =
                    if (!ai) TextTools.ticket(input)
                    else AssistantEngine.reply(ctx, "从报修、权限申请、使用咨询、待人工分流四个选项中选一个回答，只返回类别名称。", input)
                suggested = options.firstOrNull { it == pick.trim() } ?: "待人工分流"
                output = input
            } else
                output =
                    if (ai)
                        AssistantEngine.reply(
                            ctx,
                            if (requestedMode == "摘要") "提取不超过三条要点，保留原文中的人名、日期与数字，不添加事实。"
                            else "仅校正明显错别字和重复标点，保留原意，只返回修正文。",
                            input,
                        )
                    else if (requestedMode == "摘要") TextTools.summarize(input, 3)
                    else TextTools.proofread(input)
            if (raw != input || mode != requestedMode) return@run
            result = output
            category = suggested
            language = lang
            method =
                if (ai) AssistantEngine.mode(ctx)
                else if (ticket) "类别词典" else if (mode == "摘要") "抽取式摘要" else "本地校对规则"
            ready = true
        }
    }
    ScreenColumn {
        PageHeading(
            toolById.getValue(id).name,
            if (ticket) "输入现象或诉求，核对建议类别后保存。作品详情里可以提交到已配置的服务台。" else "保留原文，生成一份可编辑的摘要或校对稿。",
        )
        if (!ticket)
            Chips(listOf("摘要", "校对"), mode) {
                mode = it
                ready = false
            }
        FormField(
            if (ticket) "工单描述" else "原文",
            raw,
            {
                raw = it
                ready = false
            },
            4,
        )
        TextButton({
            raw = if (ticket) "设备无法开机，电机有异响，需要安排检修。" else "镜头己就位，，周五前完成拍摄并提交原片。下周一复核道具的位置和时间。"
            ready = false
        }) {
            Text("填入示例")
        }
        Primary(
            if (ticket) "建议工单类别" else if (mode == "摘要") "提取要点" else "校对原文",
            !job.busy && raw.isNotBlank(),
        ) {
            process(false)
        }
        if (AssistantEngine.configured(ctx))
            OutlinedButton({ process(true) }, enabled = !job.busy && raw.isNotBlank()) {
                Text("用" + AssistantEngine.mode(ctx) + "处理")
            }
        if (ready) {
            Text("复核结果 · " + method, style = MaterialTheme.typography.titleMedium)
            if (language.isNotBlank())
                Text(
                    "原文语言　" +
                        java.util.Locale.forLanguageTag(language)
                            .getDisplayName(java.util.Locale.SIMPLIFIED_CHINESE),
                    style = MaterialTheme.typography.bodySmall,
                )
            if (ticket) {
                Chips(options, category) { category = it }
            } else {
                if (mode == "校对" && result != raw) TextButton({ result = raw }) { Text("保留原文") }
                FormField(if (mode == "摘要") "整理后的要点" else "校对后的文字", result, { result = it }, 3)
            }
            FormField("作品名称", title, { title = it })
            Primary(
                if (ticket) "保存工单草稿" else "保存笔记",
                title.isNotBlank() && result.isNotBlank() && !job.busy,
            ) {
                job.run {
                    val body = data()
                    if (ticket)
                        body
                            .put("state", "draft")
                            .put("revisionKey", java.util.UUID.randomUUID().toString())
                    val file = store.newFile(if (ticket) "json" else "txt")
                    file.writeText(if (ticket) body.toString(2) else result)
                    val saved =
                        store.save(
                            (existing ?: Work(tool = id, title = title)).copy(
                                title = title,
                                summary =
                                    if (ticket) category + " · 本地草稿" else mode + " · " + method,
                                data = body.toString(),
                                mime = if (ticket) "application/json" else "text/plain",
                                outputPath = file.path,
                            )
                        )
                    store.setDraft("edit/" + (existing?.id ?: id), null)
                    onSaved(saved)
                }
            }
        }
        JobNotice(job)
    }
}
