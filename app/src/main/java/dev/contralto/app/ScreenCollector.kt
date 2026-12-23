package dev.contralto.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import dev.contralto.core.collect.BrowserPolicy
import dev.contralto.core.collect.CollectGate
import dev.contralto.core.collect.CollectPolicy
import dev.contralto.core.collect.CollectStore
import dev.contralto.core.collect.ScreenRecord
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Opt-in, default-off screen collector (training data for a small on-device brain). Records the UI structure of
 * screens the owner visits, as the brain sees it ([ScreenRecord]), to app-private filesDir/collect/ (JSONL, capped at
 * 50 MB, never sent anywhere). Turned on / off only with the debug op `collect:on|off` and only in debuggable builds.
 *
 * Never records: [CollectPolicy] packages (money, messaging, email, SNS, password managers, authenticators, system UI,
 * Contralto), the owner's protected apps, a locked phone or an off screen, a screen known to be FLAG_SECURE, a window
 * with a password field, or anything while a command runs or Contralto listens. Editable fields are redacted.
 *
 * Off: [onEvent] reads one volatile flag and returns; no thread exists. On: the accessibility thread only re-posts a
 * delayed task; the capture runs on the collector's own thread after the screen settles.
 */
class ScreenCollector(
    private val svc: ContraltoAccessibilityService,
    private val activities: ActivityTracker,
    private val knownSecure: (String) -> Boolean,
    private val locked: () -> Boolean,
    private val busy: () -> Boolean,
) {
    @Volatile private var enabled = false
    @Volatile private var handler: Handler? = null
    private var thread: HandlerThread? = null
    /** Elapsed time of the first event not yet captured (0: none pending). */
    @Volatile private var pendingSinceMs = 0L
    private val labels = ConcurrentHashMap<String, String>()
    private val store = store(svc)
    private val gate = sharedGate
    private val capture = Runnable { pendingSinceMs = 0; runCatching { captureNow() }.onFailure { Log.w(TAG, "capture failed: ${it.javaClass.simpleName}") } }

    /** Reads the setting and starts / stops the collector thread. */
    @Synchronized fun refresh() {
        val on = isOn(svc)
        if (on && thread == null) {
            thread = HandlerThread("contralto-collect", android.os.Process.THREAD_PRIORITY_BACKGROUND).also {
                it.start(); handler = Handler(it.looper)
            }
        } else if (!on && thread != null) {
            handler = null
            thread?.quitSafely(); thread = null
        }
        enabled = on
    }

    @Synchronized fun stop() { enabled = false; handler = null; thread?.quitSafely(); thread = null }

    /** Accessibility thread: main-display window events only. Cheap: no binder calls, no allocation when off. */
    fun onEvent(type: Int, pkg: String) {
        if (!enabled) return
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return
        if (pkg == SYSTEM_UI) return // status bar / shade churn; the shade itself is never recorded
        val h = handler ?: return
        val now = SystemClock.elapsedRealtime()
        if (pendingSinceMs == 0L) pendingSinceMs = now
        val delay = minOf(CollectGate.SETTLE_MS, (pendingSinceMs + CollectGate.MAX_WAIT_MS - now).coerceAtLeast(0))
        h.removeCallbacks(capture)
        h.postDelayed(capture, delay)
    }

    private fun captureNow() {
        if (!enabled || busy() || locked()) return
        val now = SystemClock.elapsedRealtime()
        val wait = gate.waitMs(now)
        if (wait > 0) { handler?.let { it.removeCallbacks(capture); it.postDelayed(capture, wait) }; return }
        if (store.full()) return
        val root = runCatching { svc.rootInActiveWindow }.getOrNull() ?: return
        val pkg = root.packageName?.toString() ?: return
        // Only an application window on the phone's screen (no shade, keyguard, IME, dialogs of the system).
        val win = runCatching { svc.windows }.getOrNull().orEmpty().firstOrNull { it.id == root.windowId }
        if (win == null || win.type != AccessibilityWindowInfo.TYPE_APPLICATION || win.displayId != Display.DEFAULT_DISPLAY) return
        val label = labels.getOrPut(pkg) {
            runCatching { svc.packageManager.getApplicationLabel(svc.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault("")
        }
        val why = CollectPolicy.skipReason(pkg, label, svc.packageName, dev.contralto.core.mode.Panes.protectedApps)
        if (why != null) { Log.d(TAG, "skip $why"); return }
        val act = activities.activityFor(pkg, root.windowId)
        if (knownSecure("$pkg/$act")) return
        gate.captured(now)
        val wm = svc.getSystemService(android.view.WindowManager::class.java).currentWindowMetrics.bounds
        val r = Snapshotter.capture(listOf(root), pkg, act, wm.width(), wm.height())
        if (r.nodes.any { it.isPassword }) { Log.d(TAG, "skip password"); return }
        if (r.snapshot.nodes.size < 2) return
        // Browsers: only a readable, allowed address in a normal tab (fail closed).
        BrowserPolicy.skipReason(r.snapshot)?.let { Log.d(TAG, "skip browser $it"); return }
        if (busy() || locked() || !enabled) return // a command started meanwhile: drop it
        val s = ScreenRecord.redact(r.snapshot)
        val hash = ScreenRecord.structuralHash(s)
        if (!gate.fresh(pkg, hash, now)) return
        val cfg = svc.resources.configuration
        val orientation = when (cfg.orientation) {
            Configuration.ORIENTATION_PORTRAIT -> "portrait"; Configuration.ORIENTATION_LANDSCAPE -> "landscape"; else -> null
        }
        val rec = ScreenRecord.build(s, System.currentTimeMillis(), orientation, cfg.smallestScreenWidthDp)
        val ok = store.append(ScreenRecord.encode(rec), rec.ts)
        Log.d(TAG, if (ok) "captured nodes=${rec.nodes.size}" else "store full: recording stopped")
    }

    companion object {
        private const val TAG = "contralto.collect"
        private const val PREFS = "collect"
        private const val KEY_ENABLED = "enabled"
        private const val SYSTEM_UI = "com.android.systemui"
        private const val DIR = "collect"

        @Volatile private var storeInstance: CollectStore? = null
        /** Shared with the debug receiver (status / clear). */
        val sharedGate = CollectGate()

        /** One store per process (the service and the debug receiver share it). */
        fun store(context: Context): CollectStore = storeInstance ?: synchronized(this) {
            storeInstance ?: CollectStore(File(context.applicationContext.filesDir, DIR)).also { storeInstance = it }
        }

        private fun debuggable(context: Context) = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

        /** On only when set and in a debuggable build (a release build never collects). */
        fun isOn(context: Context): Boolean =
            debuggable(context) && context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

        fun setOn(context: Context, on: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, on && debuggable(context)).commit()
        }
    }
}
