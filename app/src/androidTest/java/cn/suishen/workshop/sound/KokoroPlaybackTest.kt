package cn.suishen.workshop.sound

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.provider.MediaStore
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import cn.suishen.workshop.MainActivity
import cn.suishen.workshop.StudioStore
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class KokoroPlaybackTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test fun chineseFemaleAndMaleVoicesPlayAndTheSavedWaveExportsIntact() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val ctx = instrument.targetContext
        val store = StudioStore.get(ctx)
        val draftKey = "sound/tts/new"
        val previous = store.draft(draftKey)
        val title = "Kokoro 试听 ${System.currentTimeMillis()}"
        val line = "镜头准备好了。你看见了吗？先向前走两步，停一下，再回头看我。"
        val testDirectory = File(ctx.noBackupFilesDir, "kokoro-qa")
        val collect = InstrumentationRegistry.getArguments().getString("collectWaves") == "true"
        val files = mutableListOf<File>()
        fun click(label: String) = app.onNodeWithText(label).performScrollTo().performClick()
        fun waitForLabel(label: String, timeout: Long = 15000) = app.waitUntil(timeout) {
            app.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
        fun record(voice: String, name: String): File {
            click("生成试音")
            waitForLabel("已生成 WAV · Kokoro · $voice · 24000 Hz", 180000)
            val data = JSONObject(store.draft(draftKey)!!)
            assertEquals(24000, data.getInt("sampleRate"))
            val file = File(data.getString("audioPath"))
            assertTrue(file.length() > 48000)
            files += file
            if (collect) {
                testDirectory.mkdirs()
                file.copyTo(File(testDirectory, name), overwrite = true)
            }
            return file
        }

        store.setDraft(draftKey, null)
        try {
            app.onNodeWithText("工具", useUnmergedTree = true).performClick()
            app.onNode(hasSetTextAction()).performTextReplacement("台词试音")
            app.onNode(hasText("台词试音") and hasClickAction() and !hasSetTextAction()).performScrollTo().performClick()
            app.onNodeWithText("作品名称").performScrollTo().performTextReplacement(title)
            app.onNodeWithText("台词").performScrollTo().performTextReplacement(line)
            app.onNodeWithText("选择音色 · 女声 01").assertExists()
            val female = record("女声 01", "female.wav")
            click("试听台词")
            waitForLabel("停止试听")
            click("停止试听")
            click("男声")
            app.onNodeWithText("选择音色 · 男声 01").assertExists()
            val male = record("男声 01", "male.wav")
            assertFalse(female.readBytes().contentEquals(male.readBytes()))
            click("保存作品")
            waitForLabel("作品详情")
            val saved = runBlocking {
                val id = store.works.first().single { it.title == title }.id
                store.watch(id).first()!!
            }
            val data = JSONObject(saved.data)
            assertEquals("58", data.getString("voice"))
            assertEquals(24000, data.getInt("sampleRate"))
            assertTrue(data.getString("modelVersion").startsWith("kokoro-int8-multi-lang-v1_1"))

            val resolver = ctx.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "$title.wav")
                put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav")
            })!!
            try {
                val create = IntentFilter(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    addDataType("audio/wav")
                }
                val monitor = instrument.addMonitor(create, Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri)), true)
                try {
                    click("导出作品")
                    waitForLabel("已导出")
                    assertTrue(monitor.hits > 0)
                    assertArrayEquals(male.readBytes(), resolver.openInputStream(uri)!!.use { it.readBytes() })
                } finally { instrument.removeMonitor(monitor) }
            } finally { resolver.delete(uri, null, null) }
        } finally {
            runBlocking { store.works.first().find { it.title == title }?.let { store.removeWork(it) } }
            files.forEach { it.delete() }
            store.setDraft(draftKey, previous)
        }
    }
}
