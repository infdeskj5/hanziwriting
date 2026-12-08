package com.infdesk.hanziwriting.utils

/**
 * Pure geometry for the Lists screen's drag-to-reorder. Kept free of Compose so
 * it can be unit tested.
 */
object ListReorder {

    /**
     * Top edge of each card, in the given top-to-bottom order, when the cards
     * are stacked against the bottom of a layout that is at least [minHeight]
     * tall. Returns the tops and the layout's total height.
     */
    fun bottomAnchoredTops(
        heights: List<Int>,
        spacing: Int,
        paddingTop: Int,
        paddingBottom: Int,
        minHeight: Int
    ): Pair<List<Int>, Int> {
        val content = heights.sum() + spacing * (heights.size - 1).coerceAtLeast(0)
        val total = maxOf(minHeight, paddingTop + content + paddingBottom)
        var y = total - paddingBottom - content
        val tops = heights.map { h -> y.also { y += h + spacing } }
        return tops to total
    }

    /**
     * Index the dragged card should take: the slot whose top is nearest to the
     * dragged card's top ([dragTop], same coordinates as [bottomAnchoredTops]).
     *
     * The candidate slots depend only on the card heights, not on the current
     * order or on a possibly stale layout, so the result cannot oscillate. The
     * first and last slots are exactly the drag limits, so a card held at an
     * edge always reaches the end of the list. Ties keep [currentIndex].
     */
    fun targetIndex(
        otherHeights: List<Int>,
        draggedHeight: Int,
        spacing: Int,
        paddingTop: Int,
        paddingBottom: Int,
        minHeight: Int,
        dragTop: Float,
        currentIndex: Int
    ): Int {
        val (tops, _) = bottomAnchoredTops(
            otherHeights + draggedHeight, spacing, paddingTop, paddingBottom, minHeight
        )
        // Top of the dragged card if it were at index k: the first card's top
        // plus the heights of the k other cards above it.
        var slotTop = tops.first().toFloat()
        var best = currentIndex.coerceIn(0, otherHeights.size)
        var bestDistance = Float.MAX_VALUE
        for (k in 0..otherHeights.size) {
            val distance = kotlin.math.abs(slotTop - dragTop)
            if (distance < bestDistance || (distance == bestDistance && k == currentIndex)) {
                best = k
                bestDistance = distance
            }
            if (k < otherHeights.size) slotTop += otherHeights[k] + spacing
        }
        return best
    }

    /** [items] with [item] moved to [index] (clamped). */
    fun <T> moveTo(items: List<T>, item: T, index: Int): List<T> {
        val others = items.filterNot { it == item }
        return others.toMutableList().apply { add(index.coerceIn(0, others.size), item) }
    }
}
