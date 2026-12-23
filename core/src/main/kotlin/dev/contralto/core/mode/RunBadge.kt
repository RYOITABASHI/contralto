package dev.contralto.core.mode

import dev.contralto.core.Bounds

/**
 * The running indicator: a tiny blinking dot in the status-bar area instead of chips / banners while Contralto works.
 * Pure placement and colour rules (unit-tested); the view lives in the app.
 */
object RunBadge {
    enum class State { IDLE, FOREGROUND, BACKGROUND, LISTENING }

    /** ARGB colours: [foreground] (Contralto works on the screen in front), [background] (on a hidden display). */
    data class Colors(val foreground: Long = BLUE, val background: Long = ORANGE)

    /**
     * Foreground default: blue (owner, 2026-12-18) — never green, which is Android's mic / camera privacy dot; clearly
     * apart from orange (background, and the privacy dot's location colour on some builds). Drawn with a thin dark +
     * light outline so it reads on light and dark status bars.
     */
    const val BLUE = 0xFF0A84FFL
    const val ORANGE = 0xFFFF9500L

    /** Badge colour and whether it blinks; null = no badge (idle). Listening: the foreground colour, steady. */
    data class Look(val color: Long, val blinks: Boolean)

    fun look(state: State, c: Colors = Colors()): Look? = when (state) {
        State.IDLE -> null
        State.FOREGROUND -> Look(c.foreground, blinks = true)
        State.BACKGROUND -> Look(c.background, blinks = true)
        State.LISTENING -> Look(c.foreground, blinks = false)
    }

    /** ~1 Hz blink (half period on, half off); steady (null) when the owner turned animations off. */
    fun blinkHalfPeriodMs(animatorScale: Float): Long? = if (animatorScale <= 0f) null else (500 * animatorScale).toLong().coerceIn(250, 2000)

    /** Parses "#RRGGBB" / "#AARRGGBB" (settings, debug op); null when not a colour. */
    fun parseColor(s: String): Long? {
        val h = s.trim().removePrefix("#")
        val v = h.toLongOrNull(16) ?: return null
        return when (h.length) { 6 -> 0xFF000000L or v; 8 -> v; else -> null }
    }

    /**
     * Where the dot goes, in display pixels: vertically centred in the status bar ([statusBarHeight]), horizontally at
     * the first free spot among left-centre (40 %), centre (50 %), left (25 %), then right of the cutout — never inside
     * a display cutout (camera; with [margin]) and never in the right-hand area where Android shows the privacy
     * indicators (from [PRIVACY_FROM] of the width). [dot]: diameter. Null when nothing fits (no badge rather than
     * covering the camera or the privacy dot).
     */
    fun place(screenWidth: Int, statusBarHeight: Int, cutouts: List<Bounds>, dot: Int, margin: Int): Bounds? {
        if (screenWidth <= 0 || dot <= 0) return null
        val h = statusBarHeight.coerceAtLeast(dot + 2)
        val top = (h - dot) / 2
        val limit = (screenWidth * PRIVACY_FROM).toInt()
        val xs = listOf(0.40, 0.50, 0.25).map { (screenWidth * it).toInt() - dot / 2 } +
            cutouts.map { it.right + margin } + cutouts.map { it.left - margin - dot }
        return xs.asSequence().map { x -> Bounds(x, top, x + dot, top + dot) }.firstOrNull { b ->
            b.left >= margin && b.right <= limit && cutouts.none { c -> overlaps(b, c, margin) }
        }
    }

    /** The invisible touch target around the dot (≥ [minTouch] px square, centred on it). */
    fun touchTarget(dot: Bounds, minTouch: Int): Bounds {
        val w = maxOf(dot.width, minTouch); val h = maxOf(dot.height, minTouch)
        val cx = (dot.left + dot.right) / 2; val cy = (dot.top + dot.bottom) / 2
        return Bounds(cx - w / 2, maxOf(0, cy - h / 2), cx - w / 2 + w, maxOf(0, cy - h / 2) + h)
    }

    /**
     * The status-bar height to centre the dot in: the largest of the values the system reports. In split screen the
     * window insets gave 0 and the dot sat at the top edge (2026-12-18), so the visibility-ignoring inset, the
     * status_bar_height resource and the cutout's safe inset are all considered.
     */
    fun statusBarHeight(vararg reported: Int): Int = reported.maxOrNull()?.coerceAtLeast(0) ?: 0

    const val PRIVACY_FROM = 0.70

    private fun overlaps(a: Bounds, c: Bounds, m: Int) =
        a.left < c.right + m && c.left - m < a.right && a.top < c.bottom + m && c.top - m < a.bottom
}
