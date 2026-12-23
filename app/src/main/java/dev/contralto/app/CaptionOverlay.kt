package dev.contralto.app

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.VibratorManager
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import dev.contralto.core.Bounds
import dev.contralto.core.mode.SilentCaption

/**
 * What Contralto would have said, as text, when its voice is silent (media volume 0 / muted). Same dark rounded style as
 * the background chip; TYPE_ACCESSIBILITY_OVERLAY, not focusable and NOT touchable (taps go through: it never blocks
 * the owner or Contralto's own gestures). [region] (screen space) comes from [SilentCaption.placement].
 */
class CaptionOverlay(private val svc: AccessibilityService) {
    private val main = Handler(Looper.getMainLooper())
    private var view: TextView? = null
    private var sticky = false
    private val hideTask = Runnable { hideNow() }

    fun show(text: String, plan: SilentCaption.Plan, region: Bounds?) = main.post {
        if (plan.haptic) buzz()
        if (region == null) return@post // no safe place (every pane protected): haptic only
        hideNow()
        val dp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, svc.resources.displayMetrics).toInt() }
        // Design (Running.dc.html): night at 94 %, ivory text, 20 dp corners.
        val tv = TextView(svc).apply {
            this.text = text
            setTextColor(dev.contralto.app.ui.Palette.IVORY)
            textSize = 16f
            setLineSpacing(0f, 1.3f)
            maxLines = 4
            setPadding(dp(18f), dp(14f), dp(18f), dp(14f))
            background = GradientDrawable().apply { setColor(dev.contralto.app.ui.Palette.OVERLAY); cornerRadius = dp(20f).toFloat() }
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val margin = dp(8f)
        val lp = WindowManager.LayoutParams(
            (region.width - 2 * margin).coerceAtLeast(dp(120f)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.START or Gravity.TOP
            x = region.left + margin; y = region.top + margin
        }
        runCatching {
            svc.getSystemService(WindowManager::class.java).addView(tv, lp)
            view = tv; sticky = plan.sticky
            main.postDelayed(hideTask, plan.durationMs)
        }
    }

    /** A prompt was answered / timed out: its sticky caption goes. */
    fun promptDone() = main.post { if (sticky) hideNow() }

    fun hide() = main.post { hideNow() }

    private fun hideNow() {
        main.removeCallbacks(hideTask)
        view?.let { runCatching { svc.getSystemService(WindowManager::class.java).removeView(it) } }
        view = null; sticky = false
    }

    private fun buzz() {
        runCatching {
            svc.getSystemService(VibratorManager::class.java)?.defaultVibrator
                ?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK))
        }
    }
}
