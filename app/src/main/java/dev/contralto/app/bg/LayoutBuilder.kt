package dev.contralto.app.bg

import android.util.Log
import dev.contralto.core.Bounds
import dev.contralto.core.mode.Layouts
import dev.contralto.core.mode.Layouts.Request
import dev.contralto.core.mode.Panes

/** Shell for [LayoutBuilder] (Shizuku in the app, a fake in tests). */
interface LayoutShell {
    fun ready(): Boolean
    fun stackList(): String
    /** `am start` of [pkg]'s launcher activity on display 0; [popup]: freeform (--windowingMode 5). */
    fun start(pkg: String, popup: Boolean): Boolean
    /** WMShell `splitscreen moveToSideStage <task> <position>`. */
    fun toSideStage(taskId: Int, position: Int): Boolean
    /** WMShell `splitscreen exitSplitScreen <task>` (that task stays in front). */
    fun exitSplit(taskId: Int): Boolean
    /** WMShell dump (split state), "" when unknown. */
    fun wmshell(): String = ""
    /** A pop-up (freeform) task to fullscreen: WMShell `desktopmode moveTaskOutOfDesk <task>`. */
    fun popupToFullscreen(taskId: Int): Boolean = false
}

class ShizukuLayoutShell(private val component: (String) -> String?) : LayoutShell {
    override fun ready() = ShizukuShell.status() == ShizukuShell.Status.READY
    override fun stackList() = ShizukuShell.exec("am", "stack", "list", quiet = true).out
    override fun start(pkg: String, popup: Boolean): Boolean {
        val comp = component(pkg) ?: return false
        val argv = arrayOf("am", "start", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER",
            "-n", comp, "--display", "0") + (if (popup) arrayOf("--windowingMode", "5") else emptyArray())
        return ShizukuShell.exec(*argv, quiet = true).code == 0
    }
    override fun toSideStage(taskId: Int, position: Int) = ShizukuShell.exec("dumpsys", "activity", "service", "SystemUIService",
        "WMShell", "splitscreen", "moveToSideStage", "$taskId", "$position", quiet = true).code == 0
    override fun exitSplit(taskId: Int) = ShizukuShell.exec("dumpsys", "activity", "service", "SystemUIService",
        "WMShell", "splitscreen", "exitSplitScreen", "$taskId", quiet = true).code == 0
    override fun popupToFullscreen(taskId: Int) = ShizukuShell.exec("dumpsys", "activity", "service", "SystemUIService",
        "WMShell", "desktopmode", "moveTaskOutOfDesk", "$taskId", quiet = true).code == 0
    override fun wmshell() = runCatching { ShizukuShell.exec("dumpsys", "activity", "service", "SystemUIService", "WMShell", quiet = true).out }.getOrDefault("")
}

/**
 * Builds the layout the owner asked for (EXPERIMENTAL, device check pending). Only the named apps' tasks are started
 * or moved; nothing else is touched. Every step is verified against `am stack list`; the layout before is logged.
 *
 * Split [A, B]: start A, start B (both on display 0, normal launches: the owner named them), then move A into the side
 * stage at A's position (WMShell `moveToSideStage`): A left/top, B right/bottom. Refused (an app that does not support
 * split): A as a pop-up (freeform) and move that; then the same with B; still refused → [Layouts.NOT_SPLITTABLE] is
 * asked. Never changes the One UI Labs "multi window for all apps" setting.
 * 3 apps: no WMShell command makes a 3-way split → asks to make 2 + a pop-up. Pop-up: `--windowingMode 5`.
 * Exit (only when asked): `exitSplitScreen` keeping the named app (else the focused pane's).
 */
class LayoutBuilder(
    private val shell: LayoutShell,
    private val screen: () -> Bounds,
    private val ask: suspend (String) -> String?,
    private val confirm: suspend (String) -> Boolean,
    private val label: (String) -> String,
    private val focusedPkg: () -> String? = { null },
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
    /** The running command's language: what is said and asked, and how the answer is read. */
    private val lang: () -> dev.contralto.core.i18n.Lang = { dev.contralto.core.i18n.Lang.JA },
) {
    private val t: dev.contralto.core.i18n.ModeMessages get() = dev.contralto.core.i18n.ModeMessages.of(lang())

    /** The spoken result. */
    suspend fun run(r: Request): String {
        if (!shell.ready()) return t.noShizukuForLayout
        val before = Layouts.shown(shell.stackList())
        Log.i(TAG, "layout before: ${before.map { "${it.taskId}:${it.bounds}" }}")
        // A protected app (setting 「保護するアプリ」) in a pane stays as it is: Contralto does not rebuild a split around it.
        if (Layouts.isSplit(before, screen()) && before.any { it.pkg in Panes.protectedApps } && r !is Request.Exit) {
            return t.keepProtected
        }
        return when (r) {
            is Request.Unknown -> t.appNotFound(r.name)
            is Request.Popup -> popup(r.app)
            is Request.Exit -> exit(r.keep, before)
            is Request.Split -> when (r.apps.size) {
                2 -> split(r.apps, r.arrangement)
                else -> {
                    val (a, b, c) = r.apps
                    if (!confirm(t.tripleAsk(label(a), label(b), label(c)))) t.cancelled
                    else split(listOf(a, b), r.arrangement).let { s -> if (s.startsWith(t.splitDone)) "$s ${popup(c)}" else s }
                }
            }
        }
    }

    private fun settle() = pause(SETTLE_MS)
    private fun shown() = Layouts.shown(shell.stackList())
    private fun taskOf(pkg: String): Int? = Layouts.taskToUse(shell.stackList(), pkg)

    private suspend fun split(apps: List<String>, want: Layouts.Arrangement): String {
        val (a, b) = apps
        // The owner's earlier split is kept in the background: building a new one would reuse it and push their apps
        // out. Ask; on yes end it first (its task comes to the front, then A and B are started over it).
        val hidden = Layouts.hiddenSplit(shell.wmshell())
        if (hidden.isNotEmpty()) {
            if (!confirm(t.hiddenSplit)) return t.keptHiddenSplit
            Log.i(TAG, "ending the hidden split (tasks $hidden) as the owner agreed")
            shell.exitSplit(hidden.first())
            settle()
        }
        if (!shell.start(a, popup = false)) return t.couldNotOpen(label(a))
        settle()
        if (!shell.start(b, popup = false)) return t.couldNotOpen(label(b))
        settle()
        // Attempts: A to its side; B to its side; A as a pop-up then to its side; B likewise.
        val attempts = listOf(0 to false, 1 to false, 0 to true, 1 to true)
        val madePopup = LinkedHashSet<String>()
        for ((i, asPopup) in attempts) {
            val pkg = apps[i]
            if (asPopup) { if (!shell.start(pkg, popup = true)) continue; madePopup += pkg; settle() }
            val task = taskOf(pkg) ?: continue
            shell.toSideStage(task, Layouts.position(i))
            settle()
            when (val c = Layouts.check(shown(), apps, want, screen())) {
                Layouts.Check.Ok -> return t.splitDone
                is Layouts.Check.OtherArrangement ->
                    return t.splitOther(want == Layouts.Arrangement.STACKED, c.got == Layouts.Arrangement.STACKED)
                is Layouts.Check.Failed -> Log.i(TAG, "split attempt ${pkg}${if (asPopup) " (pop-up)" else ""}: ${c.reason}")
            }
        }
        // Never left as overlapping pop-ups (device, 2026-12-18: Chrome and Settings both freeform): the pop-ups made
        // here go back to fullscreen first; the owner then picks one clean layout.
        rollBackPopups(madePopup)
        // Not splittable: ask (full screen / pop-up / nothing).
        val target = apps.firstOrNull { p -> shown().none { it.pkg == p && it.bounds != screen() } } ?: b
        return when (Layouts.fallbackAnswer(ask(t.notSplittable), lang())) {
            Layouts.Fallback.POPUP -> popup(target)
            Layouts.Fallback.FULLSCREEN -> if (shell.start(target, popup = false)) t.openedFullscreen(label(target)) else t.couldNotOpenAny
            Layouts.Fallback.NONE -> t.leftAsIs
        }
    }

    /** The pop-ups this builder made for [apps] → fullscreen (verified); logged when one stays a pop-up. */
    private fun rollBackPopups(apps: Set<String>) {
        if (apps.isEmpty()) return
        val pops = shown().filter { it.pkg in apps && Layouts.isPopup(listOf(it), it.pkg, screen()) }
        if (pops.isEmpty()) return
        pops.forEach { shell.popupToFullscreen(it.taskId) }
        settle()
        val left = shown().filter { s -> pops.any { it.taskId == s.taskId } && s.bounds != screen() }
        Log.i(TAG, "split failed: pop-ups ${pops.map { it.taskId }} back to fullscreen" + if (left.isEmpty()) "" else ", still pop-ups: ${left.map { it.taskId }}")
    }

    private fun popup(app: String): String {
        if (!shell.start(app, popup = true)) return t.couldNotOpen(label(app))
        settle()
        return if (Layouts.isPopup(shown(), app, screen())) t.popupOpened(label(app))
            else t.popupFailed(label(app))
    }

    private fun exit(keep: String?, before: List<Layouts.Shown>): String {
        // A pop-up (the named one, or the top one when no split is shown): to fullscreen, verified on the stack list.
        Layouts.popupToMaximize(before, screen(), keep)?.let { pop ->
            shell.popupToFullscreen(pop.taskId)
            settle()
            val now = shown().firstOrNull { it.taskId == pop.taskId }
            return if (now != null && now.bounds == screen()) t.popupMaximized(label(pop.pkg))
                else t.popupMaximizeFailed(label(pop.pkg))
        }
        if (!Layouts.isSplit(before, screen())) return t.notSplit
        // A task shown in a stage now, never a stale one still listed there (device, 2026-12-18: exitSplit of Maps
        // 48282 after Settings 48283 took its stage did nothing). Verified on the stack list; next candidate if not.
        val candidates = Layouts.exitCandidates(before.filter { it.bounds != screen() }, keep ?: focusedPkg(), Panes.protectedApps)
        for (task in candidates.take(2)) {
            shell.exitSplit(task)
            settle()
            if (!Layouts.isSplit(shown(), screen())) return t.splitExited
            Log.i(TAG, "split still shown after exitSplitScreen $task")
        }
        return t.splitExitFailed
    }

    private companion object {
        const val TAG = "contralto.layout"
        const val SETTLE_MS = 900L
    }
}
