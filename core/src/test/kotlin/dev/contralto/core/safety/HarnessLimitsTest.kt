package dev.contralto.core.safety

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.Verdict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class HarnessLimitsTest {
    private val h = HarnessLimits(DefaultSafetyPolicy(), setOf("com.android.settings", "com.android.chrome", "com.sec.android.app.popupcalculator"))
    private fun screen(pkg: String, rid: String? = null) = ScreenSnapshot(pkg, "a", 1000, 2000, listOf(
        UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000)),
        UiNode(1, 0, text = "x", resourceId = rid, editable = rid != null, clickable = true, bounds = Bounds(0, 0, 1000, 100)),
    ))

    @Test fun outsideTheTestAppsOnlyBackAndHome() {
        val account = screen("com.osp.app.signin", "com.osp.app.signin:id/device_identity_edit")
        assertIs<Verdict.Block>(h.check(Action.ClickNode(1), account))
        assertIs<Verdict.Block>(h.check(Action.TypeText(1, "x"), account))
        assertEquals(Verdict.Allow, h.check(Action.Back, account))
        assertIs<Verdict.Block>(h.check(Action.LaunchApp("com.google.android.gm"), screen("com.android.settings")))
        assertEquals(Verdict.Allow, h.check(Action.LaunchApp("com.android.chrome"), screen("com.android.settings")))
        // An empty virtual display: launching a test app is fine, another app is not.
        val empty = ScreenSnapshot("", null, 1000, 2000, emptyList())
        assertEquals(Verdict.Allow, h.check(Action.LaunchApp("com.android.settings"), empty))
        assertIs<Verdict.Block>(h.check(Action.LaunchApp("com.google.android.gm"), empty))
    }

    @Test fun typingOnlyInTheAddressBarOrTheCalculator() {
        assertEquals(Verdict.Allow, h.check(Action.TypeText(1, "x"), screen("com.android.chrome", "com.android.chrome:id/url_bar")))
        assertEquals(Verdict.Allow, h.check(Action.TypeText(null, "x"), screen("com.android.chrome", "com.android.chrome:id/url_bar")))
        assertIs<Verdict.Block>(h.check(Action.TypeText(1, "x"), screen("com.android.chrome", "com.android.chrome:id/search_box")))
        assertIs<Verdict.Block>(h.check(Action.TypeText(1, "x"), screen("com.android.settings", "com.android.settings:id/search")))
        assertEquals(Verdict.Allow, h.check(Action.TypeText(null, "1"), screen("com.sec.android.app.popupcalculator", "x:id/calc_edt_formula")))
    }
}
