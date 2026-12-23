package dev.contralto.core.rules

import dev.contralto.core.Direction
import dev.contralto.core.i18n.Lang

/**
 * Japanese tier-0 phrases (the reference table). It also keeps the short English forms Contralto has always understood
 * in Japanese mode ("open Chrome", "go back", "scroll down"), so nothing a Japanese user says changes meaning.
 * Rule order matters and is the order the parser has always used.
 */
internal object JaIntents {
    private val I = RegexOption.IGNORE_CASE

    private val HOME = Regex(
        "^(?:ホーム|ほーむ)(?:画面)?(?:に|へ)?(?:戻って|もどって|戻る|もどる|行って|いって|行く|帰って|かえって)?$" +
            "|^(?:go\\s+)?(?:to\\s+)?(?:the\\s+)?home(?:\\s+screen)?$",
        I,
    )
    private val BACK = Regex(
        "^(?:(?:一つ|ひとつ|1つ)?(?:前|まえ)(?:の画面)?(?:に|へ)?)?(?:戻って|もどって|戻る|もどる|戻れ|バック)$" +
            "|^(?:go\\s+)?back$|^戻$",
        I,
    )
    private val SCROLL_JA = Regex(
        "^(?:(下|した|上|うえ|左|ひだり|右|みぎ)(?:に|へ|方向に|の方に)?)?(?:スクロール|すくろーる)(?:して|する|しろ)?$" +
            "|^(下|した|上|うえ)(?:に|へ)(?:行って|いって|送って|進んで)$",
        I,
    )
    private val SCROLL_EN = Regex("^scroll(?:\\s+(up|down|left|right))?$|^(?:page\\s+)?(up|down)$", I)

    private val TYPE_JA = Regex("^(.+?)(?:と|って)(?:入力|にゅうりょく|打って|うって|打つ|打ち込んで|入れて|いれて|書いて|かいて|タイプ)(?:して|する)?$")
    private val TYPE_EN = Regex("^(?:type|enter|input|write)\\s+(.+)$", I)
    private val TYPE_FIELD_JA = Regex("^(.{1,15}?)(?:に|へ)(.+)$")

    private val OPEN_URL_JA = Regex(
        "^(?:(.{1,20}?)(?:アプリ)?(?:で|から)\\s*)?(${IntentParser.URL.pattern})\\s*(?:を|に|へ)?" +
            "(?:開いて|ひらいて|開く|開けて|表示して|見せて|見て|行って|いって|移動して|アクセスして)?$",
        I,
    )
    private val OPEN_URL_EN = Regex("^(?:open|go\\s+to|visit|browse(?:\\s+to)?)\\s+(${IntentParser.URL.pattern})(?:\\s+(?:in|on|with)\\s+(.{1,20}))?$", I)

    private val LAUNCH_JA = Regex("^(.+?)(?:を)?(?:起動して|起動|立ち上げて|起ち上げて)$")
    private val OPEN_JA = Regex("^(.+?)(?:を)?(?:開いて|ひらいて|開けて|あけて|開く|ひらく|開け|開いた)$")
    private val LAUNCH_EN = Regex("^(?:open|launch|(?:start|run)(?=\\s+${EnIntents.NOT_STARTED}))\\s+(?:up\\s+)?(?:the\\s+)?(.+?)(?:\\s+app)?$", I)

    private val TAP_JA = Regex(
        "^(.+?)(?:を)?(?:押して|おして|押す|押せ|タップして|タップ|たっぷして|クリックして|クリック|選んで|えらんで|選択して|選択|tapして)$",
    )
    private val TAP_EN = Regex("^(?:tap|click|press|select|hit|choose)\\s+(?:on\\s+)?(?:the\\s+)?(.+?)(?:\\s+button)?$", I)

    /** Words that mean the "target" is actually a question or a multi-step request. */
    private val QUESTION = Regex(
        "何|なに|なん|どこ|どれ|どの|どう|いくら|いくつ|誰|だれ|いつ|一番|いちばん|最も|教えて|\\?|かな$|" +
            "\\bwhat\\b|\\bwhere\\b|\\bwhich\\b|\\bhow\\b|\\bwho\\b|\\bwhen\\b",
        I,
    )
    private val NESTED_VERB = Regex("(?:開いて|押して|タップ|クリック|起動|入力|して|て(?:から|、)|\\band\\b|\\bthen\\b)", I)

    private fun dirJa(d: String): Direction = when (d) {
        "上", "うえ" -> Direction.UP
        "左", "ひだり" -> Direction.LEFT
        "右", "みぎ" -> Direction.RIGHT
        else -> Direction.DOWN
    }

    internal fun dirEn(d: String): Direction = when (d.lowercase()) {
        "up" -> Direction.UP; "left" -> Direction.LEFT; "right" -> Direction.RIGHT; else -> Direction.DOWN
    }

    private fun type(m: MatchResult, fieldRule: Boolean): Intent {
        var body = m.groupValues[1].trim()
        var field: String? = null
        if (fieldRule) {
            TYPE_FIELD_JA.matchEntire(body)?.let { fm ->
                val f = fm.groupValues[1]
                if (f.endsWith("欄") || f.endsWith("ボックス") || f.endsWith("フィールド") || f.endsWith("バー") ||
                    f.contains("検索") || f.contains("入力")
                ) {
                    field = f
                    body = fm.groupValues[2].trim()
                }
            }
        }
        val text = unquote(body)
        return if (text.isEmpty()) Intent.Unknown("empty text") else Intent.Type(text, field)
    }

    val table = IntentTable(
        Lang.JA,
        listOf(
            PhraseRule(HOME) { _, _ -> Intent.Home },
            PhraseRule(BACK) { _, _ -> Intent.Back },
            PhraseRule(SCROLL_JA) { m, _ -> Intent.Scroll(dirJa(m.groupValues[1].ifEmpty { m.groupValues[2] })) },
            PhraseRule(SCROLL_EN) { m, _ -> Intent.Scroll(dirEn(m.groupValues[1].ifEmpty { m.groupValues[2] })) },
            // Typing is checked before launch/tap: "…と入力して" may contain any word.
            PhraseRule(TYPE_JA) { m, _ -> type(m, fieldRule = true) },
            PhraseRule(TYPE_EN) { m, _ -> type(m, fieldRule = false) },
            PhraseRule(OPEN_URL_JA) { m, _ -> Intent.OpenUrl(m.groupValues[2], m.groupValues[1].trim().ifEmpty { null }) },
            PhraseRule(OPEN_URL_EN) { m, _ -> Intent.OpenUrl(m.groupValues[1], m.groupValues[2].trim().ifEmpty { null }) },
            PhraseRule(LAUNCH_JA) { m, t -> t.target(m.groupValues[1]) { Intent.Launch(it) } },
            PhraseRule(OPEN_JA) { m, t -> t.target(m.groupValues[1]) { Intent.Open(it) } },
            PhraseRule(LAUNCH_EN) { m, t -> t.target(m.groupValues[1]) { Intent.Open(it) } },
            PhraseRule(TAP_JA) { m, t -> t.target(m.groupValues[1]) { Intent.Tap(it) } },
            PhraseRule(TAP_EN) { m, t -> t.target(m.groupValues[1]) { Intent.Tap(it) } },
        ),
        TargetCheck(QUESTION, NESTED_VERB),
    )
}
