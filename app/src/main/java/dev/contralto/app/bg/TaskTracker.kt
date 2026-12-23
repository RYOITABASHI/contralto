package dev.contralto.app.bg

import android.util.Log
import dev.contralto.core.mode.TaskCleanup
import dev.contralto.core.mode.TaskCleanup.TaskRow

/** The shell side of task cleanup (Shizuku in the app, a fake in tests). */
interface TaskShell {
    fun ready(): Boolean
    /** `am stack list` */
    fun stackList(): String
    /** `dumpsys activity recents` */
    fun recents(): String
    /** Task removal only (`am stack remove <id>`), never a force-stop. */
    fun remove(taskId: Int): Boolean
    /** Moves a root task to another display (`am display move-stack <id> <display>`). */
    fun move(taskId: Int, displayId: Int): Boolean
}

object ShizukuTaskShell : TaskShell {
    override fun ready() = ShizukuShell.status() == ShizukuShell.Status.READY
    override fun stackList() = ShizukuShell.exec("am", "stack", "list", quiet = true).out
    override fun recents() = ShizukuShell.exec("dumpsys", "activity", "recents", quiet = true).out
    override fun remove(taskId: Int) = ShizukuShell.exec("am", "stack", "remove", "$taskId", quiet = true).code == 0
    override fun move(taskId: Int, displayId: Int) =
        ShizukuShell.exec("am", "display", "move-stack", "$taskId", "$displayId", quiet = true).code == 0
}

/**
 * Tracks the tasks Contralto itself created and keeps at most one per app ([TaskCleanup]).
 *
 * Ownership is POSITIVE (since the 2026-12-18 incident, when a diff took the owner's split-screen Chrome for a new
 * task and removed it): right before each of Contralto's own launches every task id is recorded (root ids, tasks inside
 * multi-window roots, Recents); right after the launch, only a new plain root task on the launch's display (foreground:
 * of the launched app) is claimed ([TaskCleanup.claimAfterLaunch]). Nothing else is ever Contralto's, and the remover refuses
 * any id that is not ([removeOwned]).
 *
 * - Command end: duplicates among Contralto's own tasks go (one per app; the most recent, or the one in front, stays).
 *   Nothing is removed by time, so follow-up commands continue in Contralto's tasks.
 * - Front wins ([prepareLaunch], [sweep]): an app is not kept on both displays; only Contralto's tasks are moved or removed.
 * - Memory pressure ([onMemoryPressure]): Contralto's tasks go (not the one in front). Virtual display release removes its
 *   content ([onDisplayReleased] forgets it). Off ([enabled] false): nothing is claimed, moved or removed.
 * Only plain FULLSCREEN root tasks are ever claimed: split screen (2- and 3-way, app pairs from the edge panel), pop-up /
 * freeform windows and minimized pop-ups never are, whatever their ids. A task of Contralto's that the owner takes over
 * (shows up on display 0 by itself, or goes into split screen / a pop-up window) is forgotten, never removed. Package names stay here (debug op "tasks"); metrics get counts only.
 */
class TaskTracker(
    private val shell: TaskShell,
    private val enabled: () -> Boolean,
    /** Home / launcher and Contralto itself. */
    private val never: () -> Set<String>,
    private val report: (Report) -> Unit = {},
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
    /** Contralto's virtual display, or Display.INVALID_DISPLAY (-1) when there is none. */
    private val vdId: () -> Int = { -1 },
    /** A display's full bounds (rotation-aware), null when unknown (then inferred from the task list). */
    private val displayBox: (Int) -> TaskCleanup.Box? = { null },
) {
    data class Report(
        val background: Boolean, val created: Int, val removed: Int, val owned: Int, val left: Int,
        val removedPkgs: List<String>, val ownedPkgs: List<String>,
    )

    /** Every task id seen right before the pending launch (null: no launch pending). */
    private var beforeIds: Set<Int>? = null
    private var pendingPkg: String? = null
    private var pendingBg = false
    private var pendingDisplay = 0
    private var claimed = 0
    private var background = false
    private var used = false
    private val owned = LinkedHashMap<Int, TaskRow>()

    @Volatile var last: Report? = null
        private set
    /** Removal attempts refused because the id was not Contralto's (counts only; should stay 0). */
    @Volatile var refused = 0
        private set

    /** Contralto's tasks as last seen (debug). */
    @Synchronized fun owned(): List<TaskRow> = owned.values.toList()

    /** Right before Contralto launches [pkg] (null: a URL whose app is unknown) on [displayId]. Blocking (shell). */
    @Synchronized
    fun beforeLaunch(pkg: String?, background: Boolean, displayId: Int) {
        beforeIds = null
        if (!enabled() || !shell.ready()) return
        val ids = VirtualDisplayHost.allTaskIds(shell.stackList()) + TaskCleanup.parseRecents(shell.recents()).keys
        if (ids.isEmpty()) return // unreadable: claim nothing
        beforeIds = ids
        pendingPkg = pkg; pendingBg = background; pendingDisplay = displayId
        this.background = background
        used = true
    }

    /** Right after that launch (the executor waited for it to settle): claim Contralto's new task(s). Blocking (shell). */
    @Synchronized
    fun afterLaunch() {
        val b = beforeIds ?: return
        beforeIds = null
        val mine = TaskCleanup.claimAfterLaunch(stack(), b, pendingBg, pendingDisplay, pendingPkg, never())
        mine.forEach { owned[it.taskId] = it }
        claimed += mine.size
    }

    /**
     * One display per app ("front wins"), before Contralto launches [pkg]. Foreground: Contralto's task of it on the virtual
     * display is moved to display 0 (else removed), so the launch brings it forward instead of creating another.
     * Background: Contralto's own hidden task of it on display 0 is moved onto the virtual display (else a fresh task is used;
     * the owner's tasks are never touched). Only Contralto's own tasks. Blocking (shell). Returns what was done, for logs.
     */
    @Synchronized
    fun prepareLaunch(pkg: String, background: Boolean): String? {
        val vd = vdId()
        if (!enabled() || vd < 0 || !shell.ready()) return null
        val rows = refresh(stack(), vd)
        return if (!background) {
            val t = TaskCleanup.toMain(rows.filter { it.taskId in owned }, pkg, vd) ?: return null
            if (moveTo(t, 0)) "moved to front" else { removeOwned(listOf(t)); "removed from background" }
        } else {
            val t = TaskCleanup.toVd(rows, owned.keys, pkg, vd) ?: return null
            if (moveTo(t, vd)) "moved to background" else null
        }
    }

    /**
     * Front wins: Contralto's tasks on the virtual display whose app is also on display 0 go (Custom Tabs stay). Called at
     * command start / end and every 30 s by the service. Returns how many were removed.
     */
    @Synchronized
    fun sweep(): Int {
        val vd = vdId()
        if (!enabled() || vd < 0 || !shell.ready()) return 0
        val rows = refresh(stack(), vd)
        val c = TaskCleanup.conflicts(rows, vd).filter { it.taskId in owned }
        if (c.isEmpty()) return 0
        val left = removeOwned(c)
        Log.i(TAG, "front wins: removed ${c.size - left} background task(s) of apps open on the main display")
        return c.size - left
    }

    enum class Shown { DONE, NOTHING, FAILED }

    /**
     * 「表で見せて」: the task on top of Contralto's virtual display goes to the owner's screen. From then on it is the
     * owner's, never removed by Contralto. Works without cleanup too: only Contralto puts tasks on its display. Blocking.
     */
    @Synchronized
    fun showLatest(): Shown {
        val vd = vdId()
        if (vd < 0 || !shell.ready()) return Shown.NOTHING
        val t = stack().firstOrNull { it.displayId == vd && it.pkg != null && it.pkg !in never() } ?: return Shown.NOTHING
        shell.move(t.taskId, 0)
        for (i in 0 until RECHECKS) {
            if (i > 0) pause(RECHECK_MS)
            val now = stack().firstOrNull { it.taskId == t.taskId } ?: break
            if (now.displayId == 0) { owned.remove(t.taskId); return Shown.DONE }
        }
        return Shown.FAILED
    }

    /** A live task of [pkg] on [displayId] to reuse instead of starting another one (null: none). */
    fun reusable(pkg: String, displayId: Int): TaskRow? =
        if (!shell.ready()) null else TaskCleanup.reusable(stack(), pkg, displayId)

    /** When the command ends. [frontPkg]: the app in front on display 0 (foreground), if known. */
    @Synchronized
    fun finish(frontPkg: String?): Report? {
        beforeIds = null
        if (!used) return null
        used = false
        val created = claimed
        claimed = 0
        if (!enabled() || !shell.ready()) return null
        return try {
            val stackNow = stack()
            val live = refresh(stackNow, vdId()).filter { it.taskId in owned }     // Contralto's, current state, top first
            val front = stackNow.firstOrNull { it.displayId == 0 }?.takeIf { frontPkg == null || it.pkg == frontPkg }
            val dups = TaskCleanup.duplicates(live, front?.taskId)
            val left = removeOwned(dups)
            Report(background, created, dups.size - left, owned.size, left,
                dups.mapNotNull { it.pkg }, owned.values.mapNotNull { it.pkg })
                .also { last = it; report(it) }
        } catch (e: Exception) {
            Log.w(TAG, "cleanup failed: ${e::class.simpleName}")
            null
        }
    }

    /** Memory pressure (onTrimMemory / MemoryGuard low): Contralto's tasks go now, except the one in front on display 0. */
    @Synchronized
    fun onMemoryPressure(): Int {
        if (!enabled() || owned.isEmpty() || !shell.ready()) return 0
        val stackNow = stack()
        val front = stackNow.firstOrNull { it.displayId == 0 }?.taskId
        val rows = refresh(stackNow, vdId()).filter { it.taskId in owned && it.taskId != front }
        return rows.size - removeOwned(rows)
    }

    /** Contralto's virtual display was released (its tasks removed with it). */
    @Synchronized
    fun onDisplayReleased(displayId: Int) { owned.values.removeAll { it.displayId == displayId } }

    /**
     * Brings [owned] up to date with the live task list and returns that list. Contralto's tasks that are gone, that ended
     * up inside a multi-window root (not standalone any more), or that the owner took over (a Contralto task from the
     * virtual display now on display 0, not moved there by Contralto) are forgotten: never removed by Contralto.
     */
    private fun refresh(rows: List<TaskRow>, vd: Int): List<TaskRow> {
        val byId = rows.associateBy { it.taskId }
        val it = owned.entries.iterator()
        var taken = 0
        while (it.hasNext()) {
            val (id, old) = it.next()
            val now = byId[id]
            when {
                // Gone, or now in split screen (2/3-way, app pair) or a pop-up / freeform window: the owner's doing.
                now == null || !now.standalone || !now.fullscreen -> it.remove()
                vd >= 0 && old.displayId == vd && now.displayId == 0 -> { it.remove(); taken++ }
                else -> owned[id] = now
            }
        }
        if (taken > 0) Log.i(TAG, "front wins: $taken background task(s) taken over on the main display; no longer Contralto's")
        return rows
    }

    private fun moveTo(t: TaskRow, display: Int): Boolean {
        if (t.taskId !in owned) { refused++; Log.w(TAG, "refused to move a task that is not Contralto's"); return false }
        shell.move(t.taskId, display)
        for (i in 0 until RECHECKS) {
            if (i > 0) pause(RECHECK_MS)
            val now = stack().firstOrNull { it.taskId == t.taskId } ?: return false
            if (now.displayId == display) { owned[t.taskId] = now; return true }
        }
        return false
    }

    /**
     * The ONLY removal path. Refuses (and counts) any id Contralto has not positively claimed. Returns how many of [rows] are
     * still there afterwards; removed ones are no longer Contralto's.
     */
    private fun removeOwned(rows: List<TaskRow>): Int {
        val ok = rows.filter { it.taskId in owned }
        if (ok.size < rows.size) {
            refused += rows.size - ok.size
            Log.w(TAG, "refused to remove ${rows.size - ok.size} task(s) that are not Contralto's")
        }
        if (ok.isEmpty()) return 0
        ok.forEach { shell.remove(it.taskId) }
        // Removal completes asynchronously in system_server: look again a few times before calling a task left over.
        var now: Set<Int> = emptySet()
        for (i in 0 until RECHECKS) {
            if (i > 0) pause(RECHECK_MS)
            now = VirtualDisplayHost.allTaskIds(shell.stackList()) + TaskCleanup.parseRecents(shell.recents()).keys
            if (ok.none { it.taskId in now }) break
        }
        ok.forEach { if (it.taskId !in now) owned.remove(it.taskId) }
        val left = ok.count { it.taskId in now }
        if (left > 0) Log.w(TAG, "task removal: $left of ${ok.size} still there")
        return left
    }

    private fun stack(): List<TaskRow> =
        TaskCleanup.withFullscreen(VirtualDisplayHost.parseStackList(shell.stackList()).map { it.toTaskRow() }, displayBox)

    private companion object {
        const val TAG = "contralto.tasks"
        const val RECHECKS = 4
        const val RECHECK_MS = 250L
    }
}
