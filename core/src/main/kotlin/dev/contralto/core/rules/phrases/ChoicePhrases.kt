package dev.contralto.core.rules.phrases

import dev.contralto.core.i18n.Lang

/** "Forget the app I picked for X", per language. Group 1 of a [forget] regex: the spoken app word. */
interface ChoicePhrases {
    val forget: List<Regex>
    /** The command as the regexes expect it. */
    fun clean(command: String): String

    companion object {
        fun of(lang: Lang): ChoicePhrases = when (lang) {
            Lang.JA -> ChoicePhrasesJa
            Lang.EN -> ChoicePhrasesEn
            Lang.ZH -> ChoicePhrasesZh
        }
    }
}

object ChoicePhrasesEn : ChoicePhrases {
    private val I = RegexOption.IGNORE_CASE
    override val forget = listOf(
        // "forget my choice for calendar", "reset the app choice for the calendar"
        Regex("""^(?:forget|reset|clear)\s+(?:my\s+|the\s+)?(?:app\s+)?(?:choice|pick|selection)\s+(?:for|of)\s+(?:the\s+)?(.+?)(?:\s+app)?$""", I),
        // "forget which app I chose for calendar"
        Regex("""^(?:forget|reset)\s+(?:which|what)\s+app\s+(?:i\s+)?(?:chose|picked|use|used)\s+for\s+(?:the\s+)?(.+?)(?:\s+app)?$""", I),
        // "forget the calendar choice"
        Regex("""^(?:forget|reset|clear)\s+(?:my\s+|the\s+)?(.+?)\s+(?:app\s+)?(?:choice|pick|selection)$""", I),
        // "ask me again which app to use for calendar", "ask again for calendar"
        Regex("""^ask\s+(?:me\s+)?again\s+(?:which\s+app\s+(?:to\s+use\s+)?)?for\s+(?:the\s+)?(.+?)(?:\s+app)?$""", I),
    )
    override fun clean(command: String): String =
        command.trim().replace(Regex("""\s+"""), " ").trimEnd('.', '!', '?').replace(Regex("""^(?:please\s+)|\s+please$""", I), "").trim()
}

object ChoicePhrasesZh : ChoicePhrases {
    override val forget = listOf(
        // 「忘记日历的选择」「重置日历的应用选择」
        Regex("""^(?:忘记|忘掉|重置|清除)(.+?)的(?:应用)?(?:选择|设置)$"""),
        // 「日历用哪个应用，再问我一次」
        Regex("""^(.+?)(?:用哪个应用|用哪个|是哪个)[，,]?(?:再问我一次|重新问我|再问一次|下次再问我)$"""),
        // 「下次再问我日历用哪个」
        Regex("""^(?:下次)?再问我(.+?)用哪个(?:应用)?$"""),
    )
    override fun clean(command: String): String =
        dev.contralto.core.rules.CommandText.clean(command, Lang.ZH).replace(Regex("""\s+"""), "").trimEnd('。', '！', '!', '？', '?')
}
