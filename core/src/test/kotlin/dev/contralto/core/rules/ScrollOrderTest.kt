package dev.contralto.core.rules

import dev.contralto.core.Bounds
import kotlin.test.Test
import kotlin.test.assertEquals

class ScrollOrderTest {
    private fun a(l: Int, t: Int, r: Int, b: Int, c: String = "androidx.recyclerview.widget.RecyclerView") =
        ScrollOrder.Area(Bounds(l, t, r, b), c)
    private val header = a(0, 0, 968, 2376, "android.widget.ScrollView")

    @Test fun theListInsideACollapsingHeaderComesFirst() =
        assertEquals(listOf(1, 0), ScrollOrder.order(listOf(header, a(0, 807, 968, 2376)), vertical = true))

    @Test fun aPagerIsNotUsedForAVerticalScroll() {
        val pager = a(0, 0, 968, 2376, "androidx.viewpager.widget.ViewPager")
        assertEquals(listOf(1), ScrollOrder.order(listOf(pager, a(0, 0, 968, 2376)), vertical = true))
        assertEquals(listOf(0), ScrollOrder.order(listOf(pager, a(0, 0, 968, 2376)), vertical = false))
        assertEquals(listOf(0), ScrollOrder.order(listOf(pager), vertical = true))
    }

    @Test fun smallInnerRowsAndTheOtherPaneAreLeftAlone() {
        assertEquals(listOf(0), ScrollOrder.order(listOf(header, a(0, 900, 968, 1100)), vertical = true))
        assertEquals(listOf(1), ScrollOrder.order(listOf(a(0, 0, 700, 2000), a(700, 0, 1800, 2000)), vertical = true))
    }

    @Test fun nothingScrollable() = assertEquals(emptyList(), ScrollOrder.order(emptyList(), vertical = true))
}
