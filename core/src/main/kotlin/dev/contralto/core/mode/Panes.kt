package dev.contralto.core.mode

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot

/**
 * Foreground work inside ONE pane of a split screen (or among pop-up windows) while the owner uses the other pane.
 * Pure policy; the app reads the windows (AccessibilityWindowInfo) and media state.
 */
object Panes {
    /**
     * An application window on display 0 (a split pane or a pop-up window). [playingMedia]: its app has a playing media
     * session / video. [layer]: z-order (AccessibilityWindowInfo.getLayer; higher = on top).
     */
    data class Pane(
        val windowId: Int, val pkg: String?, val bounds: Bounds,
        val focused: Boolean = false, val active: Boolean = false, val playingMedia: Boolean = false,
        val layer: Int = 0,
    )

    /** Any window on display 0 (application, pop-up, keyboard, divider / handle menu, system overlay), with its z-order. */
    data class Layer(val windowId: Int, val bounds: Bounds, val layer: Int, val pkg: String? = null)

    /**
     * What covers [target]: every window above it (higher layer) that overlaps it, clamped to it (screen space). The
     * target's usable area is its bounds minus these: no gesture there, nodes under them hidden. [ignore]: packages
     * whose windows take no touches (Contralto's own caption overlay).
     */
    fun occluders(target: Pane, windows: List<Layer>, ignore: Set<String> = emptySet()): List<Bounds> =
        windows.filter { it.windowId != target.windowId && it.layer > target.layer && it.pkg !in ignore }
            .mapNotNull { clamp(it.bounds, target) }

    private fun overlap(a: Bounds, b: Bounds) = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

    /** A pop-up window: it floats over (overlaps) another application window below it. */
    fun isPopup(p: Pane, panes: List<Pane>): Boolean =
        panes.any { it.windowId != p.windowId && it.layer < p.layer && overlap(it.bounds, p.bounds) }

    /** The tiled windows (split panes / the fullscreen app), without pop-ups. */
    fun tiled(panes: List<Pane>): List<Pane> = panes.filter { !isPopup(it, panes) }

    /**
     * Protected apps (never operated, never replaced, a split around them is not rebuilt): the owner's setting
     * 「保護するアプリ」 (ProtectedApps), empty by default. The app sets it at start and whenever it changes.
     */
    @Volatile var protectedApps: Set<String> = emptySet()

    /** The owner's designated work pane (setting 「分割時は片側で操作」, debug op pane:left|right|top|bottom|off). */
    /**
     * Which pane is the work pane, from the window bounds only (any arrangement — side by side or stacked, in any fold
     * state or orientation — and any divider ratio). AUTO: the one pane that does not show a protected app.
     */
    enum class Side { LEFT, RIGHT, TOP, BOTTOM, AUTO;
        companion object { fun parse(s: String?): Side? = entries.firstOrNull { it.name.equals(s?.trim(), ignoreCase = true) } }
    }

    /** The pane on [side]: the one whose centre is furthest that way (null if the panes are not side by side that way). */
    fun paneAt(all: List<Pane>, side: Side): Pane? {
        val panes = tiled(all) // a pop-up is never "the pane on a side"
        if (panes.size < 2) return null
        if (side == Side.AUTO) return panes.filter { it.pkg !in protectedApps }.singleOrNull()
        val key: (Pane) -> Int = when (side) {
            Side.LEFT -> { p -> -p.bounds.centerX }; Side.RIGHT -> { p -> p.bounds.centerX }
            Side.TOP -> { p -> -p.bounds.centerY }; Side.BOTTOM -> { p -> p.bounds.centerY }
            Side.AUTO -> error("handled above")
        }
        val sorted = panes.sortedByDescending(key)
        return sorted.first().takeIf { key(it) != key(sorted[1]) }
    }

    /** The layout as bounds only (arrangement + divider ratio), to prove Contralto did not change it. */
    fun layout(panes: List<Pane>): List<Bounds> = panes.map { it.bounds }.sortedWith(compareBy({ it.left }, { it.top }, { it.right }, { it.bottom }))

    /**
     * WMShell side-stage position for [work] among [panes], from bounds: 0 = it is left of / above the others,
     * 1 = right of / below. Null when that cannot be told (overlapping windows: pop-ups).
     */
    fun sideStagePosition(panes: List<Pane>, work: Pane): Int? {
        val others = panes.filter { it.windowId != work.windowId }
        if (others.isEmpty()) return null
        val w = work.bounds
        return when {
            others.all { w.right <= it.bounds.left || w.bottom <= it.bounds.top } -> 0
            others.all { w.left >= it.bounds.right || w.top >= it.bounds.bottom } -> 1
            else -> null
        }
    }

    fun isProtected(p: Pane, extra: Set<String> = emptySet()): Boolean =
        p.playingMedia || p.pkg in protectedApps || p.pkg in extra

    sealed interface Choice {
        /** Not split: the whole screen as before. */
        data object Whole : Choice
        /** Work only inside [pane]. */
        data class Target(val pane: Pane) : Choice
        /**
         * The command names an app not shown in [pane] (the work pane, or with none set the pane it replaces, see
         * [replaceable]): launch it INTO [pane] (replacing that pane's app only). Falls back to [Background] when it fails.
         */
        data class LaunchInto(val pane: Pane, val apps: Set<String>) : Choice
        /** Do not touch either pane: run the command in the background (virtual display) and speak the result. */
        data class Background(val reason: String, val apps: Set<String> = emptySet()) : Choice
    }

    /** Several windows of different apps on display 0 (split screen, app pair, pop-up over an app). */
    fun isSplit(panes: List<Pane>): Boolean = panes.mapNotNull { it.pkg }.toSet().size >= 2

    /**
     * The pane to work in. [named]: installed apps the command names. A named app on screen → its pane (even if it
     * plays media: the owner asked for it). A named app not on screen → background (never replace a pane). No app
     * named → the focused / active pane unless it plays media, else another pane that does not; all panes playing
     * media → background.
     */
    /** Packages of each cue kind (a pane whose app is one of these matches the cue). */
    private val CUE_PACKAGES = mapOf(
        dev.contralto.core.rules.phrases.PaneCuesJa.Kind.BROWSER to setOf("com.android.chrome", "com.sec.android.app.sbrowser",
            "org.mozilla.firefox", "com.microsoft.emmx", "com.brave.browser", "com.opera.browser"),
        dev.contralto.core.rules.phrases.PaneCuesJa.Kind.CLOCK to setOf("com.sec.android.app.clockpackage", "com.google.android.deskclock", "com.android.deskclock"),
        dev.contralto.core.rules.phrases.PaneCuesJa.Kind.MAPS to setOf(Driving.MAPS),
    )

    /** Packages a command that names no app is about, from its content cues (「このページ」 → browsers). */
    fun cuePackages(command: String, lang: dev.contralto.core.i18n.Lang = dev.contralto.core.i18n.Lang.JA): Set<String> =
        dev.contralto.core.rules.phrases.PaneCues.of(lang).cues.filter { (re, _) -> re.containsMatchIn(command) }
            .flatMap { (_, kind) -> CUE_PACKAGES[kind].orEmpty() }.toSet()

    /** How long the pane Contralto last worked in stays "the one we are talking about" (conversation continuity). */
    const val CONTINUITY_MS = 120_000L

    /**
     * [cue]: packages the command's content points at (see [cuePackages]); [recent]: the app of the pane Contralto worked in
     * last, if within [CONTINUITY_MS]. With no app named the pane is: the cue's pane, else the recent one, else the
     * focused / active one (never a protected or media pane, never a pop-up).
     */
    fun choose(
        panes: List<Pane>, named: Set<String>, workSide: Side? = null, protect: Set<String> = emptySet(),
        cue: Set<String> = emptySet(), recent: String? = null,
    ): Choice {
        if (!isSplit(panes)) return Choice.Whole
        // A designated work pane: only ever there (unless it is itself protected).
        if (workSide != null) {
            val w = paneAt(panes, workSide) ?: return Choice.Background("no pane on the $workSide side")
            if (isProtected(w, protect)) return Choice.Background("the work pane shows a protected app")
            return if (named.isEmpty() || w.pkg in named) Choice.Target(w) else Choice.LaunchInto(w, named)
        }
        if (named.isNotEmpty()) {
            // A named app may be a pop-up window: work inside it (it is on top, so taps there hit it).
            val shown = panes.filter { it.pkg in named && it.pkg !in protectedApps && it.pkg !in protect }
            if (shown.isNotEmpty()) return Choice.Target(shown.maxBy { it.bounds.width.toLong() * it.bounds.height })
            // Shown, but protected: never touched, and never opened a second time in the other pane.
            if (panes.any { it.pkg in named }) return Choice.Background("the named app is protected", named)
            // Not on screen (「YouTubeで…」 while Chrome | Maps): launched into a pane on screen, the one a Settings page
            // would replace. The background is only for 「裏で」 / a background default (decided before this), or when
            // no pane may be replaced.
            return replaceable(panes, protect, recent)?.let { Choice.LaunchInto(it, named) } ?: Choice.Background(NAMED_NOT_SHOWN, named)
        }
        val calm = tiled(panes).filter { !isProtected(it, protect) } // a pop-up only when named
        val pick = calm.firstOrNull { it.pkg in cue } ?: calm.firstOrNull { recent != null && it.pkg == recent }
            ?: calm.firstOrNull { it.focused } ?: calm.firstOrNull { it.active }
            ?: calm.maxByOrNull { it.bounds.width.toLong() * it.bounds.height }
        return pick?.let { Choice.Target(it) } ?: Choice.Background("every pane plays media")
    }

    const val NAMED_NOT_SHOWN = "named app not on screen"

    /**
     * 「設定でWi-Fiを開いて」 while the screen is split: the page goes to the owner's screen, never silently to the
     * background (device, 2026-12-18: Chrome | Maps split, the page opened on Contralto's virtual display). The pane:
     * a Settings pane already shown, else the pane it replaces — not protected, the focused one first (then the one
     * this conversation was about, the active one, the largest). A designated work pane ([workSide]) is the only
     * place, as for any command. Background only when no pane may be replaced (all protected).
     */
    fun settingsPane(panes: List<Pane>, workSide: Side? = null, protect: Set<String> = emptySet(), recent: String? = null): Choice {
        if (!isSplit(panes)) return Choice.Whole
        if (workSide != null) {
            val w = paneAt(panes, workSide) ?: return Choice.Background("no pane on the $workSide side")
            return if (isProtected(w, protect)) Choice.Background("the work pane shows a protected app") else Choice.Target(w)
        }
        val pick = tiled(panes).firstOrNull { it.pkg == SettingsPages.SETTINGS && !isProtected(it, protect) }
            ?: replaceable(panes, protect, recent)
        return pick?.let { Choice.Target(it) } ?: Choice.Background("every pane shows a protected app")
    }

    /**
     * The pane a newly opened app or page replaces: tiled, not protected (nor playing media); the focused one first,
     * then the one this conversation was about, the active one, the largest. Null when none may be replaced.
     */
    fun replaceable(panes: List<Pane>, protect: Set<String> = emptySet(), recent: String? = null): Pane? {
        val calm = tiled(panes).filter { !isProtected(it, protect) }
        return calm.firstOrNull { it.focused } ?: calm.firstOrNull { recent != null && it.pkg == recent }
            ?: calm.firstOrNull { it.active } ?: calm.maxByOrNull { it.bounds.width.toLong() * it.bounds.height }
    }

    /**
     * What Contralto says when a command runs in the background while the screen is split: the reason and that the screen
     * stays as it is (never 「分割画面…」 alone: it was heard as "the split ended", 2026-12-18).
     */
    fun backgroundNotice(c: Choice.Background, lang: dev.contralto.core.i18n.Lang = dev.contralto.core.i18n.Lang.JA, label: (String) -> String): String {
        val t = dev.contralto.core.i18n.ModeMessages.of(lang)
        return when {
            c.reason == NAMED_NOT_SHOWN && c.apps.isNotEmpty() -> t.namedNotShown(c.apps.joinToString(t.and) { label(it) })
            c.reason == "every pane plays media" -> t.mediaPlaying
            else -> t.keepScreen
        }
    }

    /** One UI shows no Home screen inside a split pane: said instead of going Home while split (never leaves split itself). */
    /** Japanese text; spoken per command language: [dev.contralto.core.i18n.ModeMessages.noHomeInPane]. */
    val NO_HOME_IN_PANE = dev.contralto.core.i18n.ModeMessages.Ja.noHomeInPane

    /** 「ホームに戻って」 (tier-0 Home intent). */
    fun isHomeCommand(command: String, lang: dev.contralto.core.i18n.Lang = dev.contralto.core.i18n.Lang.JA): Boolean =
        dev.contralto.core.rules.IntentParser.parse(command, lang) == dev.contralto.core.rules.Intent.Home

    fun inside(p: Pane, x: Int, y: Int): Boolean =
        x >= p.bounds.left && x < p.bounds.right && y >= p.bounds.top && y < p.bounds.bottom

    /** Pane coordinates (what the brain saw: a snapshot / screenshot cropped to the pane) → screen coordinates. */
    fun toScreen(p: Pane, x: Int, y: Int): Pair<Int, Int> = (x + p.bounds.left) to (y + p.bounds.top)

    /** A snapshot in screen coordinates → the pane's own coordinates and size (recipes then differ from fullscreen). */
    fun crop(s: ScreenSnapshot, p: Pane, ime: Bounds? = null, above: List<Bounds> = emptyList()): ScreenSnapshot = s.copy(
        screenWidth = p.bounds.width, screenHeight = p.bounds.height,
        nodes = s.nodes.map { n ->
            val b = n.bounds
            // Under the keyboard or any window above the pane (pop-up, menu, overlay): not visible (never aimed at).
            val hidden = (ime != null && covered(b, ime)) || above.any { covered(b, it) }
            n.copy(
                bounds = Bounds(b.left - p.bounds.left, b.top - p.bounds.top, b.right - p.bounds.left, b.bottom - p.bounds.top),
                visibleToUser = n.visibleToUser && !hidden,
            )
        },
    )

    /** [b]'s centre lies under [cover]. */
    fun covered(b: Bounds, cover: Bounds): Boolean =
        b.centerX >= cover.left && b.centerX < cover.right && b.centerY >= cover.top && b.centerY < cover.bottom

    /**
     * The keyboard (IME window) and a pane. [imeForPane]: the input-focused window is this pane (Contralto's own TypeText
     * raised it), else the keyboard belongs to the owner's pane.
     */
    sealed interface Keyboard {
        data object None : Keyboard
        /** Contralto's own keyboard in the work pane: [blocked] (screen space) is off limits for gestures. */
        data class Ours(val blocked: Bounds) : Keyboard
        /** The owner is typing in another pane: Contralto must not take focus, tap or type (it would close their keyboard). */
        data object Owners : Keyboard
    }

    /**
     * [contraltoTyped]: windows Contralto itself typed into during this command session (e.g. the omnibox of the left pane before
     * a command for the right pane): a keyboard still up there is Contralto's, not the owner's — its area is blocked, but
     * Contralto does not wait for it.
     */
    fun keyboard(ime: Bounds?, focusedWindowId: Int?, pane: Pane, contraltoTyped: Set<Int> = emptySet()): Keyboard = when {
        ime == null || ime.width <= 0 || ime.height <= 0 -> Keyboard.None
        focusedWindowId == pane.windowId || (focusedWindowId != null && focusedWindowId in contraltoTyped) -> Keyboard.Ours(ime)
        else -> Keyboard.Owners
    }

    /** Spoken when the owner's keyboard is open in their pane and Contralto waits (the command is paused, not stopped). */
    val WAIT_FOR_KEYBOARD = dev.contralto.core.i18n.ModeMessages.Ja.waitForKeyboard

    /** Actions that take focus or input in the pane (paused while the owner types elsewhere). */
    fun takesFocus(a: Action): Boolean = when (a) {
        is Action.Answer, is Action.Done, is Action.Refuse -> false
        else -> true
    }

    /**
     * An action (coordinates in pane space) → the action to run in screen space, or a refusal reason. No Home, no
     * launching or opening another app (that would replace a pane), gestures only fully inside the pane.
     */
    fun confine(
        a: Action, p: Pane, launchIntoPane: Boolean = false, blocked: Bounds? = null, above: List<Bounds> = emptyList(),
    ): Pair<Action?, String?> {
        fun pt(x: Int, y: Int) = toScreen(p, x, y)
        fun ok(x: Int, y: Int) = inside(p, x, y) &&
            (listOfNotNull(blocked) + above).none { covered(Bounds(x, y, x + 1, y + 1), it) }
        return when (a) {
            Action.Home -> null to "split screen: no Home"
            is Action.LaunchApp -> if (a.packageName == p.pkg || launchIntoPane) a to null
                else null to "split screen: launching would replace a pane"
            // In a pane, a URL is opened by typing it into that pane's address bar (the current tab navigates): a VIEW
            // intent would open a new tab or window, or replace the other pane.
            is Action.OpenUrl -> if (p.pkg in OMNIBOX_BROWSERS && (a.packageName == null || a.packageName == p.pkg)) a to null
                else null to "split screen: opening a URL would replace a pane"
            is Action.Tap -> pt(a.x, a.y).let { (x, y) -> if (ok(x, y)) Action.Tap(x, y) to null else null to "outside the pane's usable area" }
            is Action.LongPress -> pt(a.x, a.y).let { (x, y) -> if (ok(x, y)) Action.LongPress(x, y) to null else null to "outside the pane's usable area" }
            is Action.Swipe -> {
                val (x1, y1) = pt(a.x1, a.y1); val (x2, y2) = pt(a.x2, a.y2)
                if (ok(x1, y1) && ok(x2, y2)) a.copy(x1 = x1, y1 = y1, x2 = x2, y2 = y2) to null
                else null to "outside the pane"
            }
            else -> a to null // ClickNode / TypeText (nodes of this pane only), Scroll, Back (after focus), Answer…
        }
    }

    /** Browsers whose address bar Contralto can type into (view ids of the bar: tab page, new-tab page). */
    val OMNIBOX_BROWSERS = setOf("com.android.chrome")
    val OMNIBOX_IDS = listOf("com.android.chrome:id/url_bar", "com.android.chrome:id/search_box_text")

    /** Clamp a rectangle (screen space) to the pane; null when nothing of it is inside. */
    fun clamp(r: Bounds, p: Pane): Bounds? {
        val l = maxOf(r.left, p.bounds.left); val t = maxOf(r.top, p.bounds.top)
        val rr = minOf(r.right, p.bounds.right); val b = minOf(r.bottom, p.bounds.bottom)
        return if (l < rr && t < b) Bounds(l, t, rr, b) else null
    }

    private val ROOT_LINE = Regex("""^RootTask id=\d+ .*displayId=(\d+)""")
    private val TASK_LINE = Regex("""^\s*taskId=(\d+): \S+ bounds=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\].*?visible=true""")

    /** `am stack list` → the visible task on display 0 with exactly bounds [b] (a pane's task), or null. */
    fun taskAt(stack: String, b: Bounds): Int? {
        var disp = -1
        for (line in stack.lineSequence()) {
            ROOT_LINE.find(line)?.let { disp = it.groupValues[1].toInt(); return@let }
            val m = TASK_LINE.find(line) ?: continue
            val (l, t, r, bo) = (2..5).map { m.groupValues[it].toInt() }
            if (disp == 0 && Bounds(l, t, r, bo) == b) return m.groupValues[1].toInt()
        }
        return null
    }

    /** `dumpsys activity activities` (or recents) → how many activities task [taskId] holds (Task{… #id … sz=N}), or null. */
    fun activityCount(recents: String, taskId: Int): Int? =
        Regex("""Task\{\w+ #$taskId\b[^\}]*\bsz=(\d+)""").find(recents)?.groupValues?.get(1)?.toInt()

    /**
     * Back in a pane only when the pane's task has another activity to go back to: Back on its last activity finishes
     * the task, and Android then ENDS the split screen (seen on the Fold, 2026-12-18). Unknown → no Back.
     */
    fun backAllowed(activities: Int?): Boolean = activities != null && activities >= 2

    /** One reading of display 0's windows: how many apps show application windows, and whether a divider is shown. */
    data class SplitSample(val atMs: Long, val apps: Int, val divider: Boolean) {
        val split: Boolean get() = apps >= 2
    }

    enum class SplitVerdict { SPLIT, TRANSITION, ENDED }

    /** How long "no split" must last before the split counts as ended (swap / rotate animations are shorter). */
    const val SPLIT_GONE_MS = 1_500L

    /**
     * Has the split really ended? While the owner swaps the panes (left↔right, top↔bottom) or rotates the layout, a
     * pane's app window disappears for a moment (the app is recreated) and the divider may vanish too (seen on the
     * Fold, 2026-12-18: 「分割表示が終わった」 was said wrongly). Ended only when, for [SPLIT_GONE_MS] up to the latest
     * reading, no reading had 2 apps or a divider, AND the window manager does not report an active split
     * ([shellSplit]: WMShell isSplitActive / isMultiSplitActive; null = unknown). Otherwise a transition: wait like for
     * a divider drag, re-read the geometry, continue.
     */
    fun splitVerdict(samples: List<SplitSample>, shellSplit: Boolean?): SplitVerdict {
        val last = samples.lastOrNull() ?: return SplitVerdict.TRANSITION
        if (last.split) return SplitVerdict.SPLIT
        // No split since the last reading with 2 apps or a divider (or since the first reading, if none had one).
        val goneSince = samples.lastOrNull { it.split || it.divider }?.atMs ?: samples.first().atMs
        return if (last.atMs - goneSince >= SPLIT_GONE_MS && shellSplit != true) SplitVerdict.ENDED else SplitVerdict.TRANSITION
    }

    private val SHELL_SPLIT = Regex("""is(?:Multi)?SplitActive=(true|false)""")

    /** WMShell dump → whether a split is active (true if any stage coordinator says so), null when not in the dump. */
    fun shellSplitActive(wmshell: String): Boolean? {
        val all = SHELL_SPLIT.findAll(wmshell).map { it.groupValues[1] == "true" }.toList()
        return if (all.isEmpty()) null else all.any { it }
    }

    /** Spoken when the split ends during a command (the command stops). */
    val SPLIT_ENDED = dev.contralto.core.i18n.ModeMessages.Ja.splitEnded

    private val PKG = Regex("""^\s*package=([\w.]+)""")
    private val STATE = Regex("""state=PlaybackState \{state=(?:PLAYING|3)\b|state=PLAYING\(3\)""")

    /** `dumpsys media_session` → packages with a session whose state is PLAYING. */
    fun playingPackages(dump: String): Set<String> {
        val out = HashSet<String>()
        var pkg: String? = null
        for (line in dump.lineSequence()) {
            PKG.find(line)?.let { pkg = it.groupValues[1]; return@let }
            if (pkg != null && STATE.containsMatchIn(line)) out += pkg!!
        }
        return out
    }
}
