package cn.suishen.workshop.sound

import android.content.Context
import cn.suishen.workshop.Models
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.DataType
import com.k2fsa.sherpa.onnx.*
import kotlinx.coroutines.*
import java.io.File
import java.util.Locale
import kotlin.math.sqrt

internal data class Transcript(val duration: Long, val cues: List<SoundRules.Cue>)
internal data class SoundEvent(val ms: Long, val label: String, val score: Float)

internal suspend fun transcribe(ctx: Context, file: File): Transcript = withContext(Dispatchers.Default) {
    val model = Models.ensure(ctx, "asr")
    fun path(name: String) = File(model, name).absolutePath
    val transducer = OnlineTransducerModelConfig(
        encoder = path("encoder-epoch-99-avg-1.int8.onnx"),
        decoder = path("decoder-epoch-99-avg-1.onnx"),
        joiner = path("joiner-epoch-99-avg-1.int8.onnx"))
    val recognizer = OnlineRecognizer(null, OnlineRecognizerConfig(
        featConfig = FeatureConfig(sampleRate = SOUND_RATE, featureDim = 80),
        modelConfig = OnlineModelConfig(transducer = transducer, tokens = path("tokens.txt"), numThreads = 2),
        enableEndpoint = false))
    try {
        val stream = recognizer.createStream()
        try {
            val job = currentCoroutineContext()
            fun drain() {
                while (recognizer.isReady(stream)) {
                    job.ensureActive()
                    recognizer.decode(stream)
                }
            }
            val frames = decodeAudio(file) { samples ->
                stream.acceptWaveform(samples, SOUND_RATE)
                drain()
            }
            stream.acceptWaveform(FloatArray(8000), SOUND_RATE)
            stream.inputFinished()
            drain()
            val result = recognizer.getResult(stream)
            val ms = frames * 1000 / SOUND_RATE
            check(result.text.isBlank() || result.tokens.size == result.timestamps.size) { "识别结果缺少词元时间码，请重试" }
            Transcript(ms, SoundRules.captions(result.tokens, result.timestamps, ms))
        } finally { stream.release() }
    } finally { recognizer.release() }
}

internal suspend fun synthesize(ctx: Context, text: String, voice: Int, speed: Float, out: File): Int = withContext(Dispatchers.Default) {
    require(text.isNotBlank()) { "请先输入台词" }
    require(KokoroVoices.isChinese(voice)) { "请选择 Kokoro 中文音色" }
    val model = Models.ensure(ctx, "tts")
    fun path(name: String) = File(model, name).absolutePath
    val config = OfflineTtsConfig(
        model = OfflineTtsModelConfig(kokoro = OfflineTtsKokoroModelConfig(
            model = path("model.int8.onnx"),
            voices = path("voices.bin"),
            tokens = path("tokens.txt"),
            lexicon = listOf("lexicon-us-en.txt", "lexicon-zh.txt").joinToString(",") { path(it) },
        ), numThreads = 2),
        ruleFsts = listOf("phone.fst", "date.fst", "number.fst").joinToString(",") { path(it) })
    val tts = OfflineTts(null, config)
    try {
        require(voice in 0 until tts.numSpeakers()) { "音色编号超出模型范围" }
        val job = currentCoroutineContext()
        val audio = tts.generateWithCallback(text, voice, speed, SynthesisCallback { job.isActive })
        job.ensureActive()
        check(audio.samples.isNotEmpty() && audio.samples.any { kotlin.math.abs(it) > .0001f }) { "没有生成有效声音，请输入中文台词" }
        check(audio.save(out.absolutePath) && out.length() > 44) { "写入 WAV 失败" }
        audio.sampleRate
    } catch (t: Throwable) { out.delete(); throw t } finally { tts.release() }
}

internal val targets = listOf("全部声音", "门铃", "敲门", "人声", "警报")
private fun matches(label: String, target: String): Boolean = when (target) {
    "门铃" -> label == "Doorbell" || label == "Ding-dong"
    "敲门" -> label == "Knock"
    "人声" -> label.contains("speech", ignoreCase = true)
    "警报" -> label.contains("alarm", ignoreCase = true) || label == "Siren"
    else -> true
}
internal fun localLabel(label: String) = when (label) {
    "Speech" -> "人声"
    "Doorbell", "Ding-dong" -> "门铃"
    "Knock" -> "敲门"
    "Alarm" -> "警报"
    "Music" -> "音乐"
    else -> label
}

private class WindowClassifier(private val model: Interpreter, private val labels: List<String>, target: String) {
    private val window = FloatArray(15600)
    private val gate = SoundRules.Gate()
    private val scores = arrayOf(FloatArray(labels.size))
    private val selected = labels.indices.filter { matches(labels[it], target) }
    private val hop = 7680
    private var used = 0
    private var startFrame = 0L
    suspend fun accept(samples: FloatArray, emit: suspend (SoundEvent) -> Unit) {
        var cursor = 0
        while (cursor < samples.size) {
            val n = minOf(window.size - used, samples.size - cursor)
            samples.copyInto(window, used, cursor, cursor + n)
            cursor += n
            used += n
            if (used == window.size) {
                currentCoroutineContext().ensureActive()
                val rms = sqrt(window.sumOf { it.toDouble() * it } / used).toFloat()
                var label = ""
                var score = 0f
                if (rms >= .0025f) {
                    model.run(window, scores)
                    val best = selected.maxByOrNull { scores[0][it] }
                    if (best != null) {
                        label = labels[best]
                        score = scores[0][best]
                    }
                }
                val ms = startFrame * 1000 / SOUND_RATE
                if (gate.detect(label, score, rms, ms)) emit(SoundEvent(ms, label, score))
                window.copyInto(window, 0, hop, window.size)
                used -= hop
                startFrame += hop
            }
        }
    }
}

private suspend fun <T> withWindowClassifier(ctx: Context, target: String, run: suspend (WindowClassifier) -> T): T {
    val file = Models.ensure(ctx, "sound")
    val labels = YamnetLabels.read(file)
    return Interpreter(file, Interpreter.Options().setNumThreads(2)).use { model ->
        val input = model.getInputTensor(0)
        val output = model.getOutputTensor(0)
        check(input.dataType() == DataType.FLOAT32 && input.shape().contentEquals(intArrayOf(15600))) { "声音模型的波形窗口不匹配" }
        check(output.dataType() == DataType.FLOAT32 && output.shape().contentEquals(intArrayOf(1, labels.size))) { "声音分类输出与内置标签不匹配" }
        run(WindowClassifier(model, labels, target))
    }
}

internal suspend fun classifyFile(ctx: Context, file: File, target: String, emit: suspend (SoundEvent) -> Unit): Long = withContext(Dispatchers.Default) {
    withWindowClassifier(ctx, target) { classifier ->
        decodeAudio(file) { block -> classifier.accept(block, emit) } * 1000 / SOUND_RATE
    }
}

internal suspend fun listen(ctx: Context, target: String, keep: () -> Boolean, onReady: suspend () -> Unit = {}, emit: suspend (SoundEvent) -> Unit): Long = withContext(Dispatchers.Default) {
    withWindowClassifier(ctx, target) { classifier ->
        var frames = 0L
        if (keep()) microphone(keep, onReady) { block ->
            frames += block.size
            classifier.accept(block, emit)
        }
        frames * 1000 / SOUND_RATE
    }
}

internal fun eventsCsv(events: List<SoundEvent>): String = buildString {
    append("time_ms,label,confidence\r\n")
    events.forEach {
        append(it.ms).append(",\"").append(it.label.replace("\"", "\"\"")).append("\",")
        append(String.format(Locale.ROOT, "%.5f", it.score)).append("\r\n")
    }
}
