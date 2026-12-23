package dev.contralto.core.mode

import dev.contralto.core.mode.BrowserRouting.Route
import dev.contralto.core.mode.TaskCleanup.TaskRow
import kotlin.test.Test
import kotlin.test.assertEquals

class BrowserRoutingTest {
    @Test fun customTabWheneverTheBrowserOffersIt() {
        assertEquals(Route.CUSTOM_TAB, BrowserRouting.route(onMain = true, supportsCustomTabs = true, customTabsBroken = false))
        assertEquals(Route.CUSTOM_TAB, BrowserRouting.route(onMain = false, supportsCustomTabs = true, customTabsBroken = false))
    }

    @Test fun plainOnlyWhenTheOwnersBrowserIsNotOpenElseRefuse() {
        assertEquals(Route.PLAIN, BrowserRouting.route(onMain = false, supportsCustomTabs = false, customTabsBroken = false))
        assertEquals(Route.REFUSE, BrowserRouting.route(onMain = true, supportsCustomTabs = false, customTabsBroken = false))
        assertEquals(Route.REFUSE, BrowserRouting.route(onMain = true, supportsCustomTabs = true, customTabsBroken = true))
        assertEquals(Route.PLAIN, BrowserRouting.route(onMain = false, supportsCustomTabs = true, customTabsBroken = true))
    }

    @Test fun pulledOverFindsOnlyTheOwnersTaskThatMoved() {
        val before = listOf(TaskRow(5, 0, "com.android.chrome"), TaskRow(6, 0, "x.y"), TaskRow(7, 9, "com.android.chrome"))
        val after = listOf(TaskRow(5, 9, "com.android.chrome"), TaskRow(6, 0, "x.y"), TaskRow(7, 9, "com.android.chrome"), TaskRow(8, 9, "com.android.chrome"))
        assertEquals(listOf(5), BrowserRouting.pulledOver(before, after, "com.android.chrome", 9).map { it.taskId })
        assertEquals(emptyList(), BrowserRouting.pulledOver(before, before, "com.android.chrome", 9))
    }

    @Test fun backgroundLaunchesAreKeptOutOfRecents() {
        val l = BrowserRouting.launcherArgv("com.example/.Main", 18, newTask = true)
        kotlin.test.assertTrue("--activity-exclude-from-recents" in l)
        kotlin.test.assertTrue("--activity-multiple-task" in l)
        kotlin.test.assertEquals("18", l[l.indexOf("--display") + 1])
        val v = BrowserRouting.viewArgv("https://example.com", "com.android.chrome", "dev.contralto.app", 19, customTab = true)
        kotlin.test.assertTrue("--activity-exclude-from-recents" in v)
        kotlin.test.assertTrue(v.toList().containsAll(BrowserRouting.CUSTOM_TAB_EXTRAS.toList()))
        kotlin.test.assertTrue("--activity-exclude-from-recents" in BrowserRouting.viewArgv("u", "p", "a", 1, customTab = false))
    }
}
