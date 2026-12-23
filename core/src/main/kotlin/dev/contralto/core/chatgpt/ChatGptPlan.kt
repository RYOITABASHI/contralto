package dev.contralto.core.chatgpt

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * When the plan is not asked again for a while. OpenAI gives no reset time for a limit, so none is guessed: after
 * [LIMIT_MS] Contralto just tries once more. An outage is retried after 1, 2, 4, 8, then every 15 minutes. A plan that may
 * not be used waits for the owner. Kept over a restart ([load] / [store]); never holds content.
 */
class PlanPause(private val load: () -> String?, private val store: (String?) -> Unit, private val clock: () -> Long = System::currentTimeMillis) {
    /** [untilMs] null = until the owner tries again. */
    @Serializable
    data class State(val trouble: PlanTrouble, val code: String, val untilMs: Long?, val failures: Int)

    private var known: State? = null
    private var read = false

    /** The last trouble, also when its time is over; null after an answer. */
    @Synchronized
    fun state(): State? {
        if (!read) { known = load()?.let { runCatching { Json.decodeFromString(State.serializer(), it) }.getOrNull() }; read = true }
        return known
    }

    /** Why the plan is not asked now, or null. */
    fun now(): State? = state()?.takeIf { s -> s.untilMs == null || clock().let { it < s.untilMs && s.untilMs - it <= LIMIT_MS } }

    @Synchronized
    fun failed(e: PlanException) {
        val n = (state()?.takeIf { it.trouble == e.trouble }?.failures ?: 0) + 1
        val until = when (e.trouble) {
            PlanTrouble.PRIVATE, PlanTrouble.SIGN_IN -> return // the first is about one screen, the second is the sign-in's own state
            PlanTrouble.LIMIT -> clock() + LIMIT_MS
            PlanTrouble.BLOCKED -> null
            else -> clock() + BACKOFF_MIN[minOf(n, BACKOFF_MIN.size) - 1] * 60_000L
        }
        set(State(e.trouble, e.code, until, n))
    }

    @Synchronized
    fun clear() { if (state() != null) set(null) }

    /** The network changed: an outage may be over. A limit or a block is not. */
    @Synchronized
    fun networkChanged() { if (state()?.trouble in setOf(PlanTrouble.OUTAGE, PlanTrouble.TIMEOUT)) clear() }

    private fun set(s: State?) { known = s; read = true; store(s?.let { Json.encodeToString(State.serializer(), it) }) }

    companion object {
        const val LIMIT_MS = 60 * 60_000L
        private val BACKOFF_MIN = intArrayOf(1, 2, 4, 8, 15)
    }
}

/** One question to the plan, in numbers and codes only (metrics). [trouble] null = answered. [untilMs]: not asked again before. */
class PlanCall(
    val purpose: String, val ms: Long, val inputTokens: Int?, val cachedTokens: Int?, val outputTokens: Int?,
    val trouble: PlanTrouble?, val code: String?, val untilMs: Long?,
)

/** The owner's ChatGPT plan as Contralto uses it: whether it can be asked now, one question, and what its failures mean. */
class ChatGptPlan(
    private val client: ResponsesClient,
    private val status: () -> PlanAuth.Status,
    val pause: PlanPause,
    /** The owner's switch. */
    private val enabled: () -> Boolean,
    private val model: () -> String?,
    /** Stores the first model of the list when the owner has not chosen one. */
    private val chooseModel: (String) -> Unit,
) {
    /** Told about every question that was really tried. */
    @Volatile var onCall: (PlanCall) -> Unit = {}

    /** Why the plan is not asked now; null = it is. No network. */
    fun unready(): PlanException? = when {
        !enabled() -> PlanException(PlanTrouble.SIGN_IN, "off")
        status() != PlanAuth.Status.SIGNED_IN -> PlanException(PlanTrouble.SIGN_IN, "signed_out")
        else -> pause.now()?.let { PlanException(it.trouble, it.code) }
    }

    /**
     * [brief]: a side question with a short wait; a slow answer to it says nothing about the plan.
     * [purpose]: a fixed word for the metrics ("step", "plan", "page", "mail", "sort").
     */
    suspend fun ask(
        request: PlanRequestBody, subject: CloudPolicy.Subject, timeoutMs: Long = TIMEOUT_MS, brief: Boolean = false, purpose: String = "other",
    ): PlanReply {
        unready()?.let { throw it }
        val start = System.nanoTime()
        fun told(r: PlanReply?, e: PlanException?) {
            runCatching {
                onCall(PlanCall(purpose, (System.nanoTime() - start) / 1_000_000, r?.inputTokens, r?.cachedTokens, r?.outputTokens,
                    e?.trouble, e?.code, if (e == null) null else pause.now()?.untilMs))
            }
        }
        try {
            val m = model()?.takeIf { it.isNotBlank() }
                ?: client.models().firstOrNull()?.slug?.also(chooseModel) ?: throw PlanException(PlanTrouble.BLOCKED, "no_models")
            return client.run(m, request, subject, timeoutMs).also { pause.clear(); told(it, null) }
        } catch (e: PlanException) {
            if (!(brief && e.trouble == PlanTrouble.TIMEOUT)) pause.failed(e)
            told(null, e)
            throw e
        }
    }

    companion object {
        /** A whole answer; after this the AI server is asked instead. */
        const val TIMEOUT_MS = 45_000L
    }
}
