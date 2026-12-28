package dev.contralto.app.ui

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import dev.contralto.app.R

/** Contralto's palette (design: Main.dc.html). Dark only for now. */
object Palette {
    const val NIGHT = 0xFF17131C.toInt()
    const val SURFACE = 0xFF221C29.toInt()
    const val RAISED = 0xFF2A2331.toInt()
    const val LINE = 0xFF3A3142.toInt()
    const val LINE2 = 0xFF4A3F52.toInt()
    const val BRASS = 0xFFD2AE6A.toInt()
    const val IVORY = 0xFFEFE8DD.toInt()
    const val BODY = 0xFFD8D0DA.toInt()
    const val INK2 = 0xFFB5AAB8.toInt()
    const val INK3 = 0xFF9C90A0.toInt()
    const val OK = 0xFF8FBF9A.toInt()
    const val STOP = 0xFFB4463E.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
    /** Overlays on top of other apps: night at 94 %. */
    const val OVERLAY = 0xF017131C.toInt()
}

/**
 * Typefaces. Wordmark: Cormorant Garamond SemiBold when its file is bundled (assets/fonts, OFL), else the system serif.
 * Headings: the system serif (Noto Serif CJK on most phones) in place of Shippori Mincho, to keep the APK small.
 * Body: the system sans. Nothing is downloaded.
 */
object Type {
    private const val WORDMARK_ASSET = "fonts/CormorantGaramond-SemiBold.ttf"
    @Volatile private var wordmark: Typeface? = null

    fun wordmark(ctx: Context): Typeface = wordmark ?: (runCatching { Typeface.createFromAsset(ctx.assets, WORDMARK_ASSET) }.getOrNull()
        ?: Typeface.create(Typeface.SERIF, 600, false)).also { wordmark = it }

    val heading: Typeface by lazy { Typeface.create(Typeface.SERIF, 600, false) }
    val bold: Typeface by lazy { Typeface.create(Typeface.DEFAULT, 700, false) }
    val medium: Typeface by lazy { Typeface.create(Typeface.DEFAULT, 500, false) }
}

/** Small builders for the plain-View screens (no Compose, no AppCompat). */
class Ui(val ctx: Context) {
    fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()
    fun dp(v: Int): Int = dp(v.toFloat())

    fun rounded(color: Int, radiusDp: Float, strokeColor: Int? = null, strokeDp: Float = 1f): GradientDrawable =
        GradientDrawable().apply {
            setColor(color); cornerRadius = dp(radiusDp).toFloat()
            strokeColor?.let { setStroke(dp(strokeDp).coerceAtLeast(1), it) }
        }

    fun oval(color: Int, strokeColor: Int? = null, strokeDp: Float = 1f): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL; setColor(color)
        strokeColor?.let { setStroke(dp(strokeDp).coerceAtLeast(1), it) }
    }

    fun ripple(content: Drawable?, mask: Drawable? = null): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(0x33D2AE6A), content, mask ?: content ?: rounded(Palette.WHITE, 12f))

    fun text(t: CharSequence, size: Float = 15f, color: Int = Palette.BODY, face: Typeface? = null) = TextView(ctx).apply {
        text = t; textSize = size; setTextColor(color)
        face?.let { typeface = it }
        setLineSpacing(0f, 1.35f)
    }

    fun heading(t: CharSequence, size: Float = 26f) = text(t, size, Palette.IVORY, Type.heading).apply {
        setLineSpacing(0f, 1.25f)
        isAccessibilityHeading = true
    }

    fun wordmark(size: Float) = text(ctx.getString(R.string.app_name), size, Palette.IVORY, Type.wordmark(ctx)).apply {
        setLineSpacing(0f, 1f); letterSpacing = 0.01f; includeFontPadding = false
    }

    /** Section label: small, letter-spaced, tertiary (「前回の結果」「形」…). */
    fun label(t: CharSequence) = text(t, 12f, Palette.INK3).apply { letterSpacing = 0.08f }

    /** A surface card (rounded, hairline border). */
    fun card(radiusDp: Float = 16f, padH: Int = 18, padV: Int = 16) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(Palette.SURFACE, radiusDp, Palette.LINE)
        setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
    }

    fun primaryButton(t: CharSequence, onClick: () -> Unit) = Button(ctx).apply {
        text = t; isAllCaps = false; textSize = 15f; typeface = Type.bold
        setTextColor(Palette.NIGHT)
        background = ripple(rounded(Palette.BRASS, 26f))
        minHeight = dp(52); minimumHeight = dp(52)
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    /** Outlined pill (the theme's default button). */
    fun secondaryButton(t: CharSequence, onClick: () -> Unit) = Button(ctx).apply {
        text = t; isAllCaps = false
        minHeight = dp(52); minimumHeight = dp(52)
        setOnClickListener { onClick() }
    }

    /** Text-only button (「同意しない」「やめる」). */
    fun quietButton(t: CharSequence, onClick: () -> Unit) = Button(ctx).apply {
        text = t; isAllCaps = false; textSize = 14f
        setTextColor(Palette.INK2)
        background = ripple(null, rounded(Palette.WHITE, 24f))
        minHeight = dp(48); minimumHeight = dp(48)
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    /** 48 dp icon button (back, settings). */
    fun iconButton(res: Int, description: CharSequence, onClick: () -> Unit) = ImageButton(ctx).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(Palette.INK2)
        background = ripple(null, oval(Palette.WHITE))
        contentDescription = description
        scaleType = ImageView.ScaleType.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        setOnClickListener { onClick() }
    }

    fun icon(res: Int, sizeDp: Int, tint: Int) = ImageView(ctx).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(tint)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    /** A status line: 8 dp dot (filled green when [ok], outlined otherwise) + text. */
    fun statusLine(t: CharSequence, ok: Boolean) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(View(ctx).apply {
            background = if (ok) oval(Palette.OK) else oval(0, Palette.INK3, 1.5f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(10) })
        addView(text(t, 13f, Palette.INK2))
    }

    /** The design's switch: brass track with a night knob when on, line track with a grey knob when off. */
    fun styleSwitch(s: Switch) {
        val on = intArrayOf(android.R.attr.state_checked)
        fun knob(c: Int) = InsetDrawable(oval(c).apply { setSize(dp(22), dp(22)) }, dp(3))
        s.thumbDrawable = StateListDrawable().apply { addState(on, knob(Palette.NIGHT)); addState(intArrayOf(), knob(Palette.INK2)) }
        fun track(c: Int) = rounded(c, 14f).apply { setSize(dp(46), dp(28)) }
        s.trackDrawable = StateListDrawable().apply { addState(on, track(Palette.BRASS)); addState(intArrayOf(), track(Palette.LINE)) }
        s.thumbTintList = null; s.trackTintList = null
        s.switchMinWidth = dp(46)
        s.showText = false
    }

    fun switchRow(label: CharSequence, checked: Boolean, onChange: (Boolean) -> Unit) = Switch(ctx).apply {
        text = label; textSize = 14f; setTextColor(Palette.IVORY)
        setLineSpacing(0f, 1.3f)
        styleSwitch(this)
        isChecked = checked
        minHeight = dp(52); minimumHeight = dp(52)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        switchPadding = dp(12)
        background = ripple(null, rounded(Palette.WHITE, 0f))
        setOnCheckedChangeListener { _, v -> onChange(v) }
    }

    fun divider() = View(ctx).apply { setBackgroundColor(Palette.LINE) }

    fun matchWrap(top: Int = 0, bottom: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top); bottomMargin = dp(bottom) }

    fun wrap(top: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(top) }

    /** A screen header: back button + serif title (Settings / Icon screens). */
    fun header(title: CharSequence, back: CharSequence, onBack: () -> Unit) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        addView(iconButton(R.drawable.ic_back, back, onBack))
        addView(heading(title, 22f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4) })
    }

    /** One-line value on the right of a row, ellipsized. */
    fun valueText(t: CharSequence, color: Int = Palette.INK2) = text(t, 13f, color).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.END
    }

    /** A filled circle holding a glyph (the app glyph in a ring, previews). */
    fun glyphDisc(glyphRes: Int, sizeDp: Int, glyphDp: Int, bg: Int, fg: Int, stroke: Int? = null) = FrameLayout(ctx).apply {
        background = oval(bg, stroke)
        addView(ImageView(ctx).apply {
            setImageResource(glyphRes); imageTintList = ColorStateList.valueOf(fg)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(dp(glyphDp), dp(glyphDp), Gravity.CENTER))
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }
}

/**
 * targetSdk 35+ is edge-to-edge: pad [v] by the system bar / cutout / keyboard insets, plus the given px. Up to Android 14
 * the window keeps the insets to itself and the listener is never called, so the plain padding is set first.
 */
fun padForInsets(v: View, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0) {
    v.setPadding(l, t, r, b)
    v.setOnApplyWindowInsetsListener { view, insets ->
        val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
        view.setPadding(i.left + l, i.top + t, i.right + r, i.bottom + b)
        insets
    }
}

/**
 * Contralto's own screens are in front (counted over resume / pause): the floating button hides then. The service
 * runs in the same process and listens through [listener].
 */
object AppVisibility {
    @Volatile var resumed = 0
        private set
    @Volatile var listener: (() -> Unit)? = null
    val inFront: Boolean get() = resumed > 0

    fun enter() { resumed++; listener?.invoke() }
    fun leave() { resumed = (resumed - 1).coerceAtLeast(0); listener?.invoke() }
}

/** Counts the started screens, to know when the owner has left the app (main thread only). */
class StartedScreens {
    private var n = 0
    fun started() { n++ }
    /** True when that was the last one; a screen that is only recreated ([changing]) comes straight back. */
    fun stopped(changing: Boolean): Boolean { n = (n - 1).coerceAtLeast(0); return n == 0 && !changing }
}

/**
 * Base of Contralto's activities: tells [AppVisibility] when one is in front, and switches the launcher icon once the owner
 * has left: Android closes a task whose launcher alias is disabled, so doing it earlier throws the owner to the home screen.
 * The texts follow the language setting; a screen built in another language is built again when it comes back.
 */
abstract class ContraltoActivity : Activity() {
    protected val ui by lazy { Ui(this) }
    private var shownIn: dev.contralto.core.i18n.LangSetting? = null
    override fun attachBaseContext(base: android.content.Context) {
        shownIn = dev.contralto.app.LangSettings(base).setting
        super.attachBaseContext(dev.contralto.app.LangSettings.localized(base))
    }
    override fun onStart() {
        super.onStart(); screens.started()
        if (shownIn != dev.contralto.app.LangSettings(this).setting) recreate()
    }
    override fun onStop() {
        super.onStop()
        if (!screens.stopped(isChangingConfigurations)) return
        val app = applicationContext
        Thread { runCatching { dev.contralto.app.icon.LauncherIcons.sync(app) } }.apply { isDaemon = true }.start()
    }
    override fun onResume() { super.onResume(); AppVisibility.enter() }
    override fun onPause() { AppVisibility.leave(); super.onPause() }

    private companion object { val screens = StartedScreens() }
}
