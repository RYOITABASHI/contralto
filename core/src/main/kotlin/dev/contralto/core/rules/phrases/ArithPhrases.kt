package dev.contralto.core.rules.phrases

import dev.contralto.core.i18n.Lang

/** Spoken arithmetic per language ([dev.contralto.core.mode.Arithmetic]); the command has no spaces when these are applied. */
interface ArithPhrases {
    /** Operator words → + - * /, longest first. An entry for '-' also reads a leading minus on the first number. */
    val ops: List<Pair<String, Char>>
    /** The question / request tail removed before parsing. */
    val tail: Regex
    /** The question / request lead removed before parsing (none in Japanese). */
    val lead: Regex? get() = null
    /** A named calculator app keeps the Calculator path. */
    val app: Regex
    /** Applied before the lead / tail (English: lower case). */
    fun prepare(s: String): String = s

    companion object {
        fun of(lang: Lang): ArithPhrases = when (lang) {
            Lang.JA -> ArithPhrasesJa
            Lang.EN -> ArithPhrasesEn
            Lang.ZH -> ArithPhrasesZh
        }
    }
}

object ArithPhrasesEn : ArithPhrases {
    override val ops = listOf(
        "multipliedby" to '*', "dividedby" to '/', "times" to '*', "plus" to '+', "minus" to '-', "over" to '/',
        "×" to '*', "x" to '*', "*" to '*', "÷" to '/', "/" to '/', "+" to '+', "-" to '-', "−" to '-',
    )
    override val tail = Regex("""(?:equals?|is)?[?.!]*$""")
    override val lead = Regex("""^(?:what['’]?s|whatis|howmuchis|howmuch|calculate|compute|tellme|workout)""")
    override val app = Regex("""calculator|\bcalc\b""", RegexOption.IGNORE_CASE)
    override fun prepare(s: String) = s.lowercase()
}

object ArithPhrasesZh : ArithPhrases {
    override val ops = listOf(
        "乘以" to '*', "除以" to '/', "加上" to '+', "减去" to '-', "乘" to '*', "加" to '+', "减" to '-', "负" to '-',
        "×" to '*', "x" to '*', "X" to '*', "*" to '*', "÷" to '/', "/" to '/', "+" to '+', "-" to '-', "−" to '-',
    )
    override val tail = Regex("""(?:等于|是)?(?:多少|几)?(?:呢|啊|呀|吗)?[？?。！!]*$""")
    override val lead = Regex("""^(?:请)?(?:帮我)?(?:算一下|计算一下|算算|计算|算)?""")
    override val app = Regex("""计算器""")
}
