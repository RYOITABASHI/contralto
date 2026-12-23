package dev.contralto.app.bg

import dev.contralto.core.Bounds
import dev.contralto.core.mode.Panes
import dev.contralto.core.mode.Panes.Pane
import dev.contralto.core.mode.Panes.Side
import dev.contralto.core.mode.TaskCleanup
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PaneLauncherTest {
    // A protected app (the owner's setting, empty by default).
    @kotlin.test.BeforeTest fun protect() { dev.contralto.core.mode.Panes.protectedApps = setOf("com.example.protected") }
    @kotlin.test.AfterTest fun unprotect() { dev.contralto.core.mode.Panes.protectedApps = emptySet() }

    private val prot = "com.example.protected"
    private val left = Bounds(0, 0, 50, 100)
    private val right = Bounds(50, 0, 100, 100)

    /** Split root 4 (a protected app + a work-pane app) on display 0; Contralto's virtual display is 9. */
    private inner class Fake : PaneShell {
        val roots = mutableListOf("RootTask id=1 bounds=[0,0][100,100] displayId=0 userId=0\n  taskId=1: com.example.home/.H bounds=[0,0][100,100] userId=0 visible=false")
        var panes = listOf(Pane(10, "com.android.settings", left), Pane(11, prot, right, focused = true))
        var sideStage: (Int, Int) -> Unit = { _, _ -> }
        var stageOk = true
        val moved = mutableListOf<Pair<Int, Int>>()
        var newTask: Int? = 500
        override fun ready() = true
        override fun stackList() = (listOf("RootTask id=4 bounds=[0,0][100,100] displayId=0 userId=0\n" +
            "  taskId=480: com.android.settings/.S bounds=[0,0][50,100] userId=0 visible=true\n" +
            "  taskId=481: $prot/.Main bounds=[50,0][100,100] userId=0 visible=true") + roots).joinToString("\n")
        override fun recents() = "  * Recent #0: Task{ab #481 type=standard A=10000:$prot U=0 visible=true sz=1}"
        override fun toSideStage(taskId: Int, position: Int): Boolean { sideStage(taskId, position); return stageOk }
        override fun move(taskId: Int, displayId: Int): Boolean { moved += taskId to displayId; return true }
        fun launchOnVd(pkg: String): Boolean {
            newTask?.let { roots.add(0, "RootTask id=$it bounds=[0,0][100,100] displayId=9 userId=0\n  taskId=$it: $pkg/.M bounds=[0,0][100,100] userId=0 visible=true") }
            return true
        }
    }

    private fun launcher(f: Fake) = PaneLauncher(f, { TaskCleanup.Box(0, 0, 100, 100) }, pause = {})
    private fun go(f: Fake, l: PaneLauncher = launcher(f)) =
        l.launchInto("com.android.calculator2", 9, f.panes[0], { f.panes }) { f.launchOnVd("com.android.calculator2") }

    @Test fun landsInTheWorkPaneKeepingProtected() {
        val f = Fake()
        var pos = -1
        f.sideStage = { id, p -> pos = p; assertEquals(500, id); f.panes = listOf(Pane(12, "com.android.calculator2", left), f.panes[1]) }
        assertEquals(PaneLauncher.Result.InPane(500), go(f))
        assertEquals(0, pos) // left = top/left side stage position
        assertEquals(emptyList(), f.moved)
    }

    @Test fun replacingProtectedIsUndoneAndTheCommandRunsInTheBackground() {
        val f = Fake()
        f.sideStage = { _, _ ->
            f.panes = listOf(f.panes[0], Pane(12, "com.android.calculator2", right))
            f.roots[0] = f.roots[0].replace("displayId=9", "displayId=0")
        }
        val r = go(f)
        assertTrue(r is PaneLauncher.Result.Background)
        assertEquals(listOf(500 to 9), f.moved) // only Contralto's own claimed task, back to the virtual display
    }

    @Test fun commandFailureOrUnknownTaskMeansBackgroundWithoutTouchingAnything() {
        val f = Fake().apply { stageOk = false }
        assertEquals(PaneLauncher.Result.Background("split-screen command failed", 500), go(f))
        val g = Fake().apply { newTask = null }
        var called = false
        g.sideStage = { _, _ -> called = true }
        assertTrue(go(g) is PaneLauncher.Result.Background)
        assertTrue(!called)
        assertEquals(emptyList(), f.moved + g.moved)
    }

    @Test fun nothingLandedLeavesItOnTheVirtualDisplay() {
        val f = Fake()
        assertTrue(go(f) is PaneLauncher.Result.Background)
        assertEquals(emptyList(), f.moved) // still on display 9: nothing to undo
    }

    @Test fun bottomPaneUsesPositionOne() {
        val f = Fake()
        f.panes = listOf(Pane(10, prot, Bounds(0, 0, 100, 50)), Pane(11, "com.android.settings", Bounds(0, 50, 100, 100)))
        var pos = -1
        f.sideStage = { _, p -> pos = p }
        launcher(f).launchInto("com.android.calculator2", 9, f.panes[1], { f.panes }) { f.launchOnVd("com.android.calculator2") }
        assertEquals(1, pos)
        assertTrue(Panes.isSplit(f.panes))
    }

    @Test fun aLayoutChangeDisablesTheMethodForTheSession() {
        val f = Fake()
        f.sideStage = { _, _ -> // landed, but the divider moved: 50/50 -> 30/70
            f.panes = listOf(Pane(12, "com.android.calculator2", Bounds(0, 0, 30, 100)), Pane(11, prot, Bounds(30, 0, 100, 100)))
        }
        val l = launcher(f)
        val r = go(f, l)
        assertTrue(r is PaneLauncher.Result.Background && r.reason.startsWith("the layout changed"))
        assertTrue(l.disabled != null)
        var again = false
        f.sideStage = { _, _ -> again = true }
        assertTrue(go(f, l) is PaneLauncher.Result.Background)
        assertTrue(!again) // never tried again this session
    }

    @Test fun anyRatioAndArrangementWorks() {
        val f = Fake()
        f.panes = listOf(Pane(10, prot, Bounds(0, 0, 100, 70)), Pane(11, "com.android.settings", Bounds(0, 70, 100, 100)))
        var pos = -1
        f.sideStage = { _, p -> pos = p; f.panes = listOf(f.panes[0], Pane(12, "com.android.calculator2", Bounds(0, 70, 100, 100))) }
        val r = launcher(f).launchInto("com.android.calculator2", 9, f.panes[1], { f.panes }) { f.launchOnVd("com.android.calculator2") }
        assertEquals(PaneLauncher.Result.InPane(500), r)
        assertEquals(1, pos)
    }
}
