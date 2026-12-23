package dev.contralto.core.rules.phrases

/**
 * Japanese phrasings for "forget the app I picked for X". Matched against the command with spaces removed.
 * Group 1: the spoken app word. What Contralto says back: [dev.contralto.core.i18n.ModeMessages].
 */
object ChoicePhrasesJa : ChoicePhrases {
    val FORGET = listOf(
        // 「カレンダーの選択を忘れて」「カレンダーのアプリの選択をリセットして」
        Regex("""^(.+?)の(?:アプリの)?(?:選択|選んだアプリ|設定)(?:を|は)?(?:忘れ|リセット|消し|取り消)"""),
        // 「カレンダーはどっちか聞き直して」「カレンダーはどのアプリか、また聞いて」
        Regex("""^(.+?)(?:は|を)(?:どっち|どれ|どのアプリ)(?:か|を使うか)?、?(?:聞き直し|もう一度聞い|また聞い)"""),
    )

    override val forget get() = FORGET
    override fun clean(command: String): String = command.replace(Regex("""\s+"""), "").trimEnd('。', '.', '!', '！')
}
