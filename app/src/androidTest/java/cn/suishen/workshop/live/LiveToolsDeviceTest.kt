package cn.suishen.workshop.live

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.suishen.workshop.Models
import cn.suishen.workshop.StudioStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveToolsDeviceTest {
    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun linkedModeSamplesOnItsOwnClockAndRepresentsMissingTargets() = runBlocking {
        val files = linkedModelFiles(context, true)!!
        val blank =
            Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        try {
            LiveInference(context, Models.ensure(context, "face"), "face", files).use { engine ->
                val doc = LiveDocument("face", JSONObject(), null, null).apply { linkedMode = true }
                listOf(0L, 150L, 300L).forEach { t ->
                    val observation = engine.observe(blank, t)
                    doc.capture(observation, t)
                }
                val exported = doc.snapshot()
                val events = exported.getJSONArray("events")
                assertEquals("face_upper_hands", events.getJSONObject(0).getString("mode"))
                assertFalse(events.getJSONObject(0).getBoolean("facePresent"))
                val missing = events.getJSONObject(0).getJSONObject("linked")
                assertFalse(missing.getBoolean("upperPresent"))
                assertTrue(missing.getJSONArray("upper").isNull(0))
                assertTrue(missing.getJSONArray("leftHand").isNull(0))
                assertTrue(missing.getJSONArray("rightHand").isNull(0))
                assertFalse(events.getJSONObject(1).getJSONObject("linked").getBoolean("sampled"))
                assertTrue(events.getJSONObject(2).getJSONObject("linked").getBoolean("sampled"))
            }
        } finally {
            blank.recycle()
        }
    }

    @Test
    fun emptyFrameProducesNoHandPoseGestureOrFace() = runBlocking {
        val blank =
            Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        try {
            for (tool in listOf("prompt", "draw", "squat", "face")) {
                LiveInference(context, Models.ensure(context, modelFor(tool)), tool).use { engine ->
                    val frame = engine.observe(blank, 0)
                    assertNull(frame.face)
                    assertNull(frame.tip)
                    assertNull(frame.knee)
                    assertTrue(frame.gesture.isEmpty())
                }
            }
        } finally {
            blank.recycle()
        }
    }

    @Test
    fun faceSampleExportsMeasuredWeightsAndTransform() = runBlocking {
        val doc = LiveDocument("face", JSONObject(), null, null)
        analyzeClip(context, "face", null) { frame, time, preview ->
            val face =
                requireNotNull(frame.face) { "Bundled portrait should yield a measured face" }
            doc.calibrate(face)
            doc.take++
            doc.record(face, time)
            preview?.recycle()
        }
        val store = StudioStore.get(context)
        val record = saveLive(store, null, doc.snapshot())
        try {
            val data = JSONObject(File(record.outputPath!!).readText())
            val sample = data.getJSONArray("events").getJSONObject(0)
            assertEquals(0, sample.getLong("timeMs"))
            assertEquals(16, sample.getJSONArray("headTransform").length())
            assertTrue(sample.getJSONObject("blendshapes").length() >= 50)
            assertEquals(1, data.getJSONArray("calibrations").length())
            assertEquals(record.data, store.dao.work(record.id)!!.data)
        } finally {
            store.dao.deleteWork(record.id)
            File(record.outputPath!!).delete()
        }
    }

    @Test
    fun gesturesAndTouchPathsSurviveEditingAndPngPreservesAlpha() {
        val doc = LiveDocument("draw", JSONObject(), null, null)
        doc.point(Tip(.25f, .5f), "hand")
        doc.point(Tip(.75f, .5f), "hand")
        doc.lift("hand")
        doc.point(Tip(.25f, .25f), "touch")
        doc.point(Tip(.9f, .9f), "hand")
        doc.lift("touch")
        val restored = LiveDocument("draw", doc.snapshot(), null, null)
        assertEquals(2, restored.strokes.size)
        assertEquals(1, restored.strokes.last().size)
        val file = File.createTempFile("live-draw-", ".png", context.cacheDir)
        try {
            writeDrawing(restored.snapshot(), file)
            val decoded = BitmapFactory.decodeFile(file.path)
            assertEquals(0, Color.alpha(decoded.getPixel(10, 10)))
            assertEquals(255, Color.alpha(decoded.getPixel(540, 360)))
            decoded.recycle()
        } finally {
            file.delete()
        }
    }

    @Test
    fun csvKeepsRecognitionIntervalsAndManualCorrections() {
        val doc = LiveDocument("squat", JSONObject(), null, null)
        doc.adjust(1, 400, 1200, "pose")
        doc.adjust(-1, 2000, 2000, "manual")
        val csv = squatCsv(doc.snapshot())
        assertTrue(csv.contains("400,1200,pose,1,1"))
        assertTrue(csv.contains("2000,2000,manual,-1,0"))
    }

    @Test
    fun newSetRetainsPriorCountsAndTrimKeepsOriginalTimes() {
        val squat = LiveDocument("squat", JSONObject(), null, null)
        squat.adjust(1, 200, 1500, "pose")
        squat.nextSet(2000)
        squat.adjust(1, 2800, 4000, "pose")
        assertEquals(2, squat.group)
        assertEquals(1, squat.count)
        val event = squat.snapshot().getJSONArray("events").getJSONObject(0)
        assertEquals(1, event.getInt("group"))
        val face = LiveDocument("face", JSONObject(), null, null)
        val sample = Expression(mapOf("jawOpen" to .2f), List(16) { 0f })
        listOf(20L, 110L, 250L, 380L).forEach { face.record(sample, it) }
        face.trim(1, 2)
        assertEquals(2, face.events.size)
        assertEquals(110L, face.events.first().getLong("timeMs"))
        val prompt = LiveDocument("prompt", JSONObject().put("scrollPx", 128), null, null)
        assertEquals(128, prompt.snapshot().getInt("scrollPx"))
    }
}
