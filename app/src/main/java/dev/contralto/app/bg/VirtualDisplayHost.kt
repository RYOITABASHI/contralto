package dev.contralto.app.bg

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.IVirtualDisplayCallback
import android.hardware.display.VirtualDisplayConfig
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import java.lang.reflect.InvocationTargetException

/**
 * Owns Contralto's background virtual display: created through Shizuku (shell uid) so it may host other
 * apps (TRUSTED), backed by an [ImageReader] so the agent can see it, released when idle for
 * [idleReleaseMs] and on [release].
 *
 * IDisplayManager calls adapted from ClosePaw's ShizukuDisplayTransport (Apache-2.0, see NOTICE).
 * Fix carried over from ClosePaw ("vd-capture-reuse-last-frame"): an unchanged display produces no
 * new frame, so the last frame is kept (the held [Image]) and reused.
 */
class VirtualDisplayHost(
    private val context: Context,
    private val idleReleaseMs: Long = IDLE_RELEASE_MS,
    /**
     * Task cleanup on: the idle release is skipped while Contralto's tasks are on the display (they are kept for follow-up
     * commands); the display goes when it is empty or on memory pressure ([release]).
     */
    private val keepWhileTasks: () -> Boolean = { false },
    /** After a release (its tasks removed with it). */
    private val onReleased: (displayId: Int) -> Unit = {},
) {
    class Created(val displayId: Int, val width: Int, val height: Int, val densityDpi: Int, val flags: Int)

    private val lock = Any()
    private var callback: IVirtualDisplayCallback? = null
    private var reader: ImageReader? = null
    private var current: Created? = null
    /** Latest frame from the reader, kept until a newer one arrives (last-frame reuse). */
    private var held: Image? = null
    private var frameSeq = 0L
    @Volatile private var lastUseMs = 0L
    @Volatile private var busy = 0
    private val thread = HandlerThread("contralto-vd").apply { start() }
    private val handler = Handler(thread.looper)
    private var dm: Any? = null
    /** Packages whose task we started on the current display (reuse instead of a new task). */
    val launchedHere: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    val displayId: Int get() = synchronized(lock) { current?.displayId ?: Display.INVALID_DISPLAY }
    val info: Created? get() = synchronized(lock) { current }

    /** Marks the display in use (no idle release while busy). */
    fun <T> use(block: () -> T): T {
        synchronized(lock) { busy++; lastUseMs = SystemClock.elapsedRealtime() }
        try { return block() } finally {
            synchronized(lock) { busy--; lastUseMs = SystemClock.elapsedRealtime() }
        }
    }

    fun touch() { lastUseMs = SystemClock.elapsedRealtime() }

    /** Returns the live display, creating it if needed. Throws on failure (caller reports). */
    fun acquire(): Created {
        synchronized(lock) {
            current?.let { touch(); return it }
            val c = create()
            current = c
            touch()
            scheduleIdleCheck()
            return c
        }
    }

    private fun displayManager(): Any =
        dm ?: ShizukuShell.serviceProxy("display", "android.hardware.display.IDisplayManager\$Stub").also { dm = it }

    private fun create(): Created {
        // Before touching IVirtualDisplayCallback.Stub: its constructor is hidden (max-target-o).
        ShizukuShell.ensureHiddenApi()
        // Size and density of the main display as it is now (Fold6 unfolded: 1856x2160).
        val wm = context.getSystemService(WindowManager::class.java)
        val b = wm.maximumWindowMetrics.bounds
        val w = b.width(); val h = b.height()
        val dpi = context.resources.configuration.densityDpi
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ rd ->
            val img = runCatching { rd.acquireNextImage() }.getOrNull() ?: return@setOnImageAvailableListener
            synchronized(lock) { held?.close(); held = img; frameSeq++ }
        }, handler)
        val cb = object : IVirtualDisplayCallback.Stub() {
            override fun onPaused() {}
            override fun onResumed() {}
            override fun onStopped() {}
        }
        var flags = REQUIRED_FLAGS or OPTIONAL_FLAGS
        var id = tryCreate(w, h, dpi, r.surface, flags, cb)
        if (id < 0) {
            Log.w(TAG, "create with optional flags 0x${Integer.toHexString(OPTIONAL_FLAGS)} failed; retrying without")
            flags = REQUIRED_FLAGS
            id = tryCreate(w, h, dpi, r.surface, flags, cb)
        }
        if (id < 0) { r.close(); throw IllegalStateException("createVirtualDisplay failed") }
        callback = cb
        reader = r
        launchedHere.clear()
        Log.i(TAG, "virtual display $id created ${w}x$h@$dpi flags=0x${Integer.toHexString(flags)}")
        return Created(id, w, h, dpi, flags)
    }

    private fun tryCreate(w: Int, h: Int, dpi: Int, surface: Surface, flags: Int, cb: IVirtualDisplayCallback): Int {
        val config = VirtualDisplayConfig.Builder("contralto-background", w, h, dpi)
            .setSurface(surface)
            .setFlags(flags)
            .build()
        val proxy = displayManager()
        val m = proxy.javaClass.methods.firstOrNull {
            it.name == "createVirtualDisplay" && it.parameterTypes.size == 4 &&
                it.parameterTypes[0] == VirtualDisplayConfig::class.java
        } ?: throw IllegalStateException("IDisplayManager.createVirtualDisplay(config, cb, projection, pkg) not found")
        var last: Throwable? = null
        for (pkg in listOf("com.android.shell", null, "moe.shizuku.privileged.api")) {
            try {
                return m.invoke(proxy, config, cb, null, pkg) as Int
            } catch (e: InvocationTargetException) {
                last = e.cause ?: e
                if (last.message?.contains("packageName must match") == true) continue
                Log.w(TAG, "createVirtualDisplay rejected: ${last::class.simpleName}: ${last.message}")
                return -1
            }
        }
        Log.w(TAG, "createVirtualDisplay: no package accepted: ${last?.message}")
        return -1
    }

    /**
     * Latest frame as an ARGB bitmap (caller recycles), or null if no frame arrived yet.
     * Waits up to [waitMs] for a first frame.
     */
    fun frame(waitMs: Long = 400): Bitmap? {
        val deadline = SystemClock.elapsedRealtime() + waitMs
        while (true) {
            synchronized(lock) {
                val img = held
                if (img != null) return runCatching { toBitmap(img) }.getOrNull()
            }
            if (SystemClock.elapsedRealtime() > deadline) return null
            Thread.sleep(15)
        }
    }

    val frameCount: Long get() = synchronized(lock) { frameSeq }

    private fun toBitmap(img: Image): Bitmap {
        val p = img.planes[0]
        val rowPx = p.rowStride / p.pixelStride
        val full = Bitmap.createBitmap(rowPx, img.height, Bitmap.Config.ARGB_8888)
        p.buffer.rewind()
        full.copyPixelsFromBuffer(p.buffer)
        if (rowPx == img.width) return full
        return Bitmap.createBitmap(full, 0, 0, img.width, img.height).also { full.recycle() }
    }

    private fun scheduleIdleCheck() {
        handler.postDelayed({
            val idle = SystemClock.elapsedRealtime() - lastUseMs
            var release = synchronized(lock) { current != null && busy == 0 && idle >= idleReleaseMs }
            if (release && keepWhileTasks() && runCatching { rootTasksOn(displayId).isNotEmpty() }.getOrDefault(false)) {
                release = false // Contralto's kept tasks live here: keep the display (memory pressure releases it)
            }
            if (release) { Log.i(TAG, "idle ${idle / 1000}s: releasing"); release() }
            else if (displayId != Display.INVALID_DISPLAY) scheduleIdleCheck()
        }, (idleReleaseMs / 4).coerceIn(5_000, 60_000))
    }

    /** Releases the display. Its activities are destroyed, never moved onto the user's screen. */
    fun release() {
        val (c, cb, r) = synchronized(lock) {
            val t = Triple(current, callback, reader)
            current = null; callback = null; reader = null
            held?.close(); held = null
            t
        }
        if (c == null) return
        // Remove every task on the display first: without DESTROY_CONTENT_ON_REMOVAL Android would move them to
        // display 0 (on top of the user's app), and destroyed ones could linger in Recents as duplicates.
        removeTasksOn(c.displayId)
        try {
            val proxy = displayManager()
            proxy.javaClass.getMethod("releaseVirtualDisplay", IVirtualDisplayCallback::class.java).invoke(proxy, cb)
            Log.i(TAG, "virtual display ${c.displayId} released")
        } catch (e: Exception) {
            Log.w(TAG, "release failed: ${(e.cause ?: e)::class.simpleName}")
        }
        r?.close()
        launchedHere.clear()
        onReleased(c.displayId)
    }

    /** All root tasks (top first) from `am stack list` (shell). */
    fun rootTasks(): List<StackRow> = parseStackList(ShizukuShell.exec("am", "stack", "list", quiet = true).out)

    /** Root task ids on [displayId] from `am stack list` (shell). */
    fun rootTasksOn(displayId: Int): List<Pair<Int, String?>> {
        val out = ShizukuShell.exec("am", "stack", "list", quiet = true).out
        return parseStackList(out).filter { it.displayId == displayId }.map { it.rootTaskId to it.topPackage }
    }

    private fun removeTasksOn(displayId: Int) {
        val roots = rootTasksOn(displayId)
        for ((root, _) in roots) ShizukuShell.exec("am", "stack", "remove", "$root", quiet = true)
        if (roots.isNotEmpty()) {
            var left = roots.size
            for (i in 0 until 4) { // removal completes asynchronously in system_server
                if (i > 0) SystemClock.sleep(250)
                left = rootTasksOn(displayId).size
                if (left == 0) break
            }
            Log.i(TAG, "release: removed ${roots.size - left} of ${roots.size} tasks" + if (left > 0) " ($left left)" else "")
        }
    }

    fun shutdown() {
        release()
        thread.quitSafely()
    }

    companion object {
        private const val TAG = "contralto.vd"
        const val IDLE_RELEASE_MS = 3 * 60_000L

        // DisplayManager.VIRTUAL_DISPLAY_FLAG_* (several are @hide).
        const val FLAG_PUBLIC = 1 shl 0
        const val FLAG_OWN_CONTENT_ONLY = 1 shl 3        // never mirror display 0 (no user content leaks into frames)
        const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        const val FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        const val FLAG_TRUSTED = 1 shl 10                // shell holds ADD_TRUSTED_DISPLAY
        const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
        const val FLAG_OWN_FOCUS = 1 shl 14              // API 34+, needs TRUSTED
        const val FLAG_STEAL_TOP_FOCUS_DISABLED = 1 shl 16 // API 34+, needs OWN_FOCUS

        /**
         * Deliberately NOT set: VIRTUAL_DISPLAY_FLAG_SECURE (FLAG_SECURE windows then stay black in
         * our frames, as on a normal screenshot) and SHOULD_SHOW_SYSTEM_DECORATIONS (no launcher /
         * nav bar on the virtual display).
         */
        const val REQUIRED_FLAGS = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or FLAG_TRUSTED
        /** Focus isolation keeps the user's display-0 focus / IME untouched (ClosePaw build 61 finding). */
        const val OPTIONAL_FLAGS = FLAG_DESTROY_CONTENT_ON_REMOVAL or FLAG_OWN_DISPLAY_GROUP or
            FLAG_OWN_FOCUS or FLAG_STEAL_TOP_FOCUS_DISABLED

        /** [activity]: the first task's activity class; [visible]: that task is visible (`visible=true`). */
        data class StackRow(
            val rootTaskId: Int, val displayId: Int, val topPackage: String?,
            val activity: String? = null, val visible: Boolean = false,
            /** Every task id inside this root task (split-screen / multi-window roots hold several). */
            val childIds: List<Int> = emptyList(),
            val bounds: dev.contralto.core.mode.TaskCleanup.Box? = null,
            val taskBounds: dev.contralto.core.mode.TaskCleanup.Box? = null,
        ) {
            /** A plain task: the root task is the app's only task (not a multi-window container). */
            val standalone: Boolean get() = childIds.isEmpty() || childIds == listOf(rootTaskId)
            /** Fullscreen is decided later, against the display's bounds (TaskCleanup.withFullscreen). */
            fun toTaskRow() = dev.contralto.core.mode.TaskCleanup.TaskRow(
                rootTaskId, displayId, topPackage, activity, visible, standalone, bounds, taskBounds, fullscreen = false,
            )
        }

        private val boundsRe = Regex("""\bbounds=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]""")
        private fun box(line: String) = boundsRe.find(line)?.groupValues?.let {
            dev.contralto.core.mode.TaskCleanup.Box(it[1].toInt(), it[2].toInt(), it[3].toInt(), it[4].toInt())
        }

        private val childRe = Regex("""^\s+taskId=(\d+):""")

        /** Every task id in `am stack list` output: root ids and the ids of the tasks inside them. */
        fun allTaskIds(out: String): Set<Int> = parseStackList(out).flatMapTo(HashSet()) { it.childIds + it.rootTaskId }

        private val rootRe = Regex("""RootTask id=(\d+) .*?displayId=(\d+)""")
        private val taskRe = Regex("""^\s+taskId=\d+: ([\w.]+)/([\w.$]+)""")
        private val visibleRe = Regex("""\bvisible=(true|false)""")

        /** Parses `am stack list`: one row per root task with the first task's package, activity and visibility. */
        fun parseStackList(out: String): List<StackRow> {
            val rows = ArrayList<StackRow>()
            var root: Int? = null; var disp = -1; var pkg: String? = null; var act: String? = null; var vis = false
            var kids = ArrayList<Int>()
            var rb: dev.contralto.core.mode.TaskCleanup.Box? = null; var tb: dev.contralto.core.mode.TaskCleanup.Box? = null
            fun flush() { root?.let { rows += StackRow(it, disp, pkg, act, vis, kids, rb, tb) } }
            for (line in out.lineSequence()) {
                val m = rootRe.find(line)
                if (m != null) {
                    flush(); root = m.groupValues[1].toInt(); disp = m.groupValues[2].toInt(); pkg = null; act = null; vis = false
                    kids = ArrayList(); rb = box(line); tb = null
                    continue
                }
                childRe.find(line)?.let { kids += it.groupValues[1].toInt() }
                if (pkg == null) taskRe.find(line)?.let {
                    pkg = it.groupValues[1]
                    act = it.groupValues[2].let { c -> if (c.startsWith(".")) pkg + c else c }
                    vis = visibleRe.find(line)?.groupValues?.get(1) == "true"
                    tb = box(line)
                }
            }
            flush()
            return rows
        }
    }
}
