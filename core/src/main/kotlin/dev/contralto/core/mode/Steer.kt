package dev.contralto.core.mode

import dev.contralto.core.voice.StopWords
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The owner steering a running command by voice: 「いや、大阪のほう」. While they speak the command holds still ([hold]), then
 * goes on with what they added ([add]) or as before ([release]). One per command; the words are never logged.
 *
 * It takes words only while [open] (the work can be continued) and while nothing else is waiting for the owner's voice.
 */
class Steer {
    private val lock = Any()
    private val held = MutableStateFlow(false)
    private val pending = ArrayList<String>()
    private var taken = 0
    private var asking = 0
    private var isOpen = false

    /** The part of a command that cannot go on from other words (a question about mail, a navigation change) keeps this false. */
    var open: Boolean
        get() = synchronized(lock) { isOpen }
        set(v) = synchronized(lock) { isOpen = v; if (!v) { pending.clear(); held.value = false } }

    val has: Boolean get() = synchronized(lock) { pending.isNotEmpty() }

    /** The owner may speak to the command now ([hold] would hold it). */
    val hears: Boolean get() = synchronized(lock) { isOpen && asking == 0 && !held.value && taken + pending.size < MAX }
    val holding: Boolean get() = held.value

    /** False: nothing is held, and the owner's words cannot be added now. */
    fun hold(): Boolean = synchronized(lock) {
        if (!isOpen || asking > 0 || taken + pending.size >= MAX) return false
        held.value = true
        true
    }

    fun release() { held.value = false }

    /** False: the command has ended or cannot take them. */
    fun add(words: String): Boolean = synchronized(lock) {
        val ok = isOpen && words.isNotBlank() && taken + pending.size < MAX
        if (ok) pending += words.trim()
        held.value = false
        ok
    }

    fun take(): List<String> = synchronized(lock) { pending.toList().also { taken += it.size; pending.clear() } }

    /** Returns when nobody is speaking to the command. A hold nobody ends is dropped after [HOLD_MAX_MS]. */
    suspend fun free() {
        if (held.value && withTimeoutOrNull(HOLD_MAX_MS) { held.first { !it } } == null) release()
    }

    /** Runs [question], which listens to the owner itself: the two never use the microphone at once. */
    suspend fun <T> asking(question: suspend () -> T): T {
        while (true) {
            free()
            if (synchronized(lock) { !held.value.also { h -> if (!h) asking++ } }) break
        }
        try { return question() } finally { synchronized(lock) { asking-- } }
    }

    companion object {
        /** More than this in one command: a new command is clearer. */
        const val MAX = 5
        const val HOLD_MAX_MS = 30_000L
        private val LEAD = Regex("^(?:(?:やっぱり|やっぱ|いや|いえ|違う|ちがう|no|actually|不|还是)[、,，\\s]*)+", RegexOption.IGNORE_CASE)

        /** 「やっぱりやめて」 ends the command, like 「やめて」. */
        fun isStop(words: String): Boolean = StopWords.isStop(words) || StopWords.isStop(words.trim().replace(LEAD, ""))
    }
}
