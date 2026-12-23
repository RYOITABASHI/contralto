package dev.contralto.core.mode

import dev.contralto.core.mode.TaskCleanup.TaskRow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FrontWinsTest {
    private val vd = 9
    private val cct = "org.chromium.chrome.browser.customtabs.CustomTabActivity"
    private val tabbed = "org.chromium.chrome.browser.ChromeTabbedActivity"

    @Test fun foregroundLaunchMovesContraltosVdTaskToTheFront() {
        val rows = listOf(TaskRow(10, vd, "com.example.calc"), TaskRow(11, vd, "com.android.chrome", cct), TaskRow(1, 0, "home"))
        assertEquals(10, TaskCleanup.toMain(rows, "com.example.calc", vd)?.taskId)
        assertNull(TaskCleanup.toMain(rows, "com.android.chrome", vd)) // a Custom Tab is not the app's window
        assertNull(TaskCleanup.toMain(rows, "com.example.clock", vd))
    }

    @Test fun backgroundLaunchTakesContraltosHiddenTaskFromDisplay0Only() {
        val owned = setOf(20, 21)
        val rows = listOf(
            TaskRow(20, 0, "com.android.settings", visible = true), // Contralto's, but in front: not taken
            TaskRow(21, 0, "com.example.calc", visible = false),    // Contralto's, behind: taken
            TaskRow(22, 0, "com.example.clock", visible = false),   // the owner's: never
        )
        assertNull(TaskCleanup.toVd(rows, owned, "com.android.settings", vd))
        assertEquals(21, TaskCleanup.toVd(rows, owned, "com.example.calc", vd)?.taskId)
        assertNull(TaskCleanup.toVd(rows, owned, "com.example.clock", vd))
        assertNull(TaskCleanup.toVd(rows + TaskRow(23, vd, "com.example.calc"), owned, "com.example.calc", vd)) // already there
    }

    @Test fun frontWinsExceptCustomTabs() {
        val rows = listOf(
            TaskRow(1, 0, "com.example.calc"), TaskRow(2, 0, "com.android.chrome", tabbed),
            TaskRow(30, vd, "com.example.calc"), TaskRow(31, vd, "com.android.chrome", cct), TaskRow(32, vd, "com.example.clock"),
        )
        assertEquals(listOf(30), TaskCleanup.conflicts(rows, vd).map { it.taskId })
        assertTrue(TaskCleanup.isCustomTab(rows[3]))
    }

    @Test fun claimIsPositiveOnly() {
        // Regression 2026-12-18: the owner's split-screen child task id is above every root id but is in the full before set.
        val before = setOf(1, 4, 48119, 48199, 48200)
        val rows = listOf(TaskRow(48202, vd, "com.android.chrome", cct), TaskRow(4, 0, "com.example.protected", standalone = false),
            TaskRow(48210, 0, "com.example.calc"), TaskRow(48211, 0, "com.example.other"))
        assertEquals(listOf(48202), TaskCleanup.claimAfterLaunch(rows, before, true, vd, "com.android.chrome", setOf("home")).map { it.taskId })
        assertEquals(listOf(48210), TaskCleanup.claimAfterLaunch(rows, before, false, 0, "com.example.calc", setOf("home")).map { it.taskId })
        assertEquals(emptyList(), TaskCleanup.claimAfterLaunch(rows, emptySet(), true, vd, null, emptySet()))
        assertEquals(emptyList(), TaskCleanup.claimAfterLaunch(listOf(TaskRow(48300, 0, "a.b", standalone = false)), before, false, 0, "a.b", emptySet()))
    }

    // ---- Fold multi-window: only plain fullscreen tasks are ever claimable ----

    private val full = TaskCleanup.Box(0, 0, 1856, 2160)
    private fun fs(id: Int, pkg: String, d: Int = 0) = TaskRow(id, d, pkg, bounds = full, taskBounds = full)
    private val disp = { d: Int -> if (d == 0) full else null }
    private val before = setOf(1, 4, 100)

    private fun claim(rows: List<TaskRow>, pkg: String, bg: Boolean = false, d: Int = 0) =
        TaskCleanup.claimAfterLaunch(TaskCleanup.withFullscreen(rows, disp), before, bg, d, pkg, setOf("home")).map { it.taskId }

    @Test fun plainFullscreenLaunchIsClaimed() {
        assertEquals(listOf(200), claim(listOf(fs(1, "home"), fs(200, "a.calc")), "a.calc"))
    }

    @Test fun threeWaySplitWithNewChildIdsIsNeverClaimed() {
        // A 3-way split root whose children (ids above every root id) include the app Contralto just launched.
        val root = TaskRow(201, 0, "a.calc", standalone = false, bounds = full, taskBounds = TaskCleanup.Box(0, 0, 928, 2160))
        assertEquals(emptyList(), claim(listOf(fs(1, "home"), root), "a.calc"))
    }

    @Test fun appPairFromTheEdgePanelIsNeverClaimed() {
        // App pair: a new split root (id 202) holding 2 new child tasks at once.
        val pair = TaskRow(202, 0, "a.calc", standalone = false, bounds = full, taskBounds = TaskCleanup.Box(0, 0, 1856, 1080))
        assertEquals(emptyList(), claim(listOf(fs(1, "home"), pair), "a.calc"))
    }

    @Test fun popUpAndFreeformWindowsAreNeverClaimed() {
        val popup = TaskRow(203, 0, "a.calc", bounds = TaskCleanup.Box(300, 400, 1200, 1600), taskBounds = TaskCleanup.Box(300, 400, 1200, 1600))
        val popup2 = TaskRow(204, 0, "a.clock", bounds = TaskCleanup.Box(100, 100, 900, 1000), taskBounds = TaskCleanup.Box(100, 100, 900, 1000))
        assertEquals(emptyList(), claim(listOf(popup, popup2, fs(1, "home")), "a.calc"))
        assertEquals(emptyList(), claim(listOf(popup, popup2, fs(1, "home")), "a.clock"))
    }

    @Test fun minimizedPopUpBubbleIsNeverClaimed() {
        val bubble = TaskRow(205, 0, "a.calc", visible = false, bounds = TaskCleanup.Box(1700, 900, 1840, 1040), taskBounds = TaskCleanup.Box(1700, 900, 1840, 1040))
        assertEquals(emptyList(), claim(listOf(fs(1, "home"), bubble), "a.calc"))
    }

    @Test fun aRootWhoseTaskIsSmallerIsNotFullscreen() {
        val r = TaskRow(206, 0, "a.calc", bounds = full, taskBounds = TaskCleanup.Box(0, 0, 928, 2160))
        assertEquals(emptyList(), claim(listOf(fs(1, "home"), r), "a.calc"))
    }

    @Test fun displayBoundsAreInferredFromHomeWhenUnknownAndAllFreeformIsSafe() {
        val rows = listOf(fs(1, "home"), fs(207, "a.calc"))
        val marked = TaskCleanup.withFullscreen(rows) { null }
        assertEquals(listOf(true, true), marked.map { it.fullscreen })
        // Only pop-ups on a display (no task at the origin): nothing counts as fullscreen.
        val onlyPopups = listOf(TaskRow(208, 5, "a.b", bounds = TaskCleanup.Box(10, 10, 50, 50), taskBounds = TaskCleanup.Box(10, 10, 50, 50)))
        assertEquals(listOf(false), TaskCleanup.withFullscreen(onlyPopups) { null }.map { it.fullscreen })
        // No bounds at all: never fullscreen.
        assertEquals(listOf(false), TaskCleanup.withFullscreen(listOf(TaskRow(209, 0, "a.b")), disp).map { it.fullscreen })
    }

    @Test fun rotationIsHandledByTheDisplayBox() {
        val land = TaskCleanup.Box(0, 0, 2160, 1856)
        val r = TaskRow(210, 0, "a.calc", bounds = land, taskBounds = land)
        assertEquals(listOf(false), TaskCleanup.withFullscreen(listOf(r)) { full }.map { it.fullscreen })
        assertEquals(listOf(true), TaskCleanup.withFullscreen(listOf(r)) { land }.map { it.fullscreen })
    }
}
