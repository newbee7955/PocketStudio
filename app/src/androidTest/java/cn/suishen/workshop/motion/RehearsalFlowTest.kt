package cn.suishen.workshop.motion

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import cn.suishen.workshop.StudioStore
import cn.suishen.workshop.Work
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RehearsalFlowTest {
    @get:Rule val app = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun demoReviewSavesOriginalAndManualTimesThenReopensTheVideo() {
        val store = StudioStore.get(app.activity)
        val oldDraft = store.draft("rehearsal")
        var saved: Work? = null
        store.setDraft("rehearsal", null)
        try {
            app.setContent {
                var opened by remember { mutableStateOf<Work?>(null) }
                key(opened?.id) {
                    MaterialTheme {
                        RehearsalScreen(
                            store,
                            opened,
                            "放下杯子",
                            {},
                            {
                                saved = it
                                opened = it
                            },
                        )
                    }
                }
            }
            fun click(label: String) = app.onNodeWithText(label).performScrollTo().performClick()
            click("下一步 · 选择录像")
            click("使用示例录像")
            app.waitUntil(15000) {
                app.onAllNodesWithText("1. 放下杯子").fetchSemanticsNodes().isNotEmpty()
            }
            click("1. 放下杯子")
            app.onNodeWithText("步骤范围", substring = true).assertExists()
            click("修改判断与时间")
            app.onNodeWithText("已完成").performClick()
            app.onNodeWithText("开始时间（毫秒）").performTextReplacement("6200")
            app.onNodeWithText("结束时间（毫秒）").performTextReplacement("8310")
            app.onNodeWithText("应用复核").performClick()
            app.onNodeWithText("人工复核 · 已完成", substring = true).assertExists()
            click("返回分析结果")
            click("保存排练")
            app.waitUntil(10000) { saved != null }
            val persisted = runBlocking { store.dao.work(saved!!.id)!! }
            val session = MotionSession.decode(persisted.data)
            val row = session.analysis!!.rows.single()
            assertEquals(Status.UNCERTAIN, row.auto.status)
            assertEquals(6520L, row.auto.start)
            assertEquals(8500L, row.auto.end)
            assertEquals(Status.DONE, row.manual!!.status)
            assertEquals(6200L, row.manual.start)
            assertEquals(8310L, row.manual.end)
            assertTrue(File(persisted.mediaPath!!).length() > 0)
            click("1. 放下杯子")
            app.onNodeWithText("原始判断 · 待核对", substring = true).assertExists()
            app.onNodeWithText("人工复核 · 已完成", substring = true).assertExists()
            click("看全片")
            app.onNodeWithText("全片  00:00.000", substring = true).assertExists()
        } finally {
            store.setDraft("rehearsal", oldDraft)
            saved?.let { w ->
                store.setDraft("rehearsal/${w.id}", null)
                runBlocking { store.dao.deleteWork(w.id) }
                w.mediaPath?.let { File(it).delete() }
            }
        }
    }

    @Test
    fun cameraRecordingUsesUserStartAndStopAndProducesPlayableFrames() {
        val context = app.activity.applicationContext
        org.junit.Assume.assumeTrue(
            context.packageManager.hasSystemFeature(
                android.content.pm.PackageManager.FEATURE_CAMERA_ANY
            )
        )
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .uiAutomation
            .grantRuntimePermission(context.packageName, android.Manifest.permission.CAMERA)
        val store = StudioStore.get(context)
        val oldDraft = store.draft("rehearsal")
        val original = store.newFile("webm")
        context.assets.open("demo/desk.webm").use { input ->
            original.outputStream().use(input::copyTo)
        }
        val before =
            MotionSession(
                brief = "坐下",
                labels = listOf("坐下"),
                source = "import",
                path = original.absolutePath,
                recordId = "previous-recording",
                createdAt = 100,
                linkedBrief = "坐下",
            )
        store.setDraft("rehearsal", before.encode(true))
        var output: File? = null
        try {
            app.setContent { MaterialTheme { RehearsalScreen(store, null, "坐下", {}, {}) } }
            fun click(label: String) = app.onNodeWithText(label).performScrollTo().performClick()
            click("下一步 · 选择录像")
            app.onNodeWithText("用系统相机").assertDoesNotExist()
            click("用相机录制")
            app.waitUntil(25000) {
                app.onAllNodes(hasText("开始录制") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            click("开始录制")
            app.waitUntil(25000) {
                app.onAllNodesWithText("正在录制  00:01.", substring = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            val during = MotionSession.decode(store.draft("rehearsal")!!)
            assertEquals(original.absolutePath, during.path)
            assertEquals("previous-recording", during.recordId)
            assertNotNull(during.pendingPath)
            click("结束录制")
            app.waitUntil(15000) {
                app.onAllNodesWithText("已拍摄录像").fetchSemanticsNodes().isNotEmpty()
            }
            val session = MotionSession.decode(store.draft("rehearsal")!!)
            assertEquals("camera", session.source)
            assertEquals(during.pendingPath, session.path)
            assertNull(session.pendingPath)
            assertNull(session.recordId)
            assertTrue(original.isFile)
            output = File(session.path!!)
            assertTrue(runBlocking { videoDuration(output) } >= 900L)
            val tracks = android.media.MediaExtractor()
            try {
                tracks.setDataSource(output.absolutePath)
                assertEquals(1, tracks.trackCount)
                assertTrue(
                    tracks
                        .getTrackFormat(0)
                        .getString(android.media.MediaFormat.KEY_MIME)!!
                        .startsWith("video/")
                )
            } finally {
                tracks.release()
            }
            click("开始逐步分析")
            app.waitUntil(40000) {
                app.onAllNodesWithText("1. 坐下").fetchSemanticsNodes().isNotEmpty()
            }
            val analyzed = MotionSession.decode(store.draft("rehearsal")!!).analysis!!
            assertTrue(analyzed.decodedCount >= 2)
            assertEquals(3, analyzed.models.size)
        } finally {
            store.setDraft("rehearsal", oldDraft)
            output?.delete()
            original.delete()
        }
    }

    @Test
    fun reopeningAfterInterruptedCaptureKeepsThePriorPlayableFile() {
        val store = StudioStore.get(app.activity)
        val oldDraft = store.draft("rehearsal")
        val original = store.newFile("webm")
        val partial = store.newFile("mp4")
        val previous =
            MotionSession(
                brief = "坐下",
                labels = listOf("坐下"),
                source = "import",
                path = original.absolutePath,
                stage = "source",
                recordId = "saved-take",
                createdAt = 28,
            )
        try {
            app.activity.assets.open("demo/desk.webm").use { input ->
                original.outputStream().use(input::copyTo)
            }
            partial.writeBytes(byteArrayOf(0, 0, 1))
            store.setDraft("rehearsal", previous.beginCapture(partial).encode(true))
            app.setContent { MaterialTheme { RehearsalScreen(store, null, null, {}, {}) } }
            app.onNodeWithText("已导入录像").assertExists()
            assertEquals(previous, MotionSession.decode(store.draft("rehearsal")!!))
            assertFalse(partial.exists())
            assertTrue(runBlocking { videoDuration(original) } > 0)
        } finally {
            store.setDraft("rehearsal", oldDraft)
            original.delete()
            partial.delete()
        }
    }
}
