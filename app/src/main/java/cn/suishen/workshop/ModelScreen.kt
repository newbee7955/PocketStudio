package cn.suishen.workshop

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.work.WorkManager
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ModelScreen(store: StudioStore, settings: () -> Unit) {
    val ctx = store.context
    val packs = remember { Models.list(ctx) }
    val job = rememberJobUi()
    var confirm by remember { mutableStateOf<ModelPack?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    ScreenColumn {
        PageHeading("模型管理", "按工具准备模型。标为「可离线准备」的模型可直接从安装包启用。")
        Text(
            "内部存储可用 " +
                String.format(java.util.Locale.ROOT, "%.1f GB", ctx.filesDir.usableSpace / 1e9),
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton(settings) { Text("语言模型与服务台设置") }
        for (p in packs) {
            val jobs by
                remember(p.id) {
                        WorkManager.getInstance(ctx).getWorkInfosForUniqueWorkFlow("model-" + p.id)
                    }
                    .collectAsState(initial = emptyList())
            val installed = remember(p, jobs, refresh) { Models.installed(ctx, p) }
            val running = jobs.any { !it.state.isFinished }
            val msg =
                jobs
                    .firstOrNull { it.state == androidx.work.WorkInfo.State.FAILED }
                    ?.outputData
                    ?.getString("error")
            OutlinedCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(p.title, style = MaterialTheme.typography.titleSmall)
                        Text(p.use, style = MaterialTheme.typography.bodySmall)
                        Text(
                            String.format(java.util.Locale.ROOT, "%.1f MB", p.size / 1000000.0) +
                                " · " +
                                (if (installed) "已就绪"
                                else if (running) "准备中" else if (p.bundled) "可离线准备" else "可下载"),
                            style = MaterialTheme.typography.labelMedium,
                        )
                        if (!installed && !running && msg != null)
                            Text(
                                msg,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                    }
                    TextButton({
                        when {
                            installed -> confirm = p
                            running ->
                                WorkManager.getInstance(ctx).cancelUniqueWork("model-" + p.id)
                            else -> Models.enqueue(ctx, p.id)
                        }
                    }) {
                        Text(if (installed) "移除" else if (running) "暂停" else "准备")
                    }
                }
            }
        }
        JobNotice(job)
    }
    confirm?.let { p ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("移除" + p.title + "的工作副本？") },
            text = { Text("下次使用这个工具时可以重新准备。") },
            confirmButton = {
                TextButton({
                    confirm = null
                    job.run {
                        Models.remove(ctx, p)
                        refresh++
                    }
                }) {
                    Text("移除")
                }
            },
            dismissButton = { TextButton({ confirm = null }) { Text("取消") } },
        )
    }
}

@Composable
fun SettingsScreen(store: StudioStore) {
    val ctx = store.context
    val prefs = remember { Services.prefs(ctx) }
    val job = rememberJobUi()
    var visionDialog by rememberSaveable { mutableStateOf(false) }
    if (visionDialog) cn.suishen.workshop.motion.VisionSettings(ctx) { visionDialog = false }
    var mode by rememberSaveable { mutableStateOf(AssistantEngine.mode(ctx)) }
    var endpoint by rememberSaveable { mutableStateOf(prefs.getString("endpoint", "").orEmpty()) }
    var model by rememberSaveable { mutableStateOf(prefs.getString("model", "").orEmpty()) }
    var key by remember { mutableStateOf("") }
    var ticket by rememberSaveable { mutableStateOf(prefs.getString("ticket", "").orEmpty()) }
    var ticketKey by remember { mutableStateOf("") }
    var local by remember { mutableStateOf(AssistantEngine.localFile(ctx).isFile) }
    var pinned by remember {
        mutableStateOf(Models.installed(ctx, Models.list(ctx).first { it.id == "language-zh" }))
    }
    val pick =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                job.run {
                    val file = AssistantEngine.localFile(ctx)
                    val tmp = File(file.parentFile, "language.import")
                    withContext(Dispatchers.IO) {
                        try {
                            ctx.contentResolver.openInputStream(uri)!!.use { src ->
                                tmp.outputStream().use { src.copyTo(it) }
                            }
                            require(tmp.length() > 1024 * 1024) { "文件太小，无法作为语言模型" }
                            if (Models.installPinnedFile(ctx, "language-zh", tmp)) file.delete()
                            else
                                Files.move(
                                    tmp.toPath(),
                                    file.toPath(),
                                    StandardCopyOption.REPLACE_EXISTING,
                                )
                        } finally {
                            tmp.delete()
                        }
                    }
                    local = file.isFile
                    pinned =
                        Models.installed(ctx, Models.list(ctx).first { it.id == "language-zh" })
                    job.report("语言模型已导入，首次使用时会初始化")
                }
        }
    ScreenColumn {
        PageHeading("语言模型与服务台", "动作要求、笔记或工单只有在点选对应服务后才会发送。")
        Chips(listOf("本机模型", "远程服务"), mode) { mode = it }
        if (mode == "本机模型") {
            Text(
                if (local) "已导入本机语言模型"
                else if (pinned) "本机中文指令模型已就绪"
                else "在模型管理中准备「本机中文指令模型」，也可以导入兼容 MediaPipe LLM Inference 的 .task 或 .bin 文件。"
            )
            OutlinedButton({ pick.launch(arrayOf("*/*")) }, enabled = !job.busy) {
                Text(if (local) "替换本机模型" else "选择本机模型")
            }
        } else {
            FormField("HTTPS 对话接口完整地址", endpoint, { endpoint = it })
            FormField("模型名称", model, { model = it })
            OutlinedTextField(
                key,
                { key = it },
                Modifier.fillMaxWidth(),
                label = { Text("模型密钥（留空保留已有值）") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
            )
        }
        OutlinedButton({ visionDialog = true }) { Text("配置录像视觉服务") }
        Text("工单服务台", style = MaterialTheme.typography.titleMedium)
        FormField("HTTPS 工单创建接口", ticket, { ticket = it })
        OutlinedTextField(
            ticketKey,
            { ticketKey = it },
            Modifier.fillMaxWidth(),
            label = { Text("服务台密钥（留空保留已有值）") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
        )
        Primary("保存设置", !job.busy) {
            job.run {
                for (url in listOf(endpoint, ticket).filter { it.isNotBlank() }) {
                    val u = URI(url.trim())
                    require(u.scheme == "https" && !u.host.isNullOrBlank() && u.userInfo == null) {
                        "请输入有效的 HTTPS 地址"
                    }
                }
                if (endpoint.trim() != prefs.getString("endpoint", "") && key.isBlank())
                    Services.setSecret(ctx, "ai-key", "")
                if (ticket.trim() != prefs.getString("ticket", "") && ticketKey.isBlank())
                    Services.setSecret(ctx, "ticket-key", "")
                if (key.isNotBlank()) Services.setSecret(ctx, "ai-key", key.trim())
                if (ticketKey.isNotBlank()) Services.setSecret(ctx, "ticket-key", ticketKey.trim())
                prefs
                    .edit()
                    .putString("mode", mode)
                    .putString("endpoint", endpoint.trim())
                    .putString("model", model.trim())
                    .putString("ticket", ticket.trim())
                    .apply()
                key = ""
                ticketKey = ""
                job.report("设置已保存")
            }
        }
        JobNotice(job)
    }
}
