package dev.contralto.app.icon

import android.content.ComponentName
import android.os.Bundle
import android.service.quicksettings.TileService
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.contralto.app.ContraltoAccessibilityService
import dev.contralto.app.ContraltoTileService
import dev.contralto.app.R
import dev.contralto.app.ui.ContraltoActivity
import dev.contralto.app.ui.Palette
import dev.contralto.app.ui.padForInsets

/**
 * アイコン (design: IconPicker.dc.html): glyph, colourway and the floating button's opacity, with a live preview on a
 * light and a dark screen. The launcher alias follows when the owner leaves the app (ContraltoActivity).
 */
class IconActivity : ContraltoActivity() {
    private lateinit var settings: IconSettings
    private val previews = mutableListOf<FrameLayout>()
    private val glyphButtons = mutableMapOf<Glyph, View>()
    private val colorButtons = mutableMapOf<Colorway, View>()
    private val alphaButtons = mutableMapOf<FloatAlpha, View>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = iconSettings(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(ui.header(getString(R.string.icon_title), getString(R.string.onb_back)) { finish() })

        // Previews on a light and a dark screen.
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; contentDescription = getString(R.string.icon_preview) }
        row.addView(backdrop(0xFFF4F2F5.toInt(), 0xFFDDD8E0.toInt(), 0xFF5D5463.toInt(), getString(R.string.icon_preview_light)),
            LinearLayout.LayoutParams(0, ui.dp(132), 1f).apply { marginEnd = ui.dp(5) })
        row.addView(backdrop(0xFF0E0C10.toInt(), 0xFF2A2630.toInt(), Palette.INK2, getString(R.string.icon_preview_dark)),
            LinearLayout.LayoutParams(0, ui.dp(132), 1f).apply { marginStart = ui.dp(5) })
        col.addView(row, ui.matchWrap(top = 12))

        col.addView(ui.label(getString(R.string.icon_shape)).apply { isAccessibilityHeading = true }, ui.matchWrap(top = 20, bottom = 8))
        col.addView(grid(Glyph.entries) { g ->
            optionButton(getString(IconAssets.glyphName(g)), 48) { pick(settings.choice.copy(glyph = g)) }.also { glyphButtons[g] = it }
        })

        col.addView(ui.label(getString(R.string.icon_color)).apply { isAccessibilityHeading = true }, ui.matchWrap(top = 20, bottom = 8))
        col.addView(grid(Colorway.entries) { c -> colorButton(c).also { colorButtons[c] = it } })

        col.addView(ui.label(getString(R.string.icon_alpha)).apply { isAccessibilityHeading = true }, ui.matchWrap(top = 20, bottom = 8))
        col.addView(grid(FloatAlpha.entries) { a ->
            optionButton(getString(IconAssets.alphaName(a)), 48) {
                settings.floatAlpha = a; refresh(); ContraltoAccessibilityService.instance?.floatingSettingsChanged()
            }.also { alphaButtons[a] = it }
        })

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.rounded(Palette.SURFACE, 14f, Palette.LINE); clipToOutline = true
        }
        card.addView(ui.switchRow(getString(R.string.icon_floating), settings.floating) { on ->
            settings.floating = on; ContraltoAccessibilityService.instance?.floatingSettingsChanged()
        })
        col.addView(card, ui.matchWrap(top = 20))
        col.addView(ui.text(getString(R.string.icon_floating_note), 12f, Palette.INK3), ui.matchWrap(top = 8))

        col.addView(ui.text(getString(R.string.icon_note), 12f, Palette.INK3), ui.matchWrap(top = 20))
        col.addView(ui.text(getString(R.string.icon_launcher_note), 12f, Palette.INK3), ui.matchWrap(top = 8))

        val scroll = ScrollView(this).apply {
            addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        padForInsets(scroll, ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(24))
        setContentView(scroll)
        refresh()
    }

    private fun pick(choice: IconChoice) {
        if (choice == settings.choice) return
        settings.choice = choice
        refresh()
        ContraltoAccessibilityService.instance?.floatingSettingsChanged()
        runCatching { TileService.requestListeningState(this, ComponentName(this, ContraltoTileService::class.java)) }
    }

    private fun <T> grid(items: List<T>, make: (T) -> View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        items.forEachIndexed { i, item ->
            addView(make(item), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) marginStart = ui.dp(8)
            })
        }
    }

    private fun optionButton(t: String, heightDp: Int, onClick: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; textSize = 13f; setTextColor(Palette.IVORY)
        minHeight = ui.dp(heightDp); minimumHeight = ui.dp(heightDp)
        setPadding(ui.dp(4), 0, ui.dp(4), 0)
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    private fun colorButton(c: Colorway) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        minimumHeight = ui.dp(76)
        isClickable = true; isFocusable = true
        contentDescription = getString(IconAssets.colorName(c))
        val swatch = FrameLayout(this@IconActivity).apply {
            background = ui.oval(if (c == Colorway.GLASS) 0xFF2E2736.toInt() else IconAssets.background(c), Palette.LINE2)
            addView(View(this@IconActivity).apply { background = ui.oval(IconAssets.foreground(c)) },
                FrameLayout.LayoutParams(ui.dp(12), ui.dp(12), Gravity.CENTER))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(swatch, LinearLayout.LayoutParams(ui.dp(32), ui.dp(32)))
        addView(ui.text(getString(IconAssets.colorName(c)), 11f, Palette.BODY).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, ui.wrap(top = 6))
        setOnClickListener { pick(settings.choice.copy(colorway = c)) }
    }

    private fun backdrop(bg: Int, line: Int, labelColor: Int, name: String) = FrameLayout(this).apply {
        background = ui.rounded(bg, 16f); clipToOutline = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        val lines = LinearLayout(this@IconActivity).apply { orientation = LinearLayout.VERTICAL }
        listOf(1f, 0.7f, 0.85f).forEachIndexed { i, w ->
            // A line of w of the width: a weighted bar in a row of weight 1.
            val r = LinearLayout(this@IconActivity).apply { orientation = LinearLayout.HORIZONTAL; weightSum = 1f }
            r.addView(View(this@IconActivity).apply { background = ui.rounded(line, 5f) }, LinearLayout.LayoutParams(0, ui.dp(10), w))
            lines.addView(r, ui.matchWrap(top = if (i > 0) 8 else 0))
        }
        addView(lines, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = ui.dp(14); topMargin = ui.dp(16); rightMargin = ui.dp(60)
        })
        addView(ui.text(name, 11f, labelColor), FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { leftMargin = ui.dp(14); bottomMargin = ui.dp(12) })
        previews += this
    }

    private fun refresh() {
        val c = settings.choice
        for (p in previews) {
            p.findViewWithTag<View>(PREVIEW_TAG)?.let { p.removeView(it) }
            val b = ui.glyphDisc(IconAssets.glyphRes(c.glyph), 52, 32, IconAssets.background(c.colorway), IconAssets.foreground(c.colorway))
            b.tag = PREVIEW_TAG
            b.alpha = settings.floatAlpha.value
            b.elevation = ui.dp(4).toFloat()
            p.addView(b, FrameLayout.LayoutParams(ui.dp(52), ui.dp(52), Gravity.BOTTOM or Gravity.END).apply {
                rightMargin = ui.dp(12); bottomMargin = ui.dp(14)
            })
        }
        glyphButtons.forEach { (g, v) -> mark(v, g == c.glyph) }
        colorButtons.forEach { (k, v) -> mark(v, k == c.colorway) }
        alphaButtons.forEach { (a, v) -> mark(v, a == settings.floatAlpha) }
    }

    /** Selected: a 2 dp brass border (and "selected" for TalkBack); otherwise the hairline. */
    private fun mark(v: View, on: Boolean) {
        v.isSelected = on
        v.background = ui.ripple(ui.rounded(Palette.SURFACE, 12f, if (on) Palette.BRASS else Palette.LINE, if (on) 2f else 1f))
    }

    companion object { private const val PREVIEW_TAG = "preview" }
}
