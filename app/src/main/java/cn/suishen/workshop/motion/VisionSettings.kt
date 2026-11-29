package cn.suishen.workshop.motion

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import cn.suishen.workshop.Services
import java.net.URI

@Composable
internal fun VisionSettings(context: Context, close: () -> Unit) {
    val prefs = remember(context) { Services.prefs(context) }
    var endpoint by rememberSaveable {
        mutableStateOf(prefs.getString("vision-endpoint", "").orEmpty())
    }
    var model by rememberSaveable { mutableStateOf(prefs.getString("vision-model", "").orEmpty()) }
    var token by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("录像视觉服务") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("填写可接收多张图片的对话接口。每条录像都可以单独选择本机分析或此服务。")
                OutlinedTextField(
                    endpoint,
                    { endpoint = it },
                    label = { Text("HTTPS 对话接口完整地址") },
                    singleLine = true,
                )
                OutlinedTextField(
                    model,
                    { model = it },
                    label = { Text("视觉模型名称") },
                    singleLine = true,
                )
                OutlinedTextField(
                    token,
                    { token = it },
                    label = { Text("密钥（可选，留空保留）") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val url = endpoint.trim()
                    val name = model.trim()
                    val uri = runCatching { URI(url) }.getOrNull()
                    if (
                        (url.isNotEmpty() || name.isNotEmpty()) &&
                            (uri?.scheme != "https" ||
                                uri.host.isNullOrBlank() ||
                                uri.userInfo != null ||
                                name.isEmpty())
                    ) {
                        error = "请填写 HTTPS 接口和模型名称。清空两项可移除此服务。"
                    } else {
                        runCatching {
                                if (
                                    token.isNotBlank() ||
                                        url != prefs.getString("vision-endpoint", "")
                                )
                                    Services.setSecret(context, "vision-key", token.trim())
                                prefs
                                    .edit()
                                    .putString("vision-endpoint", url)
                                    .putString("vision-model", name)
                                    .apply()
                            }
                            .onSuccess { close() }
                            .onFailure { error = "设置未保存，请重试。" }
                    }
                }
            ) {
                Text("保存")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}
