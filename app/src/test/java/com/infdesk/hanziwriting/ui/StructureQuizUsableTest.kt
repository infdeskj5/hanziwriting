package com.infdesk.hanziwriting.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StructureQuizUsableTest {
    @Test
    fun unknownComponentAndOverlayAreRejected() {
        // MakeMeAHanzi: 乎 = ⿻丿⿻？丷 (unknown part, overlapping layout).
        assertFalse(isStructureQuizUsable("乎", "⿻丿⿻？丷", leafCount = 2, leavesWithStrokes = 2))
        // Overlay alone is not drawable as separate boxes.
        assertFalse(isStructureQuizUsable("東", "⿻木日", leafCount = 2, leavesWithStrokes = 2))
    }

    @Test
    fun incompleteOrDegenerateDecompositionsAreRejected() {
        assertFalse(isStructureQuizUsable("好", "⿰女", leafCount = 1, leavesWithStrokes = 1))
        assertFalse(isStructureQuizUsable("好", "⿰女子子", leafCount = 3, leavesWithStrokes = 3))
        assertFalse(isStructureQuizUsable("一", "一", leafCount = 1, leavesWithStrokes = 1))
        assertFalse(isStructureQuizUsable("好", "", leafCount = 0, leavesWithStrokes = 0))
        // A component that owns no stroke has no writing order.
        assertFalse(isStructureQuizUsable("好", "⿰女子", leafCount = 2, leavesWithStrokes = 1))
    }

    @Test
    fun wellFormedDecompositionsAreAccepted() {
        assertTrue(isStructureQuizUsable("好", "⿰女子", leafCount = 2, leavesWithStrokes = 2))
        assertTrue(isStructureQuizUsable("這", "⿺辶言", leafCount = 2, leavesWithStrokes = 2))
        assertTrue(isStructureQuizUsable("謝", "⿲言身寸", leafCount = 3, leavesWithStrokes = 3))
        assertTrue(isStructureQuizUsable("国", "⿴囗玉", leafCount = 2, leavesWithStrokes = 2))
    }
}
