package dev.contralto.core.rules.phrases

/** Japanese spoken arithmetic (「12かける3は？」). What Contralto says: [dev.contralto.core.i18n.ModeMessages]. */
object ArithPhrasesJa : ArithPhrases {
    /** Operator words → + - * /. Longest first. */
    val OPS = listOf(
        "足す" to '+', "たす" to '+', "プラス" to '+', "＋" to '+', "+" to '+',
        "引く" to '-', "ひく" to '-', "マイナス" to '-', "－" to '-', "−" to '-', "-" to '-',
        "掛ける" to '*', "かける" to '*', "×" to '*', "＊" to '*', "*" to '*', "x" to '*', "X" to '*',
        "割る" to '/', "わる" to '/', "÷" to '/', "／" to '/', "/" to '/',
    )
    /** The question / request tail removed before parsing. */
    val TAIL = Regex("""(?:は|って|わ)?(?:いくつ|何|なに|なん|どれくらい|どのくらい)?(?:ですか|になる|になりますか|でしょう|か)?(?:を?計算して(?:ください)?)?[？?。！!]*$""")
    /** Never here: a named calculator app keeps the Calculator path (「電卓で12かける3を計算して」). */
    val APP = Regex("""電卓|計算機|カリキュレーター|Calculator""", RegexOption.IGNORE_CASE)
    val DIV_ZERO = dev.contralto.core.i18n.ModeMessages.Ja.divByZero

    override val ops get() = OPS
    override val tail get() = TAIL
    override val app get() = APP
}
