package dev.contralto.core.wake

/**
 * Turns the wake-word head's per-frame scores (one per 80 ms) into detection events.
 *
 * A detection needs [minFrames] consecutive scores >= [threshold]; afterwards nothing fires for [refractoryFrames]
 * frames (2 s by default), so one spoken phrase gives one event. Pure logic, no Android.
 */
class WakeScorer(
    threshold: Float,
    val minFrames: Int = 1,
    val refractoryFrames: Int = REFRACTORY_FRAMES,
) {
    init {
        require(minFrames >= 1) { "minFrames must be >= 1" }
        require(refractoryFrames >= 0) { "refractoryFrames must be >= 0" }
    }

    @Volatile var threshold: Float = threshold
        set(v) { require(v in 0f..1f) { "threshold must be in [0, 1]" }; field = v }

    private var run = 0
    private var cooldown = 0

    init { this.threshold = threshold }

    /** Feeds one frame score; true when this frame completes a detection. */
    fun push(score: Float): Boolean {
        if (cooldown > 0) { cooldown--; run = 0; return false }
        run = if (score >= threshold) run + 1 else 0
        if (run >= minFrames) {
            run = 0
            cooldown = refractoryFrames
            return true
        }
        return false
    }

    /** Forget partial runs and any cooldown (after the microphone was reopened). */
    fun reset() { run = 0; cooldown = 0 }

    companion object {
        const val FRAME_MS = 80
        const val REFRACTORY_FRAMES = 2000 / FRAME_MS
    }
}

/** Owner-facing sensitivity; each wake model ships its own three thresholds ([WakeModelSpec.thresholds]). */
enum class WakeSensitivity {
    LOW, NORMAL, HIGH;

    companion object {
        fun parse(s: String?): WakeSensitivity = entries.firstOrNull { it.name.equals(s, ignoreCase = true) } ?: NORMAL
    }
}
