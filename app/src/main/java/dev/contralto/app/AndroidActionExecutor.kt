package dev.contralto.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.provider.Browser
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import dev.contralto.core.Action
import dev.contralto.core.ActionExecutor
import dev.contralto.core.Direction
import dev.contralto.core.ExecResult
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.mode.Panes
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

/** Result of a screenshot attempt. [secure] = the screen contains a FLAG_SECURE window. */
class Shot(val png: ByteArray?, val secure: Boolean, val error: Int?, val width: Int = 0, val height: Int = 0, val look: List<Int>? = null)

/** App-side extension of [ActionExecutor] that also reports secure screens. */
/**
 * Split screen: when [pane] is set, the executor sees and acts ONLY inside that window of display 0 (snapshot and
 * screenshot cropped to it, coordinates in pane space, gestures confined, no Home, Back only with the pane focused).
 */
interface PaneConfinable {
    var pane: dev.contralto.core.mode.Panes.Pane?
    /** Back allowed in this pane (its task has another activity); null = unknown → no Back. */
    var paneBackCheck: ((dev.contralto.core.mode.Panes.Pane) -> Boolean)?
    /** Speaks a short status while a pane command waits (the owner's keyboard). */
    var paneSay: ((String) -> Unit)?
}

/** The packages of [windows], or null when there is none or one of them does not say whose it is. */
internal suspend fun packagesOf(windows: () -> List<android.view.accessibility.AccessibilityWindowInfo>): Set<String>? {
    repeat(3) { i ->
        if (i > 0) delay(40)
        val pkgs = windows().map { w -> runCatching { w.root?.packageName?.toString() }.getOrNull() }
        if (pkgs.isNotEmpty() && pkgs.none { it.isNullOrEmpty() }) return pkgs.filterNotNull().toSet()
    }
    return null
}

/** The ordinary wait for the windows after an action. */
internal const val WINDOWS_MS = 640L

/** Asks [visible] until it knows whose windows are shown, for at most [maxMs]; false: still unknown. */
internal suspend fun untilKnown(maxMs: Long, visible: suspend () -> Set<String>?): Boolean {
    val t0 = System.nanoTime()
    while (true) {
        if (visible() != null) return true
        if ((System.nanoTime() - t0) / 1_000_000 >= maxMs) return false
        delay(80)
    }
}

/** The split screen ended during a command: the command stops (and says [Panes.SPLIT_ENDED]). */
class SplitEnded : kotlinx.coroutines.CancellationException("split screen ended")

interface ScreenExecutor : ActionExecutor {
    suspend fun capture(maxLongEdge: Int): Shot
    /**
     * Whether the screen is FLAG_SECURE, for a brain that gets no screenshot. Android tells this only in answer to a
     * screenshot request, so one is requested and dropped unread: no bitmap, no scaling, no PNG.
     */
    suspend fun probeSecure(): Boolean = capture(1).secure
    /**
     * Waits (briefly) until every window belongs to a known app, as it does not while one app gives way to another. Called
     * before the screen is read, so that what is sent and what is checked right before sending are the same windows.
     */
    suspend fun awaitWindows(maxMs: Long = WINDOWS_MS): Boolean = true
    /**
     * A tap or typing for the read-only questions about mail ([StrictNodes]): exactly the view that was read, by its own
     * accessibility action, or nothing (false).
     */
    suspend fun exact(action: Action, target: dev.contralto.core.ask.Target): Boolean = false
    /** One page up or down for the same questions, through the accessibility scroll action only. */
    suspend fun exactScroll(area: dev.contralto.core.ask.Target, down: Boolean): dev.contralto.core.ask.Scrolled = dev.contralto.core.ask.Scrolled.FAILED
    /** Settle (wait-for-idle) part of the last execute() latency, ms. */
    val lastSettleMs: Long
}

/**
 * Executes [Action]s through the accessibility service.
 *
 * Node ids: [Action.ClickNode] / [Action.TypeText] ids refer to the most recent [snapshot] taken
 * by this executor (the orchestrator re-snapshots before every action after the first).
 *
 * Scroll direction = the direction the *content* moves into view: Scroll(DOWN) reveals content
 * further down (finger swipes up).
 */
class AndroidActionExecutor(
    private val svc: AccessibilityService,
    private val events: EventClock,
    private val activities: ActivityTracker,
) : ScreenExecutor, PaneConfinable {

    @Volatile override var pane: Panes.Pane? = null
    /** Windows Contralto typed into in pane mode → when (elapsedRealtime): a keyboard left up there is Contralto's, not the owner's. */
    private val contraltoTyped = ConcurrentHashMap<Int, Long>()
    /** Fields Contralto typed into or clicked during the running command: their input focus is cleared at the end. */
    private val focusedByContralto = java.util.Collections.synchronizedList(ArrayList<AccessibilityNodeInfo>())

    /** Clears input (and accessibility) focus Contralto gave a field, so the app does not restore it with a keyboard later. */
    private fun clearFocus(n: AccessibilityNodeInfo): Boolean {
        n.refresh()
        if (!n.isFocused && !n.isAccessibilityFocused) return false
        n.performAction(AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS)
        return n.performAction(AccessibilityNodeInfo.ACTION_CLEAR_FOCUS)
    }

    /** End of a command: every field Contralto focused that still has input focus loses it. */
    fun releaseFocus() {
        val nodes = synchronized(focusedByContralto) { focusedByContralto.toList().also { focusedByContralto.clear() } }
        var n = 0
        for (x in nodes) runCatching {
            x.refresh()
            if (dev.contralto.core.mode.ContraltoTyping.clearAtEnd(focusedByContralto = true, stillFocused = x.isFocused) && clearFocus(x)) n++
        }
        if (n > 0) Log.i(TAG, "cleared input focus Contralto set on $n field(s)")
    }
    private fun contraltoTypedRecently(): Set<Int> {
        val now = android.os.SystemClock.elapsedRealtime()
        contraltoTyped.entries.removeIf { now - it.value > 120_000 }
        return contraltoTyped.keys.toSet()
    }
    @Volatile override var paneBackCheck: ((Panes.Pane) -> Boolean)? = null
    @Volatile override var paneSay: ((String) -> Unit)? = null
    /** Contralto's own keyboard area (screen space) while it is up in the work pane: no gestures there. */
    @Volatile private var blocked: dev.contralto.core.Bounds? = null
    /** Windows above the work pane (pop-ups, menus, system overlays), clamped to it (screen space): no gestures there. */
    @Volatile private var above: List<dev.contralto.core.Bounds> = emptyList()
    @Volatile private var lastNodes: List<AccessibilityNodeInfo> = emptyList()
    /** Ids in [lastNodes] that another button hides: never pressed, for the finger would touch that one. */
    @Volatile private var covered: Set<Int> = emptySet()
    /** "package/activity" keys seen to be FLAG_SECURE (learned from takeScreenshot). */
    private val secureScreens: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** "package/activity" [key] was seen to be FLAG_SECURE (read-only; the screen collector skips it). */
    fun knownSecure(key: String): Boolean = key in secureScreens
    @Volatile private var lastKey: String = ""
    @Volatile override var lastSettleMs: Long = 0
        private set

    private fun screenSize(): Pair<Int, Int> {
        val wm = svc.getSystemService(android.view.WindowManager::class.java)
        val b = wm.currentWindowMetrics.bounds
        return b.width() to b.height()
    }

    override suspend fun snapshot(): ScreenSnapshot {
        pane?.let { return paneSnapshot(it) }
        val t0 = System.nanoTime()
        var root = fetchRoot()
        var tries = 0
        while (root == null && tries < 5) { delay(40); root = fetchRoot(); tries++ }
        val (w, h) = screenSize()
        if (root == null) {
            lastNodes = emptyList()
            return ScreenSnapshot("", null, w, h, emptyList(), secure = false, capturedAtMs = System.currentTimeMillis())
        }
        val pkg = root.packageName?.toString().orEmpty()
        val panes = paneRoots(root, pkg)
        // Activity of every pane, left to right: stable whichever pane has focus.
        val act = panes.map { activities.activityFor(pkg, it.windowId) }.distinct().let { acts ->
            if (acts.size == 1) acts[0] else acts.joinToString("+") { it.orEmpty() }
        }
        val key = "$pkg/${activities.activityFor(pkg, root.windowId)}"
        lastKey = key
        if (key in secureScreens) {
            // FLAG_SECURE screen: do not read it (design.md 安全策).
            lastNodes = emptyList()
            return ScreenSnapshot(pkg, act, w, h, emptyList(), secure = true, capturedAtMs = System.currentTimeMillis())
        }
        val r = Snapshotter.capture(panes, pkg, act, w, h)
        lastNodes = r.nodes
        covered = dev.contralto.core.rules.Covered.of(r.snapshot)
        Log.d(TAG, "snapshot ${r.snapshot.nodes.size} nodes in ${Metrics.ms(System.nanoTime() - t0)} ms")
        return r.snapshot
    }

    /** The window of [p] (null when it is gone: the layout changed). */
    private fun paneWindow(p: Panes.Pane): android.view.accessibility.AccessibilityWindowInfo? {
        val wins = runCatching { svc.windows }.getOrNull().orEmpty().filter {
            it.displayId == Display.DEFAULT_DISPLAY && it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
        }
        wins.firstOrNull { it.id == p.windowId }?.let { return it }
        // A new activity in the pane comes with a new window: the pane is the application window with exactly the
        // pane's bounds (never another pane's: panes do not share bounds). Follow it.
        val r = Rect()
        val w = wins.firstOrNull {
            it.getBoundsInScreen(r)
            r.left == p.bounds.left && r.top == p.bounds.top && r.right == p.bounds.right && r.bottom == p.bounds.bottom
        } ?: return null
        val pkg = runCatching { w.root?.packageName?.toString() }.getOrNull()
        if (pkg in Panes.protectedApps) return null
        if (pane?.windowId == p.windowId) pane = p.copy(windowId = w.id, pkg = pkg ?: p.pkg)
        return w
    }

    /** Every app window of the display, also beside or above a pane (never less than what the picture can show). */
    override suspend fun visiblePackages(): Set<String>? = packagesOf { appWindows() }
    override suspend fun awaitWindows(maxMs: Long): Boolean = untilKnown(maxMs) { visiblePackages() }

    private fun appWindows() = runCatching { svc.windows }.getOrNull().orEmpty().filter {
        it.displayId == Display.DEFAULT_DISPLAY && it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
    }

    private fun splitSample(): Panes.SplitSample {
        val wins = runCatching { svc.windows }.getOrNull().orEmpty().filter { it.displayId == Display.DEFAULT_DISPLAY }
        val apps = wins.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            .mapNotNull { runCatching { it.root?.packageName?.toString() }.getOrNull() }.toSet().size
        val divider = wins.any { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER }
        return Panes.SplitSample(android.os.SystemClock.elapsedRealtime(), apps, divider)
    }

    /**
     * The split is still there (true), or it really ended (false). A swap / rotate of the panes hides a pane's window
     * for a moment: keep reading (every 150 ms) until both panes are back, or until "no split" has lasted
     * [Panes.SPLIT_GONE_MS] and WMShell (through Shizuku, when available) agrees. A transition that does not settle
     * within 6 s counts as split: the pane geometry checks before every action then decide.
     */
    private suspend fun confirmSplit(): Boolean {
        val samples = ArrayList<Panes.SplitSample>()
        val t0 = android.os.SystemClock.elapsedRealtime()
        while (true) {
            val s = splitSample().also { samples += it }
            if (s.split) {
                if (samples.size > 1) { Log.i(TAG, "split back after a ${s.atMs - t0} ms transition"); delay(300) }
                return true
            }
            if (s.atMs - t0 >= Panes.SPLIT_GONE_MS) {
                val shell = if (dev.contralto.app.bg.ShizukuShell.status() != dev.contralto.app.bg.ShizukuShell.Status.READY) null
                    else runCatching { Panes.shellSplitActive(dev.contralto.app.bg.ShizukuShell.exec("dumpsys", "activity", "service",
                        "SystemUIService", "WMShell", quiet = true).out) }.getOrNull()
                when (Panes.splitVerdict(samples, shell)) {
                    Panes.SplitVerdict.ENDED -> { Log.i(TAG, "split ended (gone ${s.atMs - t0} ms, wmshell=$shell)"); return false }
                    Panes.SplitVerdict.SPLIT -> return true
                    Panes.SplitVerdict.TRANSITION -> if (s.atMs - t0 > 6_000) { Log.i(TAG, "split transition did not settle; continuing"); return true }
                }
            }
            delay(150)
        }
    }

    /**
     * Where the divider handle is (null: none shown). On the Fold the divider is a handle-sized
     * TYPE_SPLIT_SCREEN_DIVIDER window that moves with the finger during a drag (no full-screen resize layer was seen in
     * the 2026-12-18 capture); a large divider / "Divider" window also counts as a drag.
     */
    private fun dividerBounds(): Rect? {
        val r = Rect()
        return runCatching { svc.windows }.getOrNull().orEmpty().firstOrNull { w ->
            w.displayId == Display.DEFAULT_DISPLAY && (w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER ||
                w.title?.toString()?.contains("Divider", ignoreCase = true) == true)
        }?.let { w -> w.getBoundsInScreen(r); Rect(r) }
    }

    private fun dividerLarge(r: Rect?): Boolean {
        val (sw, sh) = screenSize()
        return r != null && r.width().toLong() * r.height() * 2 >= sw.toLong() * sh
    }

    /**
     * Every window of display 0 above [p] in z-order (pop-up windows, the keyboard, divider / handle menus, system
     * overlays), clamped to the pane. Contralto's own windows are left out (the caption takes no touches).
     */
    private fun occluders(p: Panes.Pane): List<dev.contralto.core.Bounds> {
        val wins = runCatching { svc.windows }.getOrNull().orEmpty().filter { it.displayId == Display.DEFAULT_DISPLAY }
        val me = wins.firstOrNull { it.id == p.windowId } ?: paneWindow(p) ?: return emptyList()
        val r = Rect()
        val layers = wins.map { w ->
            w.getBoundsInScreen(r)
            val pkg = if (w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
                w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION)
                runCatching { w.root?.packageName?.toString() }.getOrNull() else null
            Panes.Layer(w.id, dev.contralto.core.Bounds(r.left, r.top, r.right, r.bottom), w.layer, pkg)
        }
        return Panes.occluders(p.copy(windowId = me.id, layer = me.layer), layers, ignore = setOf(svc.packageName))
    }

    private fun coveredByAbove(r: Rect): Boolean =
        above.any { Panes.covered(dev.contralto.core.Bounds(r.left, r.top, r.right, r.bottom), it) }

    private fun imeBounds(): dev.contralto.core.Bounds? {
        val r = Rect()
        val w = runCatching { svc.windows }.getOrNull().orEmpty().firstOrNull {
            it.displayId == Display.DEFAULT_DISPLAY && it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
        } ?: return null
        w.getBoundsInScreen(r)
        return dev.contralto.core.Bounds(r.left, r.top, r.right, r.bottom)
    }

    private fun keyboard(p: Panes.Pane): Panes.Keyboard =
        Panes.keyboard(imeBounds(), appWindows().firstOrNull { it.isFocused }?.id, p, contraltoTypedRecently())

    /**
     * The owner is typing in their pane: anything Contralto does in the work pane would take focus and close their keyboard
     * (or send input to the wrong place). Wait up to 3 s, then say so once and keep waiting (≤ 2 min). Never dismisses
     * the keyboard. False when it is still open.
     */
    private suspend fun awaitOwnersKeyboard(p: Panes.Pane): Boolean {
        if (keyboard(p) != Panes.Keyboard.Owners) return true
        var n = 0
        while (keyboard(p) == Panes.Keyboard.Owners && n++ < 12) delay(250)
        if (keyboard(p) != Panes.Keyboard.Owners) return true
        Log.i(TAG, "owner's keyboard open in their pane: waiting")
        paneSay?.invoke(dev.contralto.core.i18n.ModeMessages.of(dev.contralto.app.CommandLang.current).waitForKeyboard)
        n = 0
        while (keyboard(p) == Panes.Keyboard.Owners && n++ < 240) delay(500)
        if (keyboard(p) == Panes.Keyboard.Owners) return false
        delay(300) // the layout settles after the keyboard closes; the geometry is re-checked before acting
        return true
    }

    /** True when it waited for a divider drag (≤ 10 s). */
    private suspend fun awaitDividerIdle(): Boolean {
        var waited = false
        var n = 0
        var prev = dividerBounds()
        while (n++ < 50) {
            delay(150)
            val now = dividerBounds()
            if (now == prev && !dividerLarge(now)) break // still for 150 ms: not being dragged
            waited = true; prev = now
        }
        if (waited) { delay(300); Log.i(TAG, "waited for the split divider to settle") }
        return waited
    }

    /** The pane's window is still there with exactly the bounds the current plan was made on. */
    private fun paneUnchanged(p: Panes.Pane): Boolean {
        val w = paneWindow(p) ?: return false
        val r = Rect().also { w.getBoundsInScreen(it) }
        return r.left == p.bounds.left && r.top == p.bounds.top && r.right == p.bounds.right && r.bottom == p.bounds.bottom
    }

    /** Snapshot of the pane only, in pane coordinates (its size is the screen size: recipes are pane-specific). */
    private suspend fun paneSnapshot(p0: Panes.Pane): ScreenSnapshot {
        awaitDividerIdle()
        if (!confirmSplit()) throw SplitEnded()
        // Right after a new activity opened in the pane its window may be missing for a moment.
        var tries = 0
        while (paneWindow(p0) == null && tries++ < 6) delay(100)
        return paneSnapshotOf(pane ?: p0) // followed to the pane's new window, if any
    }

    private suspend fun paneSnapshotOf(p0: Panes.Pane): ScreenSnapshot {
        // The pane as it is NOW (the owner may have resized / rearranged the split): later actions are checked against
        // exactly these bounds. Mid-transition bounds are partial: wait until two readings agree.
        fun read(): Panes.Pane? = paneWindow(p0)?.let { win ->
            val r = Rect().also { win.getBoundsInScreen(it) }
            p0.copy(bounds = dev.contralto.core.Bounds(r.left, r.top, r.right, r.bottom))
        }
        var p = read() ?: p0
        var tries = 0
        while (p != p0 && tries++ < 8) { delay(150); val again = read() ?: break; if (again == p) break; p = again }
        val w = paneWindow(p0)
        if (p != p0) { Log.i(TAG, "split pane bounds changed; re-planning on the new pane"); pane = p }
        val root = w?.let { readOrNull { if (android.os.Build.VERSION.SDK_INT >= 33) it.getRoot(PREFETCH) else it.root } }
        val now = System.currentTimeMillis()
        if (root == null) {
            lastNodes = emptyList()
            return ScreenSnapshot("", null, p.bounds.width, p.bounds.height, emptyList(), capturedAtMs = now)
        }
        val pkg = root.packageName?.toString().orEmpty()
        val act = activities.activityFor(pkg, root.windowId)
        val key = "$pkg/$act"
        lastKey = key
        if (key in secureScreens) {
            lastNodes = emptyList()
            return ScreenSnapshot(pkg, act, p.bounds.width, p.bounds.height, emptyList(), secure = true, capturedAtMs = now)
        }
        val (sw, sh) = screenSize()
        val r = Snapshotter.capture(listOf(root), pkg, act, sw, sh)
        lastNodes = r.nodes
        covered = dev.contralto.core.rules.Covered.of(r.snapshot)
        // Nodes under a keyboard (Contralto's own, or the owner's reaching into this pane) are not visible / tappable.
        // ...and nodes under any window above the pane (a pop-up over it, a menu, an overlay).
        return Panes.crop(r.snapshot, p, imeBounds(), occluders(p))
    }

    /**
     * Unfolded, Samsung Settings (activity embedding) shows two panes in two windows, and
     * rootInActiveWindow returns only the focused one, so an item in the other pane was "not on screen"
     * and the snapshot / signature flipped with focus. Returns the roots of every side-by-side
     * (non-overlapping) application window of [pkg] on the default display, left to right; just [active]
     * when there is one window or they overlap (a popup over its activity stays the active window only).
     */
    private fun paneRoots(active: AccessibilityNodeInfo, pkg: String): List<AccessibilityNodeInfo> {
        val wins = runCatching { svc.windows }.getOrNull().orEmpty()
            .filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && it.displayId == Display.DEFAULT_DISPLAY }
        if (wins.size < 2) return listOf(active)
        val roots = ArrayList<Pair<Rect, AccessibilityNodeInfo>>()
        for (wi in wins) {
            val r = if (wi.id == active.windowId) active
                else readOrNull { if (android.os.Build.VERSION.SDK_INT >= 33) wi.getRoot(PREFETCH) else wi.root } ?: continue
            if (r.packageName?.toString() != pkg) continue
            roots += Rect().also { wi.getBoundsInScreen(it) } to r
        }
        if (roots.size < 2 || roots.none { it.second.windowId == active.windowId }) return listOf(active)
        for (i in roots.indices) for (j in i + 1 until roots.size) {
            if (Rect.intersects(roots[i].first, roots[j].first)) return listOf(active)
        }
        return roots.sortedWith(compareBy({ it.first.left }, { it.first.top })).map { it.second }
    }

    /**
     * API 33+: ask for the whole subtree in one uninterruptible depth-first prefetch, so a cold
     * snapshot (right after the screen changed) needs far fewer binder round trips.
     */
    private fun fetchRoot(): AccessibilityNodeInfo? = readOrNull {
        if (android.os.Build.VERSION.SDK_INT >= 33) svc.getRootInActiveWindow(PREFETCH) else svc.rootInActiveWindow
    }

    /** While a window is being replaced, debuggable system images throw (NullPointerException inside the framework's own
     *  result check) where release images return null: both mean "not readable yet". */
    private fun <T> readOrNull(read: () -> T?): T? =
        try { read() } catch (e: RuntimeException) { Log.d(TAG, "window not readable: ${e::class.simpleName}"); null }

    override suspend fun screenshotPng(maxLongEdge: Int): ByteArray? = capture(maxLongEdge).png

    override suspend fun capture(maxLongEdge: Int): Shot = take(maxLongEdge)

    override suspend fun probeSecure(): Boolean = take(null).secure

    private suspend fun take(maxLongEdge: Int?): Shot {
        var shot = takeOnce(maxLongEdge)
        if (shot.error == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
            delay(350)
            shot = takeOnce(maxLongEdge)
        }
        if (shot.secure) secureScreens += lastKey
        return shot
    }

    /** [maxLongEdge] null = only whether it is allowed (not secure): the pixels are dropped unread. */
    private suspend fun takeOnce(maxLongEdge: Int?): Shot = suspendCancellableCoroutine { cont ->
        svc.takeScreenshot(Display.DEFAULT_DISPLAY, svc.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                val shot = try {
                    val hb = result.hardwareBuffer
                    val hw = if (maxLongEdge == null) null else Bitmap.wrapHardwareBuffer(hb, result.colorSpace)
                    hb.close()
                    when {
                        maxLongEdge == null -> Shot(null, false, null)
                        hw == null -> Shot(null, false, -1)
                        else -> encode(hw, maxLongEdge, pane)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "screenshot encode failed", e); Shot(null, false, -1)
                }
                if (cont.isActive) cont.resume(shot)
            }

            override fun onFailure(errorCode: Int) {
                val secure = errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
                if (cont.isActive) cont.resume(Shot(null, secure, errorCode))
            }
        })
    }

    private fun encode(hw: Bitmap, maxLongEdge: Int, p: Panes.Pane?): Shot {
        val full = hw.copy(Bitmap.Config.ARGB_8888, false)
        hw.recycle()
        // Split screen: the brain sees only the pane (its coordinates are pane coordinates).
        val sw = if (p == null) full else {
            val b = Panes.clamp(p.bounds, Panes.Pane(-1, null, dev.contralto.core.Bounds(0, 0, full.width, full.height)))
            if (b == null) full else Bitmap.createBitmap(full, b.left, b.top, b.width, b.height).also { if (it !== full) full.recycle() }
        }
        val long = max(sw.width, sw.height)
        val scaled = if (long > maxLongEdge) {
            val s = maxLongEdge.toFloat() / long
            Bitmap.createScaledBitmap(sw, (sw.width * s).roundToInt(), (sw.height * s).roundToInt(), true)
                .also { sw.recycle() }
        } else sw
        val bos = ByteArrayOutputStream(256 * 1024)
        scaled.compress(Bitmap.CompressFormat.PNG, 100, bos)
        val shot = Shot(bos.toByteArray(), false, null, scaled.width, scaled.height, dev.contralto.core.rules.Look.of(scaled.width, scaled.height, scaled::getPixel))
        scaled.recycle()
        return shot
    }

    override suspend fun execute(action: Action): ExecResult {
        val t0 = System.nanoTime()
        val before = events.count
        var p = pane
        if (p != null) {
            if (!confirmSplit()) throw SplitEnded()
            // The owner is dragging the divider: wait for it to settle, then the geometry is re-checked below.
            if (awaitDividerIdle()) { if (!confirmSplit()) throw SplitEnded() }
            p = pane
            if (p != null && Panes.takesFocus(action) && !awaitOwnersKeyboard(p)) {
                return ExecResult(false, "the owner's keyboard is still open in their pane", (System.nanoTime() - t0) / 1_000_000)
            }
            blocked = p?.let { (keyboard(it) as? Panes.Keyboard.Ours)?.blocked }
            above = p?.let { occluders(it) }.orEmpty()
        }
        val (ok, msg) = try {
            if (p == null) perform(action) else {
                val (a, why) = Panes.confine(action, p, blocked = blocked, above = above)
                when {
                    a == null -> false to (why ?: "refused in split screen")
                    // Re-read before EVERY action: the owner may resize / rotate / rearrange the split at any time; an
                    // action planned on the old pane geometry is not run.
                    !paneUnchanged(p) -> false to "split screen changed"
                    a is Action.LaunchApp && a.packageName == p.pkg -> true to "already in the pane"
                    a is Action.OpenUrl -> omnibox(p, a.url)
                    a is Action.Back -> when {
                        paneBackCheck?.invoke(p) != true -> false to "no Back: it would close the pane's app and end the split"
                        !focusPane(p) -> false to "pane not focused; no Back"
                        else -> perform(a)
                    }
                    else -> perform(a)
                }
            }
        } catch (e: SecurityException) { false to "security: ${e.message}" }
        val settleMs = when {
            !ok -> 0L
            msg == "already in the pane" -> 0L
            action is Action.LaunchApp -> events.awaitSettle(before, quietMs = 150, graceMs = 600, capMs = 3000) {
                readOrNull { svc.rootInActiveWindow?.packageName?.toString() } == action.packageName
            }
            // Page load: wait for the browser to be in front and its events to calm down (a slower page settles later).
            action is Action.OpenUrl -> events.awaitSettle(before, quietMs = 300, graceMs = 800, capMs = 5000) {
                val top = readOrNull { svc.rootInActiveWindow?.packageName?.toString() }
                if (action.packageName != null) top == action.packageName else top != null && top != svc.packageName
            }
            action is Action.Answer || action is Action.Done || action is Action.Refuse -> 0L
            else -> events.awaitSettle(before)
        }
        val total = (System.nanoTime() - t0) / 1_000_000
        lastSettleMs = settleMs
        Log.d(TAG, "${action::class.simpleName} ok=$ok settle=${settleMs}ms total=${total}ms $msg")
        return ExecResult(ok, msg, total)
    }

    override suspend fun exact(action: Action, target: dev.contralto.core.ask.Target): Boolean {
        val p = pane
        if (p != null && (!confirmSplit() || !paneUnchanged(p) || (Panes.takesFocus(action) && !awaitOwnersKeyboard(p)))) return false
        return when (action) {
            is Action.ClickNode -> {
                val before = events.count
                StrictNodes.click(svc, lastNodes, target).also { if (it) events.awaitSettle(before) }
            }
            // Typing has no coordinate fallback: only the view needs the check.
            is Action.TypeText -> StrictNodes.live(svc, lastNodes, target)?.isEditable == true && action.nodeId == target.nodeId && execute(action).ok
            else -> false
        }
    }

    override suspend fun exactScroll(area: dev.contralto.core.ask.Target, down: Boolean): dev.contralto.core.ask.Scrolled {
        val p = pane
        if (p != null && (!confirmSplit() || !paneUnchanged(p))) return dev.contralto.core.ask.Scrolled.FAILED
        val before = events.count
        return StrictNodes.scroll(svc, lastNodes, area, down).also { if (it == dev.contralto.core.ask.Scrolled.MOVED) events.awaitSettle(before) }
    }

    private suspend fun perform(a: Action): Pair<Boolean, String> = when (a) {
        is Action.LaunchApp -> {
            val intent = svc.packageManager.getLaunchIntentForPackage(a.packageName)
            if (intent == null) false to "no launch intent" else {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                svc.startActivity(intent)
                true to "launched"
            }
        }
        is Action.ClickNode -> click(a.nodeId)
        is Action.Tap -> tap(a.x, a.y, 50) to "tap(${a.x},${a.y})"
        is Action.LongPress -> screenSize().let { (w, h) -> NodeLongPress.run(lastNodes, a.x, a.y, w.toLong() * h, covered) }
            .let { byNode -> (byNode || tap(a.x, a.y, 700)) to "longpress(${a.x},${a.y})" + if (byNode) " node" else "" }
        // Off-screen points (a list partly off screen, a brain guess) are moved inside or the swipe is skipped.
        is Action.Swipe -> screenSize().let { (w, h) -> dev.contralto.core.rules.ResolverHints.clampSwipe(a, w, h) }
            ?.let { s -> swipe(s.x1, s.y1, s.x2, s.y2, s.durationMs) to "swipe(${s.x1},${s.y1}->${s.x2},${s.y2})" + (if (s != a) " clamped" else "") }
            ?: (false to "swipe(${a.x1},${a.y1}->${a.x2},${a.y2}) off screen: skipped")
        is Action.TypeText -> type(a.nodeId, a.text, a.submit)
        is Action.OpenUrl -> openUrl(a)
        is Action.Scroll -> scroll(a.direction)
        Action.Back -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) to "back"
        Action.Home -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) to "home"
        is Action.Answer, is Action.Done, is Action.Refuse -> true to "no-op"
    }

    private suspend fun click(id: Int): Pair<Boolean, String> {
        val node = lastNodes.getOrNull(id) ?: return false to "unknown node"
        if (id in covered) return false to "behind another button"
        node.refresh()
        var n: AccessibilityNodeInfo? = node
        var depth = 0
        while (n != null && !n.isClickable && depth < 3) { n = n.parent; depth++ }
        // Clicking a text field raises the keyboard: that keyboard is Contralto's, not the owner's.
        if (pane != null && (node.isEditable || n?.isEditable == true)) contraltoTyped[node.windowId] = android.os.SystemClock.elapsedRealtime()
        if (node.isEditable) focusedByContralto += node else if (n?.isEditable == true) focusedByContralto += n
        if (n != null && n.isClickable && n.isEnabled && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true to "click(up=$depth)"
        }
        val r = Rect().also { node.getBoundsInScreen(it) }
        // Only the part on screen can be tapped (a row half scrolled out of view has a negative top).
        val (w, h) = screenSize()
        if (!r.intersect(0, 0, w, h) || r.isEmpty) return false to "click failed, not on screen"
        pane?.let { p -> if (!r.intersect(p.bounds.left, p.bounds.top, p.bounds.right, p.bounds.bottom)) return false to "outside the pane" }
        blocked?.let { k -> if (Panes.covered(dev.contralto.core.Bounds(r.left, r.top, r.right, r.bottom), k)) return false to "under the keyboard" }
        if (pane != null && coveredByAbove(r)) return false to "under another window (pop-up / menu)"
        return tap(r.centerX(), r.centerY(), 50) to "click->tap(${r.centerX()},${r.centerY()})"
    }

    private fun type(id: Int?, text: String, submit: Boolean): Pair<Boolean, String> {
        val target = when {
            id != null -> lastNodes.getOrNull(id)
            else -> svc.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: lastNodes.firstOrNull { it.isEditable && it.isVisibleToUser }
        } ?: return false to "no editable target"
        pane?.let { p -> if (target.windowId != p.windowId) return false to "not in the pane" }
        val mayHide = dev.contralto.core.mode.ContraltoTyping.mayHideKeyboard(imeBounds(), appWindows().firstOrNull { it.isFocused }?.id, target.windowId, contraltoTypedRecently())
        if (pane != null) contraltoTyped[target.windowId] = android.os.SystemClock.elapsedRealtime()
        focusedByContralto += target
        return KeyboardHider.during(svc, mayHide) {
            setTextAndSubmit(target, text, submit).also { (ok, _) ->
                if (ok && dev.contralto.core.mode.ContraltoTyping.clearFocusNow(submitted = submit)) clearFocus(target)
            }
        }
    }

    /**
     * In a browser pane: open [url] by typing it into that pane's address bar, so the CURRENT tab navigates (a VIEW
     * intent would add a tab / window or land in the other pane). Never closes or opens tabs.
     */
    private suspend fun omnibox(p: Panes.Pane, url: String): Pair<Boolean, String> {
        val uri = Uri.parse(url)
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return false to "not an http(s) url"
        fun find(): AccessibilityNodeInfo? = paneWindow(p)?.root?.let { r ->
            Panes.OMNIBOX_IDS.firstNotNullOfOrNull { id -> r.findAccessibilityNodeInfosByViewId(id).firstOrNull { it.isVisibleToUser } }
        }
        val bar = find() ?: return false to "no address bar in the pane"
        val mayHide = dev.contralto.core.mode.ContraltoTyping.mayHideKeyboard(imeBounds(), appWindows().firstOrNull { it.isFocused }?.id, bar.windowId, contraltoTypedRecently())
        return KeyboardHider.duringSuspend(svc, mayHide) {
            // The address bar needs edit mode first (a click); the keyboard stays down meanwhile.
            if (!bar.isFocused) { bar.performAction(AccessibilityNodeInfo.ACTION_CLICK); delay(500) }
            val edit = find() ?: return@duringSuspend false to "address bar gone"
            contraltoTyped[edit.windowId] = android.os.SystemClock.elapsedRealtime()
            focusedByContralto += edit
            setTextAndSubmit(edit, url, true, editModeFirst = true).let { (ok, m) ->
                if (ok && dev.contralto.core.mode.ContraltoTyping.clearFocusNow(submitted = true)) clearFocus(edit)
                ok to "omnibox: $m"
            }
        }
    }

    /** Opens [a] with a VIEW intent; Contralto's application id makes Chrome reuse Contralto's tab, never one of the user's. */
    private fun openUrl(a: Action.OpenUrl): Pair<Boolean, String> {
        val uri = Uri.parse(a.url)
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return false to "not an http(s) url"
        val intent = Intent(Intent.ACTION_VIEW, uri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(Browser.EXTRA_APPLICATION_ID, svc.packageName)
        a.packageName?.let { if (svc.packageManager.getLaunchIntentForPackage(it) != null) intent.setPackage(it) }
        return try { svc.startActivity(intent); true to "view intent" } catch (e: android.content.ActivityNotFoundException) {
            false to "no browser"
        }
    }

    companion object {
        private const val TAG = "contralto.exec"
        private const val PREFETCH = AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_DEPTH_FIRST or
            AccessibilityNodeInfo.FLAG_PREFETCH_UNINTERRUPTIBLE

        /**
         * ACTION_SET_TEXT, then (if [submit]) the IME action (Enter / Go / Search) on the same field, in the order of
         * [dev.contralto.core.mode.ContraltoTyping.steps]: the field is not focused (no keyboard) unless IME_ENTER needs it.
         * [editModeFirst]: Chrome's address bar ignores IME_ENTER until it is in edit mode, so it is focused first.
         */
        fun setTextAndSubmit(target: AccessibilityNodeInfo, text: String, submit: Boolean, editModeFirst: Boolean = false): Pair<Boolean, String> {
            val trail = ArrayList<String>()
            var entered = false
            for (step in dev.contralto.core.mode.ContraltoTyping.steps(submit, target.isFocused, editModeFirst)) when (step) {
                dev.contralto.core.mode.ContraltoTyping.Step.FOCUS -> {
                    if (entered) break
                    target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    target.refresh()
                    if (!target.isFocused) target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    trail += "focus"
                }
                dev.contralto.core.mode.ContraltoTyping.Step.SET_TEXT -> {
                    val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
                    if (!target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false to (trail + "set_text failed").joinToString("+")
                    trail += "set_text"
                }
                dev.contralto.core.mode.ContraltoTyping.Step.IME_ENTER -> {
                    if (entered) break
                    target.refresh()
                    entered = target.performAction(AccessibilityAction.ACTION_IME_ENTER.id)
                    trail += if (entered) "ime_enter" else "ime_enter failed"
                }
            }
            return (!submit || entered) to trail.joinToString("+")
        }
    }

    private suspend fun scroll(dir: Direction): Pair<Boolean, String> {
        val r = Rect()
        val byNode = dev.contralto.app.NodeScroll.run(lastNodes, dir)
        if (byNode.done) return true to byNode.how
        if (byNode.area != null) r.set(byNode.area) else {
            val (w, h) = screenSize()
            r.set(0, 0, w, h)
        }
        pane?.let { p -> if (!r.intersect(p.bounds.left, p.bounds.top, p.bounds.right, p.bounds.bottom)) return false to "outside the pane" }
        blocked?.let { k -> if (k.top > r.top && k.top < r.bottom) r.bottom = k.top } // swipe above Contralto's keyboard
        if (pane != null && coveredByAbove(r)) return false to "scroll area under another window (pop-up / menu)"
        // Fallback: a finger swipe inside the scrollable area (or the screen).
        val cx = r.centerX(); val cy = r.centerY()
        val dy = (r.height() * 0.3).toInt(); val dx = (r.width() * 0.3).toInt()
        val ok = when (dir) {
            Direction.DOWN -> swipe(cx, cy + dy, cx, cy - dy, 300)
            Direction.UP -> swipe(cx, cy - dy, cx, cy + dy, 300)
            Direction.RIGHT -> swipe(cx + dx, cy, cx - dx, cy, 300)
            Direction.LEFT -> swipe(cx - dx, cy, cx + dx, cy, 300)
        }
        return ok to "scroll(swipe ${r.centerX()},${r.centerY()})"
    }

    /**
     * Back acts on the focused window: make sure it is the pane. ACTION_FOCUS on a focusable node of the pane (no tap,
     * so nothing in the pane is activated); verified through the window's focus state.
     */
    private suspend fun focusPane(p: Panes.Pane): Boolean {
        if (paneWindow(p)?.isFocused == true) return true
        val root = paneWindow(p)?.root ?: return false
        val q = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        var n = 0
        while (q.isNotEmpty() && n++ < 200) {
            val x = q.removeFirst()
            if (x.isFocusable && x.isVisibleToUser && x.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) break
            for (i in 0 until x.childCount) x.getChild(i)?.let { q.add(it) }
        }
        delay(150)
        return paneWindow(p)?.isFocused == true
    }

    private suspend fun tap(x: Int, y: Int, durationMs: Long): Boolean =
        gesture(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, durationMs)

    private suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean =
        gesture(Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }, durationMs.coerceIn(50, 5000))

    private suspend fun gesture(path: Path, durationMs: Long): Boolean {
        // GestureDescription throws on negative coordinates; such a gesture is simply not possible.
        val b = android.graphics.RectF().also { path.computeBounds(it, true) }
        if (b.left < 0 || b.top < 0) return false
        return dispatch(path, durationMs)
    }

    private suspend fun dispatch(path: Path, durationMs: Long): Boolean = suspendCancellableCoroutine { cont ->
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val dispatched = svc.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            override fun onCancelled(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }, null)
        if (!dispatched && cont.isActive) cont.resume(false)
    }

}
