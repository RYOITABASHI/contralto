package dev.contralto.core.wake.enroll

import java.util.concurrent.CancellationException

/**
 * The steps of registering a phrase, and the only owner of the recordings. They live in memory only, are never written to
 * a file, and are overwritten with zeros as soon as training ends in any way, on cancel and on [close].
 *
 * Thread-safe: the screen calls from the main thread, [train] runs on a worker.
 */
class EnrollSession(val clipsNeeded: Int = 5, val checksNeeded: Int = 3) {
    enum class Phase { PHRASE, RECORD, TRAIN, VERIFY, CLOSED }

    @Volatile var phase = Phase.PHRASE
        private set
    @Volatile var text = ""
        private set
    private val clips = arrayOfNulls<ClipCheck.Ok>(clipsNeeded)
    private val checks = mutableListOf<Boolean>()
    @Volatile private var run = 0
    @Volatile var result: EnrollResult? = null
        private set

    val verified: List<Boolean> @Synchronized get() = checks.toList()
    val recorded: Int @Synchronized get() = clips.count { it != null }
    val complete: Boolean get() = recorded == clipsNeeded
    /** The phrase as spoken is short (median under 0.6 s): it may react to similar words. */
    val spokenShort: Boolean @Synchronized get() =
        clips.mapNotNull { it?.speechMs }.sorted().let { it.size >= 3 && it[it.size / 2] < ClipCheck.SHORT_WARN_MS }

    /** Speech length of a usable recording, null for an empty slot. */
    @Synchronized fun speechMs(slot: Int): Int? = clips[slot]?.speechMs

    /** The first empty slot, -1 when all are filled. */
    @Synchronized fun nextSlot(): Int = clips.indexOfFirst { it == null }

    /** PHRASE -> RECORD; false when the text cannot be used. */
    @Synchronized fun begin(phrase: String): Boolean {
        if (phase != Phase.PHRASE) return false
        text = PhraseAdvice.clean(phrase) ?: return false
        phase = Phase.RECORD
        return true
    }

    /** Back to the text (recordings of another phrase are useless: deleted). */
    @Synchronized fun editPhrase() { if (phase == Phase.RECORD || phase == Phase.VERIFY) { forget(); phase = Phase.PHRASE } }

    /** Judges a raw recording and keeps the trimmed speech if it is usable. [raw] is overwritten in every case. */
    @Synchronized fun offer(slot: Int, raw: ShortArray): ClipCheck? {
        try {
            if (phase != Phase.RECORD) return null
            val c = ClipCheck.of(raw)
            if (c is ClipCheck.Ok) { drop(slot); clips[slot] = c }
            return c
        } finally { raw.fill(0) }
    }

    @Synchronized fun drop(slot: Int) { clips[slot]?.pcm?.fill(0); clips[slot] = null }

    /**
     * RECORD -> TRAIN -> VERIFY, on the calling (worker) thread. The recordings are gone when this returns or throws,
     * whatever happened. False when it was cancelled or closed meanwhile; other failures are thrown.
     */
    fun train(trainer: (clips: List<ShortArray>, checkpoint: () -> Unit) -> EnrollResult): Boolean {
        val mine: Int
        val input: List<ShortArray>
        synchronized(this) {
            if (phase != Phase.RECORD || !complete) return false
            phase = Phase.TRAIN
            mine = ++run
            input = clips.map { it!!.pcm }
        }
        val stopped = { mine != run }
        try {
            val r = trainer(input) { if (stopped()) throw CancellationException("enrollment stopped") }
            synchronized(this) {
                if (stopped()) return false
                forget()
                result = r
                phase = Phase.VERIFY
                return true
            }
        } catch (e: CancellationException) {
            return false
        } finally {
            synchronized(this) { if (!stopped() && phase == Phase.TRAIN) { forget(); phase = Phase.RECORD } }
        }
    }

    /** Stops training: back to recording, with the recordings deleted. */
    @Synchronized fun cancelTraining() { if (phase == Phase.TRAIN) { run++; forget(); phase = Phase.RECORD } }

    @Synchronized fun checked(heard: Boolean) { if (phase == Phase.VERIFY && checks.size < checksNeeded) checks += heard }

    @Synchronized fun retryCheck() { checks.clear() }

    /** Record everything again for the same phrase. */
    @Synchronized fun recordAgain() { if (phase == Phase.VERIFY) { forget(); phase = Phase.RECORD } }

    /** The screen is going away, for any reason. */
    @Synchronized fun close() { run++; forget(); phase = Phase.CLOSED }

    private fun forget() { for (i in clips.indices) drop(i); checks.clear(); result = null }
}
