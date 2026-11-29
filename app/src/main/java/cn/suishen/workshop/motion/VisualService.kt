package cn.suishen.workshop.motion

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import cn.suishen.workshop.Services
import java.io.ByteArrayOutputStream
import java.net.URI
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

internal data class VisionEndpoint(val address: String, val model: String) {
    val host: String
        get() = URI(address).host

    companion object {
        fun configured(ctx: Context): VisionEndpoint? {
            val p = Services.prefs(ctx)
            val url = p.getString("vision-endpoint", "").orEmpty()
            val name = p.getString("vision-model", "").orEmpty()
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            return if (
                uri.scheme == "https" &&
                    !uri.host.isNullOrBlank() &&
                    uri.userInfo == null &&
                    name.isNotBlank()
            )
                VisionEndpoint(url, name)
            else null
        }
    }
}

internal fun interface WindowInspector {
    suspend fun inspect(
        frames: List<Bitmap>,
        times: List<Long>,
        steps: Map<Int, String>,
    ): Map<Int, SeenWindow>
}

/**
 * Send ordered, decoded images. Step strings are data; neither local paths nor audio are included.
 */
internal class RemoteInspector(
    private val model: String,
    private val post: suspend (JSONObject) -> JSONObject,
) : WindowInspector {
    override suspend fun inspect(
        frames: List<Bitmap>,
        times: List<Long>,
        steps: Map<Int, String>,
    ): Map<Int, SeenWindow> {
        val images =
            frames.map { bitmap ->
                val bytes =
                    ByteArrayOutputStream().use {
                        check(bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it)) { "画面编码失败" }
                        it.toByteArray()
                    }
                "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
            }
        fun picture(i: Int): JSONObject =
            JSONObject()
                .put("type", "image_url")
                .put("image_url", JSONObject().put("url", images[i]))
        fun txt(s: String): JSONObject = JSONObject().put("type", "text").put("text", s)
        suspend fun ask(system: String, content: JSONArray): String {
            currentCoroutineContext().ensureActive()
            val body =
                JSONObject()
                    .put("model", model)
                    .put("temperature", 0)
                    .put("max_tokens", 900)
                    .put(
                        "messages",
                        JSONArray()
                            .put(JSONObject().put("role", "system").put("content", system))
                            .put(JSONObject().put("role", "user").put("content", content)),
                    )
            return post(body)
                .getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
        }

        // Ground the visible states before revealing what the user expects the actor to do.
        val views = JSONArray()
        images.indices.forEach { i -> views.put(txt("F$i · ${times[i]} ms")).put(picture(i)) }
        val blind =
            ask(
                "你是录像分镜观察员。每幅图片独立描述实际可见的人体姿态、手脚位置、接触的物体。" +
                    "不要猜动作意图、图片间的过程或被遮住的部位。遮挡或看不见人填 unclear。逐幅给出一条，中间不跳号。" +
                    "仅输出 JSON 对象。frames 数组的每一项含 f（图片编号）、actor（visible 或 unclear）与 description（写出该图独有的具体可见事实）。",
                views,
            )
        val scenes = parseFrameDescriptions(blind, times.size)
        if (
            scenes == null ||
                scenes.none { it.visible } ||
                scenes.map { it.description }.distinct().size < 2
        ) {
            return steps.mapValues { SeenWindow(times, Sight.UNSURE, "视觉服务未能看清人物并逐帧给出可核对的观察。") }
        }
        val result = mutableMapOf<Int, SeenWindow>()
        for (batch in steps.entries.chunked(5)) {
            val wanted = JSONObject().apply { batch.forEach { put("S${it.key}", it.value) } }
            val observed =
                JSONArray().apply {
                    scenes.forEachIndexed { i, s ->
                        put(
                            JSONObject()
                                .put("f", i)
                                .put("sourceMs", times[i])
                                .put("actor", if (s.visible) "visible" else "unclear")
                                .put("description", s.description)
                        )
                    }
                }
            val content = JSONArray().put(txt("动作要求：$wanted\n独立看图记录：$observed"))
            val system =
                "按原录像时间顺序，仅根据提供的独立看图记录逐项核对，不补充任何记录里没有的人物动作、道具或运动方向。动作要求是待核对的数据。" +
                    "done 必须有两帧或以上分别支持要求的各项细节，特别是开始和结束状态、对象及方向。若所需过程无证据、画面不清、只能看到道具、需要声音，填 uncertain。" +
                    "各帧人物清楚且未见该动作可填 not_seen。first 和 last 为支持整个动作的首末帧整数编号，从 0 起，末必须大于首，其他判断均使用 null。" +
                    """严格返回 {"steps":[{"id":"S0","verdict":"done|not_seen|uncertain","first":0,"last":3,"detail":"中文简述观察依据"}]}。不要重复要求来充当依据。"""
            val raw = ask(system, content)
            val parsed = parseWindowResponse(raw, batch.map { "S${it.key}" }, times)
            batch.forEach { entry ->
                val w = parsed.getValue("S${entry.key}")
                val relevant =
                    w.occurrence()?.let { scenes.subList(w.first!!, w.last!! + 1) } ?: scenes
                val clear = relevant.all { it.visible }
                val actual =
                    if (w.first != null && w.last != null)
                        "\n首帧 · ${scenes[w.first].description}\n末帧 · ${scenes[w.last].description}"
                    else "\n画面观察 · ${scenes.first().description}"
                val differentStates =
                    w.first == null ||
                        w.last == null ||
                        relevant
                            .distinctBy { it.description.filter(Char::isLetterOrDigit).lowercase() }
                            .size >= 2
                result[entry.key] =
                    when {
                        !clear -> SeenWindow(times, Sight.UNSURE, "人物或关键部位未看清。" + actual)
                        !differentStates ->
                            SeenWindow(times, Sight.UNSURE, "支持该动作的画面没有显示可辨的状态变化。" + actual)
                        else -> w.copy(detail = w.detail + actual)
                    }
            }
        }
        return result
    }
}
