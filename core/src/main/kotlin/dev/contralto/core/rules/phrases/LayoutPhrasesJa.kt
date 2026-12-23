package dev.contralto.core.rules.phrases

/**
 * Japanese phrasings for multi-window layout commands. Matched against the command with spaces removed and the polite
 * tail stripped.
 */
object LayoutPhrasesJa : LayoutPhrases {
    /** Trailing verbs dropped before matching (「…を開いて」「…にして」). */
    val TAIL = Regex("""(?:を|で|に)?(?:開いて(?:ください)?|開く|表示して|出して|して(?:ください)?|お願い)$""")

    /** 「2画面をやめて」「分割を解除して」「全画面にして」「マップを全画面にして」 (group 1: the app to keep, optional). */
    val EXIT = listOf(
        Regex("""^(?:2画面|二画面|分割画面|分割|画面分割|マルチウィンドウ)(?:表示)?(?:を|は)?(?:やめ|終わ|終了|解除|閉じ|戻)"""),
        Regex("""^(?:全画面|フル画面)(?:に|へ)?(?:戻|して|する|$)"""),
        Regex("""^(.+?)(?:を|だけ(?:を)?)(?:全画面|フル画面)(?:に|で|表示)?"""),
    )

    /** 「マップをポップアップで」 (group 1: the app). */
    val POPUP = Regex("""^(.+?)(?:を)?(?:ポップアップ|ポップアップ画面|小さい画面|小窓|フローティング)(?:で|に)?$""")

    /** 「左にマップ、右にYouTube」「上にA下にB」: (position, segment) pairs. */
    val POSITIONED = Regex("""(左|右|上|下)(?:側)?(?:に|へ|は)(.+?)(?=(?:、|,|と)?(?:左|右|上|下)(?:側)?(?:に|へ|は)|$)""")

    /** 「AとBを2画面で」「AとBを上下で」「AとBを左右に」 (1: the apps, 2: the arrangement word). */
    val PAIR = Regex("""^(.+?)を?(2画面|二画面|画面分割|分割画面|分割|左右|上下|横並び|縦並び)(?:で|に)?$""")

    /** 「3画面でA、B、C」「A、B、Cを3画面で」. */
    val TRIPLE = listOf(Regex("""^(?:3画面|三画面)(?:で|に)(.+)$"""), Regex("""^(.+?)を?(?:3画面|三画面)(?:で|に)?$"""))

    /** Separators between app names. */
    val SEPARATOR = Regex("""と|、|,|，|・""")

    val STACKED_WORDS = setOf("上下", "縦並び")
    val SIDE_WORDS = setOf("左右", "横並び")

    /** Answers to 「全画面かポップアップで開きますか？」. */
    val ANSWER_POPUP = Regex("ポップアップ|小さい|小窓")
    val ANSWER_FULL = Regex("全画面|フル|大きく")

    override fun clean(command: String): String =
        command.trim().replace(" ", "").replace("　", "").trimEnd('。', '！', '!').replace(TAIL, "")
    override val exitAll get() = EXIT.take(2)
    override val exitKeep get() = EXIT.drop(2)
    override val popup get() = listOf(POPUP)
    override fun positioned(c: String) = POSITIONED.findAll(c).map { m ->
        LayoutPhrases.Positioned(when (m.groupValues[1]) {
            "左" -> LayoutPhrases.Side.LEFT; "右" -> LayoutPhrases.Side.RIGHT; "上" -> LayoutPhrases.Side.TOP; else -> LayoutPhrases.Side.BOTTOM
        }, m.groupValues[2])
    }.toList()
    override val pair get() = listOf(PAIR)
    override fun arrangement(word: String) = when (word) {
        in STACKED_WORDS -> dev.contralto.core.mode.Layouts.Arrangement.STACKED
        in SIDE_WORDS -> dev.contralto.core.mode.Layouts.Arrangement.SIDE_BY_SIDE
        else -> dev.contralto.core.mode.Layouts.Arrangement.ANY
    }
    override val triple get() = TRIPLE
    override val separator get() = SEPARATOR
    override val answerPopup get() = ANSWER_POPUP
    override val answerFull get() = ANSWER_FULL
}
