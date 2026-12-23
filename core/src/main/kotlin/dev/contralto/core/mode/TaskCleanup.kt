package dev.contralto.core.mode

/**
 * Which of Contralto's own tasks to remove (pure policy; the app reads the task lists through Shizuku's shell).
 *
 * Rule: at most one Contralto task per app (per display). Contralto's tasks otherwise stay, so a follow-up command
 * (「ホテルを調べて」 … later 「予約して」) can continue in them. A task is Contralto's when it did not exist when Contralto first
 * launched something in a command and it is
 * - in the background: on Contralto's own virtual display (or, gone from it already, still in Recents, of an app Contralto
 *   launched there);
 * - in the foreground: of an app Contralto launched in that command.
 * Duplicates (several Contralto tasks of one app) go at once, keeping the most recent (top-most) one, or the one in front.
 * Home / the launcher and Contralto itself are never removed; tasks of other apps (other automations, the owner's) and
 * tasks that existed before never. Removal is task removal only, never a force-stop.
 */
object TaskCleanup {
    const val UNKNOWN_DISPLAY = -1

    /**
     * [displayId] is [UNKNOWN_DISPLAY] for a task seen only in Recents (no longer on any display). [activity]: its
     * top activity class when known; [visible]: shown on its display now.
     */
    data class TaskRow(
        val taskId: Int, val displayId: Int, val pkg: String?,
        val activity: String? = null, val visible: Boolean = false,
        /** A plain root task (not a split-screen / multi-window container holding several tasks). */
        val standalone: Boolean = true,
        /** The root task's bounds, and its (first) task's bounds, from `am stack list`. */
        val bounds: Box? = null,
        val taskBounds: Box? = null,
        /**
         * A plain FULLSCREEN task: standalone, and root and task both cover the whole display. False for split-screen
         * (2- and 3-way, app pairs), pop-up / freeform windows and minimized pop-ups. Set by [withFullscreen].
         */
        val fullscreen: Boolean = true,
    )

    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val area: Long get() = (right - left).toLong().coerceAtLeast(0) * (bottom - top).toLong().coerceAtLeast(0)
    }

    /**
     * Marks which rows are plain fullscreen tasks. `am stack list` has no windowing mode, so the bounds decide: the root
     * and its task must both equal the display's bounds ([displayBox]; when unknown, the largest root at the origin on
     * that display, normally Home). Rows without bounds are never fullscreen.
     */
    fun withFullscreen(rows: List<TaskRow>, displayBox: (Int) -> Box?): List<TaskRow> {
        val inferred = HashMap<Int, Box?>()
        fun boxOf(d: Int): Box? = displayBox(d) ?: inferred.getOrPut(d) {
            rows.filter { it.displayId == d && it.bounds != null && it.bounds.left == 0 && it.bounds.top == 0 }
                .maxByOrNull { it.bounds!!.area }?.bounds
        }
        return rows.map { r ->
            val full = boxOf(r.displayId)
            r.copy(fullscreen = r.standalone && full != null && r.bounds == full && (r.taskBounds == null || r.taskBounds == full))
        }
    }

    /**
     * POSITIVE ownership (since the 2026-12-18 incident, where an owner's split-screen child task was taken for a new
     * one): right after Contralto's own launch, the tasks Contralto may claim. Only plain root tasks live on [displayId] whose id is
     * absent from [beforeIds] (every task id seen just before the launch: root ids, the tasks inside multi-window roots,
     * and Recents) and above all of them (task ids only grow). Background: any such task on Contralto's virtual display;
     * foreground: only one of the launched [pkg]. Recents-only rows, unknown displays and child tasks never qualify.
     */
    fun claimAfterLaunch(
        rows: List<TaskRow>, beforeIds: Set<Int>, background: Boolean, displayId: Int, pkg: String?, never: Set<String>,
    ): List<TaskRow> {
        val max = beforeIds.maxOrNull() ?: return emptyList() // nothing known about "before": claim nothing
        val fresh = rows.filter { r ->
            r.standalone && r.fullscreen && r.displayId == displayId && r.taskId !in beforeIds && r.taskId > max &&
                r.pkg != null && r.pkg !in never && (background || r.pkg == pkg)
        }
        return if (background) fresh else fresh.take(1)
    }

    // ---- One display per app ("front wins"): an app is never on display 0 and Contralto's virtual display at once. ----

    /** A browser Custom Tab (Chrome: …customtabs.CustomTabActivity): its own activity and task, exempt from the rule. */
    fun isCustomTab(r: TaskRow): Boolean = r.activity?.contains(".customtabs.", ignoreCase = true) == true

    /**
     * Foreground command about to launch [pkg]: Contralto's task of it on the virtual display (not a Custom Tab), to move to
     * display 0 (continuity; else remove it) so no second task is created. Null: nothing to do.
     */
    fun toMain(rows: List<TaskRow>, pkg: String, vdId: Int): TaskRow? =
        rows.firstOrNull { it.displayId == vdId && it.pkg == pkg && !isCustomTab(it) }

    /**
     * Background command about to launch [pkg]: Contralto's own task of it on display 0 ([owned]), when not visible there and
     * the virtual display has none, to move onto the virtual display. Null: launch as usual (a fresh task; the owner's
     * tasks are never touched).
     */
    fun toVd(rows: List<TaskRow>, owned: Set<Int>, pkg: String, vdId: Int): TaskRow? {
        if (rows.any { it.displayId == vdId && it.pkg == pkg }) return null
        return rows.firstOrNull { it.displayId == 0 && it.pkg == pkg && it.taskId in owned && !it.visible }
    }

    /**
     * Tasks on the virtual display whose app is also on display 0 (the owner opened it, or Contralto's foreground task):
     * front wins, they go. Custom Tabs stay (the owner's tabbed browser is a different activity and task).
     */
    fun conflicts(rows: List<TaskRow>, vdId: Int): List<TaskRow> {
        val onMain = rows.filter { it.displayId == 0 }.mapNotNullTo(HashSet()) { it.pkg }
        return rows.filter { it.displayId == vdId && it.pkg in onMain && !isCustomTab(it) }
    }

    /** Live root tasks (top first, with display) plus Recents-only tasks (display unknown). */
    fun merge(stack: List<TaskRow>, recents: Map<Int, String?>): List<TaskRow> {
        val ids = stack.mapTo(HashSet()) { it.taskId }
        return stack + recents.filterKeys { it !in ids }.map { (id, pkg) -> TaskRow(id, UNKNOWN_DISPLAY, pkg) }
    }

    /**
     * Tasks in [after] that are not in [before]. Task ids only grow, so [before] may be the live tasks alone (one cheap
     * `am stack list`): a Recents-only task with an id at or below the highest one seen before is old too.
     */
    fun created(before: Collection<TaskRow>, after: List<TaskRow>): List<TaskRow> {
        val old = before.mapTo(HashSet()) { it.taskId }
        val max = old.maxOrNull() ?: return emptyList() // nothing known about "before": nothing is provably new
        return after.filter { it.taskId !in old && it.taskId > max }
    }

    /** Of the tasks [created] in a command, the ones that are Contralto's (see the class comment). */
    fun mine(
        created: List<TaskRow>,
        background: Boolean,
        /** Contralto's virtual display (background), else display 0. */
        displayId: Int,
        /** Packages Contralto launched (LaunchApp / OpenUrl target) in this command. */
        launched: Set<String>,
        /** Home / launcher and Contralto itself. */
        never: Set<String>,
    ): List<TaskRow> = created.filter { r ->
        val pkg = r.pkg ?: return@filter false
        if (pkg in never) return@filter false
        when (r.displayId) {
            displayId -> background || pkg in launched
            UNKNOWN_DISPLAY -> pkg in launched
            else -> false
        }
    }

    /**
     * Contralto's duplicate tasks to remove. [owned]: Contralto's tasks as they are now, live ones top first, Recents-only ones
     * after. Per app (and display; a Recents-only task joins its app's live group) the first one stays, or
     * [frontTaskId] when it is in the group.
     */
    fun duplicates(owned: List<TaskRow>, frontTaskId: Int?): List<TaskRow> {
        val liveDisplay = HashMap<String, Int>()
        owned.forEach { r -> if (r.pkg != null && r.displayId != UNKNOWN_DISPLAY) liveDisplay.putIfAbsent(r.pkg, r.displayId) }
        val groups = owned.filter { it.pkg != null }
            .groupBy { r -> r.pkg!! to (if (r.displayId == UNKNOWN_DISPLAY) liveDisplay[r.pkg] ?: UNKNOWN_DISPLAY else r.displayId) }
        return groups.values.flatMap { g ->
            val keep = g.firstOrNull { it.taskId == frontTaskId } ?: g.first()
            g.filter { it !== keep }
        }
    }

    /** Everything left on Contralto's virtual display (when it is released): it is Contralto's own display. */
    fun onDisplay(rows: List<TaskRow>, displayId: Int, never: Set<String>): List<TaskRow> =
        rows.filter { it.displayId == displayId && it.pkg !in never }

    /** An existing task of [pkg] on [displayId] to bring forward instead of creating another one. */
    fun reusable(rows: List<TaskRow>, pkg: String, displayId: Int): TaskRow? =
        rows.firstOrNull { it.displayId == displayId && it.pkg == pkg }

    private val RECENT = Regex("""^\s*\* Recent #\d+: Task\{\w+ #(\d+)(.*)$""")
    private val PKG_ON_LINE = Regex("""\b[AI]=(?:\d+:)?([\w.]+)""")
    private val REAL = Regex("""^\s*realActivity=\{?([\w.]+)/""")

    /** `dumpsys activity recents` → taskId → package (realActivity=, else A= / I= on the task line). */
    fun parseRecents(text: String): Map<Int, String?> {
        val out = LinkedHashMap<Int, String?>()
        var cur: Int? = null
        for (line in text.lineSequence()) {
            val m = RECENT.find(line)
            if (m != null) {
                cur = m.groupValues[1].toInt()
                out[cur] = PKG_ON_LINE.find(m.groupValues[2])?.groupValues?.get(1)
                continue
            }
            val c = cur ?: continue
            REAL.find(line)?.let { out[c] = it.groupValues[1] }
        }
        return out
    }
}
