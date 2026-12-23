package dev.contralto.app

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView

/**
 * Small always-on-top STOP button shown while a command runs. Uses TYPE_ACCESSIBILITY_OVERLAY,
 * so no SYSTEM_ALERT_WINDOW permission is needed. Placed at the right edge, vertically centred,
 * away from typical tap targets (list rows are tapped at their centre).
 */
class StopOverlay(private val svc: AccessibilityService, private val onStop: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var view: TextView? = null

    fun show() = main.post {
        if (view != null) return@post
        val dp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, svc.resources.displayMetrics).toInt() }
        // Design (Running.dc.html): a 64 dp red disc, a white square and "STOP".
        val tv = TextView(svc).apply {
            text = "STOP"
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 700, false)
            letterSpacing = 0.06f
            gravity = Gravity.CENTER
            compoundDrawablePadding = dp(2f)
            setCompoundDrawablesRelative(null,
                svc.getDrawable(R.drawable.ic_stop)?.mutate()?.apply { setTint(Color.WHITE); setBounds(0, 0, dp(18f), dp(18f)) }, null, null)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(dev.contralto.app.ui.Palette.STOP) }
            elevation = dp(6f).toFloat()
            contentDescription = svc.getString(R.string.stop_contralto)
            setOnClickListener { onStop() }
        }
        val lp = WindowManager.LayoutParams(
            dp(64f),
            dp(64f),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            x = dp(14f)
        }
        runCatching { svc.getSystemService(WindowManager::class.java).addView(tv, lp); view = tv }
    }

    fun hide() = main.post {
        view?.let { v -> runCatching { svc.getSystemService(WindowManager::class.java).removeView(v) } }
        view = null
    }
}
