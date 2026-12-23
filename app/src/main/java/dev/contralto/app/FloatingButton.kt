package dev.contralto.app

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import dev.contralto.app.icon.Colorway
import dev.contralto.app.icon.FloatingPlacement
import dev.contralto.app.icon.IconAssets
import dev.contralto.app.icon.iconSettings
import dev.contralto.app.ui.AppVisibility
import dev.contralto.app.ui.Palette

/**
 * Contralto's own floating button (opt-in, アイコン screen): a 52 dp disc in the chosen glyph / colourway / opacity,
 * TYPE_ACCESSIBILITY_OVERLAY like the STOP button (no extra permission). Tap = [onTap] (start listening; while busy it
 * shows STOP and the same tap stops). Long press while busy = [onLong] (say something to the running command). Drag to move; released, it snaps to the nearer side edge and the position is kept.
 * Hidden while the screen is locked / off and while one of Contralto's own screens is in front. Its window is exactly
 * the disc: touches elsewhere go to the apps below.
 */
class FloatingButton(
    private val svc: AccessibilityService,
    private val busy: () -> Boolean,
    private val onLong: () -> Boolean = { false },
    private val onTap: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val wm = svc.getSystemService(WindowManager::class.java)
    private var view: FrameLayout? = null
    private var glyph: ImageView? = null
    private var lp: WindowManager.LayoutParams? = null
    private var snap: ValueAnimator? = null
    private var started = false
    private val refreshTask = Runnable { apply() }
    /** The アイコン screen's choices apply at once (glyph, colourway, opacity, on / off). */
    private val prefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refresh() }
    private val prefs = svc.getSharedPreferences(dev.contralto.app.icon.IconSettings.PREFS, Context.MODE_PRIVATE)

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refresh()
            // The keyguard may still read "locked" for a moment around USER_PRESENT: look again shortly after.
            main.postDelayed(refreshTask, 700)
            main.postDelayed(refreshTask, 2_000)
        }
    }

    fun start() {
        if (started) return
        started = true
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT)
        }
        // EXPORTED: USER_PRESENT comes from SystemUI's uid (see ContraltoAccessibilityService.registerUnlockReceiver).
        // All three are protected broadcasts: no other app can send them.
        runCatching { svc.registerReceiver(screenReceiver, f, Context.RECEIVER_EXPORTED) }
            .onFailure { Log.w(TAG, "screen receiver not registered", it) }
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        AppVisibility.listener = {
            main.removeCallbacks(refreshTask)
            // Between two of Contralto's own screens the count drops to 0 for a moment: wait before showing.
            main.postDelayed(refreshTask, if (AppVisibility.inFront) 0 else 400)
        }
        refresh()
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { svc.unregisterReceiver(screenReceiver) }
        prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        AppVisibility.listener = null
        main.removeCallbacks(refreshTask)
        main.post { remove() }
    }

    /** Settings, busy state, lock or screen changed: show / hide / restyle. */
    fun refresh() { main.post(refreshTask) }

    /** A window changed (TYPE_WINDOW_STATE_CHANGED): Contralto's own screen may have come to the front or gone. */
    fun windowChanged() {
        if (!started) return
        main.removeCallbacks(refreshTask)
        main.postDelayed(refreshTask, 150)
    }

    /**
     * One of Contralto's own activities is the focused app window. Checked from the window list as well as the
     * activities' resume / pause count ([AppVisibility]), so a missed callback cannot leave the button over the app.
     */
    private fun ownAppInFront(): Boolean = AppVisibility.inFront || runCatching {
        svc.windows.any { w ->
            w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && (w.isFocused || w.isActive) &&
                runCatching { w.root?.packageName?.toString() }.getOrNull() == svc.packageName
        }
    }.getOrDefault(false)

    /** Rotation / fold: put it back at its edge in the new bounds. */
    fun relayout() = main.post { remove(); apply() }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, svc.resources.displayMetrics).toInt()

    private fun locked(): Boolean {
        val km = svc.getSystemService(android.app.KeyguardManager::class.java)
        val pm = svc.getSystemService(android.os.PowerManager::class.java)
        return km?.isKeyguardLocked == true || pm?.isInteractive == false
    }

    private fun apply() {
        val s = iconSettings(svc)
        val show = started && s.floating && !locked() && !ownAppInFront()
        if (!show) { remove(); return }
        val v = view ?: add() ?: return
        val g = glyph ?: return
        val choice = s.choice
        if (busy()) {
            v.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Palette.STOP) }
            g.setImageResource(R.drawable.ic_stop)
            g.imageTintList = ColorStateList.valueOf(Palette.WHITE)
            v.alpha = 1f
            v.contentDescription = svc.getString(R.string.stop_or_add)
        } else {
            v.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(IconAssets.background(choice.colorway))
                // A hairline keeps the disc readable on a screen of its own colour.
                setStroke(dp(1f).coerceAtLeast(1), if (choice.colorway == Colorway.NIGHT || choice.colorway == Colorway.GLASS) 0x33FFFFFF else 0x2617131C)
            }
            g.setImageResource(IconAssets.glyphRes(choice.glyph))
            g.imageTintList = ColorStateList.valueOf(IconAssets.foreground(choice.colorway))
            v.alpha = s.floatAlpha.value
            v.contentDescription = svc.getString(R.string.floating_talk)
        }
    }

    private data class Area(val width: Int, val top: Int, val bottom: Int)

    private fun area(): Area {
        val m = wm.currentWindowMetrics
        val i = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        return Area(m.bounds.width(), i.top, m.bounds.height() - i.bottom)
    }

    private fun add(): FrameLayout? {
        val size = dp(SIZE_DP)
        val s = iconSettings(svc)
        val a = area()
        // Only the disc is drawn and touchable: no window background, clipped to the oval, no rectangular focus box.
        val v = FrameLayout(svc).apply {
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) { outline.setOval(0, 0, view.width, view.height) }
            }
            clipToOutline = true
            elevation = 0f
            defaultFocusHighlightEnabled = false
            setWillNotDraw(false)
        }
        val g = ImageView(svc).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        v.addView(g, FrameLayout.LayoutParams(dp(GLYPH_DP), dp(GLYPH_DP), Gravity.CENTER))
        v.isClickable = true; v.isFocusable = false
        v.setOnClickListener { onTap() }
        v.setOnTouchListener(DragListener())
        val p = WindowManager.LayoutParams(size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = FloatingPlacement.x(s.edge, a.width, size, dp(MARGIN_DP))
            y = FloatingPlacement.y(s.yFraction, a.top, a.bottom, size)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            windowAnimations = 0
        }
        return runCatching { wm.addView(v, p); v }.onFailure { Log.w(TAG, "floating button not shown", it) }.getOrNull()?.also {
            view = it; glyph = g; lp = p
        }
    }

    private fun remove() {
        snap?.cancel(); snap = null
        view?.let { runCatching { wm.removeView(it) } }
        view = null; glyph = null; lp = null
    }

    /** Drag past the touch slop moves the button; a release snaps it to the nearer side edge. Otherwise a click. */
    private inner class DragListener : View.OnTouchListener {
        private val slop = ViewConfiguration.get(svc).scaledTouchSlop
        private var downX = 0f; private var downY = 0f
        private var startX = 0; private var startY = 0
        private var dragging = false
        /** The press was a long one: its release is no tap (a tap would stop the command). */
        private var long = false
        private val longPress = Runnable {
            if (!dragging && busy()) {
                long = true
                view?.let { it.isPressed = false; it.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }
                onLong()
            }
        }

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            val p = lp ?: return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snap?.cancel()
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y; dragging = false; long = false
                    main.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                    v.isPressed = true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && dx * dx + dy * dy > slop * slop) { dragging = true; v.isPressed = false; main.removeCallbacks(longPress) }
                    if (dragging) {
                        val a = area(); val size = v.width
                        p.x = (startX + dx).toInt().coerceIn(0, (a.width - size).coerceAtLeast(0))
                        p.y = (startY + dy).toInt().coerceIn(a.top, (a.bottom - size).coerceAtLeast(a.top))
                        runCatching { wm.updateViewLayout(v, p) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    main.removeCallbacks(longPress)
                    if (dragging) settle(v, p) else if (!long) v.performClick()
                }
                MotionEvent.ACTION_CANCEL -> { v.isPressed = false; main.removeCallbacks(longPress); if (dragging) settle(v, p) }
            }
            return true
        }

        private fun settle(v: View, p: WindowManager.LayoutParams) {
            val a = area(); val size = v.width
            val edge = FloatingPlacement.edgeFor(p.x + size / 2, a.width)
            val s = iconSettings(svc)
            s.edge = edge
            s.yFraction = FloatingPlacement.fraction(p.y, a.top, a.bottom, size)
            val target = FloatingPlacement.x(edge, a.width, size, dp(MARGIN_DP))
            snap = ValueAnimator.ofInt(p.x, target).apply {
                duration = 180
                addUpdateListener { an ->
                    if (view !== v) return@addUpdateListener
                    p.x = an.animatedValue as Int
                    runCatching { wm.updateViewLayout(v, p) }
                }
                start()
            }
        }
    }

    companion object {
        private const val TAG = "contralto.floating"
        private const val SIZE_DP = 52f
        private const val GLYPH_DP = 32f
        private const val MARGIN_DP = 8f
    }
}
