package dev.contralto.core.rules.phrases

import dev.contralto.core.i18n.Lang
import dev.contralto.core.mode.Layouts.Arrangement

/** Multi-window layout commands, per language ([dev.contralto.core.mode.Layouts.parse]). */
interface LayoutPhrases {
    enum class Side { LEFT, RIGHT, TOP, BOTTOM }
    data class Positioned(val side: Side, val segment: String)

    /** The command as the regexes expect it. */
    fun clean(command: String): String
    /** Leave split screen / back to full screen. */
    val exitAll: List<Regex>
    /** Make one app (group 1) full screen. */
    val exitKeep: List<Regex>
    /** Open an app (group 1) as a pop-up. */
    val popup: List<Regex>
    /** 「左にA、右にB」 / "A on the left and B on the right": (side, app segment) pairs in spoken order. */
    fun positioned(c: String): List<Positioned>
    /** Group 1: the apps, group 2: the arrangement word ([arrangement]). */
    val pair: List<Regex>
    fun arrangement(word: String): Arrangement
    /** Group 1: three apps. */
    val triple: List<Regex>
    val separator: Regex
    /** Answers to "full screen or pop-up?". */
    val answerPopup: Regex
    val answerFull: Regex

    companion object {
        fun of(lang: Lang): LayoutPhrases = when (lang) {
            Lang.JA -> LayoutPhrasesJa
            Lang.EN -> LayoutPhrasesEn
            Lang.ZH -> LayoutPhrasesZh
        }
    }
}

object LayoutPhrasesEn : LayoutPhrases {
    private val I = RegexOption.IGNORE_CASE
    private const val SPLIT = """split[\s-]?screen|split\s+view|split|multi[\s-]?window"""
    private const val FULL = """full[\s-]?screen"""

    override fun clean(command: String): String =
        dev.contralto.core.rules.CommandText.clean(command, Lang.EN).replace(Regex("""\s+"""), " ").trimEnd('.', '!').trim()

    override val exitAll = listOf(
        Regex("""^(?:exit|end|close|stop|leave|quit|cancel|turn\s+off)\s+(?:the\s+)?(?:$SPLIT)(?:\s+mode)?$""", I),
        Regex("""^(?:(?:go\s+)?back\s+to|return\s+to|switch\s+to)\s+$FULL$|^$FULL$|^no\s+more\s+split(?:\s+screen)?$""", I),
    )
    override val exitKeep = listOf(
        Regex("""^(?:make|put|show|open|switch)\s+(?:the\s+)?(.+?)\s+(?:in\s+|to\s+)?$FULL$""", I),
        Regex("""^(.+?)\s+$FULL$""", I),
    )
    override val popup = listOf(
        Regex("""^(?:open|show|put|launch)\s+(?:the\s+)?(.+?)\s+(?:in|as)\s+(?:a\s+)?(?:pop[\s-]?up|floating|small)(?:\s+(?:window|view))?$""", I),
        Regex("""^(.+?)\s+(?:in|as)\s+(?:a\s+)?(?:pop[\s-]?up|floating\s+window|small\s+window)$""", I),
    )

    private val POSITIONED = Regex(
        """(?:^|,\s*|\s+and\s+)(?:(?:put|open|show)\s+)?(?:the\s+)?(.+?)\s+(?:on|at|to)\s+(?:the\s+)?(left|right|top|bottom)(?:\s+side)?(?=\s*,|\s+and\s+|$)""",
        I,
    )
    override fun positioned(c: String) = POSITIONED.findAll(c).map { m ->
        LayoutPhrases.Positioned(when (m.groupValues[2].lowercase()) {
            "left" -> LayoutPhrases.Side.LEFT; "right" -> LayoutPhrases.Side.RIGHT; "top" -> LayoutPhrases.Side.TOP; else -> LayoutPhrases.Side.BOTTOM
        }, m.groupValues[1])
    }.toList()

    override val pair = listOf(
        Regex("""^(?:open|put|show|split)?\s*(.+?)\s+(?:in\s+|as\s+|on\s+)?(?:a\s+)?(split[\s-]?screen|split\s+view|side\s+by\s+side|top\s+and\s+bottom|stacked|one\s+above\s+the\s+other)$""", I),
    )
    override fun arrangement(word: String) = when (word.lowercase().replace(Regex("""\s+"""), " ")) {
        "top and bottom", "stacked", "one above the other" -> Arrangement.STACKED
        "side by side" -> Arrangement.SIDE_BY_SIDE
        else -> Arrangement.ANY
    }
    override val triple = listOf(
        Regex("""^(?:open\s+)?(.+?)\s+in\s+(?:three|3)\s+(?:panes|windows|ways)$""", I),
        Regex("""^split\s+(?:the\s+screen\s+)?(?:into|in)\s+(?:three|3)(?:\s+(?:panes|ways|windows))?\s*[:,]?\s*(?:with\s+)?(.+)$""", I),
    )
    override val separator = Regex("""\s*,\s*(?:and\s+)?|\s+and\s+|\s*&\s*""", I)
    override val answerPopup = Regex("""pop[\s-]?up|floating|small""", I)
    override val answerFull = Regex("""full|big|large""", I)
}

object LayoutPhrasesZh : LayoutPhrases {
    private const val SPLIT = "分屏|双屏|多窗口"
    override fun clean(command: String): String =
        dev.contralto.core.rules.CommandText.clean(command, Lang.ZH).replace(Regex("""\s+"""), "").trimEnd('。', '！', '!')
            .replace(Regex("""(?:打开|显示|开)$"""), "")

    override val exitAll = listOf(
        Regex("""^(?:退出|取消|关闭|结束|停止|关掉)(?:$SPLIT)(?:模式|显示)?$"""),
        Regex("""^(?:恢复|回到|返回|切换回|切回)全屏(?:显示)?$|^全屏$|^不要分屏了?$"""),
    )
    override val exitKeep = listOf(Regex("""^(?:把)?(.+?)(?:设为|切换为|切换成|变成|改为|改成)?全屏(?:显示)?$"""))
    override val popup = listOf(
        Regex("""^(?:用|以)(?:小窗|悬浮窗|浮窗|弹出窗口)(?:口)?(?:模式)?(.+)$"""),
        Regex("""^(?:把)?(.+?)(?:用|以|放到|变成)?(?:小窗|悬浮窗|浮窗|弹出窗口)(?:口)?(?:模式)?$"""),
    )

    private val POSITIONED = Regex(
        """(左边|右边|左侧|右侧|上面|下面|上方|下方)(?:是|放|显示|开)?(.+?)(?=[，,、]?(?:左边|右边|左侧|右侧|上面|下面|上方|下方)|$)""",
    )
    override fun positioned(c: String) = POSITIONED.findAll(c).map { m ->
        LayoutPhrases.Positioned(when (m.groupValues[1].first()) {
            '左' -> LayoutPhrases.Side.LEFT; '右' -> LayoutPhrases.Side.RIGHT; '上' -> LayoutPhrases.Side.TOP; else -> LayoutPhrases.Side.BOTTOM
        }, m.groupValues[2].trimEnd('，', ',', '、'))
    }.toList()

    override val pair = listOf(Regex("""^(?:把)?(.+?)(?:用|以)?(左右分屏|上下分屏|分屏|双屏|左右|上下|并排)(?:显示|模式)?$"""))
    override fun arrangement(word: String) = when (word) {
        "上下", "上下分屏" -> Arrangement.STACKED
        "左右", "左右分屏", "并排" -> Arrangement.SIDE_BY_SIDE
        else -> Arrangement.ANY
    }
    override val triple = listOf(Regex("""^(?:三分屏|三屏)[:：]?(.+)$"""), Regex("""^(?:把)?(.+?)(?:三分屏|三屏)$"""))
    override val separator = Regex("""和|与|跟|、|,|，""")
    override val answerPopup = Regex("小窗|悬浮|弹出|浮窗")
    override val answerFull = Regex("全屏|大")
}
