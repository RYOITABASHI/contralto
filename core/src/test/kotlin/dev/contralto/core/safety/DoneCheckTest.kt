package dev.contralto.core.safety

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DoneCheckTest {
    private fun s(vararg t: String, checked: Boolean? = null) = ScreenSnapshot("a.b", "Main", 1000, 2000,
        t.mapIndexed { i, x -> UiNode(i, -1, text = x, checked = checked, bounds = Bounds(0, i * 100, 1000, i * 100 + 90)) })
    private val click = Action.ClickNode(0)

    @Test fun whatTheScreensContradictDoesNotCount() {
        assertEquals("NOT DONE: no action was run", DoneCheck.why("アラームを追加", emptyList(), false, s("時計")))
        assertEquals("NOT DONE: last action failed", DoneCheck.why("x", listOf(s("A") to click), true, s("B")))
        assertEquals("NOT DONE: nothing changed yet", DoneCheck.why("x", listOf(s("A") to click), false, s("A")))
        assertEquals("NOT DONE: typed text not seen", DoneCheck.why("x", listOf(s("A") to Action.TypeText(0, "牛乳")), false, s("B")))
    }

    @Test fun whatTheyShowCounts() {
        assertNull(DoneCheck.why("時計を開いて", emptyList(), false, s("時計")))
        assertNull(DoneCheck.why("x", listOf(s("A") to click), false, s("B")))
        assertNull(DoneCheck.why("x", listOf(s("Wi-Fi", checked = false) to click), false, s("Wi-Fi", checked = true)))
        assertNull(DoneCheck.why("x", listOf(s("A") to Action.TypeText(0, "牛乳")), false, s("牛 乳")))
        assertNull(DoneCheck.why("x", listOf(s("A") to click), false, s("")), "nothing readable: not judged")
    }

    @Test fun theNotesFitWhatAModelIsShown() {
        for (n in listOf("NOT DONE: no action was run", "NOT DONE: last action failed", "NOT DONE: nothing changed yet", "NOT DONE: typed text not seen"))
            assert(n.length <= 30) { n }
    }
}
