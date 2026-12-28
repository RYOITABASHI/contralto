package dev.contralto.app.bg

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import dev.contralto.app.ActivityTracker
import dev.contralto.app.EventClock
import dev.contralto.app.Metrics
import dev.contralto.app.ScreenExecutor
import dev.contralto.app.Shot
import dev.contralto.app.Snapshotter
import dev.contralto.core.Action
import dev.contralto.core.mode.BrowserRouting
import dev.contralto.core.mode.TaskCleanup
import dev.contralto.core.Direction
import dev.contralto.core.ExecResult
import dev.contralto.core.ScreenSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * [ScreenExecutor] for Contralto's background virtual display ([VirtualDisplayHost]).
 *
 *  - nodes: AccessibilityService.getWindowsOnAllDisplays() filtered to the display
 *  - gestures: GestureDescription.Builder.setDisplayId, fallback `input -d <id>` through Shizuku
 *  - Back: `input -d <id> keyevent BACK`; Home: removes the display's tasks (there is no launcher
 *    on the virtual display, and a HOME key could reach the user's screen)
 *  - launch: `am start --display <id>` through Shizuku (new task when the app also lives on display 0)
 *  - pixels: the display's ImageReader (FLAG_SECURE windows render black there → treated as secure)
 *
 * Node ids refer to the most recent [snapshot] of this executor, as in AndroidActionExecutor.
 */
class VirtualDisplayExecutor(
    private val svc: AccessibilityService,
    private val host: VirtualDisplayHost,
    private val events: EventClock,
    private val activities: ActivityTracker,
) : ScreenExecutor {

    @Volatile private var lastNodes: List<AccessibilityNodeInfo> = emptyList()
    /** Ids in [lastNodes] that another button hides: never pressed, for the finger would touch that one. */
    @Volatile private var covered: Set<Int> = emptySet()
    private val secureScreens: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var lastKey: String = ""
    @Volatile override var lastSettleMs: Long = 0
        private set
    /** null = untested; false once an accessibility gesture on the virtual display was refused. */
    @Volatile private var a11yGestures: Boolean? = null
    @Volatile var lastInputChannel: String = ""
        private set

    private val displayId: Int get() = host.displayId

    private fun size(): Pair<Int, Int> = host.info?.let { it.width to it.height } ?: (0 to 0)

    private fun topRoot(): AccessibilityNodeInfo? {
        val id = displayId
        if (id == Display.INVALID_DISPLAY) return null
        val windows = svc.windowsOnAllDisplays.get(id) ?: return null
        val eligible = windows.filter {
            it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD
        }.sortedByDescending { it.layer }
        val top = eligible.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } ?: eligible.firstOrNull()
        return top?.root
    }

    /** Package of the top app window on the virtual display ("" when empty). */
    fun topPackage(): String = topRoot()?.packageName?.toString().orEmpty()

    override suspend fun snapshot(): ScreenSnapshot {
        val t0 = System.nanoTime()
        var root = topRoot()
        var tries = 0
        // An empty display has no windows at all: don't spin long on it.
        while (root == null && tries < 3 && hasWindows()) { delay(40); root = topRoot(); tries++ }
        val (w, h) = size()
        if (root == null) {
            lastNodes = emptyList()
            lastKey = ""
            return ScreenSnapshot("", null, w, h, emptyList(), secure = false, capturedAtMs = System.currentTimeMillis())
        }
        val pkg = root.packageName?.toString().orEmpty()
        val act = activities.activityFor(pkg)
        val key = "$pkg/$act"
        lastKey = key
        if (key in secureScreens) {
            lastNodes = emptyList()
            return ScreenSnapshot(pkg, act, w, h, emptyList(), secure = true, capturedAtMs = System.currentTimeMillis())
        }
        val r = Snapshotter.capture(root, pkg, act, w, h)
        lastNodes = r.nodes
        covered = dev.contralto.core.rules.Covered.of(r.snapshot)
        Log.d(TAG, "vd snapshot ${r.snapshot.nodes.size} nodes in ${Metrics.ms(System.nanoTime() - t0)} ms")
        return r.snapshot
    }

    override suspend fun awaitWindows(maxMs: Long): Boolean = dev.contralto.app.untilKnown(maxMs) { visiblePackages() }
    override suspend fun visiblePackages(): Set<String>? = dev.contralto.app.packagesOf {
        runCatching { svc.windowsOnAllDisplays.get(displayId) }.getOrNull().orEmpty().filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
    }

    private fun hasWindows(): Boolean = displayId != Display.INVALID_DISPLAY &&
        !svc.windowsOnAllDisplays.get(displayId).isNullOrEmpty()

    override suspend fun screenshotPng(maxLongEdge: Int): ByteArray? = capture(maxLongEdge).png

    override suspend fun capture(maxLongEdge: Int): Shot = runInterruptible(Dispatchers.Default) {
        val bmp = host.frame() ?: return@runInterruptible Shot(null, false, -1)
        if (!isBlank(bmp)) return@runInterruptible encode(bmp, maxLongEdge)
        bmp.recycle()
        val drawn = drawnAfterBlank()
        when {
            drawn != null -> encode(drawn, maxLongEdge)
            confirmSecure() -> Shot(null, true, -2)
            else -> Shot(null, false, -1)
        }
    }

    override suspend fun probeSecure(): Boolean = runInterruptible(Dispatchers.Default) {
        val bmp = host.frame() ?: return@runInterruptible false
        val blank = isBlank(bmp).also { bmp.recycle() }
        if (!blank) return@runInterruptible false
        val drawn = drawnAfterBlank()
        if (drawn != null) { drawn.recycle(); false } else confirmSecure()
    }

    /** A black frame can also be a window that has not drawn yet: look again for a moment. Null = still black. */
    private fun drawnAfterBlank(): Bitmap? {
        repeat(BLANK_RETRIES) {
            Thread.sleep(BLANK_RETRY_MS)
            val b = host.frame() ?: return@repeat
            if (!isBlank(b)) return b
            b.recycle()
        }
        return null
    }

    /**
     * Still black: FLAG_SECURE windows are composed black on a non-secure virtual display. Remembered for the screen
     * that was read last. With no app on the display black only means empty: nothing is protected, and nothing may be
     * remembered (device, 12-20: the Settings home was then refused until a restart).
     */
    private fun confirmSecure(): Boolean {
        if (topPackage().isEmpty()) return false
        if (lastKey.isNotEmpty()) secureScreens += lastKey
        return true
    }

    /** True when every sampled pixel is black (secure window, or nothing drawn yet). */
    private fun isBlank(b: Bitmap): Boolean {
        val step = 8
        val row = IntArray(b.width)
        var y = 0
        while (y < b.height) {
            b.getPixels(row, 0, b.width, 0, y, b.width, 1)
            var x = 0
            while (x < row.size) { if (row[x] and 0x00FFFFFF != 0) return false; x += step }
            y += step
        }
        return true
    }

    private fun encode(sw: Bitmap, maxLongEdge: Int): Shot {
        val long = max(sw.width, sw.height)
        val scaled = if (long > maxLongEdge) {
            val s = maxLongEdge.toFloat() / long
            Bitmap.createScaledBitmap(sw, (sw.width * s).roundToInt(), (sw.height * s).roundToInt(), true).also { sw.recycle() }
        } else sw
        val bos = ByteArrayOutputStream(256 * 1024)
        scaled.compress(Bitmap.CompressFormat.PNG, 100, bos)
        val shot = Shot(bos.toByteArray(), false, null, scaled.width, scaled.height, dev.contralto.core.rules.Look.of(scaled.width, scaled.height, scaled::getPixel))
        scaled.recycle()
        return shot
    }

    override suspend fun execute(action: Action): ExecResult {
        if (displayId == Display.INVALID_DISPLAY) return ExecResult(false, "no virtual display", 0)
        val t0 = System.nanoTime()
        val before = events.count
        host.touch()
        val (ok, msg) = try { perform(action) } catch (e: SecurityException) { false to "security: ${e.message}" }
        val settleMs = when {
            !ok -> 0L
            action is Action.LaunchApp -> events.awaitSettle(before, quietMs = 150, graceMs = 600, capMs = 4000) {
                topPackage() == action.packageName
            }
            action is Action.Answer || action is Action.Done || action is Action.Refuse -> 0L
            else -> events.awaitSettle(before)
        }
        val total = (System.nanoTime() - t0) / 1_000_000
        lastSettleMs = settleMs
        Log.d(TAG, "vd ${action::class.simpleName} ok=$ok settle=${settleMs}ms total=${total}ms $msg")
        return ExecResult(ok, msg, total)
    }

    private suspend fun shell(vararg argv: String): Boolean =
        runInterruptible(Dispatchers.IO) { ShizukuShell.exec(*argv, quiet = true).code == 0 }

    private suspend fun input(vararg argv: String): Boolean {
        val id = displayId
        // Android can route input with an invalid display id to the focused display.
        return id != Display.INVALID_DISPLAY && shell("input", "-d", "$id", *argv)
    }

    override suspend fun exact(action: Action, target: dev.contralto.core.ask.Target): Boolean {
        if (displayId == Display.INVALID_DISPLAY) return false
        host.touch()
        return when (action) {
            is Action.ClickNode -> {
                val before = events.count
                dev.contralto.app.StrictNodes.click(svc, lastNodes, target).also { if (it) events.awaitSettle(before) }
            }
            is Action.TypeText -> dev.contralto.app.StrictNodes.live(svc, lastNodes, target)?.isEditable == true && action.nodeId == target.nodeId && execute(action).ok
            else -> false
        }
    }

    override suspend fun exactScroll(area: dev.contralto.core.ask.Target, down: Boolean): dev.contralto.core.ask.Scrolled {
        if (displayId == Display.INVALID_DISPLAY) return dev.contralto.core.ask.Scrolled.FAILED
        host.touch()
        val before = events.count
        return dev.contralto.app.StrictNodes.scroll(svc, lastNodes, area, down).also { if (it == dev.contralto.core.ask.Scrolled.MOVED) events.awaitSettle(before) }
    }

    private suspend fun perform(a: Action): Pair<Boolean, String> = when (a) {
        is Action.LaunchApp -> launch(a.packageName)
        is Action.ClickNode -> click(a.nodeId)
        is Action.Tap -> tap(a.x, a.y, 50)
        is Action.LongPress -> size().let { (w, h) -> dev.contralto.app.NodeLongPress.run(lastNodes, a.x, a.y, w.toLong() * h, covered) }
            .let { byNode -> if (byNode) true to "longpress node" else tap(a.x, a.y, 700) }
        is Action.Swipe -> size().let { (w, h) -> dev.contralto.core.rules.ResolverHints.clampSwipe(a, w, h) }
            ?.let { s -> swipe(s.x1, s.y1, s.x2, s.y2, s.durationMs) } ?: (false to "swipe off screen: skipped")
        is Action.TypeText -> type(a.nodeId, a.text, a.submit)
        is Action.OpenUrl -> openUrl(a)
        is Action.Scroll -> scroll(a.direction)
        Action.Back -> input("keyevent", "${KeyEvent.KEYCODE_BACK}") to "back(input -d)"
        Action.Home -> clearDisplay()
        is Action.Answer, is Action.Done, is Action.Refuse -> true to "no-op"
    }

    /**
     * Launches [pkg] onto the virtual display. If the app already has a task on display 0 (the
     * user's screen) it gets a separate task here (--activity-multiple-task) so the user's task
     * is not moved; apps whose launcher activity is singleTask / singleInstance cannot be
     * duplicated, and launching them would pull the user's task off their screen: refused.
     */
    private suspend fun launch(pkg: String): Pair<Boolean, String> {
        val intent = svc.packageManager.getLaunchIntentForPackage(pkg) ?: return false to "no launch intent"
        val comp = intent.component ?: return false to "no component"
        val id = displayId
        if (id == Display.INVALID_DISPLAY) return false to "no virtual display"
        // A live task of the app on this display is reused (never a duplicate); otherwise a second task only when
        // the app is open on display 0. (launchedHere is not trusted: Contralto's cleanup removes tasks between commands.)
        val rows = runInterruptible(Dispatchers.IO) { host.rootTasks() }
        val onHere = rows.any { it.displayId == id && it.topPackage == pkg }
        val newTask = if (onHere) false else {
            val onMain = rows.any { it.displayId == Display.DEFAULT_DISPLAY && it.topPackage == pkg }
            if (onMain && !canDuplicate(comp)) return false to "app is open on the main display (singleTask): not moving it"
            onMain
        }
        val argv = BrowserRouting.launcherArgv(comp.flattenToShortString(), id, newTask)
        val ok = shell(*argv)
        if (ok) host.launchedHere += pkg
        return ok to "am start --display $id${if (newTask) " (new task)" else ""}"
    }

    private fun canDuplicate(comp: android.content.ComponentName): Boolean {
        val ai = runCatching { svc.packageManager.getActivityInfo(comp, 0) }.getOrNull() ?: return false
        return ai.launchMode != ActivityInfo.LAUNCH_SINGLE_TASK && ai.launchMode != ActivityInfo.LAUNCH_SINGLE_INSTANCE
    }

    private suspend fun clearDisplay(): Pair<Boolean, String> {
        val id = displayId
        val roots = runInterruptible(Dispatchers.IO) { host.rootTasksOn(id) }
        for ((root, _) in roots) shell("am", "stack", "remove", "$root")
        host.launchedHere.clear()
        return true to "home(vd: removed ${roots.size} tasks)"
    }

    private suspend fun click(id: Int): Pair<Boolean, String> {
        val node = lastNodes.getOrNull(id) ?: return false to "unknown node"
        if (id in covered) return false to "behind another button"
        node.refresh()
        var n: AccessibilityNodeInfo? = node
        var depth = 0
        while (n != null && !n.isClickable && depth < 3) { n = n.parent; depth++ }
        if (n != null && n.isClickable && n.isEnabled && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true to "click(up=$depth)"
        }
        val r = Rect().also { node.getBoundsInScreen(it) }
        if (r.isEmpty) return false to "click failed, empty bounds"
        // Only the part on the display can be tapped (a row half scrolled out of view has a negative top).
        if (!r.intersect(0, 0, Int.MAX_VALUE, Int.MAX_VALUE) || r.isEmpty) return false to "click failed, not on screen"
        return tap(r.centerX(), r.centerY(), 50).let { it.first to "click->${it.second}" }
    }

    private fun type(id: Int?, text: String, submit: Boolean): Pair<Boolean, String> {
        val target = when {
            id != null -> lastNodes.getOrNull(id)
            else -> lastNodes.firstOrNull { it.isFocused && it.isEditable } ?: lastNodes.firstOrNull { it.isEditable && it.isVisibleToUser }
        } ?: return false to "no editable target"
        return dev.contralto.app.AndroidActionExecutor.setTextAndSubmit(target, text, submit)
    }

    /**
     * VIEW intent onto the virtual display (http/https only), tagged with Contralto's application id like the foreground path.
     * The owner's browser is never moved ([BrowserRouting]): a browser with Custom Tabs (Chrome) opens the URL as a
     * Custom Tab, its own task here; otherwise a plain VIEW only when the browser is not open on the main display.
     */
    private suspend fun openUrl(a: Action.OpenUrl): Pair<Boolean, String> {
        val scheme = a.url.substringBefore(':').lowercase()
        if (scheme != "http" && scheme != "https") return false to "not an http(s) url"
        val id = displayId
        if (id == Display.INVALID_DISPLAY) return false to "no virtual display"
        val view = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(a.url))
            .apply { a.packageName?.let { setPackage(it) } }
        val pkg = a.packageName ?: runCatching { svc.packageManager.resolveActivity(view, 0)?.activityInfo?.packageName }.getOrNull()
            ?.takeIf { it != "android" } // the chooser: no default browser
            ?: return false to "no default browser"
        val before = runInterruptible(Dispatchers.IO) { host.rootTasks() }
        val onMain = before.any { it.displayId == Display.DEFAULT_DISPLAY && it.topPackage == pkg }
        val route = BrowserRouting.route(onMain, supportsCustomTabs(pkg), pkg in customTabsBroken)
        if (route == BrowserRouting.Route.REFUSE) return false to "browser is open on the main display: not moving it"
        val argv = BrowserRouting.viewArgv(a.url, pkg, svc.packageName, id, route == BrowserRouting.Route.CUSTOM_TAB)
        val ok = shell(*argv)
        if (ok) host.launchedHere += pkg
        // Safety net: if the owner's task was pulled over anyway, put it back on the main display and stop using
        // Custom Tabs for this browser (until Contralto restarts).
        if (ok && onMain) {
            delay(700) // the browser hands over asynchronously
            val after = runInterruptible(Dispatchers.IO) { host.rootTasks() }
            val pulled = BrowserRouting.pulledOver(
                before.map { TaskCleanup.TaskRow(it.rootTaskId, it.displayId, it.topPackage) },
                after.map { TaskCleanup.TaskRow(it.rootTaskId, it.displayId, it.topPackage) }, pkg, id)
            if (pulled.isNotEmpty()) {
                pulled.forEach { shell("am", "display", "move-stack", "${it.taskId}", "${Display.DEFAULT_DISPLAY}") }
                customTabsBroken += pkg
                Log.w(TAG, "openUrl moved the main display's browser task: moved back, Custom Tabs off for this browser")
                return false to "browser task was pulled over: moved back"
            }
        }
        return ok to "am start VIEW --display $id ${route.name.lowercase()}"
    }

    /** Browsers whose Custom Tab once pulled the owner's task over (in memory). */
    private val customTabsBroken = java.util.Collections.synchronizedSet(HashSet<String>())

    private fun supportsCustomTabs(pkg: String): Boolean = runCatching {
        svc.packageManager.queryIntentServices(
            android.content.Intent("android.support.customtabs.action.CustomTabsService").setPackage(pkg), 0,
        ).isNotEmpty()
    }.getOrDefault(false)

    private suspend fun scroll(dir: Direction): Pair<Boolean, String> {
        val r = Rect()
        val byNode = dev.contralto.app.NodeScroll.run(lastNodes, dir)
        if (byNode.done) return true to byNode.how
        if (byNode.area != null) r.set(byNode.area) else {
            val (w, h) = size()
            r.set(0, 0, w, h)
        }
        val cx = r.centerX(); val cy = r.centerY()
        val dy = (r.height() * 0.3).toInt(); val dx = (r.width() * 0.3).toInt()
        val res = when (dir) {
            Direction.DOWN -> swipe(cx, cy + dy, cx, cy - dy, 300)
            Direction.UP -> swipe(cx, cy - dy, cx, cy + dy, 300)
            Direction.RIGHT -> swipe(cx + dx, cy, cx - dx, cy, 300)
            Direction.LEFT -> swipe(cx - dx, cy, cx + dx, cy, 300)
        }
        return res.first to "scroll(${res.second})"
    }

    private suspend fun tap(x: Int, y: Int, durationMs: Long): Pair<Boolean, String> {
        if (gesture(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, durationMs)) return true to "tap(a11y)"
        val ok = if (durationMs >= 500) input("swipe", "$x", "$y", "$x", "$y", "$durationMs")
        else input("tap", "$x", "$y")
        lastInputChannel = "shell"
        return ok to "tap(input -d)"
    }

    private suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Pair<Boolean, String> {
        val d = durationMs.coerceIn(50, 5000)
        if (gesture(Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }, d)) return true to "swipe(a11y)"
        lastInputChannel = "shell"
        return input("swipe", "$x1", "$y1", "$x2", "$y2", "$d") to "swipe(input -d)"
    }

    /** Accessibility gesture on the virtual display. False = not dispatched / cancelled (caller falls back). */
    private suspend fun gesture(path: Path, durationMs: Long): Boolean {
        if (a11yGestures == false) return false
        // GestureDescription throws on negative coordinates.
        val pb = android.graphics.RectF().also { path.computeBounds(it, true) }
        if (pb.left < 0 || pb.top < 0) return false
        val id = displayId
        val ok = withTimeoutOrNull(durationMs + 2000) {
            suspendCancellableCoroutine { cont ->
                val g = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
                    .setDisplayId(id)
                    .build()
                val dispatched = svc.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                    override fun onCancelled(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(false) }
                }, null)
                if (!dispatched && cont.isActive) cont.resume(false)
            }
        } ?: false
        if (!ok && a11yGestures == null) {
            Log.w(TAG, "accessibility gesture on display $id refused; using input -d from now on")
            a11yGestures = false
        } else if (ok) { a11yGestures = true; lastInputChannel = "a11y" }
        return ok
    }

    companion object {
        private const val BLANK_RETRIES = 3
        private const val BLANK_RETRY_MS = 120L
        private const val TAG = "contralto.vdexec"
    }
}
