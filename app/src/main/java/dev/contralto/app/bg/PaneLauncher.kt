package dev.contralto.app.bg

import android.util.Log
import dev.contralto.core.mode.Panes
import dev.contralto.core.mode.TaskCleanup
import dev.contralto.core.mode.TaskCleanup.TaskRow

/** Shell access for [PaneLauncher] (Shizuku in the app, a fake in tests). */
interface PaneShell {
    fun ready(): Boolean
    fun stackList(): String
    fun recents(): String
    /** WMShell split-screen command: put [taskId] into the side stage at [position] (0 = top/left, 1 = bottom/right). */
    fun toSideStage(taskId: Int, position: Int): Boolean
    /** `am display move-stack` (only for the task this launcher itself claimed). */
    fun move(taskId: Int, displayId: Int): Boolean
}

object ShizukuPaneShell : PaneShell {
    override fun ready() = ShizukuShell.status() == ShizukuShell.Status.READY
    override fun stackList() = ShizukuShell.exec("am", "stack", "list", quiet = true).out
    override fun recents() = ShizukuShell.exec("dumpsys", "activity", "recents", quiet = true).out
    override fun toSideStage(taskId: Int, position: Int) =
        ShizukuShell.exec("dumpsys", "activity", "service", "SystemUIService", "WMShell", "splitscreen", "moveToSideStage", "$taskId", "$position", quiet = true).code == 0
    override fun move(taskId: Int, displayId: Int) =
        ShizukuShell.exec("am", "display", "move-stack", "$taskId", "$displayId", quiet = true).code == 0
}

/**
 * Launch an app INTO the owner's designated work pane of a split screen, never into the protected pane
 * (EXPERIMENTAL, device verification pending on Android 17 / One UI).
 *
 * Candidate approaches (see design.md):
 *  1. (used) start the app on Contralto's virtual display, positively claim its new task, then the WMShell split-screen
 *     shell command `splitscreen moveToSideStage <task> <position>` (dumpsys activity service SystemUIService WMShell) at the work
 *     pane's position (from the bounds); verify the panes afterwards;
 *  2. FLAG_ACTIVITY_LAUNCH_ADJACENT needs a source activity in the OTHER pane: Contralto (a service) has none;
 *  3. ActivityOptions.setLaunchRootTask needs the split root's WindowContainerToken (system API only);
 *  4. ActivityOptions launchTaskId / `am start --task` only re-launches an existing task; `am start --windowingMode`
 *     has no "which pane".
 * Any failure leaves the app on the virtual display: the command then simply runs in the background. A wrong result
 * (the protected pane changed) moves Contralto's own claimed task back to the virtual display.
 *
 * Contralto must never change the owner's layout: the pane bounds (arrangement and divider ratio) are recorded before; if they
 * differ afterwards the method counts as failed and is DISABLED for the rest of the session (the divider is not
 * restored: the owner decides), and launches while split run in the background.
 */
class PaneLauncher(
    private val shell: PaneShell,
    private val displayBox: (Int) -> TaskCleanup.Box?,
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
) {
    /** Set when the method changed the layout once: never used again in this session. */
    @Volatile var disabled: String? = null
        private set

    sealed interface Result {
        data class InPane(val taskId: Int) : Result
        /** The app runs on the virtual display ([taskId] if claimed): continue the command in the background. */
        data class Background(val reason: String, val taskId: Int? = null) : Result
    }

    /**
     * [launchOnVd] starts [pkg] on display [vd] (and waits for it to settle). [panes] re-reads the windows of display 0.
     * Blocking (shell); call from a background thread.
     */
    fun launchInto(
        pkg: String, vd: Int, work: Panes.Pane,
        panes: () -> List<Panes.Pane>, launchOnVd: () -> Boolean,
    ): Result {
        disabled?.let { return Result.Background("launch into a pane disabled: $it") }
        if (!shell.ready() || vd < 0) return Result.Background("shizuku/virtual display unavailable")
        val layout0 = stable(panes).let { Panes.layout(it) to it }
        val position = Panes.sideStagePosition(layout0.second, work) ?: return Result.Background("pane position unknown")
        val before = VirtualDisplayHost.allTaskIds(shell.stackList()) + TaskCleanup.parseRecents(shell.recents()).keys
        if (before.isEmpty()) return Result.Background("task list unreadable")
        if (!launchOnVd()) return Result.Background("launch failed")
        val mine = TaskCleanup.claimAfterLaunch(stack(), before, true, vd, pkg, emptySet()).firstOrNull()
            ?: return Result.Background("new task not identified")
        val keep = layout0.second.filter { it.windowId != work.windowId }.map { it.pkg }.toSet()
        if (!shell.toSideStage(mine.taskId, position)) return Result.Background("split-screen command failed", mine.taskId)
        for (i in 0 until CHECKS) {
            pause(CHECK_MS)
            val now = stable(panes)
            if (Panes.layout(now) != layout0.first) {
                disabled = "the layout changed (${layout0.first} -> ${Panes.layout(now)})"
                Log.w(TAG, "launch into pane changed the owner's layout; disabled for this session")
                break
            }
            val there = now.firstOrNull { it.bounds == work.bounds }
            val othersKept = now.filter { it !== there }.map { it.pkg }.toSet().containsAll(keep)
            if (!othersKept) break // the protected pane changed: undo at once
            if (there?.pkg == pkg) return Result.InPane(mine.taskId)
        }
        Log.w(TAG, "launch into pane did not land in the work pane; back to the virtual display")
        val onMain = stack().firstOrNull { it.taskId == mine.taskId }?.displayId == 0
        if (onMain) shell.move(mine.taskId, vd) // Contralto's own claimed task only; the divider is left as it is
        return Result.Background(disabled ?: "not placed in the work pane", mine.taskId)
    }

    /**
     * The panes once their bounds stop moving: during an activity transition a window's bounds are briefly partial
     * (seen on the Fold: [937..1856] read as [1814..1856] mid-animation), which is not a layout change.
     */
    private fun stable(panes: () -> List<Panes.Pane>): List<Panes.Pane> {
        var prev = panes()
        for (i in 0 until STABLE_TRIES) {
            pause(STABLE_MS)
            val now = panes()
            if (Panes.layout(now) == Panes.layout(prev)) return now
            prev = now
        }
        return prev
    }

    private fun stack(): List<TaskRow> =
        TaskCleanup.withFullscreen(VirtualDisplayHost.parseStackList(shell.stackList()).map { it.toTaskRow() }, displayBox)

    private companion object {
        const val TAG = "contralto.pane"
        const val CHECKS = 6
        const val CHECK_MS = 250L
        const val STABLE_TRIES = 8
        const val STABLE_MS = 150L
    }
}
