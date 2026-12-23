package dev.contralto.core.wake

/**
 * One listening session: silence gate with pre-roll, then the detector, then the threshold. Used by the always-on
 * service and by the enrollment check, so a phrase is verified by exactly what will listen for it later.
 */
class WakeStream(
    private val scorer: WakeScorer,
    private val gate: WakeGate = WakeGate(),
    private val score: (ShortArray) -> Float?,
) {
    private val preRoll = ArrayDeque<ShortArray>()

    /** The score that completed the last detection. */
    var lastScore = 0f
        private set

    /** Feeds one chunk (copied, the caller may reuse it); true when it completes a detection. */
    fun push(chunk: ShortArray): Boolean {
        val open = gate.push(chunk)
        val copy = chunk.copyOf()
        if (!open) {
            preRoll.addLast(copy)
            if (preRoll.size > gate.preRollFrames) preRoll.removeFirst()
            return false
        }
        val frames = if (gate.justOpened) (preRoll + listOf(copy)).also { preRoll.clear() } else listOf(copy)
        for (f in frames) {
            val s = score(f) ?: continue
            if (scorer.push(s)) { lastScore = s; return true }
        }
        return false
    }

    fun reset() { scorer.reset(); gate.reset(); preRoll.clear() }
}
