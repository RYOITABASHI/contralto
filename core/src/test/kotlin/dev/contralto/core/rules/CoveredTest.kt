package dev.contralto.core.rules

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.Verdict
import dev.contralto.core.brain.ActionParser
import dev.contralto.core.brain.BrainPrompt
import dev.contralto.core.safety.DefaultSafetyPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CoveredTest {
    private val place = Bounds(954, 63, 1080, 189)
    private fun n(id: Int, parent: Int, desc: String? = null, at: Bounds = Bounds(0, 63, 1080, 189), draw: Int = 0, click: Boolean = desc != null) =
        UiNode(id, parent, contentDescription = desc, bounds = at, clickable = click, drawing = draw)

    /** Files with a file selected: root > toolbar > button, root > selection bar > button. */
    private fun screen(old: Int, bar: Int, second: String = "More options", at: Bounds = place) = ScreenSnapshot("com.google.android.documentsui", null, 1080, 2400,
        listOf(n(0, -1), n(1, 0, draw = old), n(2, 1, "More options", place, draw = 9), n(3, 0, draw = bar), n(4, 3, second, at, draw = 1)))
    private fun listed(s: ScreenSnapshot) = BrainPrompt.promptNodes(s, 100).map { it.node.id }

    @Test fun theButtonBehindIsNotListed() {
        assertEquals(listOf(4), listed(screen(1, 2)))
        assertEquals(listOf(2), listed(screen(2, 1))) // by the drawing order, not by the place in the list
    }

    @Test fun whatIsNotProvenStays() {
        assertEquals(listOf(2, 4), listed(screen(1, 1)))
        assertEquals(listOf(2, 4), listed(screen(1, 1, second = "Share")))
        assertEquals(listOf(2, 4), listed(screen(1, 2, second = ""))) // the words are needed
        assertEquals(listOf(2, 4), listed(screen(1, 2, second = "Page", at = Bounds(0, 0, 1080, 2400)))) // a clickable page is no button
        assertEquals(listOf(2, 4), listed(screen(1, 2, at = Bounds(828, 63, 954, 189))))
        // A row and the button in it; two windows.
        val nested = ScreenSnapshot("x", null, 1080, 2400, listOf(n(0, -1), n(1, 0, "Play", place, 1), n(2, 1, "Play", place, 2)))
        assertEquals(emptySet(), Covered.of(nested))
        val windows = ScreenSnapshot("x", null, 1080, 2400, listOf(n(0, -1, "OK", place, 1), n(1, -1, "OK", place, 2)))
        assertEquals(emptySet(), Covered.of(windows))
    }

    /** "Search" lies behind "Delete". */
    @Test fun aPointIsJudgedByTheButtonInFront() {
        fun files(front: Int) = ScreenSnapshot("com.google.android.documentsui", null, 1080, 2400,
            listOf(n(0, -1), n(1, 0, draw = 1), n(2, 1, "Search", place), n(3, 0, draw = front), n(4, 3, "Delete", place)))
        val s = files(2); val x = place.centerX; val y = place.centerY
        assertEquals(listOf(4), listed(s))
        assertEquals(4, Covered.hit(s, x, y)?.id)
        val policy = DefaultSafetyPolicy()
        for (a in listOf(Action.Tap(x, y), Action.LongPress(x, y), Action.ClickNode(4))) assertTrue(policy.check(a, s) is Verdict.Confirm, "$a")
        fun parse(json: String) = ActionParser.parse(json, s, normalized = false, snapTapToNode = true)
        assertTrue(parse("""{"action":"click_node","id":2}""").let { it is Action.Refuse && it.invalid })
        assertEquals(Action.ClickNode(4), parse("""{"action":"click_node","id":4}"""))
        assertEquals(Action.ClickNode(4), parse("""{"action":"tap","x":$x,"y":$y}"""))
    }
}
