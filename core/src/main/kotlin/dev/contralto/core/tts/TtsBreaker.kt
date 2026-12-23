package dev.contralto.core.tts

/**
 * Circuit breaker for the remote TTS server. After [failures] failed utterances in a row (no first audio in time,
 * unreachable, 5xx, broken stream) the remote voice is skipped for [openMs]; every utterance in that time goes
 * straight to the system voice with no wait. When the time is up, the next utterance still uses the system voice and
 * asks for ONE recovery probe ([Decision.SYSTEM_AND_PROBE], GET /v1/health); only a successful probe (or a successful
 * utterance) closes the breaker. A failed probe opens it again for [openMs].
 *
 * Configuration errors (the server answered 4xx: language / voice not offered) are not failures: the server is up.
 * Thread-safe; [now] is injectable for tests.
 */
class TtsBreaker(
    private val failures: Int = DEFAULT_FAILURES,
    private val openMs: Long = DEFAULT_OPEN_MS,
    private val now: () -> Long = System::currentTimeMillis,
) {
    enum class Decision { REMOTE, SYSTEM, SYSTEM_AND_PROBE }
    enum class State { CLOSED, OPEN, PROBING }

    private var state = State.CLOSED
    private var consecutive = 0
    private var openUntil = 0L

    @Synchronized fun state(): State = state

    @Synchronized fun decide(): Decision = when (state) {
        State.CLOSED -> Decision.REMOTE
        State.PROBING -> Decision.SYSTEM
        State.OPEN -> if (now() >= openUntil) { state = State.PROBING; Decision.SYSTEM_AND_PROBE } else Decision.SYSTEM
    }

    @Synchronized fun success() { consecutive = 0; state = State.CLOSED }

    @Synchronized fun failure() {
        consecutive++
        if (state == State.PROBING || consecutive >= failures) open()
    }

    /** The recovery probe's result. */
    @Synchronized fun probed(ok: Boolean) { if (ok) success() else open() }

    /** Forget everything (settings changed: new endpoint). */
    @Synchronized fun reset() { consecutive = 0; state = State.CLOSED; openUntil = 0 }

    private fun open() { state = State.OPEN; openUntil = now() + openMs }

    companion object {
        const val DEFAULT_FAILURES = 2
        const val DEFAULT_OPEN_MS = 5 * 60_000L
    }
}
