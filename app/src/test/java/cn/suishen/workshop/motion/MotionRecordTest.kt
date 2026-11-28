package cn.suishen.workshop.motion

import org.junit.Assert.*
import org.junit.Test

class MotionRecordTest {
    @Test
    fun recordRestoresRawAndEditedResultsWithoutLeakingLocalPath() {
        val events = demoEvents()
        val coverage = Coverage(1.0, 1.0)
        val rows =
            align(listOf("放杯"), events, 13000, coverage).map {
                it.reviewed(Status.DONE, 6000, 8200, 13000)
            }
        val report = Analysis("demo", 13000, events, coverage, rows, emptyMap(), 0, 0)
        val doc =
            MotionSession(
                title = "桌边",
                brief = "放杯",
                labels = listOf("放杯"),
                path = "/private/desk.webm",
                analysis = report,
                stage = "review",
            )
        val json = doc.encode(false)
        assertFalse(json.contains("/private/"))
        assertEquals(doc, MotionSession.decode(doc.encode(true)))
        assertEquals(report, MotionSession.decode(json).analysis)
    }

    @Test
    fun manualOnlyReportDoesNotClaimAModelWasRun() {
        val a =
            Analysis("import", 1300, emptyList(), Coverage(0.0, 0.0), emptyList(), emptyMap(), 0, 0)
        val data = org.json.JSONObject(MotionSession(source = "import", analysis = a).encode(false))
        assertEquals("manual-review", data.getString("method"))
        assertEquals(0L, data.getLong("sampleIntervalMs"))
    }

    @Test
    fun reopenedLinkedBriefRetainsEditsAndDifferentBriefStartsNew() {
        val linked = startSession(null, null, "请起身")
        val edited = linked.copy(brief = "先起身，再拿杯", labels = listOf("起身", "拿杯"))
        val restored = startSession(MotionSession.decode(edited.encode(true)), null, "请起身")
        assertEquals(edited, restored)
        val other = startSession(restored, null, "请坐下")
        assertEquals(listOf("坐下"), other.labels)
    }

    @Test
    fun retryingSaveUsesTheSameIdAndCreationTime() {
        val first = MotionSession().identified()
        assertNotNull(first.recordId)
        assertNotNull(first.createdAt)
        assertEquals(first, MotionSession.decode(first.encode(true)).identified())
    }

    @Test
    fun failedOrInterruptedReplacementPreservesExistingTakeAndItsIdentity() {
        val dir = java.nio.file.Files.createTempDirectory("motion-pending").toFile()
        val old = java.io.File(dir, "old.mp4").apply { writeText("original") }
        val candidate = java.io.File(dir, "candidate.mp4").apply { writeText("partial") }
        try {
            val previous =
                MotionSession(
                    source = "import",
                    path = old.absolutePath,
                    recordId = "saved",
                    createdAt = 12,
                )
            val pending = previous.beginCapture(candidate)
            assertEquals(old.absolutePath, pending.path)
            assertEquals("saved", pending.recordId)
            assertFalse(pending.encode(false).contains(candidate.absolutePath))
            val restored = MotionSession.decode(pending.encode(true))
            assertEquals(previous, restored.abandonCapture(candidate, dir))
            assertFalse(candidate.exists())
            assertEquals("original", old.readText())
            val corrupt = previous.copy(pendingPath = old.absolutePath)
            assertEquals(previous, corrupt.abandonCapture(old, dir))
            assertEquals("original", old.readText())
        } finally {
            candidate.delete()
            old.delete()
            dir.delete()
        }
    }

    @Test
    fun staleCompletionCannotReplaceALaterRecordingAndSuccessStartsANewTake() {
        val original =
            MotionSession(
                path = "/private/old.mp4",
                source = "import",
                recordId = "saved",
                createdAt = 12,
            )
        val first = java.io.File("/private/first.mp4")
        val second = java.io.File("/private/second.mp4")
        val pending = original.beginCapture(first).beginCapture(second)
        assertEquals(pending, pending.acceptCapture(first))
        val result = pending.acceptCapture(second)
        assertEquals("camera", result.source)
        assertEquals(second.absolutePath, result.path)
        assertNull(result.pendingPath)
        assertNull(result.recordId)
        assertNull(result.createdAt)
    }
}
