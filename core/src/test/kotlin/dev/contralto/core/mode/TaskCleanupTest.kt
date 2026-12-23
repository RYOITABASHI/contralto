package dev.contralto.core.mode

import dev.contralto.core.mode.TaskCleanup
import dev.contralto.core.mode.TaskCleanup.TaskRow
import dev.contralto.core.mode.TaskCleanup.UNKNOWN_DISPLAY
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TaskCleanupTest {
    private val never = setOf("com.example.home", "dev.contralto.app")
    private val vd = 7

    private val before = listOf(
        TaskRow(1, 0, "com.example.home"),
        TaskRow(2, 0, "com.android.chrome"), // the owner's Chrome
        TaskRow(3, 0, "com.android.settings"),
    )

    @Test fun contraltosTasksInTheBackgroundAreEverythingNewOnItsDisplay() {
        val after = listOf(
            TaskRow(20, vd, "com.android.settings"), TaskRow(21, vd, "com.example.calc"),
            TaskRow(23, UNKNOWN_DISPLAY, "com.example.clock"), // finished, still in Recents
            TaskRow(24, 0, "com.example.other"), // another automation on display 0
        ) + before
        val mine = TaskCleanup.mine(TaskCleanup.created(before, after), background = true, displayId = vd,
            launched = setOf("com.android.settings", "com.example.clock"), never = never)
        assertEquals(listOf(20, 21, 23), mine.map { it.taskId })
    }

    @Test fun contraltosTasksInTheForegroundAreThoseOfAppsItLaunched() {
        val after = listOf(
            TaskRow(31, 0, "com.example.clock"), TaskRow(30, 0, "com.example.calc"),
            TaskRow(32, 0, "com.example.other"), // not launched by Contralto: never touched
            TaskRow(33, 0, "com.example.home"),
        ) + before
        val mine = TaskCleanup.mine(TaskCleanup.created(before, after), false, 0,
            setOf("com.example.calc", "com.example.clock", "com.example.home"), never)
        assertEquals(listOf(31, 30), mine.map { it.taskId })
    }

    @Test fun oneTaskPerAppTheMostRecentStays() {
        val owned = listOf(
            TaskRow(42, vd, "com.example.calc"), TaskRow(41, vd, "com.example.clock"), TaskRow(40, vd, "com.example.calc"),
            TaskRow(44, 0, "com.example.calc"), // another display: its own group
            TaskRow(39, UNKNOWN_DISPLAY, "com.example.clock"), // Recents-only leftover of the clock
        )
        assertEquals(listOf(40, 39), TaskCleanup.duplicates(owned, frontTaskId = null).map { it.taskId })
    }

    @Test fun theTaskInFrontStaysEvenIfOlder() {
        val owned = listOf(TaskRow(51, 0, "com.example.calc"), TaskRow(50, 0, "com.example.calc"))
        assertEquals(listOf(51), TaskCleanup.duplicates(owned, frontTaskId = 50).map { it.taskId })
    }

    @Test fun preExistingTasksAreNeverMine() {
        assertEquals(emptyList(), TaskCleanup.mine(TaskCleanup.created(before, before), false, 0, setOf("com.android.chrome"), never))
    }

    @Test fun oldRecentsOnlyTasksAndAnUnknownBeforeAreNotNew() {
        val after = before + TaskRow(2, UNKNOWN_DISPLAY, "x.y").copy(taskId = 0) + TaskRow(9, 0, "a.b")
        assertEquals(listOf(9), TaskCleanup.created(before, after).map { it.taskId })
        assertEquals(emptyList(), TaskCleanup.created(emptyList(), after))
    }

    @Test fun unknownPackageIsNeverMine() {
        assertEquals(emptyList(), TaskCleanup.mine(listOf(TaskRow(60, vd, null)), true, vd, emptySet(), never))
        assertEquals(emptyList(), TaskCleanup.duplicates(listOf(TaskRow(61, vd, null), TaskRow(62, vd, null)), null))
    }

    @Test fun releaseAndReuse() {
        val rows = listOf(TaskRow(70, vd, "a.b"), TaskRow(71, 0, "a.b"), TaskRow(72, vd, "dev.contralto.app"))
        assertEquals(listOf(70), TaskCleanup.onDisplay(rows, vd, never).map { it.taskId })
        assertEquals(70, TaskCleanup.reusable(rows, "a.b", vd)?.taskId)
        assertNull(TaskCleanup.reusable(rows, "c.d", vd))
    }

    @Test fun mergeAndParseRecents() {
        val dump = """
            |  Recent tasks:
            |  * Recent #0: Task{a1 #101 type=home A=10045:com.example.home U=0 visible=true sz=1}
            |    realActivity=com.example.home/.Home
            |  * Recent #1: Task{b2 #102 type=standard A=10123:com.android.chrome U=0 visible=false sz=1}
            |    realActivity={com.android.chrome/com.google.android.apps.chrome.Main}
            |  * Recent #2: Task{c3 #103 type=standard I=com.example.calc/.Calc U=0 visible=false sz=1}
        """.trimMargin()
        val r = TaskCleanup.parseRecents(dump)
        assertEquals(mapOf(101 to "com.example.home", 102 to "com.android.chrome", 103 to "com.example.calc"), r)
        val merged = TaskCleanup.merge(listOf(TaskRow(101, 0, "com.example.home")), r)
        assertEquals(listOf(101, 102, 103), merged.map { it.taskId })
        assertEquals(UNKNOWN_DISPLAY, merged[1].displayId)
    }
}
