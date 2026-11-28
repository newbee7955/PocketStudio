package cn.suishen.workshop

import org.junit.Assert.*
import org.junit.Test

class ActionDecompositionTest {
    @Test
    fun missingFirstActionAndEscapedModelOutputKeepTheWholeBrief() {
        val result =
            ActionDecomposition.review("坐下，然后拿起杯子，最后起身。", "[\\r\\n  \\\"拿起杯子\\\",\\n \\\"起身\\\", ]")
        assertEquals(listOf("坐下", "拿起杯子", "起身"), result.steps)
        assertTrue(result.keptOriginal)
    }

    @Test
    fun modelCanSplitAnUnpunctuatedCompoundAction() {
        val result = ActionDecomposition.review("举起手臂缓缓转身", "[\"举起手臂\",\"缓缓转身\"]")
        assertEquals(listOf("举起手臂", "缓缓转身"), result.steps)
        assertFalse(result.keptOriginal)
    }

    @Test
    fun inventedActionsAndDroppedHandednessNeverReplaceTheOriginal() {
        val result = ActionDecomposition.review("用左手拿起杯子，拿起杯子", "[\"拿起杯子\",\"鞠躬\"]")
        assertEquals(listOf("用左手拿起杯子", "拿起杯子"), result.steps)
        assertTrue(result.keptOriginal)
    }
}
