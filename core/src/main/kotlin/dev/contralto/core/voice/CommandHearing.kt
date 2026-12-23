package dev.contralto.core.voice

import dev.contralto.core.mode.ModePrefix

/**
 * What was heard of one command, for a recognizer that does not notice the end of speech in a noisy room. Interim words
 * only say when to end and whether to ask again: they may be cut short ("open Maps and search"), so they are never run.
 */
class CommandHearing(private val quietMs: Long = QUIET_MS) {
    var heard: String = ""
        private set
    var partials: Int = 0
        private set
    private var changedAt = 0L

    fun partial(text: String, nowMs: Long) {
        partials++
        val t = text.trim()
        if (t.isEmpty() || t == heard) return
        heard = t
        changedAt = nowMs
    }

    /** Milliseconds until the words count as finished (0 = now), or null while nothing was heard. */
    fun endsInMs(nowMs: Long): Long? = if (heard.isEmpty()) null else (changedAt + quietMs - nowMs).coerceAtLeast(0)

    /** Words were heard but the recognizer gave no result: the speaker is asked to say it again. */
    fun lost(final: String): Boolean = final.isBlank() && heard.isNotEmpty()

    companion object {
        /** Longer than a breath between words, so a slow speaker is not cut off. */
        const val QUIET_MS = 1800L

        /** Only 「画面で」 / "on screen" was heard: the command itself is still to come. */
        fun isOnlyPrefix(text: String): Boolean = ModePrefix.parse(text).let { it.mode != null && it.command.isBlank() }
    }
}
