package cn.suishen.workshop

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import java.io.File
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

object Services {
    fun prefs(ctx: Context) = ctx.getSharedPreferences("connections", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val alias = "workshop-service-credentials"
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keys.getKey(alias, null) as? SecretKey)?.let {
            return it
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                            alias,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
            }
            .generateKey()
    }

    fun setSecret(ctx: Context, k: String, value: String) {
        if (value.isEmpty()) {
            prefs(ctx).edit().remove(k).apply()
            return
        }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val stored =
            Base64.encodeToString(c.iv, Base64.NO_WRAP) +
                "." +
                Base64.encodeToString(c.doFinal(value.toByteArray()), Base64.NO_WRAP)
        prefs(ctx).edit().putString(k, stored).apply()
    }

    fun secret(ctx: Context, k: String): String {
        val stored = prefs(ctx).getString(k, null) ?: return ""
        val (iv, payload) = stored.split(".", limit = 2)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        return String(c.doFinal(Base64.decode(payload, Base64.NO_WRAP)), Charsets.UTF_8)
    }

    suspend fun post(
        address: String,
        token: String,
        body: JSONObject,
        idempotency: String? = null,
        readTimeoutMs: Int = 90000,
    ): JSONObject =
        withContext(Dispatchers.IO) {
            val url = URL(address)
            require(url.protocol == "https" && url.host.isNotBlank() && url.userInfo == null) {
                "服务地址需要使用 HTTPS"
            }
            val c = url.openConnection() as HttpsURLConnection
            kotlinx.coroutines.suspendCancellableCoroutine { pending ->
                pending.invokeOnCancellation { c.disconnect() }
                try {
                    c.instanceFollowRedirects = false
                    c.connectTimeout = 12000
                    c.readTimeout = readTimeoutMs
                    c.requestMethod = "POST"
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    c.setRequestProperty("Accept", "application/json")
                    if (token.isNotBlank()) c.setRequestProperty("Authorization", "Bearer " + token)
                    if (idempotency != null) c.setRequestProperty("Idempotency-Key", idempotency)
                    c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                    val code = c.responseCode
                    require(code in 200..299) { "服务返回 HTTP " + code + "，请检查端点、模型和授权" }
                    val text =
                        c.inputStream.bufferedReader(Charsets.UTF_8).use { input ->
                            val buffer = CharArray(8192)
                            val out = StringBuilder()
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                out.append(buffer, 0, n)
                                require(out.length <= 1024 * 1024) { "服务响应过大" }
                            }
                            out.toString()
                        }
                    pending.resumeWith(
                        Result.success(if (text.isBlank()) JSONObject() else JSONObject(text))
                    )
                } catch (e: Exception) {
                    if (pending.isActive) pending.resumeWith(Result.failure(e))
                } finally {
                    c.disconnect()
                }
            }
        }
}

object AssistantEngine {
    fun localFile(ctx: Context) = File(ctx.noBackupFilesDir, "language.task")

    fun mode(ctx: Context) = Services.prefs(ctx).getString("mode", "本机模型") ?: "本机模型"

    fun configured(context: Context) =
        if (mode(context) == "本机模型")
            localFile(context).isFile ||
                Models.list(context).any {
                    it.id == "language-zh" && (it.bundled || Models.installed(context, it))
                }
        else
            Services.prefs(context).let {
                !it.getString("endpoint", "").isNullOrBlank() &&
                    !it.getString("model", "").isNullOrBlank()
            }

    suspend fun reply(ctx: Context, instruction: String, text: String): String {
        require(configured(ctx)) { "请先在模型管理中配置语言模型" }
        if (mode(ctx) == "本机模型")
            return localAnswers(ctx, instruction, listOf(text), localFile(ctx).isFile).single()
        val pref = Services.prefs(ctx)
        val messages =
            JSONArray()
                .put(JSONObject().put("role", "system").put("content", instruction))
                .put(JSONObject().put("role", "user").put("content", text))
        return Services.post(
                pref.getString("endpoint", "")!!,
                Services.secret(ctx, "ai-key"),
                JSONObject()
                    .put("model", pref.getString("model", ""))
                    .put("messages", messages)
                    .put("temperature", 0.1),
            )
            .getJSONArray("choices")
            .getJSONObject(0)
            .getJSONObject("message")
            .getString("content")
            .trim()
    }

    /** The English-only vision weights need a faithful rendering of each original requirement. */
    internal suspend fun visualQueries(ctx: Context, labels: List<String>): List<String?> {
        val foreign = labels.distinct().filter { s -> s.any { it.code > 127 && it.isLetter() } }
        val translated =
            if (foreign.isEmpty()) emptyMap()
            else {
                val instruction =
                    "Translate the Chinese phrase into English. Use the shortest faithful verb phrase. " +
                        "Translate only what the source says: keep its object, direction and number. Never explain the action or add typical equipment. " +
                        "Examples: 做饭 = cooking; 读报纸 = reading a newspaper; 左手拿起勺子 = picking up a spoon with the left hand. " +
                        "Return only the English phrase, without a label, quotation marks, alternatives, or the Chinese original."
                foreign.zip(localAnswers(ctx, instruction, foreign, imported = false)).toMap()
            }
        return labels.map { original ->
            val en = (translated[original] ?: original).trim().trim('"', '“', '”')
            val lower = en.lowercase()
            en.takeIf {
                it.length in 2..280 &&
                    it.any { c -> c in 'A'..'Z' || c in 'a'..'z' } &&
                    it.none { c -> c.code > 127 && c.isLetter() } &&
                    it.lines().size == 1 &&
                    ('左' !in original || "left" in lower) &&
                    ('右' !in original || "right" in lower)
            }
        }
    }

    private suspend fun localAnswers(
        ctx: Context,
        instruction: String,
        inputs: List<String>,
        imported: Boolean,
    ): List<String> =
        withContext(Dispatchers.Default) {
            HeavyInference.run {
                val file = if (imported) localFile(ctx) else Models.ensure(ctx, "language-zh")
                val maxTokens = if (imported) 2048 else 1280
                val opts =
                    LlmInference.LlmInferenceOptions.builder()
                        .setModelPath(file.absolutePath)
                        .setMaxTokens(maxTokens)
                        .setPreferredBackend(LlmInference.Backend.CPU)
                        .build()
                val options =
                    LlmInferenceSession.LlmInferenceSessionOptions.builder()
                        .setTopK(1)
                        .setTopP(1f)
                        .setTemperature(.15f)
                        .setRandomSeed(17)
                        .build()
                LlmInference.createFromOptions(ctx, opts).use { model ->
                    inputs.map { text ->
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val prompt =
                            if (imported) "$instruction\n<输入>\n$text\n</输入>\n只输出结果。"
                            else
                                "<|im_start|>system\n$instruction<|im_end|>\n<|im_start|>user\n$text<|im_end|>\n<|im_start|>assistant\n"
                        LlmInferenceSession.createFromOptions(model, options).use { session ->
                            require(session.sizeInTokens(prompt) < maxTokens - 250) {
                                "这段文字超过本机模型的上下文，请分段处理"
                            }
                            session.addQueryChunk(prompt)
                            session.generateResponse().trim()
                        }
                    }
                }
            }
        }

    suspend fun decompose(context: Context, brief: String): ProposedActions {
        val raw =
            reply(
                context,
                "把原文中的人物动作依次切成短句。每句从原文摘取，保留左右手、道具和次数，包含第一个和最后一个动作。输出一行 JSON 字符串数组。",
                brief,
            )
        return ActionDecomposition.review(brief, raw)
    }
}
