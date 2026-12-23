package dev.contralto.core.rules

import dev.contralto.core.Bounds

/**
 * Which scrollable to move for a plain scroll. Screens nest them: the Settings home is a list inside a collapsing
 * header, and an app with tabs is a list inside a pager. Scrolling only the largest one folded the header once and then
 * moved nothing while still reporting success (device, 12-20); on a pager it changes the tab.
 */
object ScrollOrder {
    /** [className] of the node; [bounds] on screen. The list is in tree order (parents before children). */
    data class Area(val bounds: Bounds, val className: String?)

    /** An inner scrollable counts as the page's own list when it covers at least this much of the outer one. */
    private const val MIN_SHARE = 0.4
    private val SIDEWAYS = listOf("ViewPager", "HorizontalScrollView")

    /**
     * Indices to try in order until one moves. Vertical: the innermost large scrollable inside the largest one first,
     * then outwards; a sideways container only when there is nothing else. Horizontal: the largest only.
     * Scrollables outside the largest one (the other pane) are never tried.
     */
    fun order(areas: List<Area>, vertical: Boolean): List<Int> {
        val outer = areas.indices.maxByOrNull { size(areas[it].bounds) } ?: return emptyList()
        if (!vertical) return listOf(outer)
        val o = areas[outer].bounds
        val chain = areas.indices
            .filter { it == outer || (it > outer && inside(areas[it].bounds, o) && size(areas[it].bounds) >= MIN_SHARE * size(o)) }
            .sortedDescending()
        return chain.filterNot { i -> SIDEWAYS.any { areas[i].className?.contains(it) == true } }.ifEmpty { listOf(outer) }
    }

    private fun size(b: Bounds) = (b.right - b.left).toLong() * (b.bottom - b.top)
    private fun inside(a: Bounds, b: Bounds) = a.left >= b.left && a.top >= b.top && a.right <= b.right && a.bottom <= b.bottom
}
