package dev.contralto.app.bg

import android.content.Context
import android.util.Log
import android.view.Display
import dev.contralto.app.PaneConfinable
import dev.contralto.app.ScreenExecutor
import dev.contralto.app.Shot
import dev.contralto.core.Action
import dev.contralto.core.ExecResult
import dev.contralto.core.ScreenSnapshot
import dev.contralto.app.CommandLang
import dev.contralto.core.i18n.ModeMessages
import dev.contralto.core.mode.ExecutionMode
import dev.contralto.core.mode.ModePrefix
import dev.contralto.core.mode.Panes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put

/** Where one command runs. */
data class SurfacePlan(val mode: ExecutionMode, val command: String)

/** Chooses and prepares the execution surface per command (used by the Orchestrator). */
interface SurfaceSwitch {
    /** The running command works inside one split-screen pane (no Back-based retries there). */
    val confinedToPane: Boolean get() = false
    /** The running command works on the virtual display (settings pages are not opened by intent there). */
    val inBackground: Boolean get() = false
    /** Strips a spoken mode prefix; [forced] (debug) wins over the prefix, the prefix over the default. */
    fun plan(command: String, forced: ExecutionMode?): SurfacePlan
    /**
     * Called once per command, after the previous command finished and before the first executor
     * call. Returns a refusal message (the command must not run), or null.
     */
    suspend fun enter(plan: SurfacePlan): String?
    /** Called when the command ends (always, also after a refusal). */
    fun exit()
}

/** Persisted default execution mode (SharedPreferences). */
class ExecutionSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("execution", Context.MODE_PRIVATE)
    var defaultMode: ExecutionMode
        get() = ExecutionMode.orDefault(ExecutionMode.parse(prefs.getString("defaultMode", null)))
        set(v) = prefs.edit().putString("defaultMode", v.name.lowercase()).apply()

    /**
     * 「実行後にアプリを片付ける」: at most one Contralto task per app (duplicates removed). Default OFF since the 2026-12-18
     * incident (an owner task in a split-screen root was taken for Contralto's and removed). Debug op "tasks:on|off".
     */
    var cleanupTasks: Boolean
        get() = prefs.getBoolean("cleanupTasks", false)
        set(v) = prefs.edit().putBoolean("cleanupTasks", v).apply()

    /**
     * 「分割時は片側で操作」: the owner's work pane of a split screen (null: off — Contralto then picks the pane per command and
     * launches of apps not on screen run in the background). Debug op "pane:left|right|top|bottom|off".
     */
    /** 運転モード: off / auto (Maps visible on the main display while navigating) / on. Debug op "driving:". */
    var drivingMode: dev.contralto.core.mode.Driving.Mode
        get() = dev.contralto.core.mode.Driving.Mode.parse(prefs.getString("drivingMode", null)) ?: dev.contralto.core.mode.Driving.Mode.AUTO
        set(v) = prefs.edit().putString("drivingMode", v.name.lowercase()).apply()

    var workPane: dev.contralto.core.mode.Panes.Side?
        get() = dev.contralto.core.mode.Panes.Side.parse(prefs.getString("workPane", null))
        set(v) = prefs.edit().putString("workPane", v?.name?.lowercase()).apply()

    /**
     * 「保護するアプリ」 (Panes.protectedApps): packages Contralto never operates in or replaces. Empty on a fresh install;
     * created once from ProtectedApps.LEGACY on an install that already has data (see [hadPriorData]). Setting it
     * also updates Panes.protectedApps.
     */
    var protectedApps: Set<String>
        get() {
            dev.contralto.core.mode.ProtectedApps.migrate(prefs.getString(PROTECTED, null), hadPriorData())
                ?.let { prefs.edit().putString(PROTECTED, it).commit() }
            return dev.contralto.core.mode.ProtectedApps.parse(prefs.getString(PROTECTED, ""))
        }
        set(v) {
            prefs.edit().putString(PROTECTED, dev.contralto.core.mode.ProtectedApps.format(v)).apply()
            dev.contralto.core.mode.Panes.protectedApps = v
        }

    /** Any setting or data from an earlier version (brain endpoints, execution settings, app choices, recipes). */
    private fun hadPriorData(): Boolean =
        prefs.all.keys.any { it != PROTECTED } ||
            listOf("brain", "app_choices", "recipes_multistep2").any { app.getSharedPreferences(it, Context.MODE_PRIVATE).all.isNotEmpty() } ||
            java.io.File(app.filesDir, "metrics.jsonl").exists() || java.io.File(app.filesDir, "recipes.json").exists()

    private val app = context.applicationContext

    companion object { private const val PROTECTED = "protectedApps" }
}

/**
 * The executor the Orchestrator talks to: delegates to the foreground executor (display 0) or to
 * the [VirtualDisplayExecutor], as chosen by [enter] for the running command. Only one command
 * runs at a time (the Orchestrator joins the previous one first), so a single active target is enough.
 *
 * Fallback rules (Shizuku missing / not running / not permitted, display creation failed):
 *  - background requested explicitly (「裏で…」, debug --es mode background): REFUSE, never take the screen;
 *  - background only as the saved default: run in the foreground and say so.
 */
class ExecutionSurfaces(
    private val settings: ExecutionSettings,
    private val foreground: ScreenExecutor,
    val background: VirtualDisplayExecutor,
    private val host: VirtualDisplayHost,
    private val announce: (String) -> Unit,
    /** Removes the tasks Contralto created when a command ends (null: no cleanup). */
    val tasks: TaskTracker? = null,
    /** The app in front on display 0 (foreground cleanup keeps it). */
    private val frontPackage: () -> String? = { null },
    /** The app a URL opens in (for tracking), if known. */
    private val urlPackage: (Action.OpenUrl) -> String? = { it.packageName },
    /** Split screen (null: ignore panes, the whole screen as before). */
    private val panes: PaneGate? = null,
    /** Launch into the work pane (experimental; null: launches while split always run in the background). */
    private val paneLauncher: PaneLauncher? = null,
) : ScreenExecutor, SurfaceSwitch {

    @Volatile private var active: ScreenExecutor = foreground
    @Volatile var activeMode: ExecutionMode = ExecutionMode.FOREGROUND
        private set
    override val inBackground: Boolean get() = activeMode == ExecutionMode.BACKGROUND

    override fun plan(command: String, forced: ExecutionMode?): SurfacePlan {
        val req = ModePrefix.parse(command)
        val mode = forced ?: req.mode ?: settings.defaultMode
        return SurfacePlan(mode, req.command)
    }

    /** What Contralto says, in the running command's language (set before [enter]). */
    private val mm: ModeMessages get() = ModeMessages.of(CommandLang.current)

    override suspend fun enter(plan: SurfacePlan): String? {
        // Front wins: drop Contralto's background tasks of apps the owner has opened on the main display (only when a
        // virtual display exists: no cost otherwise).
        tasks?.let { t -> if (host.displayId != Display.INVALID_DISPLAY) runInterruptible(Dispatchers.IO) { t.sweep() } }
        confine(null)
        if (plan.mode == ExecutionMode.FOREGROUND) {
            val choice = panes?.let { g -> runInterruptible(Dispatchers.IO) { g.choose(plan.command) } } ?: Panes.Choice.Whole
            if (choice != Panes.Choice.Whole && SHOW_FRONT.any { it.containsMatchIn(plan.command) }) return showWhileSplitPrompt()
            // One UI: no Home screen in a split pane. Say so (and how to leave split); never leave split automatically.
            if (choice != Panes.Choice.Whole && Panes.isHomeCommand(plan.command, CommandLang.current)) return mm.noHomeInPane
            when (choice) {
                Panes.Choice.Whole -> { use(ExecutionMode.FOREGROUND); return null }
                is Panes.Choice.Target -> {
                    Log.i(TAG, "split screen: working in one pane only")
                    layoutAtStart = runInterruptible(Dispatchers.IO) { panes?.panes()?.let { Panes.layout(it) } }
                    confine(choice.pane); use(ExecutionMode.FOREGROUND); return null
                }
                is Panes.Choice.LaunchInto -> launchIntoPane(choice)?.let { p -> confine(p); use(ExecutionMode.FOREGROUND); return null }
                is Panes.Choice.Background -> Log.i(TAG, "split screen: background (${choice.reason})")
            }
            // Split screen and no pane may be used / replaced: the background, or not at all (never take a pane).
            val problem = acquireBackground()
            if (problem == null) {
                use(ExecutionMode.BACKGROUND)
                announce((choice as? Panes.Choice.Background)?.let { c -> Panes.backgroundNotice(c, CommandLang.current) { panes?.label(it) ?: it } }
                    ?: mm.keepScreen)
                return null
            }
            use(ExecutionMode.FOREGROUND)
            return mm.splitNoPane(problem)
        }
        val problem = acquireBackground()
        if (problem == null) { use(ExecutionMode.BACKGROUND); return null }
        use(ExecutionMode.FOREGROUND)
        return mm.cannotBackground(problem)
    }

    // TODO(split, owner): 「表で見せて」 after a background run while split: ask which pane (or open as a pop-up window);
    //  until then the spoken prompt below is all Contralto does.
    /** Spoken when the owner asks to see a background result while the screen is split. */
    fun showWhileSplitPrompt(): String = mm.showWhileSplit

    /**
     * Null when the app is not in [c]'s pane afterwards (the command then runs in the background, see enter). The pane
     * is the owner's work pane, or with none set the one the app replaces (Panes.replaceable: never protected / playing).
     */
    private suspend fun launchIntoPane(c: Panes.Choice.LaunchInto): Panes.Pane? {
        val l = paneLauncher ?: return null
        val g = panes ?: return null
        val pkg = c.apps.first()
        if (acquireBackground() != null) return null
        use(ExecutionMode.BACKGROUND)
        val r = runInterruptible(Dispatchers.IO) {
            l.launchInto(pkg, host.displayId, c.pane, g::panes) {
                kotlinx.coroutines.runBlocking { background.execute(Action.LaunchApp(pkg)).ok }
            }
        }
        Log.i(TAG, "launch into the work pane: $r")
        if (r is PaneLauncher.Result.Background && r.reason.startsWith("the layout changed")) {
            announce(mm.layoutChanged)
        }
        if (r !is PaneLauncher.Result.InPane) return null
        return runInterruptible(Dispatchers.IO) { g.panes() }.firstOrNull { it.bounds == c.pane.bounds && it.pkg == pkg }
    }

    override val confinedToPane: Boolean
        get() = activeMode == ExecutionMode.FOREGROUND && (foreground as? PaneConfinable)?.pane != null

    /** Why launching into a pane is off for this session (it changed the layout once), or null. Debug op "pane". */
    val paneLaunchDisabled: String? get() = paneLauncher?.disabled

    private fun confine(p: Panes.Pane?) { (foreground as? PaneConfinable)?.pane = p }

    /** Null when the virtual display is ready, else the (spoken) problem. */
    private suspend fun acquireBackground(): String? {
        return when (val st = ShizukuShell.status()) {
            ShizukuShell.Status.READY -> try {
                runInterruptible(Dispatchers.IO) { host.acquire() }
                null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) { // also LinkageError from hidden-API denial
                Log.w(TAG, "virtual display unavailable: ${e::class.simpleName}: ${e.message}")
                mm.noVirtualDisplay
            }
            // Permission is requested from onboarding or settings. A background command must not open a dialog.
            else -> mm.shizuku(st.name)
        }
    }

    /** Split layout when a pane command started: Contralto must leave it as it was (checked at exit, logged). */
    @Volatile private var layoutAtStart: List<dev.contralto.core.Bounds>? = null
    /** Pane commands after which the owner's split layout differed (should stay 0; counts only). */
    @Volatile var layoutChanged = 0
        private set

    override fun exit() {
        layoutAtStart?.let { before ->
            layoutAtStart = null
            // Settled reading: mid-transition window bounds are partial (not a layout change).
            var after = runCatching { panes?.panes()?.let { Panes.layout(it) } }.getOrNull()
            var tries = 0
            while (after != null && after != before && tries++ < 8) {
                Thread.sleep(150)
                val again = runCatching { panes?.panes()?.let { Panes.layout(it) } }.getOrNull()
                if (again == after) break
                after = again
            }
            if (after != null && after != before) { layoutChanged++; Log.w(TAG, "split layout changed during a pane command: $before -> $after") }
        }
        val bg = activeMode == ExecutionMode.BACKGROUND
        // Command over (done / error / stop): its new tasks become Contralto's; duplicates of an app are removed (one Contralto task
        // per app). Blocking shell calls; runs after the command's own timing.
        tasks?.finish(if (bg) null else frontPackage())
        if (host.displayId != Display.INVALID_DISPLAY) tasks?.sweep() // front wins
        if (bg) host.touch()
        confine(null)
        use(ExecutionMode.FOREGROUND)
    }

    private fun use(m: ExecutionMode) {
        activeMode = m
        active = if (m == ExecutionMode.BACKGROUND) background else foreground
    }

    /** Releases the virtual display now (debug / tests); it is recreated on the next background command. */
    fun releaseDisplay() = host.release()

    /** A background virtual display exists right now. */
    fun hasDisplay(): Boolean = host.displayId != Display.INVALID_DISPLAY

    /** Executor for a debug snapshot outside a command. */
    fun executorFor(mode: ExecutionMode?): ScreenExecutor =
        if (mode == ExecutionMode.BACKGROUND && host.displayId != Display.INVALID_DISPLAY) background else foreground

    val displayId: Int get() = if (activeMode == ExecutionMode.BACKGROUND) host.displayId else Display.DEFAULT_DISPLAY

    /** Added to every contralto.metrics line. */
    fun metricsTags(b: JsonObjectBuilder) {
        b.put("mode", activeMode.name.lowercase())
        b.put("displayId", displayId)
    }

    override suspend fun execute(action: Action): ExecResult {
        // Split screen: a launch of another app goes INTO the pane Contralto works in (the work pane, or the pane chosen
        // for this command; or is refused); it never replaces the other pane or exits split screen.
        val p = (foreground as? PaneConfinable)?.pane
        if (p != null && activeMode == ExecutionMode.FOREGROUND && action is Action.LaunchApp && action.packageName != p.pkg) {
            val g = panes
            val ws = g?.workSide
            val now = if (g != null && (ws == null || Panes.paneAt(runInterruptible(Dispatchers.IO) { g.panes() }, ws)?.bounds == p.bounds))
                launchIntoPane(Panes.Choice.LaunchInto(p, setOf(action.packageName))) else null
            use(ExecutionMode.FOREGROUND)
            if (now == null) return ExecResult(false, "split screen: launching would replace a pane", 0)
            confine(now)
            return ExecResult(true, "launched into the work pane", 0)
        }
        val t = tasks
        if (t != null && (action is Action.LaunchApp || action is Action.OpenUrl)) {
            val pkg = (action as? Action.LaunchApp)?.packageName ?: urlPackage(action as Action.OpenUrl)
            val bg = activeMode == ExecutionMode.BACKGROUND
            runInterruptible(Dispatchers.IO) {
                // One display per app: bring Contralto's task across instead of creating a second one.
                if (pkg != null) t.prepareLaunch(pkg, bg)?.let { Log.i(TAG, "launch: $it") }
                t.beforeLaunch(pkg, bg, if (bg) host.displayId else Display.DEFAULT_DISPLAY) // after any move
            }
            return active.execute(action).also { runInterruptible(Dispatchers.IO) { t.afterLaunch() } }
        }
        return active.execute(action)
    }
    override suspend fun snapshot(): ScreenSnapshot = active.snapshot()
    override suspend fun screenshotPng(maxLongEdge: Int): ByteArray? = active.screenshotPng(maxLongEdge)
    override suspend fun capture(maxLongEdge: Int): Shot = active.capture(maxLongEdge)
    override suspend fun probeSecure(): Boolean = active.probeSecure()
    override suspend fun visiblePackages(): Set<String>? = active.visiblePackages()
    override suspend fun awaitWindows(maxMs: Long): Boolean = active.awaitWindows(maxMs)
    override suspend fun exact(action: Action, target: dev.contralto.core.ask.Target): Boolean = active.exact(action, target)
    override suspend fun exactScroll(area: dev.contralto.core.ask.Target, down: Boolean): dev.contralto.core.ask.Scrolled = active.exactScroll(area, down)
    override val lastSettleMs: Long get() = active.lastSettleMs

    companion object {
        private const val TAG = "contralto.surface"
        private val SHOW_FRONT = listOf(
            Regex("表で見せて|表に出して|前に出して"),
            Regex("""\b(?:show\s+(?:it|me)\s+(?:on\s+(?:the\s+)?screen|in\s+front)|bring\s+it\s+(?:to\s+the\s+)?front)\b""", RegexOption.IGNORE_CASE),
            Regex("在前台显示|显示在屏幕上|放到前台"),
        )
    }
}
