package dev.contralto.core.mode

import dev.contralto.core.Bounds

/**
 * Media volume at 0 (or the stream muted): Contralto's voice is silent, so what it would have said is shown as a short
 * on-screen caption. Confirmation prompts (「〜しますか？」 / which app?) also buzz once and stay until answered or timed
 * out. Placement: the work pane's top (split screen) or the screen's top edge; never over a protected pane / a
 * protected pane.
 */
object SilentCaption {
    data class Plan(val haptic: Boolean, val sticky: Boolean, val durationMs: Long)

    const val SHOW_MS = 4_000L
    /** A prompt's caption stays until answered; this is only the safety timeout (prompts time out at 30 s). */
    const val PROMPT_MS = 35_000L

    /** Null: audible, nothing to show. */
    fun plan(volume: Int, muted: Boolean, prompt: Boolean): Plan? = when {
        volume > 0 && !muted -> null
        prompt -> Plan(haptic = true, sticky = true, durationMs = PROMPT_MS)
        else -> Plan(haptic = false, sticky = false, durationMs = SHOW_MS)
    }

    /** Fraction of the region's height used by the caption strip at its top. */
    private const val STRIP = 0.14

    /**
     * Where the caption goes (screen space): a strip at the top of the work pane when split ([workSide], else the pane
     * that is not protected), the screen's top edge otherwise. Null: no safe place (every pane protected) — then only
     * the haptic / nothing.
     */
    fun placement(screen: Bounds, panes: List<Panes.Pane>, workSide: Panes.Side?): Bounds? {
        if (!Panes.isSplit(panes)) return strip(screen)
        val work = workSide?.let { Panes.paneAt(panes, it) }
            ?: panes.filter { !Panes.isProtected(it) }.maxByOrNull { it.bounds.width.toLong() * it.bounds.height }
        return work?.takeIf { !Panes.isProtected(it) }?.let { strip(it.bounds) }
    }

    private fun strip(b: Bounds) = Bounds(b.left, b.top, b.right, b.top + (b.height * STRIP).toInt().coerceAtLeast(1))
}
