package dev.contralto.core.wake.enroll

import dev.contralto.core.wake.WakeModelSpec
import dev.contralto.core.wake.WakeScorer
import kotlin.math.ln

/**
 * Thresholds from the held-out speech of the bank (the study's shipref.py `threshold`): count the false wakes per hour at many
 * thresholds, fit a line to log(rate) and read off the threshold for the wanted rate. When that rate allows less than one
 * false wake in the held-out speech, the threshold is never below the highest score seen there.
 *
 * One hour of speech makes that estimate unstable from voice to voice, so it only moves a threshold inside fixed logit limits
 * (re-measured with the shipped bank, FORMAT.md "Threshold rule"); high sensitivity does not use it at all.
 */
object EnrollThresholds {
    /** Wanted false wakes per hour of ordinary speech. */
    const val LOW_PER_HOUR = 1.0 / 24
    const val NORMAL_PER_HOUR = 1.0 / 12
    /** Probability 0.9. */
    const val HIGH_LOGIT = 2.197
    private const val NORMAL_MAX = 4.0
    private const val LOW_MIN = 3.0
    private const val LOW_MAX = 5.0
    private const val TOP = 4_000
    private const val MAX_EVENTS = 40
    private const val FRAMES_PER_HOUR = 3_600_000.0 / WakeScorer.FRAME_MS

    /** [logits] of windows starting at frames [starts] (ascending, one frame = 80 ms), from [frames] held-out frames. */
    fun of(logits: FloatArray, starts: IntArray, frames: Int): WakeModelSpec.Thresholds {
        val hours = frames / FRAMES_PER_HOUR
        val high = HIGH_LOGIT
        val normal = logitFor(logits, starts, hours, NORMAL_PER_HOUR).coerceIn(HIGH_LOGIT, NORMAL_MAX)
        val low = maxOf(logitFor(logits, starts, hours, LOW_PER_HOUR).coerceIn(LOW_MIN, LOW_MAX), normal)
        fun p(z: Double) = LinearHead.sigmoid(z).toFloat()
        return WakeModelSpec.Thresholds(p(low), p(normal), p(high))
    }

    fun logitFor(logits: FloatArray, starts: IntArray, hours: Double, perHour: Double): Double {
        require(logits.isNotEmpty() && logits.size == starts.size)
        val sorted = logits.sortedArray()
        val cut = sorted[(sorted.size - TOP).coerceAtLeast(0)]
        val top = logits.indices.filter { logits[it] >= cut }.toIntArray() // in time order
        val levels = FloatArray(minOf(TOP, sorted.size)) { sorted[sorted.size - 1 - it] }
        val xs = mutableListOf<Double>(); val ys = mutableListOf<Double>()
        for (i in levels.indices step 10) {
            val n = events(top, logits, starts, levels[i])
            if (n > MAX_EVENTS) break
            xs += levels[i].toDouble(); ys += ln(n / hours)
        }
        val best = levels[0].toDouble()
        if (xs.size < 3) return best
        val mx = xs.average(); val my = ys.average()
        val sxx = xs.sumOf { (it - mx) * (it - mx) }
        val slope = if (sxx > 0) xs.indices.sumOf { (xs[it] - mx) * (ys[it] - my) } / sxx else 0.0
        if (slope >= 0) return best
        val th = mx + (ln(perHour) - my) / slope
        return if (perHour * hours < 1) maxOf(th, best) else th
    }

    /** Detections with the live detector's 2 s refractory time. */
    private fun events(top: IntArray, logits: FloatArray, starts: IntArray, th: Float): Int {
        var n = 0; var last = -WakeScorer.REFRACTORY_FRAMES
        for (i in top) if (logits[i] >= th && starts[i] - last >= WakeScorer.REFRACTORY_FRAMES) { n++; last = starts[i] }
        return n
    }
}
