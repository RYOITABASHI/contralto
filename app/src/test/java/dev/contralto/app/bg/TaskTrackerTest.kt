package dev.contralto.app.bg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TaskTrackerTest {
    /**
     * A fake device. Plain tasks are root tasks of their own; [split] roots hold several child tasks (split screen).
     * Removal / moves only work on root ids that exist.
     */
    private class FakeShell : TaskShell {
        val tasks = mutableListOf<Triple<Int, Int, String>>() // root id, display, pkg (top first)
        val split = mutableMapOf<Int, List<Pair<Int, String>>>() // root id -> child (id, pkg)
        val recentsOnly = mutableMapOf<Int, String>()
        val removed = mutableListOf<Int>()
        val moved = mutableListOf<Pair<Int, Int>>()
        var stuck = setOf<Int>()
        var canMove = true
        var up = true
        var visible = setOf<Int>()
        var activity = mapOf<Int, String>()
        /** Root / task bounds per id (default: the whole 100x100 display). */
        val box = mutableMapOf<Int, String>()
        override fun ready() = up
        override fun stackList() = tasks.joinToString("\n") { (id, d, p) ->
            val kids = split[id] ?: listOf(id to p)
            "RootTask id=$id bounds=${box[id] ?: FULL} displayId=$d userId=0\n" + kids.joinToString("\n") { (k, kp) ->
                "  taskId=$k: $kp/${activity[k] ?: ".Main"} bounds=${box[k] ?: FULL} userId=0 visible=${k in visible}"
            }
        }
        override fun recents() = (tasks.flatMap { (id, _, p) -> split[id] ?: listOf(id to p) } + recentsOnly.toList())
            .joinToString("\n") { (id, p) -> "  * Recent #0: Task{ab #$id type=standard A=10000:$p U=0 visible=false sz=1}" }
        override fun remove(taskId: Int): Boolean {
            removed += taskId
            if (taskId !in stuck) tasks.removeAll { it.first == taskId }
            return true
        }
        override fun move(taskId: Int, displayId: Int): Boolean {
            moved += taskId to displayId
            if (canMove) { val t = tasks.first { it.first == taskId }; tasks[tasks.indexOf(t)] = Triple(taskId, displayId, t.third) }
            return true
        }
        fun at(id: Int) = tasks.first { it.first == id }.second
        fun launch(id: Int, d: Int, p: String) { tasks.add(0, Triple(id, d, p)) }
        fun toFront(id: Int) { val t = tasks.first { it.first == id }; tasks.remove(t); tasks.add(0, t) }
        fun ids() = tasks.map { it.first }.sorted()
    }

    private companion object { const val FULL = "[0,0][100,100]" }

    private val home = "com.example.home"
    private var on = true
    private var vd = 9
    private fun tracker(sh: FakeShell) = TaskTracker(sh, { on }, { setOf(home, "dev.contralto.app") }, pause = {}, vdId = { vd })

    private fun device() = FakeShell().apply {
        launch(1, 0, home); launch(2, 0, "com.android.settings"); launch(3, 0, "com.android.chrome") // the owner's
    }

    /** Contralto's own launch, as ExecutionSurfaces does it. */
    private fun TaskTracker.contraltoLaunch(sh: FakeShell, pkg: String, bg: Boolean, id: Int?) {
        beforeLaunch(pkg, bg, if (bg) vd else 0)
        if (id != null) sh.launch(id, if (bg) vd else 0, pkg)
        afterLaunch()
    }

    @Test fun regressionOwnersSplitScreenChromeIsNeverContraltos() {
        // 2026-12-18: the owner's Chrome (child task 48200) inside split-screen root 4, its id above every root id.
        val sh = FakeShell().apply {
            launch(1, 0, home); launch(48199, 0, "com.example.calc")
            launch(4, 0, "com.example.protected"); split[4] = listOf(48119 to "com.example.protected", 48200 to "com.android.chrome")
        }
        val t = tracker(sh)
        t.contraltoLaunch(sh, "com.android.chrome", bg = true, id = 48202) // Contralto's Custom Tab on the virtual display
        val r = t.finish(null)!!
        assertEquals(emptyList(), sh.removed)
        assertEquals(listOf(48202), t.owned().map { it.taskId })
        assertEquals(1, r.created)
        assertEquals(0, t.onMemoryPressure().let { sh.removed.count { it != 48202 } }) // never the owner's
        assertEquals(0, t.refused)
    }

    @Test fun theLatestBackgroundResultGoesToTheOwnersScreenAndIsTheirs() {
        for (cleanup in listOf(true, false)) {
            on = cleanup
            val sh = device(); val t = tracker(sh)
            assertEquals(TaskTracker.Shown.NOTHING, t.showLatest())
            t.contraltoLaunch(sh, "com.example.calc", bg = true, id = 20)
            t.contraltoLaunch(sh, "com.example.maps", bg = true, id = 21)
            t.finish(null)
            assertEquals(TaskTracker.Shown.DONE, t.showLatest())
            assertEquals(listOf(21 to 0), sh.moved)
            assertEquals(false, 21 in t.owned().map { it.taskId })
            t.onMemoryPressure()
            assertEquals(false, 21 in sh.removed)
        }
        on = true
        val sh = device().apply { canMove = false }; val t = tracker(sh)
        t.contraltoLaunch(sh, "com.example.maps", bg = true, id = 21)
        assertEquals(TaskTracker.Shown.FAILED, t.showLatest())
    }

    @Test fun foregroundClaimsOnlyTheLaunchedAppsNewTask() {
        val sh = device(); val t = tracker(sh)
        t.beforeLaunch("com.example.calc", false, 0)
        sh.launch(10, 0, "com.example.calc"); sh.launch(11, 0, "com.example.other") // another automation meanwhile
        t.afterLaunch()
        assertEquals(listOf(10), t.owned().map { it.taskId })
    }

    @Test fun reusedOrPreExistingTasksAreNotClaimed() {
        val sh = device(); val t = tracker(sh)
        t.contraltoLaunch(sh, "com.android.settings", bg = false, id = null) // Android brought the owner's Settings forward
        assertEquals(emptyList(), t.owned())
        sh.recentsOnly[50] = "com.example.calc" // a high id seen only in Recents
        t.contraltoLaunch(sh, "com.example.calc", bg = false, id = 40) // below it: not provably new
        assertEquals(emptyList(), t.owned())
    }

    @Test fun aDuplicateOfContraltosOwnGoesAndTheMostRecentStays() {
        val sh = device(); val t = tracker(sh)
        t.contraltoLaunch(sh, "com.example.calc", true, 20); t.finish(null)
        t.contraltoLaunch(sh, "com.example.calc", true, 21); sh.launch(22, 0, "com.example.other")
        val r = t.finish(null)!!
        assertEquals(listOf(20), sh.removed)
        assertEquals(1, r.owned)
        assertEquals(listOf(1, 2, 3, 21, 22), sh.ids())
    }

    @Test fun theTaskInFrontIsKeptOverANewerDuplicate() {
        val sh = device(); val t = tracker(sh)
        t.contraltoLaunch(sh, "com.example.calc", false, 30); t.finish("com.example.calc")
        t.contraltoLaunch(sh, "com.example.calc", false, 31); sh.toFront(30)
        t.finish("com.example.calc")
        assertEquals(listOf(31), sh.removed)
    }

    @Test fun nothingIsRemovedByTimeOrByCommandsThatLaunchNothing() {
        val sh = device(); val t = tracker(sh)
        t.contraltoLaunch(sh, "com.example.calc", true, 40); t.finish(null)
        assertNull(t.finish(null))
        assertEquals(emptyList(), sh.removed)
    }

    @Test fun memoryPressureRemovesContraltosTasksButNotTheOneInFrontNorOthers() {
        val sh = device(); val t = tracker(sh)
        t.contraltoLaunch(sh, "com.example.calc", false, 50)
        t.contraltoLaunch(sh, "com.example.clock", false, 51)
        t.finish("com.example.clock")
        assertEquals(1, t.onMemoryPressure())
        assertEquals(listOf(50), sh.removed)
        on = false
        assertEquals(0, t.onMemoryPressure())
    }

    @Test fun contraltosTaskPutIntoSplitScreenIsForgottenNotRemoved() {
        val sh = device(); val t = tracker(sh)
        t.contraltoLaunch(sh, "com.example.calc", false, 55); t.finish("com.example.calc")
        // The owner puts Contralto's calculator into split screen: now a child of root 56.
        sh.tasks.removeAll { it.first == 55 }; sh.launch(56, 0, "com.example.calc"); sh.split[56] = listOf(55 to "com.example.calc", 3 to "com.android.chrome")
        assertEquals(0, t.onMemoryPressure())
        assertEquals(emptyList(), sh.removed)
        assertEquals(emptyList(), t.owned())
    }

    @Test fun releaseForgetsTheDisplaysTasks() {
        val sh = device(); val t = tracker(sh)
        t.contraltoLaunch(sh, "com.example.calc", true, 60); t.finish(null)
        t.onDisplayReleased(9)
        assertEquals(emptyList(), t.owned())
    }

    @Test fun leftoversAreCounted() {
        val sh = device().apply { stuck = setOf(70) }; val t = tracker(sh)
        t.contraltoLaunch(sh, "x.y", true, 70); t.finish(null)
        t.contraltoLaunch(sh, "x.y", true, 71)
        assertEquals(1, t.finish(null)!!.left)
    }

    @Test fun offOrNoShizukuMeansNothingHappens() {
        val sh = device(); val t = tracker(sh)
        on = false
        t.contraltoLaunch(sh, "com.example.calc", false, 80)
        assertNull(t.finish(home))
        on = true; sh.up = false
        t.contraltoLaunch(sh, "com.example.calc", false, 81)
        assertNull(t.finish(home))
        assertEquals(emptyList(), sh.removed)
        assertEquals(emptyList(), t.owned())
    }

    @Test fun offMeansNoRemovalOnMemoryPressureEither() {
        val sh = device(); val t = tracker(sh)
        t.beforeLaunch("com.example.calc", false, 0); sh.launch(85, 0, "com.example.calc"); t.finish(home)
        on = false
        assertEquals(0, t.onMemoryPressure())
        assertEquals(emptyList(), sh.removed)
    }

    @Test fun reuseFindsALiveTaskOnThatDisplay() {
        val sh = device(); val t = tracker(sh)
        sh.launch(90, 9, "com.example.calc")
        assertEquals(90, t.reusable("com.example.calc", 9)?.taskId)
        assertNull(t.reusable("com.example.calc", 0))
    }

    // ---- one display per app ("front wins"), Contralto's tasks only ----

    @Test fun foregroundLaunchMovesContraltosBackgroundTaskToTheFront() {
        val sh = device(); val t = tracker(sh)
        t.contraltoLaunch(sh, "com.example.calc", true, 100); t.finish(null)
        assertEquals("moved to front", t.prepareLaunch("com.example.calc", background = false))
        assertEquals(0, sh.at(100))
        assertEquals(emptyList(), sh.removed)
    }

    @Test fun foregroundLaunchRemovesContraltosTaskWhenItCannotBeMovedButNeverAnUnownedOne() {
        val sh = device().apply { canMove = false }; val t = tracker(sh)
        t.contraltoLaunch(sh, "com.example.calc", true, 101)
        assertEquals("removed from background", t.prepareLaunch("com.example.calc", false))
        assertEquals(listOf(101), sh.removed)
        sh.launch(102, 9, "com.example.clock") // on the display but never claimed
        assertNull(t.prepareLaunch("com.example.clock", false))
        assertEquals(listOf(101), sh.removed)
    }

    @Test fun backgroundLaunchTakesOnlyContraltosHiddenTaskFromTheFront() {
        val sh = device(); val t = tracker(sh)
        t.contraltoLaunch(sh, "com.example.calc", false, 110)
        t.contraltoLaunch(sh, "com.example.clock", false, 111); sh.visible = setOf(111)
        t.finish("com.example.clock")
        assertEquals("moved to background", t.prepareLaunch("com.example.calc", true))
        assertEquals(9, sh.at(110))
        assertNull(t.prepareLaunch("com.example.clock", true))
        assertNull(t.prepareLaunch("com.android.settings", true))
        assertEquals(listOf(110 to 9), sh.moved)
    }

    @Test fun sweepRemovesOnlyContraltosBackgroundTasksOfAppsInFrontAndKeepsCustomTabs() {
        val sh = device(); val t = tracker(sh)
        t.contraltoLaunch(sh, "com.android.settings", true, 120) // the owner has Settings (2) on display 0
        t.contraltoLaunch(sh, "com.android.chrome", true, 121); sh.activity = mapOf(121 to "org.chromium.chrome.browser.customtabs.CustomTabActivity")
        t.contraltoLaunch(sh, "com.example.calc", true, 122)
        sh.launch(123, 9, "com.android.settings") // on the display, not claimed: never removed
        assertEquals(1, t.sweep())
        assertEquals(listOf(120), sh.removed)
        vd = -1
        assertEquals(0, t.sweep())
    }

    @Test fun aBackgroundTaskTheOwnerTookToTheFrontIsNoLongerContraltos() {
        val sh = device(); val t = tracker(sh)
        t.contraltoLaunch(sh, "com.example.calc", true, 130); t.finish(null)
        sh.move(130, 0); sh.moved.clear()
        t.sweep()
        assertEquals(emptyList(), t.owned())
        assertEquals(0, t.onMemoryPressure())
        assertEquals(emptyList(), sh.removed)
    }

    // ---- Fold multi-window ----

    @Test fun threeWaySplitWithChildIdsAboveEveryRootIsNeverClaimed() {
        val sh = device(); val t = tracker(sh)
        t.beforeLaunch("com.example.calc", false, 0)
        sh.launch(300, 0, "com.example.calc")
        sh.split[300] = listOf(301 to "com.example.calc", 302 to "com.example.clock", 303 to "com.android.chrome")
        t.afterLaunch()
        assertEquals(emptyList(), t.owned())
        t.finish("com.example.calc"); t.onMemoryPressure()
        assertEquals(emptyList(), sh.removed)
    }

    @Test fun appPairCreatingTwoNewChildrenAtOnceIsNeverClaimed() {
        val sh = device(); val t = tracker(sh)
        t.beforeLaunch("com.example.calc", false, 0)
        sh.launch(310, 0, "com.example.calc"); sh.split[310] = listOf(311 to "com.example.calc", 312 to "com.example.clock")
        t.afterLaunch()
        assertEquals(emptyList(), t.owned())
    }

    @Test fun popUpWindowsAndMinimizedBubblesAreNeverClaimed() {
        val sh = device(); val t = tracker(sh)
        t.beforeLaunch("com.example.calc", false, 0)
        sh.launch(320, 0, "com.example.calc"); sh.box[320] = "[10,10][60,70]"            // pop-up
        sh.launch(321, 0, "com.example.calc"); sh.box[321] = "[90,40][98,48]"            // minimized bubble
        t.afterLaunch()
        assertEquals(emptyList(), t.owned())
    }

    @Test fun aClaimedTaskThatGoesSplitOrPopUpIsForgottenNotRemoved() {
        val sh = device(); val t = tracker(sh)
        t.contraltoLaunch(sh, "com.example.calc", false, 330); t.finish("com.example.calc")
        t.contraltoLaunch(sh, "com.example.clock", false, 331); t.finish("com.example.clock")
        assertEquals(listOf(330, 331), t.owned().map { it.taskId }.sorted())
        sh.box[330] = "[0,0][50,100]"                       // the owner moved the calculator into split / a pop-up
        sh.box[331] = "[5,5][95,60]"
        assertEquals(0, t.onMemoryPressure())
        assertEquals(emptyList(), sh.removed)
        assertEquals(emptyList(), t.owned())
        sh.box.clear()                                       // back to fullscreen later: still not Contralto's
        assertEquals(0, t.onMemoryPressure())
        assertEquals(emptyList(), sh.removed)
    }
}
