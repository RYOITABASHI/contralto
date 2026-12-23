package dev.contralto.core.brain

import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * How large the screenshot sent to the brain is. The setting is a long edge (512 / 768).
 *
 * - [Mode.EDGE]: scale so the long edge is the setting. A tall, narrow screen (the Fold6 cover, 968x2376) becomes
 *   ~208x512: too narrow to read small rows.
 * - [Mode.AREA] (default): the same pixel budget whatever the shape. The budget is what the long edge gives on the
 *   unfolded Fold6 (1856x2160 → 440x512 at 512), so that screen is sent exactly as before and a narrow one gets the
 *   same number of pixels (968x2376 → ~303x744). Never upscales.
 */
object ImageSizing {
    enum class Mode { EDGE, AREA }

    /** Width / height of the screen the budget is calibrated on (unfolded Fold6). */
    private const val REF_SHORT = 1856.0
    private const val REF_LONG = 2160.0

    /** Pixel budget for a long-edge setting: edge × (edge × 1856/2160). 512 → 225,280. */
    fun budget(edge: Int): Double = edge.toDouble() * (edge * REF_SHORT / REF_LONG).roundToInt()

    /** The long edge (px) to scale a [width]x[height] screen to. */
    fun longEdge(width: Int, height: Int, edge: Int, mode: Mode): Int {
        val long = maxOf(width, height)
        if (mode == Mode.EDGE || width <= 0 || height <= 0) return edge
        val s = sqrt(budget(edge) / (width.toDouble() * height))
        if (s >= 1.0) return long
        return (long * s).roundToInt()
    }
}
