package cn.suishen.workshop.sound

import cn.suishen.workshop.Work
import org.json.JSONArray
import org.json.JSONObject

internal data class SoundDraft(
    val title: String,
    val text: String = "",
    val voice: String = "10",
    val speed: String = "1.0",
    val path: String = "",
    val sourceName: String = "",
    val duration: Long = 0,
    val rate: Int = 0,
    val cues: List<SoundRules.Cue> = emptyList(),
    val events: List<SoundEvent> = emptyList(),
    val filter: String = targets.first(),
    val vibrate: Boolean = false,
    val analyzed: Boolean = false,
    val upstreamId: String = "",
    val upstreamVersion: Long = 0,
    val originalAudioPath: String = "",
    val language: String = "中英混合"
) {
    fun json(id: String): String = JSONObject().apply {
        put("title", title)
        put("text", if (id == "asr") cues.joinToString("\n") { it.text } else text)
        put("audioPath", path)
        put("originalAudioPath", if (id == "asr") path else originalAudioPath)
        put("language", language)
        put("modelVersion", when (id) {
            "tts" -> "vits-icefall-zh-aishell3 · 5511d651b784 · sherpa-onnx 2.0.3"
            "asr" -> "zipformer-bilingual-zh-en-2023-02-16 · sherpa-onnx 2.0.3"
            else -> "YAMNet 10c95ea3eb9a · MediaPipe 0.10.32"
        })
        put("sourceName", sourceName)
        put("durationMs", duration)
        put("sampleRate", rate)
        put("voice", voice)
        put("speed", speed)
        put("filter", filter)
        put("vibrate", vibrate)
        put("analyzed", analyzed)
        put("upstreamId", upstreamId)
        put("upstreamVersion", upstreamVersion)
        put("segments", JSONArray().apply {
            cues.forEach { put(JSONObject().put("startMs", it.start).put("endMs", it.end).put("text", it.text)) }
        })
        put("events", JSONArray().apply {
            events.forEach { put(JSONObject().put("timeMs", it.ms).put("label", it.label).put("score", it.score.toDouble())) }
        })
    }.toString()

    companion object {
        fun restore(id: String, saved: String?, existing: Work?, upstream: Work?): SoundDraft {
            fun obj(raw: String?) = runCatching { JSONObject(raw ?: "{}") }.getOrElse { JSONObject() }
            val j = obj(saved ?: existing?.data)
            val input = obj(upstream?.data)
            val segments = j.optJSONArray("segments") ?: JSONArray()
            val events = j.optJSONArray("events") ?: JSONArray()
            val title = when (id) { "tts" -> "台词试音"; "env" -> "声音事件记录"; else -> "片场字幕" }
            val incomingPath = input.optString("audioPath").ifBlank { upstream?.mediaPath.orEmpty() }
            return SoundDraft(
                title = j.optString("title", existing?.title ?: title),
                text = j.optString("text", input.optString("text")),
                voice = j.optString("voice", "10"), speed = j.optString("speed", "1.0"),
                path = j.optString("audioPath", existing?.mediaPath ?: if (id == "tts") "" else incomingPath),
                sourceName = j.optString("sourceName", upstream?.title.orEmpty()),
                duration = j.optLong("durationMs"), rate = j.optInt("sampleRate"),
                cues = (0 until segments.length()).mapNotNull { i -> segments.optJSONObject(i)?.let { SoundRules.Cue(it.optLong("startMs"), it.optLong("endMs"), it.optString("text")) } },
                events = (0 until events.length()).mapNotNull { i -> events.optJSONObject(i)?.let { SoundEvent(it.optLong("timeMs"), it.optString("label"), it.optDouble("score", 0.0).toFloat()) } },
                filter = j.optString("filter", targets.first()), vibrate = j.optBoolean("vibrate"),
                analyzed = j.optBoolean("analyzed"), upstreamId = j.optString("upstreamId", upstream?.id.orEmpty()),
                upstreamVersion = j.optLong("upstreamVersion", upstream?.updatedAt ?: 0),
                originalAudioPath = j.optString("originalAudioPath", input.optString("originalAudioPath", incomingPath)),
                language = j.optString("language", "中英混合")
            )
        }
    }
}
