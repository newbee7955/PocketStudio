package cn.suishen.workshop.sound

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.graphics.BitmapFactory
import cn.suishen.workshop.Models
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import cn.suishen.workshop.StudioStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class SoundModelsTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private suspend fun sample() = StudioStore.get(ctx).sample("demo/read.wav", "wav")

    @Test fun shippedReadingProducesTimedMandarinCaptions() = runBlocking {
        val file = sample()
        try {
            val result = transcribe(ctx, file)
            assertTrue(result.cues.size >= 2)
            val joined = result.cues.joinToString("") { it.text }
            assertTrue(joined, joined.contains("镜头") && joined.contains("开拍"))
            assertTrue(result.cues.last().end <= result.duration)
            assertTrue(result.cues.first().end <= result.cues[1].start)
        } finally { file.delete() }
    }

    @Test fun shippedReadingTriggersSpeechAtMeasuredTime() = runBlocking {
        val file = sample()
        val events = mutableListOf<SoundEvent>()
        try {
            classifyFile(ctx, file, "全部声音") { events.add(it) }
            assertTrue(events.toString(), events.any { it.label == "Speech" && it.score >= 0.3f && it.ms in 0..5520 })
        } finally { file.delete() }
    }

    @Test fun speechClassificationWorksAfterVisionGraphRunsInSameProcess() = runBlocking {
        val bitmap = ctx.assets.open("demo/coffee.png").use { BitmapFactory.decodeStream(it) }
        try {
            ObjectDetector.createFromFile(ctx, Models.ensure(ctx, "object")).use { detector ->
                BitmapImageBuilder(bitmap).build().use { assertTrue(detector.detect(it).detections().isNotEmpty()) }
            }
        } finally { bitmap.recycle() }
        val file = sample()
        try {
            val events = mutableListOf<SoundEvent>()
            classifyFile(ctx, file, "人声") { events.add(it) }
            assertTrue(events.toString(), events.any { it.label == "Speech" && it.score >= .3f })
        } finally { file.delete() }
    }

    @Test fun synthesizesAnAudibleChineseWaveAtNativeSampleRate() = runBlocking {
        val out = File.createTempFile("sherpa-test", ".wav", ctx.cacheDir)
        try {
            val rate = synthesize(ctx, "你好，今天开始排练。", 3, 1.0f, out)
            assertEquals(24000, rate)
            assertTrue(out.length() > 8000)
            var peak = 0f
            val samples = decodeAudio(out) { block -> block.forEach { peak = maxOf(peak, kotlin.math.abs(it)) } }
            assertTrue(samples > 8000)
            assertTrue(peak > 0.02f)
        } finally { out.delete() }
    }
}
