package dev.contralto.core.i18n

/**
 * The safety policy's reasons ([dev.contralto.core.Verdict]) are English codes for logs. What Contralto says or shows about
 * them follows the command's language: [parse] reads a code, [Messages.safetyReason] words it.
 */
object SafetyReasons {
    sealed interface Kind {
        data object BlockedApp : Kind
        data object UrlScheme : Kind
        data object SecureScreen : Kind
        data object NodeGone : Kind
        data object Submit : Kind
        data class Purchase(val word: String) : Kind
        data class Send(val word: String) : Kind
        data class Save(val word: String) : Kind
        data class Delete(val word: String) : Kind
        data class Commit(val word: String) : Kind
        data object Harness : Kind
        /** A reason already worded for the owner (a driving rule says it in the command's language). */
        data class Worded(val text: String) : Kind
        data object Other : Kind
    }

    /** A reason that is a question to the owner (「ナビを終了しますか？」): asked as it is. */
    fun isQuestion(reason: String): Boolean = reason.trimEnd().let { it.endsWith("？") || it.endsWith("?") }

    private val WORD = Regex("'(.*)'\\s*$")

    fun parse(reason: String): Kind {
        val r = reason.trim()
        fun word() = WORD.find(r)?.groupValues?.get(1).orEmpty()
        return when {
            r.startsWith("blocked app") -> Kind.BlockedApp
            r.startsWith("only http") -> Kind.UrlScheme
            r.startsWith("secure screen") -> Kind.SecureScreen
            r.startsWith("node ") && r.endsWith("not on the current screen") -> Kind.NodeGone
            r.startsWith("submit (Enter)") -> Kind.Submit
            r.startsWith("purchase / payment control") -> Kind.Purchase(word())
            r.startsWith("send / post control") -> Kind.Send(word())
            r.startsWith("save control") -> Kind.Save(word())
            r.startsWith("delete control") -> Kind.Delete(word())
            r.startsWith("booking / sign-up control") -> Kind.Commit(word())
            r.startsWith("harness:") -> Kind.Harness
            r.any { it.code > 127 } -> Kind.Worded(r)
            else -> Kind.Other
        }
    }
}
