package dev.contralto.core.mode

import dev.contralto.core.Bounds
import dev.contralto.core.mode.Panes.Pane
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SilentCaptionTest {
    // A protected app (the owner's setting, empty by default).
    @kotlin.test.BeforeTest fun protect() { Panes.protectedApps = setOf("com.example.protected") }
    @kotlin.test.AfterTest fun unprotect() { Panes.protectedApps = emptySet() }

    private val screen = Bounds(0, 0, 1856, 2160)
    private val prot = Pane(1, "com.example.protected", Bounds(0, 0, 920, 2160))
    private val settings = Pane(2, "com.android.settings", Bounds(937, 0, 1856, 2160))

    @Test fun onlyWhenSilent() {
        assertNull(SilentCaption.plan(volume = 5, muted = false, prompt = false))
        assertEquals(SilentCaption.Plan(false, false, 4_000), SilentCaption.plan(0, false, false))
        assertTrue(SilentCaption.plan(7, muted = true, prompt = false) != null)
    }

    @Test fun promptsBuzzAndStay() {
        val p = SilentCaption.plan(0, false, prompt = true)!!
        assertTrue(p.haptic && p.sticky && p.durationMs > 30_000)
    }

    @Test fun placementNeverOverProtected() {
        val top = SilentCaption.placement(screen, listOf(prot), null)!!
        assertEquals(0, top.top); assertEquals(1856, top.right)
        val inWork = SilentCaption.placement(screen, listOf(prot, settings), null)!!
        assertEquals(937, inWork.left); assertEquals(0, inWork.top)
        assertTrue(inWork.bottom < 2160 / 4)
        val stacked = listOf(prot.copy(bounds = Bounds(0, 0, 1856, 1072)), settings.copy(bounds = Bounds(0, 1089, 1856, 2160)))
        assertEquals(1089, SilentCaption.placement(screen, stacked, Panes.Side.AUTO)!!.top)
        // The work side shows the protected app / every pane protected: no safe place.
        assertNull(SilentCaption.placement(screen, listOf(prot, settings), Panes.Side.LEFT))
        assertNull(SilentCaption.placement(screen, listOf(prot, settings.copy(playingMedia = true)), null))
    }
}
