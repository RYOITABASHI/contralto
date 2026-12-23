package dev.contralto.core.wake

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Energy gate in front of the wake-word models: while the microphone hears (near) silence the feature extractor is
 * not run, which is most of the time when the phone lies still. Opens when a frame is louder than [openDbfs] and stays
 * open for [hangoverFrames] frames after the last loud one (so the end of a phrase is not cut). When it opens, the
 * caller re-feeds the [preRollFrames] most recent frames so the phrase onset is not lost.
 */
class WakeGate(
    val openDbfs: Double = -55.0,
    val hangoverFrames: Int = 25,
    val preRollFrames: Int = 12,
) {
    private var hang = 0

    /** True while the gate is open after this frame. [justOpened] tells the caller to replay the pre-roll. */
    var justOpened = false
        private set

    fun push(frame: ShortArray, size: Int = frame.size): Boolean {
        val loud = dbfs(frame, size) >= openDbfs
        val wasOpen = hang > 0
        hang = if (loud) hangoverFrames else (hang - 1).coerceAtLeast(0)
        justOpened = !wasOpen && hang > 0
        return hang > 0
    }

    fun reset() { hang = 0; justOpened = false }

    companion object {
        /** RMS level of 16-bit PCM in dB re full scale (-inf for an empty or all-zero frame). */
        fun dbfs(frame: ShortArray, size: Int = frame.size): Double {
            if (size <= 0) return Double.NEGATIVE_INFINITY
            var sum = 0.0
            for (i in 0 until size) { val v = frame[i].toDouble(); sum += v * v }
            val rms = sqrt(sum / size)
            return if (rms <= 0.0) Double.NEGATIVE_INFINITY else 20 * log10(rms / 32768.0)
        }
    }
}
