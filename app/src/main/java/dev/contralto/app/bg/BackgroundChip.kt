package dev.contralto.app.bg

import dev.contralto.app.uiString
import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * Small chip on the user's screen while a command runs in the background:
 * "Contralto: running in the background" (R.string.chip_running) + STOP, plus a tiny live thumbnail of the virtual display.
 * TYPE_ACCESSIBILITY_OVERLAY, not focusable, so it never takes the user's input focus.
 */
class BackgroundChip(
    private val svc: AccessibilityService,
    private val host: VirtualDisplayHost,
    private val onStop: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "contralto-chip").apply { isDaemon = true } }
    private var root: LinearLayout? = null
    private var thumb: ImageView? = null
    private var lastFrame = -1L

    fun show() = main.post {
        if (root != null) return@post
        val dp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, svc.resources.displayMetrics).toInt() }
        val box = LinearLayout(svc).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(6f), dp(6f), dp(6f))
            background = GradientDrawable().apply { setColor(dev.contralto.app.ui.Palette.OVERLAY); cornerRadius = dp(20f).toFloat() }
        }
        val iv = ImageView(svc).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = svc.uiString(dev.contralto.app.R.string.chip_screen)
        }
        box.addView(iv, LinearLayout.LayoutParams(dp(40f), dp(46f)).apply { marginEnd = dp(8f) })
        box.addView(TextView(svc).apply {
            text = svc.uiString(dev.contralto.app.R.string.chip_running)
            setTextColor(dev.contralto.app.ui.Palette.IVORY)
            textSize = 13f
        })
        box.addView(TextView(svc).apply {
            text = "STOP"
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            minHeight = dp(48f); gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 700, false)
            background = GradientDrawable().apply { setColor(dev.contralto.app.ui.Palette.STOP); cornerRadius = dp(24f).toFloat() }
            contentDescription = svc.uiString(dev.contralto.app.R.string.stop_contralto)
            setOnClickListener { onStop() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8f) })
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.END or Gravity.TOP
            x = dp(8f); y = dp(96f)
        }
        runCatching {
            svc.getSystemService(WindowManager::class.java).addView(box, lp)
            root = box; thumb = iv; lastFrame = -1
            main.postDelayed(refresh, 0)
        }
    }

    private val refresh: Runnable = object : Runnable {
        override fun run() {
            if (root == null) return
            val seq = host.frameCount
            if (seq != lastFrame) {
                lastFrame = seq
                worker.execute {
                    val b = host.frame(waitMs = 0) ?: return@execute
                    val h = 140; val w = (b.width * h / b.height.coerceAtLeast(1)).coerceAtLeast(1)
                    val small = Bitmap.createScaledBitmap(b, w, h, true)
                    if (small !== b) b.recycle()
                    main.post { thumb?.setImageBitmap(small) }
                }
            }
            main.postDelayed(this, THUMB_INTERVAL_MS)
        }
    }

    fun hide() = main.post {
        main.removeCallbacks(refresh)
        root?.let { v -> runCatching { svc.getSystemService(WindowManager::class.java).removeView(v) } }
        root = null; thumb = null
    }

    companion object { private const val THUMB_INTERVAL_MS = 700L }
}
