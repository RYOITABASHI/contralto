package dev.contralto.app

import kotlin.test.Test
import kotlin.test.assertEquals

class ActivityTrackerTest {
    private val activities = setOf("com.android.settings/.Settings\$ConnectionsSettingsActivity", "com.android.settings/.SubSettings")
    private fun tracker() = ActivityTracker { pkg, cls -> "$pkg/$cls" in activities }

    @Test fun twoPaneBackKeepsEachWindowsActivity() {
        val t = tracker()
        val pkg = "com.android.settings"
        // Fresh launch: connections pane (window 10) comes up.
        t.onWindowStateChanged(pkg, ".Settings\$ConnectionsSettingsActivity", 10)
        assertEquals(".Settings\$ConnectionsSettingsActivity", t.activityFor(pkg, 10))
        // その他の接続設定 opens SubSettings in the right pane (window 11).
        t.onWindowStateChanged(pkg, "android.widget.FrameLayout", 11) // fragment/view class: ignored
        t.onWindowStateChanged(pkg, ".SubSettings", 11)
        assertEquals(".SubSettings", t.activityFor(pkg, 11))
        // Back: window 10 is active again and fires no new activity event. It must not read as SubSettings.
        assertEquals(".Settings\$ConnectionsSettingsActivity", t.activityFor(pkg, 10))
        // Unknown window: last activity of the package.
        assertEquals(".SubSettings", t.activityFor(pkg, 99))
        assertEquals(null, t.activityFor("other.pkg", 10))
    }
}
