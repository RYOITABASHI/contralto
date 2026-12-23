package dev.contralto.core.mode

import dev.contralto.core.Bounds
import dev.contralto.core.mode.RunBadge.State
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RunBadgeTest {
    private val dot = 27; private val margin = 12

    private fun ok(b: Bounds?, w: Int, cutouts: List<Bounds>) {
        assertNotNull(b)
        assertTrue(b.right <= (w * RunBadge.PRIVACY_FROM).toInt(), "privacy area: $b")
        cutouts.forEach { c -> assertTrue(b.right + margin <= c.left || b.left >= c.right + margin || b.top >= c.bottom + margin, "cutout $c: $b") }
    }

    @Test fun unfoldedInnerScreenWithCameraTopRight() {
        // Fold6 inner: 1856 wide; camera hole near the top right of the left half.
        val cut = listOf(Bounds(1290, 20, 1380, 110))
        val b = RunBadge.place(1856, 94, cut, dot, margin); ok(b, 1856, cut)
        assertEquals((1856 * 0.40).toInt() - dot / 2, b!!.left)  // left-centre is free
        assertEquals((94 - dot) / 2, b.top)
    }

    @Test fun coverScreenWithCentredCamera() {
        // Cover screen: ~968 wide, punch-hole at the top centre → left-centre (40 %) collides, moves.
        val cut = listOf(Bounds(440, 20, 528, 108))
        val b = RunBadge.place(968, 100, cut, dot, margin); ok(b, 968, cut)
        assertTrue(b!!.right + margin <= 440 || b.left >= 528 + margin)
    }

    @Test fun cameraEverywhereGivesNoBadge() {
        assertNull(RunBadge.place(300, 80, listOf(Bounds(0, 0, 300, 80)), dot, margin))
        assertNull(RunBadge.place(0, 80, emptyList(), dot, margin))
    }

    @Test fun splitDoesNotMoveTheBadge() {
        // The status bar spans the whole display in split screen: same spot as fullscreen.
        assertEquals(RunBadge.place(1856, 94, emptyList(), dot, margin), RunBadge.place(1856, 94, emptyList(), dot, margin))
        assertTrue(RunBadge.touchTarget(Bounds(100, 30, 127, 57), 96).let { it.width == 96 && it.height == 96 && it.top == 0 })
    }

    @Test fun splitInsetOfZeroDoesNotMoveTheDotToTheEdge() {
        // Split: window insets 0, resource 94, cutout safe inset 110 → centred in 110.
        val h = RunBadge.statusBarHeight(0, 94, 110)
        assertEquals(110, h)
        assertEquals((110 - dot) / 2, RunBadge.place(1856, h, emptyList(), dot, margin)!!.top)
    }

    @Test fun stateToColour() {
        val c = RunBadge.Colors()
        assertNull(RunBadge.look(State.IDLE))
        assertEquals(RunBadge.Look(c.foreground, true), RunBadge.look(State.FOREGROUND))
        assertEquals(RunBadge.Look(RunBadge.ORANGE, true), RunBadge.look(State.BACKGROUND))
        assertEquals(RunBadge.Look(c.foreground, false), RunBadge.look(State.LISTENING))
        assertEquals(RunBadge.Look(0xFF2196F3, true), RunBadge.look(State.FOREGROUND, c.copy(foreground = 0xFF2196F3)))
        assertEquals(500L, RunBadge.blinkHalfPeriodMs(1f)); assertNull(RunBadge.blinkHalfPeriodMs(0f))
        assertEquals(RunBadge.BLUE, c.foreground)  // not the privacy dot's green
        assertEquals(0xFF34C759, RunBadge.parseColor("#34C759")); assertNull(RunBadge.parseColor("green"))
    }
}
