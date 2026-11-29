package cn.suishen.workshop.motion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VisualEvidenceTest {
    private val times = listOf(100L, 980L, 1940L, 2880L)

    private fun answer(verdict: String, first: Any, last: Any, id: String = "S0") =
        JSONObject()
            .put("id", id)
            .put("verdict", verdict)
            .put("first", first)
            .put("last", last)
            .put("detail", "双手从体侧举过头顶")

    private fun parse(vararg rows: JSONObject) =
        parseWindowResponse(
                JSONObject().put("steps", JSONArray(rows.toList())).toString(),
                listOf("S0"),
                times,
            )
            .getValue("S0")

    @Test
    fun visualVerdictAnchorsOnlyToDecodedSourceFrames() {
        val w = parse(answer("done", 1, 3))
        val j = judgeVisual(listOf("双手举过头顶"), mapOf(0 to listOf(w)), 3000, "test").getValue(0)
        assertEquals(Status.DONE, j.status)
        assertEquals(980L, j.start)
        assertEquals(2880L, j.end)
        assertEquals(times, j.trace!!.windows.single().frames)
    }

    @Test
    fun malformedOrAmbiguousAnswersCannotCreatePositiveEvidence() {
        val good = answer("done", 0, 3)
        listOf(
                parse(good, good),
                parse(answer("done", 3, 1)),
                parse(answer("done", 1, 1)),
                parse(answer("done", 0, 4)),
                parse(answer("done", 0.5, 3)),
                parse(answer("done", 0, 3, "S5")),
                parse(answer("done", 0, 3).put("detail", "")),
            )
            .forEach { assertEquals(Sight.UNSURE, it.sight) }
    }

    @Test
    fun visualChecksKeepOriginalCountingTimingAndNegativeRequirements() {
        assertNotNull(visualLimit("把双手拍三下"))
        assertNotNull(visualLimit("保持这个姿势两秒"))
        assertNotNull(visualLimit("全程不要放下书"))
        assertNotNull(visualLimit("始终把手保持在头顶上方"))
        assertNotNull(visualLimit("clap twice"))
        assertNull(visualLimit("双手举过头顶"))
    }

    @Test
    fun rawArraysStillRequireValidIdsAndMissingNeverAcceptsMadeUpTimes() {
        val no = parse(answer("not_seen", 0, 3))
        assertEquals(Sight.UNSURE, no.sight)
        val w =
            parseWindowResponse(
                JSONArray(listOf(answer("done", 0, 2))).toString(),
                listOf("S0"),
                times,
            )
        assertEquals(Sight.YES, w.getValue("S0").sight)
        val blind =
            """{"frames":[{"f":1,"actor":"visible","description":"hands raised"},{"f":0,"actor":"unclear","description":"hands obscured"}]}"""
        assertEquals(false, parseFrameDescriptions(blind, 2)!!.first().visible)
        assertNull(parseFrameDescriptions(blind, 4))
        assertNull(parseFrameDescriptions(blind.replace("\"f\":1", "\"f\":0"), 2))
    }

    @Test
    fun visuallyDistinctShortPoseSurvivesFrameSelection() {
        val flat = Thumbnail(IntArray(1024) { -0x1000000 })
        val gesture = Thumbnail(IntArray(1024) { if (it in 200..542) -1 else -0x1000000 })
        val pts = (0L..12L).map { it * 250 to if (it == 2L) gesture else flat }
        val chosen = selectFrames(pts)
        assertEquals(4, chosen.size)
        assertTrue(500L in chosen)
        assertEquals(listOf(0L, 3000L), listOf(chosen.first(), chosen.last()))
    }

    @Test
    fun persistingAndReanalyzingTheSameTakePreservesOriginalEvidenceAndManualReview() {
        val w = parse(answer("done", 1, 3))
        val judgment = judgeVisual(listOf("举手"), mapOf(0 to listOf(w)), 3000, "model").getValue(0)
        val row = Step("举手", judgment).reviewed(Status.UNCERTAIN, 300, 2900, 3000)
        val a =
            Analysis("camera", 3000, emptyList(), Coverage(0.0, 0.0), listOf(row), emptyMap(), 4, 4)
        val s =
            MotionSession(labels = listOf("举手"), analysis = a, source = "camera", path = "take.mp4")
        assertEquals(a, MotionSession.decode(s.encode(false)).analysis)
        assertEquals(
            row,
            s.retainReviews(a.copy(rows = listOf(Step("举手", judgment)))).rows.single(),
        )
        assertNull(s.withTake(java.io.File("another.mp4"), "camera").analysis)
    }

    @Test
    fun absenceRequiresCoverageAndDoesNotInventAnOccurrence() {
        val no = parse(answer("not_seen", JSONObject.NULL, JSONObject.NULL))
        val j = judgeVisual(listOf("挥手"), mapOf(0 to listOf(no)), 3000, "test").getValue(0)
        assertEquals(Status.MISSING, j.status)
        assertNull(j.start)
        assertEquals(times, j.trace!!.windows.first().frames)
        assertEquals(
            Status.UNCERTAIN,
            judgeVisual(listOf("挥手"), mapOf(0 to listOf(no)), 10000, "test").getValue(0).status,
        )
    }

    @Test
    fun duplicateStepsNeedSeparateOccurrencesAndInversionsKeepTheirTimes() {
        val early = parse(answer("done", 0, 2))
        val late = early.copy(frames = times.map { it + 4000 })
        val labels = listOf("拍掌", "举手", "拍掌")
        val rows =
            judgeVisual(
                labels,
                mapOf(0 to listOf(late), 1 to listOf(early), 2 to listOf(late)),
                7000,
                "test",
            )
        assertEquals(Status.ORDER, rows.getValue(1).status)
        assertEquals(early.frames.first(), rows.getValue(1).start)
        assertNotEquals(Status.DONE, rows.getValue(2).status)
        assertNull(rows.getValue(2).start)
    }

    @Test
    fun earlierFixedStepSelectsTheLaterValidOccurrenceAndAliasesShareOneOccurrence() {
        val early = parse(answer("done", 0, 2))
        val late = early.copy(frames = times.map { it + 7000L })
        val rows =
            judgeVisual(
                listOf("坐下", "左手举过头顶", "把左手举过头顶"),
                mapOf(1 to listOf(early, late), 2 to listOf(late)),
                12000,
                "test",
                mapOf(0 to Judgment(Status.DONE, 4000, 5000, "桌边动作")),
                mapOf(1 to "left-up", 2 to "left-up"),
            )
        assertEquals(7100L, rows.getValue(1).start)
        assertEquals(Status.UNCERTAIN, rows.getValue(2).status)
    }

    @Test
    fun customStepBeforeRepeatedDeskActionPlaysTheLaterOccurrence() {
        val w = parse(answer("done", 0, 2)).copy(frames = times.map { it + 5000 })
        val a = judgeVisual(listOf("挥手"), mapOf(0 to listOf(w)), 12000, "test").getValue(0)
        val events =
            listOf(Event(Kind.SIT, 2000, 2800, "较早落座"), Event(Kind.SIT, 8000, 8900, "稍后落座"))
        val c = Coverage(1.0, 1.0)
        val rows = listOf(Step("挥手", a), align(listOf("坐下"), events, 12000, c).single())
        val base = Analysis("import", 12000, events, c, rows, emptyMap(), 0, 0)
        val j = reconcileRows(base, rows)[1].auto
        assertEquals(8000L, j.start)
        assertEquals(Status.REPEATED, j.status)
    }

    @Test
    fun sourceSamplingIsBoundedAndNeverExpandsAVfrHoldIntoDifferentPictures() {
        val windows = visualWindows(240000) { target -> (target / 5000000L) * 5000000L }
        assertTrue(windows.size <= 16)
        assertTrue(windows.all { it == it.distinct().sorted() })
        assertTrue(windows.flatMap { it }.all { it % 5000000L == 0L })
        assertTrue(windows.last().last() >= 235000000L)
    }
}
