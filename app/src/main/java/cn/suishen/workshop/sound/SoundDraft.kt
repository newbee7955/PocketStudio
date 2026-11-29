package cn.suishen.workshop.sound

import cn.suishen.workshop.Work
import org.json.JSONArray
import org.json.JSONObject

internal data class SoundDraft(
    val title: String,
    val text: String = "",
    val voice: String = KokoroVoices.female.first.toString(),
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
    val language: String = "中英混合",
    val ttsModel: String = KokoroVoices.version,
) {
    val synthesisVoice: Int
        get() = if (KokoroVoices.belongsToModel(ttsModel)) {
            voice.toIntOrNull()?.takeIf(KokoroVoices::isChinese) ?: KokoroVoices.female.first
        } else KokoroVoices.female.first

    val recordedVoiceLabel: String
        get() = if (KokoroVoices.belongsToModel(ttsModel)) "Kokoro · " + KokoroVoices.label(synthesisVoice)
        else if (ttsModel == KokoroVoices.legacyVersion) "AISHELL-3 · 音色 $voice"
        else "${ttsModel.substringBefore(" · ")} · 音色 $voice"

    fun forSynthesis(text: String = this.text, speaker: Int = synthesisVoice, speed: String = this.speed) =
        copy(text = text, voice = speaker.toString(), speed = speed, ttsModel = KokoroVoices.version,
            path = "", rate = 0, duration = 0, analyzed = false)

    fun json(id: String): String = JSONObject().apply {
        put("title", title)
        put("text", if (id == "asr") cues.joinToString("\n") { it.text } else text)
        put("audioPath", path)
        put("originalAudioPath", if (id == "asr") path else originalAudioPath)
        put("language", language)
        put("modelVersion", when (id) {
            "tts" -> ttsModel
            "asr" -> "zipformer-bilingual-zh-en-2023-02-16 · sherpa-onnx 2.0.3"
            else -> "YAMNet 10c95ea3eb9a · LiteRT 1.4.2"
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
            val path = j.optString("audioPath", existing?.mediaPath ?: if (id == "tts") "" else incomingPath)
            val savedModel = j.optString("modelVersion")
            val hasRecording = id == "tts" && path.isNotBlank()
            val ttsModel = if (hasRecording) savedModel.ifBlank { KokoroVoices.legacyVersion } else KokoroVoices.version
            val voice = when {
                id != "tts" -> j.optString("voice", "10")
                hasRecording && !KokoroVoices.belongsToModel(ttsModel) -> j.optString("voice", "10")
                KokoroVoices.belongsToModel(savedModel) -> j.optInt("voice", -1).takeIf(KokoroVoices::isChinese)?.toString()
                else -> null
            }
            return SoundDraft(
                title = j.optString("title", existing?.title ?: title),
                text = j.optString("text", input.optString("text")),
                voice = voice ?: KokoroVoices.female.first.toString(), speed = j.optString("speed", "1.0"),
                ttsModel = ttsModel, path = path,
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
