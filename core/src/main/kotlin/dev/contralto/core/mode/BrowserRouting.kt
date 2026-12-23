package dev.contralto.core.mode

import dev.contralto.core.mode.TaskCleanup.TaskRow

/**
 * How a URL is opened on Contralto's background virtual display without touching the owner's browser.
 *
 * Device finding (Chrome, Android 17): a plain VIEW intent goes through Chrome's trampoline to its tabbed activity and
 * MOVES the owner's existing Chrome task onto the virtual display (even with --activity-multiple-task). A Custom Tab is
 * a separate activity (its own task, Chrome's profile so logins work) and leaves the tabbed task alone. So:
 * - a browser that offers Custom Tabs is always used as a Custom Tab in the background (its tabbed window never lives
 *   on the virtual display, so it can never be pulled over either way);
 * - otherwise a plain VIEW only when the browser has no task on display 0;
 * - else refuse (last resort). If a Custom Tab ever moved the owner's task anyway, Contralto moves it back, stops using
 *   Custom Tabs for that browser ([customTabsBroken]) and says so.
 */
object BrowserRouting {
    enum class Route { CUSTOM_TAB, PLAIN, REFUSE }

    fun route(onMain: Boolean, supportsCustomTabs: Boolean, customTabsBroken: Boolean): Route = when {
        supportsCustomTabs && !customTabsBroken -> Route.CUSTOM_TAB
        !onMain -> Route.PLAIN
        else -> Route.REFUSE
    }

    /** Tasks of [pkg] that were on display 0 [before] and are on [vdId] [after]: pulled over, to be moved back. */
    fun pulledOver(before: List<TaskRow>, after: List<TaskRow>, pkg: String, vdId: Int): List<TaskRow> {
        val onMain = before.filter { it.displayId == 0 && it.pkg == pkg }.mapTo(HashSet()) { it.taskId }
        return after.filter { it.taskId in onMain && it.displayId == vdId }
    }

    /** `am start` extras that make Chrome (and other Custom Tabs browsers) open a Custom Tab: EXTRA_SESSION present. */
    val CUSTOM_TAB_EXTRAS = arrayOf("--esn", "android.support.customtabs.extra.SESSION")

    /**
     * Every task Contralto starts on its virtual display is kept out of the owner's Recents (FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS):
     * on 2026-12-18 the owner picked Contralto's background Custom Tab from the Edge-panel recents as "Chrome" and Android
     * pulled it into their split screen. The task still lives (follow-ups keep working).
     */
    const val EXCLUDE_FROM_RECENTS = "--activity-exclude-from-recents"

    /** `am start` for an app's launcher activity on the virtual display [display]. */
    fun launcherArgv(component: String, display: Int, newTask: Boolean): Array<String> =
        arrayOf("am", "start", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
            "-n", component, "--display", "$display", EXCLUDE_FROM_RECENTS) +
            (if (newTask) arrayOf("--activity-multiple-task") else emptyArray())

    /** `am start` VIEW of [url] in [pkg] on the virtual display (a Custom Tab when [customTab]). */
    fun viewArgv(url: String, pkg: String, appId: String, display: Int, customTab: Boolean): Array<String> =
        arrayOf("am", "start", "-a", "android.intent.action.VIEW", "-d", url, "-p", pkg,
            "--es", "com.android.browser.application_id", appId, "--display", "$display", EXCLUDE_FROM_RECENTS) +
            (if (customTab) CUSTOM_TAB_EXTRAS else emptyArray())
}
