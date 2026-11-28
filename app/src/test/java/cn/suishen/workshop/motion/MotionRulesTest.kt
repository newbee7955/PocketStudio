package cn.suishen.workshop.motion

import org.junit.Assert.*
import org.junit.Test

class MotionRulesTest {
    private val duration = 13000L

    private fun result(vararg labels: String, events: List<Event> = demoEvents()) =
        align(labels.toList(), events, duration, Coverage(1.0, 1.0))

    @Test
    fun splitsNaturalLanguageAndRetainsUnrecognizedActions() {
        assertEquals(
            listOf("坐下", "拿起杯子", "看向镜头", "放下杯子", "起身"),
            splitBrief("先坐下，然后拿起杯子，再看向镜头，放下杯子后起身。"),
        )
        assertEquals(Kind.PICK, kindOf("伸手拿起桌上的水杯"))
        assertEquals(Kind.OTHER, kindOf("不要拿杯子"))
    }

    @Test
    fun missingAndUnsupportedAreDistinct() {
        val rows = result("坐下", "拿杯子", "鞠躬", events = listOf(Event(Kind.SIT, 100, 850, "坐姿")))
        assertEquals(
            listOf(Status.DONE, Status.MISSING, Status.UNSUPPORTED),
            rows.map { it.auto.status },
        )
    }

    @Test
    fun invertedRequestedOrderAndExtraOccurrenceAreVisible() {
        val rows = result("起身", "坐下")
        assertEquals(listOf(Status.ORDER, Status.ORDER), rows.map { it.auto.status })
        val twice = listOf(Event(Kind.SIT, 100, 950, "A"), Event(Kind.SIT, 3200, 3900, "B"))
        assertEquals(Status.REPEATED, result("坐下", events = twice).single().auto.status)
        assertEquals(
            listOf(Status.DONE, Status.DONE),
            result("坐下", "坐下", events = twice).map { it.auto.status },
        )
    }

    @Test
    fun clippedOrObscuredEvidenceRequiresReview() {
        val rows = align(listOf("坐下", "拿杯", "放杯"), demoEvents(), 4500, Coverage(1.0, 1.0))
        assertEquals(Status.UNCERTAIN, rows[1].auto.status)
        assertEquals(4500L, rows[1].auto.end)
        assertEquals(Status.MISSING, rows[2].auto.status)
        assertEquals(Status.UNCERTAIN, result("放杯").single().auto.status)
        assertEquals(
            Status.UNCERTAIN,
            align(listOf("拿杯"), emptyList(), duration, Coverage(.9, .15)).single().auto.status,
        )
    }

    @Test
    fun manualEditPreservesMachineEvidenceAndRejectsInvalidTimes() {
        val original = result("放杯").single()
        val edited = original.reviewed(Status.DONE, 6300, 8700, duration)
        assertEquals(original.auto, edited.auto)
        assertEquals(Status.DONE, edited.manual?.status)
        assertThrows(IllegalArgumentException::class.java) {
            original.reviewed(Status.DONE, 800, 500, duration)
        }
    }

    @Test
    fun realPoseAndCupSignalsProduceAuditableTransitions() {
        val frames =
            (0..23).map { i ->
                val bent = i in 4..18
                val cupY =
                    when (i) {
                        7 -> .65
                        8 -> .57
                        in 9..12 -> .48
                        13 -> .55
                        14 -> .63
                        else -> .70
                    }
                Signal(
                    i * 350L,
                    if (bent) 88.0 else 172.0,
                    if (bent) .57 else .35,
                    Pt(.60, cupY),
                    if (i in 6..15) listOf(Pt(.59, cupY)) else listOf(Pt(.29, .54)),
                )
            }
        val found = infer(frames)
        assertEquals(listOf(Kind.SIT, Kind.PICK, Kind.PLACE, Kind.RISE), found.map { it.kind })
        assertTrue(found.all { it.hi > it.lo && it.evidence.isNotBlank() })
        assertTrue(
            infer(frames.map { it.copy(cup = null) }).none {
                it.kind in setOf(Kind.PICK, Kind.PLACE)
            }
        )
    }

    @Test
    fun cameraCutsAndLongObservationGapsDoNotInventTransitions() {
        val standing = (0..4).map { Signal(it * 350L, 172.0, .32, null, emptyList()) }
        val sitting = (0..4).map { Signal(5800 + it * 350L, 90.0, .58, null, emptyList()) }
        assertTrue(infer(standing + sitting).isEmpty())
    }

    @Test
    fun isolatedPlacementCanStartWithCupInHand() {
        val samples =
            (0..8).map { i ->
                val y = listOf(.38, .38, .38, .43, .50, .60, .64, .64, .64)[i]
                Signal(
                    i * 350L,
                    null,
                    null,
                    Pt(.5, y),
                    listOf(if (i < 7) Pt(.50, y) else Pt(.2, .36)),
                )
            }
        val row = result("放杯", events = infer(samples)).single()
        assertEquals(Status.DONE, row.auto.status)
    }

    @Test
    fun cupDescendingIntoAnOcclusionRemainsUncertain() {
        val frames =
            (0..13).map { i ->
                val y =
                    listOf(.73, .73, .73, .72, .65, .55, .48, .48, .49, .56, .65, .70, .70, .70)[i]
                Signal(
                    i * 350L,
                    null,
                    null,
                    if (i < 11) Pt(.50, y) else null,
                    listOf(if (i < 3) Pt(.2, .36) else Pt(.50, y)),
                )
            }
        val event = infer(frames).single { it.kind == Kind.PLACE }
        assertTrue(event.uncertain)
    }

    @Test
    fun splitsConjoinedActionsWithoutBreakingAnObjectName() {
        assertEquals(
            listOf("坐下", "拿起杯子", "把杯子放回桌上", "站起来"),
            splitBrief("先坐下并拿起杯子，接下来把杯子放回桌上，然后站起来。"),
        )
        assertEquals(listOf("看着盘子和杯子"), splitBrief("看着盘子和杯子"))
    }
}
