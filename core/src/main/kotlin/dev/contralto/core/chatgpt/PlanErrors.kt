package dev.contralto.core.chatgpt

import dev.contralto.core.brain.BrainPassException

/** Why the ChatGPT plan did not answer. */
enum class PlanTrouble {
    /** [CloudPolicy] refused: nothing was sent. */
    PRIVATE,
    /** The plan's usage limit. */
    LIMIT,
    /** This account, plan or grant may not be used here. */
    BLOCKED,
    /** Network, 5xx, a broken stream. */
    OUTAGE,
    TIMEOUT,
    /** Not signed in, or the sign-in has ended. */
    SIGN_IN,
    /** The request was not accepted (a model or a field). */
    REJECTED,
}

/** Codes only: no request or response text, no token and no address is ever in here. */
class PlanException(val trouble: PlanTrouble, code: String = "") :
    BrainPassException("chatgpt ${trouble.name.lowercase()}" + safeCode(code).let { if (it.isEmpty()) "" else " ($it)" }) {
    val code: String = safeCode(code)

    companion object {
        /** A server's error code when it looks like one (a message or an address never passes). */
        fun safeCode(s: String?): String =
            s.orEmpty().takeIf { it.length <= 64 && it.all { c -> c in 'a'..'z' || c in '0'..'9' || c == '_' || c == '.' } }.orEmpty()
    }
}
