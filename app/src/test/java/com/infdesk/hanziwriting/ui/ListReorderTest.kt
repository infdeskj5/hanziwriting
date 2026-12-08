package com.infdesk.hanziwriting.ui

import com.infdesk.hanziwriting.utils.ListReorder
import org.junit.Assert.assertEquals
import org.junit.Test

class ListReorderTest {

    private val spacing = 9
    private val viewport = 1000

    /** Lays out [order] like the screen does and returns each id's top. */
    private fun layout(order: List<String>, heights: Map<String, Int>): Map<String, Int> {
        val (tops, _) = ListReorder.bottomAnchoredTops(order.map { heights.getValue(it) }, spacing, 4, 4, viewport)
        return order.zip(tops).toMap()
    }

    private fun target(order: List<String>, heights: Map<String, Int>, id: String, dragTop: Float): Int =
        ListReorder.targetIndex(
            otherHeights = order.filterNot { it == id }.map { heights.getValue(it) },
            draggedHeight = heights.getValue(id),
            spacing = spacing, paddingTop = 4, paddingBottom = 4, minHeight = viewport,
            dragTop = dragTop, currentIndex = order.indexOf(id)
        )

    /** Drags [id] in steps of [step] px, clamped to the list area like the screen. */
    private fun drag(start: List<String>, heights: Map<String, Int>, id: String, step: Float, steps: Int): List<String> {
        var order = start
        val h = heights.getValue(id)
        var dragTop = layout(order, heights).getValue(id).toFloat()
        repeat(steps) {
            dragTop = (dragTop + step).coerceIn(4f, (viewport - 4 - h).toFloat())
            order = ListReorder.moveTo(order, id, target(order, heights, id, dragTop))
        }
        return order
    }

    @Test
    fun bottomAnchoredWhenShort() {
        val (tops, total) = ListReorder.bottomAnchoredTops(listOf(80, 80, 80), spacing, 4, 4, viewport)
        assertEquals(viewport, total)
        assertEquals(listOf(1000 - 4 - 258, 1000 - 4 - 169, 1000 - 4 - 80), tops)
    }

    @Test
    fun deletingMiddleMovesUpperCardDown() {
        val before = layout(listOf("a", "b", "c"), mapOf("a" to 80, "b" to 80, "c" to 80))
        val after = layout(listOf("a", "c"), mapOf("a" to 80, "c" to 80))
        assertEquals(before.getValue("b"), after.getValue("a"))
        assertEquals(before.getValue("c"), after.getValue("c"))
    }

    @Test
    fun growsWhenTallerThanViewport() {
        val (tops, total) = ListReorder.bottomAnchoredTops(List(20) { 80 }, spacing, 4, 4, viewport)
        assertEquals(4 + 20 * 80 + 19 * spacing + 4, total)
        assertEquals(4, tops.first())
    }

    @Test
    fun twoCardsSwapBothWays() {
        val h = mapOf("a" to 80, "b" to 80)
        val up = drag(listOf("a", "b"), h, "b", -10f, 20)
        assertEquals(listOf("b", "a"), up)
        assertEquals(listOf("a", "b"), drag(up, h, "b", 10f, 20))
        assertEquals(listOf("b", "a"), drag(listOf("a", "b"), h, "a", 10f, 20))
    }

    @Test
    fun dragAcrossAllCardsWithMixedHeights() {
        val h = mapOf("a" to 78, "b" to 120, "c" to 78, "d" to 95)
        val toTop = drag(listOf("a", "b", "c", "d"), h, "d", -7f, 100)
        assertEquals(listOf("d", "a", "b", "c"), toTop)
        assertEquals(listOf("a", "b", "c", "d"), drag(toTop, h, "d", 7f, 100))
    }

    @Test
    fun smallMovesNeverFlipBackAndForth() {
        val h = mapOf("a" to 80, "b" to 80)
        var order = listOf("a", "b")
        var dragTop = layout(order, h).getValue("b").toFloat()
        val seen = mutableListOf<List<String>>()
        // Jiggle around the swap point: the order may change at most once per crossing.
        for (step in listOf(-30f, -30f, -30f, 2f, -2f, 2f, -2f, 1f, -1f)) {
            dragTop += step
            order = ListReorder.moveTo(order, "b", target(order, h, "b", dragTop))
            seen += order
        }
        assertEquals(listOf("b", "a"), seen.last())
        assertEquals(1, seen.zipWithNext().count { (x, y) -> x != y })
    }

    @Test
    fun cardHeldAtEitherEdgeReachesTheEnd() {
        val h = mapOf("a" to 80, "b" to 80)
        // Held exactly at the bottom limit: must become the bottom card.
        assertEquals(1, target(listOf("b", "a"), h, "b", (viewport - 4 - 80).toFloat()))
        // Held exactly at the top limit of the cards: must become the top card.
        val topSlot = layout(listOf("a", "b"), h).getValue("a").toFloat()
        assertEquals(0, target(listOf("a", "b"), h, "b", topSlot))
    }
}
