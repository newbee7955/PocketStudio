package cn.suishen.workshop.motion

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RehearsalMediaTest {
    @Test
    fun importedDemoRunsModelsAndNeverBorrowsTheBundledAnnotations() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("motion-import-", ".webm", context.cacheDir)
        try {
            context.assets.open("demo/desk.webm").use { input ->
                file.outputStream().use(input::copyTo)
            }
            val labels = listOf("坐下", "拿杯", "放杯", "起身", "转圈")
            val report = analyzeDeskVideo(context, file, "import", labels) { _, _ -> }
            assertEquals("import", report.source)
            assertTrue(report.duration > 11000)
            assertEquals(3, report.models.size)
            assertTrue(report.models.values.all { it.matches(Regex("[0-9a-f]{64}")) })
            assertEquals((report.duration + SAMPLE_MS - 1) / SAMPLE_MS, report.sampleCount.toLong())
            assertTrue(report.decodedCount > 1)
            assertFalse(report.rows.any { "示例" in it.auto.evidence })
            assertEquals(Status.UNSUPPORTED, report.rows.last().auto.status)
            val annotated = align(labels, demoEvents(), report.duration, Coverage(1.0, 1.0))
            assertNotEquals(annotated[0].auto, report.rows[0].auto)
        } finally {
            file.delete()
        }
    }

    @Test
    fun emptyVideoHasRecoverableReadError() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("motion-empty-", ".mp4", context.cacheDir)
        try {
            try {
                videoDuration(file)
                fail("Expected empty video rejection")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message.orEmpty().contains("为空"))
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun sparseVariableRateVideoDecodesEachSourceFrameOnce() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("sparse-motion-", ".webm", ctx.cacheDir)
        val pts = longArrayOf(0, 120_000, 721_000, 2_100_000, 2_670_000)
        try {
            // Retimestamp five consecutive VP8 packets from the bundled movie.
            val extractor = android.media.MediaExtractor()
            val muxer =
                android.media.MediaMuxer(
                    file.absolutePath,
                    android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM,
                )
            try {
                ctx.assets.openFd("demo/desk.webm").use { input ->
                    extractor.setDataSource(input.fileDescriptor, input.startOffset, input.length)
                }
                extractor.selectTrack(0)
                val track = muxer.addTrack(extractor.getTrackFormat(0))
                muxer.start()
                val buffer = java.nio.ByteBuffer.allocateDirect(1 shl 20)
                for (t in pts) {
                    buffer.clear()
                    val bytes = extractor.readSampleData(buffer, 0)
                    check(bytes > 0)
                    val info =
                        android.media.MediaCodec.BufferInfo().apply {
                            set(
                                0,
                                bytes,
                                t,
                                extractor.sampleFlags and
                                    android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME,
                            )
                        }
                    muxer.writeSampleData(track, buffer, info)
                    extractor.advance()
                }
                muxer.stop()
            } finally {
                extractor.release()
                muxer.release()
            }
            val a = analyzeVideo(ctx, file, "import", listOf("坐下")) { _, _ -> }
            assertTrue(a.duration >= 2400)
            val expected =
                samplePresentationUs(a.duration) { target ->
                        pts.minBy { kotlin.math.abs(it - target) }
                    }
                    .toList()
            assertEquals(expected.size, a.sampleCount)
            assertEquals(a.sampleCount, a.decodedCount)
            assertTrue(a.decodedCount <= pts.size)
            assertEquals("source-pts", a.frameTiming)
        } finally {
            file.delete()
        }
    }
}
