package dev.contralto.app

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/** A small list of numbered buttons while Contralto asks "which one?"; tapping one answers instead of speaking. */
class ChoiceOverlay(private val svc: AccessibilityService) {
    private val main = Handler(Looper.getMainLooper())
    private var view: LinearLayout? = null

    fun show(options: List<String>, onPick: (Int) -> Unit) = main.post {
        hideNow()
        val dp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, svc.resources.displayMetrics).toInt() }
        // Design (System.dc.html 「選択肢を聞くとき」): a surface card, a small note, one 52 dp row per option with its
        // number in brass.
        val P = dev.contralto.app.ui.Palette
        val col = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(20f), dp(20f), dp(16f))
            background = GradientDrawable().apply { setColor(P.SURFACE); cornerRadius = dp(24f).toFloat(); setStroke(dp(1f), P.LINE) }
            elevation = dp(8f).toFloat()
        }
        col.addView(TextView(svc).apply {
            text = svc.getString(R.string.choice_hint)
            setTextColor(P.INK3); textSize = 12f; letterSpacing = 0.06f
        })
        options.forEachIndexed { i, o ->
            col.addView(LinearLayout(svc).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(52f)
                setPadding(dp(16f), dp(8f), dp(16f), dp(8f))
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33D2AE6A),
                    GradientDrawable().apply { setColor(P.RAISED); cornerRadius = dp(14f).toFloat(); setStroke(dp(1f), P.LINE2) }, null)
                isClickable = true
                contentDescription = "${i + 1}. $o"
                addView(TextView(svc).apply {
                    text = "${i + 1}"
                    setTextColor(P.BRASS); textSize = 13f
                    typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 700, false)
                    importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(12f) })
                addView(TextView(svc).apply {
                    text = o
                    setTextColor(P.IVORY); textSize = 15f
                    importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                setOnClickListener { onPick(i) }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(if (i == 0) 14f else 10f) })
        }
        val width = minOf(svc.resources.displayMetrics.widthPixels - dp(32f), dp(360f))
        val lp = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.CENTER }
        runCatching { svc.getSystemService(WindowManager::class.java).addView(col, lp); view = col }
    }

    fun hide() = main.post { hideNow() }

    private fun hideNow() {
        view?.let { v -> runCatching { svc.getSystemService(WindowManager::class.java).removeView(v) } }
        view = null
    }
}
