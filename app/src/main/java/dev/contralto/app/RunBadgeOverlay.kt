package dev.contralto.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import dev.contralto.core.Bounds
import dev.contralto.core.mode.RunBadge

/** Badge colours and whether the old STOP chip / button is shown too (hidden by default). */
class BadgeSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("badge", Context.MODE_PRIVATE)
    var foreground: Long
        get() = prefs.getLong("fg", BRASS) // design: the brass dot (was RunBadge.BLUE)
        set(v) = prefs.edit().putLong("fg", v).apply()
    var background: Long
        get() = prefs.getLong("bg", RunBadge.ORANGE)
        set(v) = prefs.edit().putLong("bg", v).apply()
    var showStopButton: Boolean
        get() = prefs.getBoolean("stopButton", false)
        set(v) = prefs.edit().putBoolean("stopButton", v).apply()
    fun colors() = RunBadge.Colors(foreground, background)

    companion object { const val BRASS = 0xFFD2AE6AL }
}

/**
 * The running indicator: a ~9 dp dot in the status-bar area ([RunBadge.place]: clear of the camera cutout and the
 * privacy-indicator corner), blinking ~1 Hz (steady when animations are off). TYPE_ACCESSIBILITY_OVERLAY, not
 * focusable. Its window is a larger invisible touch target: a tap stops Contralto. Nothing is shown while idle.
 */
class RunBadgeOverlay(
    private val svc: AccessibilityService,
    private val settings: BadgeSettings,
    private val onLong: () -> Boolean = { false },
    private val onStop: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var view: DotView? = null
    private var state = RunBadge.State.IDLE

    fun show(s: RunBadge.State) = main.post { apply(s) }
    fun hide() = main.post { apply(RunBadge.State.IDLE) }

    private fun apply(s: RunBadge.State) {
        state = s
        val look = RunBadge.look(s, settings.colors())
        if (look == null) { remove(); return }
        val v = view ?: add() ?: return
        v.color = look.color.toInt()
        v.blinkMs = if (look.blinks) RunBadge.blinkHalfPeriodMs(animatorScale()) else null
        v.contentDescription = svc.getString(if (s == RunBadge.State.LISTENING) R.string.badge_listening else R.string.badge_running)
        v.restart()
    }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, svc.resources.displayMetrics).toInt()

    private fun add(): DotView? {
        val wm = svc.getSystemService(WindowManager::class.java)
        val metrics = wm.currentWindowMetrics
        val insets = metrics.windowInsets
        @android.annotation.SuppressLint("DiscouragedApi", "InternalInsetResource")
        val res = svc.resources.getIdentifier("status_bar_height", "dimen", "android").takeIf { it != 0 }
            ?.let { svc.resources.getDimensionPixelSize(it) } ?: 0
        val statusBar = RunBadge.statusBarHeight(
            insets.getInsets(WindowInsets.Type.statusBars()).top,
            insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top,
            res,
            insets.displayCutout?.safeInsetTop ?: 0,
        )
        val cutouts = insets.displayCutout?.boundingRects.orEmpty().map { Bounds(it.left, it.top, it.right, it.bottom) }
        val dot = RunBadge.place(metrics.bounds.width(), statusBar, cutouts, dp(9f), dp(4f)) ?: return null
        val touch = RunBadge.touchTarget(dot, dp(32f))
        val v = DotView(svc, dot.width / 2f, (dot.left - touch.left + dot.width / 2f), (dot.top - touch.top + dot.height / 2f)).apply {
            setOnClickListener { onStop() }
            setOnLongClickListener { onLong(); true }
        }
        val lp = WindowManager.LayoutParams(touch.width, touch.height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = touch.left; y = touch.top
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        return runCatching { wm.addView(v, lp); v }.getOrNull()?.also { view = it }
    }

    private fun remove() {
        view?.let { v -> v.stop(); runCatching { svc.getSystemService(WindowManager::class.java).removeView(v) } }
        view = null
    }

    private fun animatorScale(): Float =
        runCatching { Settings.Global.getFloat(svc.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f)

    private class DotView(ctx: Context, private val r: Float, private val cx: Float, private val cy: Float) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val px = resources.displayMetrics.density
        var color: Int = 0
        var blinkMs: Long? = null
        private var on = true
        private val tick = object : Runnable {
            override fun run() { on = !on; invalidate(); blinkMs?.let { postDelayed(this, it) } }
        }
        fun restart() { removeCallbacks(tick); on = true; invalidate(); blinkMs?.let { postDelayed(tick, it) } }
        fun stop() { removeCallbacks(tick) }
        // Fill + a thin dark ring + a thin light ring outside it: readable on light and dark status bars.
        override fun onDraw(c: Canvas) {
            if (!on) return
            paint.color = color; c.drawCircle(cx, cy, r, paint)
            ring.strokeWidth = px * 0.75f
            ring.color = 0x99000000.toInt(); c.drawCircle(cx, cy, r, ring)
            ring.color = 0xB3FFFFFF.toInt(); c.drawCircle(cx, cy, r + px * 0.75f, ring)
        }
    }
}
