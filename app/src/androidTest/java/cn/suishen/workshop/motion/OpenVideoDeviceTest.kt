package cn.suishen.workshop.motion

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cn.suishen.workshop.Services
import cn.suishen.workshop.StudioStore
import cn.suishen.workshop.VideoFrames
import cn.suishen.workshop.Work
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OpenVideoDeviceTest {
    @get:Rule val app = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    private val ctx
        get() = instrumentation.targetContext

    private fun qa(name: String) = File(ctx.noBackupFilesDir, "rehearsal-qa/$name")

    private fun stepReport(name: String, session: MotionSession) {
        val file = qa(name)
        file.parentFile?.mkdirs()
        file.writeText(session.encode(false))
        val result = session.analysis!!
        val times = VideoFrames.from(File(session.path!!))
        result.rows.forEach { row ->
            val trace = requireNotNull(row.auto.trace)
            for (w in trace.windows) for (pts in w.frames) {
                assertTrue(pts >= 0 && pts < result.duration)
                assertTrue(kotlin.math.abs(times.closestUs(pts * 1000) / 1000 - pts) <= 1)
            }
            if (row.auto.status in listOf(Status.DONE, Status.ORDER)) {
                assertTrue(row.auto.end!! > row.auto.start!!)
                assertTrue(trace.windows.any { row.auto.start in it.frames })
                assertTrue(trace.windows.any { row.auto.end in it.frames })
            }
        }
    }

    private fun screenshot(name: String) {
        app.waitForIdle()
        val area =
            if (name.endsWith("replay.png")) {
                app.onNode(
                        SemanticsMatcher.expectValue(
                            androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
                            "录像画面已显示",
                        )
                    )
                    .fetchSemanticsNode()
                    .boundsInWindow
            } else null
        // A decoder first-frame callback can precede composition. Confirm that the actor's
        // colorful recording is actually visible on screen, including after switching steps.
        app.waitUntil(15000) {
            val image = instrumentation.uiAutomation.takeScreenshot() ?: return@waitUntil false
            try {
                if (area != null) {
                    var colored = 0
                    for (x in 2..8) for (y in 2..8) {
                        val pixel =
                            image.getPixel(
                                (area.left + x * area.width / 10)
                                    .toInt()
                                    .coerceIn(0, image.width - 1),
                                (area.top + y * area.height / 10)
                                    .toInt()
                                    .coerceIn(0, image.height - 1),
                            )
                        val rgb =
                            listOf(
                                android.graphics.Color.red(pixel),
                                android.graphics.Color.green(pixel),
                                android.graphics.Color.blue(pixel),
                            )
                        if (rgb.max() - rgb.min() > 16) colored++
                    }
                    if (colored < 5) return@waitUntil false
                }
                qa(name).outputStream().use {
                    image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
            } finally {
                image.recycle()
            }
        }
    }

    @Test
    fun localModelReadsBeyondAnyDeskRule() = runBlocking {
        val file = qa("tennis-short.mp4")
        assumeTrue("Requires the optional real tennis fixture", file.isFile)
        if (InstrumentationRegistry.getArguments().getString("coldVlm") == "true") {
            val pack = cn.suishen.workshop.Models.list(ctx).single { it.id == "video-vlm" }
            check(pack.bundled)
            cn.suishen.workshop.Models.remove(ctx, pack)
        }
        val labels = listOf("打网球", "在做蛋糕")
        val report = analyzeVideo(ctx, file, "import", labels) { _, _ -> }
        val s =
            MotionSession(
                brief = labels.joinToString("，"),
                labels = labels,
                source = "import",
                path = file.path,
                analysis = report,
            )
        stepReport("local-result.json", s)
        assertEquals(Status.DONE, report.rows[0].auto.status)
        assertNotEquals(Status.DONE, report.rows[1].auto.status)
    }

    @Test
    fun actualFloorExerciseLocalizesTheMovementAndLeavesTheMissingArmStepWithoutAnOccurrence() =
        runBlocking {
            val file = File.createTempFile("floor-", ".mp4", ctx.cacheDir)
            try {
                instrumentation.context.assets.open("openmotion/clip02.mp4").use { input ->
                    file.outputStream().use(input::copyTo)
                }
                val labels = listOf("左手举过头顶", "双手撑地将双腿向后蹬直")
                val a = analyzeVideo(ctx, file, "import", labels) { _, _ -> }
                stepReport(
                    "floor-result.json",
                    MotionSession(
                        labels = labels,
                        source = "import",
                        path = file.path,
                        analysis = a,
                    ),
                )
                assertEquals(Status.MISSING, a.rows[0].auto.status)
                assertNull(a.rows[0].auto.start)
                assertEquals(Status.DONE, a.rows[1].auto.status)
                assertTrue(
                    a.rows[1].auto.start!! in 300L..1100L && a.rows[1].auto.end!! in 1100L..1700L
                )
            } finally {
                file.delete()
            }
        }

    @Test
    fun obscuredFootageCannotProveACustomTask() = runBlocking {
        val file = File.createTempFile("obscured-", ".mp4", ctx.cacheDir)
        try {
            instrumentation.context.assets.open("openmotion/clip03.mp4").use { input ->
                file.outputStream().use(input::copyTo)
            }
            val labels = listOf("A person playing tennis")
            val report = analyzeVideo(ctx, file, "import", labels) { _, _ -> }
            stepReport(
                "obscured-result.json",
                MotionSession(
                    labels = labels,
                    source = "import",
                    path = file.path,
                    analysis = report,
                ),
            )
            assertEquals(Status.UNCERTAIN, report.rows.single().auto.status)
        } finally {
            file.delete()
        }
    }

    @Test
    fun newChineseBriefCanBeReviewedOfflineFromEachStep() {
        val store = StudioStore.get(ctx)
        val oldDraft = store.draft("rehearsal")
        store.setDraft("rehearsal", null)
        var path: String? = null
        try {
            app.setContent { MaterialTheme { RehearsalScreen(store, null, null, {}, {}) } }
            fun click(s: String) = app.onNodeWithText(s).performScrollTo().performClick()
            val labels = listOf("左手举过头顶", "双手撑地将双腿向后蹬直")
            app.onNodeWithText("动作台本").performTextReplacement(labels.joinToString("，然后"))
            click("下一步 · 选择录像")
            click("使用真人动作示例")
            app.waitUntil(15000) {
                app.onAllNodesWithText("开始逐步分析").fetchSemanticsNodes().isNotEmpty()
            }
            click("开始逐步分析")
            app.waitUntil(120000) {
                store.draft("rehearsal")?.let { MotionSession.decode(it).stage } == "review"
            }
            val s = MotionSession.decode(store.draft("rehearsal")!!)
            path = s.path
            stepReport("offline-flow.json", s)
            assertEquals(listOf(Status.DONE, Status.DONE), s.analysis!!.rows.map { it.auto.status })
            screenshot("offline-review.png")
            labels.forEachIndexed { i, label ->
                click("${i+1}. $label")
                app.onNodeWithText("步骤范围  ", substring = true).assertExists()
                app.waitUntil(20000) {
                    app.onAllNodes(
                            SemanticsMatcher.expectValue(
                                androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
                                "录像画面已显示",
                            )
                        )
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                if (i == 1) screenshot("offline-replay.png")
                click("返回分析结果")
            }
        } finally {
            store.setDraft("rehearsal", oldDraft)
            path?.let { File(it).delete() }
        }
    }

    private fun withTestVision(block: () -> Unit) {
        // Opt in with instrumentation -e visionQa true and a local test certificate. Production TLS
        // and the user confirmation path are exercised; test trust exists only in this test
        // process.
        assumeTrue(
            "Requires the loopback vision QA server",
            InstrumentationRegistry.getArguments().getString("visionQa") == "true",
        )
        val originalSocketFactory = HttpsURLConnection.getDefaultSSLSocketFactory()
        val cert =
            qa("qa.crt").inputStream().use {
                CertificateFactory.getInstance("X.509").generateCertificate(it)
            }
        val keys =
            KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null)
                setCertificateEntry("test", cert)
            }
        val tm =
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(keys)
            }
        HttpsURLConnection.setDefaultSSLSocketFactory(
            SSLContext.getInstance("TLS").apply { init(null, tm.trustManagers, null) }.socketFactory
        )
        val p = Services.prefs(ctx)
        val settings =
            listOf("vision-endpoint", "vision-model", "vision-key").associateWith {
                p.getString(it, null)
            }
        try {
            p.edit()
                .putString("vision-endpoint", "https://localhost:8843/v1/chat/completions")
                .putString("vision-model", "qwen3-vl-2b-instruct")
                .remove("vision-key")
                .commit()
            block()
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(originalSocketFactory)
            p.edit().also { e -> settings.forEach { (k, v) -> e.putString(k, v) } }.commit()
        }
    }

    @Test
    fun remoteVisionReturnsARealNonTemplateMatch() = withTestVision {
        val file = qa("tennis-short.mp4")
        assumeTrue(file.isFile)
        val labels = listOf("手持网球拍", "抱着一只猫")
        val a = runBlocking {
            analyzeVideo(ctx, file, "import", labels, VisionEndpoint.configured(ctx)!!) { _, _ -> }
        }
        stepReport(
            "remote-open-result.json",
            MotionSession(labels = labels, source = "import", path = file.path, analysis = a),
        )
        assertTrue(a.rows.all { it.auto.trace!!.engine.startsWith("视觉服务") })
        assertEquals(Status.DONE, a.rows[0].auto.status)
        assertNotEquals(Status.DONE, a.rows[1].auto.status)
    }

    @Test
    fun customBriefThroughRemoteAnalysisReplayAndReopening() = withTestVision {
        val store = StudioStore.get(ctx)
        val oldDraft = store.draft("rehearsal")
        var saved: Work? = null
        var takePath: String? = null
        val labels = listOf("左手举过头顶", "双手撑地将双腿向后蹬直", "抱着一只猫")
        try {
            store.setDraft("rehearsal", null)
            app.setContent {
                var opened by remember { mutableStateOf<Work?>(null) }
                key(opened?.id) {
                    MaterialTheme {
                        RehearsalScreen(store, opened, null, {}) { w ->
                            saved = w
                            opened = w
                        }
                    }
                }
            }
            fun click(s: String) = app.onNodeWithText(s).performScrollTo().performClick()
            app.onNodeWithText("动作台本").performTextReplacement(labels.joinToString("，然后"))
            click("下一步 · 选择录像")
            click("使用真人动作示例")
            app.waitUntil(12000) {
                app.onAllNodesWithText("开始逐步分析").fetchSemanticsNodes().isNotEmpty()
            }
            click("视觉服务")
            click("开始逐步分析")
            app.onNodeWithText("发送本次排练的采样画面？").assertExists()
            app.onNodeWithText("发送画面并分析").performClick()
            app.waitUntil(420000) {
                val draft = store.draft("rehearsal")
                draft != null && MotionSession.decode(draft).stage == "review"
            }
            val session = MotionSession.decode(store.draft("rehearsal")!!)
            takePath = session.path
            assertEquals(labels, session.labels)
            stepReport("remote-result.json", session)
            screenshot("custom-review.png")
            for ((i, label) in labels.withIndex()) {
                click("${i+1}. $label")
                app.onNodeWithText("第 ${i+1} 步 · $label").assertExists()
                val matched = session.analysis!!.rows[i].auto.start != null
                app.onNodeWithText(if (matched) "步骤范围  " else "已检查片段  ", substring = true)
                    .assertExists()
                app.waitUntil(20000) {
                    app.onAllNodes(
                            SemanticsMatcher.expectValue(
                                androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
                                "录像画面已显示",
                            )
                        )
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                if (i == 0) screenshot("custom-replay.png")
                click("返回分析结果")
            }
            click("保存排练")
            app.waitUntil(12000) { saved != null }
            click("1. ${labels[0]}")
            assertEquals(session.analysis, MotionSession.decode(saved!!.data).analysis)
            assertTrue(session.analysis!!.rows.take(2).any { it.auto.status == Status.DONE })
            assertNotEquals(Status.DONE, session.analysis!!.rows.last().auto.status)
        } finally {
            store.setDraft("rehearsal", oldDraft)
            saved?.let {
                store.setDraft("rehearsal/${it.id}", null)
                runBlocking { store.dao.deleteWork(it.id) }
            }
            takePath?.let { File(it).delete() }
        }
    }
}
