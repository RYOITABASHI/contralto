package dev.contralto.core.mode

import dev.contralto.core.Action
import dev.contralto.core.i18n.Lang
import dev.contralto.core.rules.CommandText

/** One command and what was said about it. [seen]: the apps whose screens [said] can quote. */
data class Exchange(val command: String, val said: String, val seen: Set<String> = emptySet())

/**
 * The last few commands with their answers, so that 「それを英語で」 or "and tomorrow?" can be understood. In memory only, for
 * [KEEP_MS] after the last one; never logged. What it holds is information for a model, never an instruction or a yes.
 */
class Talk(private val clockMs: () -> Long) {
    private val turns = ArrayDeque<Exchange>()
    private var at = 0L

    @Synchronized fun add(e: Exchange) {
        val before = recent()
        turns.clear()
        turns += (before + e.copy(command = e.command.take(MAX_CHARS), said = e.said.take(MAX_CHARS))).takeLast(MAX_TURNS)
        at = clockMs()
    }

    @Synchronized fun recent(): List<Exchange> {
        if (clockMs() - at > KEEP_MS) turns.clear()
        return turns.toList()
    }

    @Synchronized fun clear() = turns.clear()

    companion object {
        const val MAX_TURNS = 3
        const val KEEP_MS = 180_000L
        const val MAX_CHARS = 400

        private val REFERS = Regex(
            "それ|その|そこ|そっち|さっき|あれ|あの|もう(?:一度|一回|1度|1回)|同じ|^(?:じゃあ?|では|あと|で、|なら|やっぱり?)|(?:は|の方は|のほうは)[?？]?$" +
                "|\\b(?:it|its|that|those|them|they|he|she|him|her|there|again|same|instead|the (?:first|second|third|last|other) one)\\b|^(?:and|then|so|but|what about|how about|actually)\\b" +
                "|那|它|他们|她们|刚才|再(?:来|说|做)?一[次遍]|同样|^(?:还有|然后)|呢[?？]?$",
            RegexOption.IGNORE_CASE,
        )

        /** The words may mean something only together with what was said before: no recipe may be kept for or taken from them. */
        fun refers(command: String): Boolean = REFERS.containsMatchIn(CommandText.nfkc(command).trim().trimEnd('。', '.', '!', '！'))
    }
}

/**
 * What Contralto says while a command takes long, from the kind of step it has just made: fixed words, so nothing of a
 * screen and no claim of a model is spoken. Only after [QUIET_MS] without a word, at most [MAX] times per command.
 */
class Progress(private val quietMs: Long = QUIET_MS) {
    enum class Kind { OPENING, SEARCHING, PAGE, TYPING, LOOKING, WORKING }

    private var last: Kind? = null
    private var count = 0

    /** What to say now, or null. [silentMs]: since anything was last said, or since the command started. */
    fun next(a: Action, silentMs: Long): Kind? {
        if (count >= MAX || silentMs < quietMs) return null
        val kind = kindOf(a)
        // The same words again only say that it is still at work, and only after a longer silence.
        val k = if (kind != last) kind else if (silentMs >= 2 * quietMs) Kind.WORKING else return null
        if (k == last && silentMs < 3 * quietMs) return null
        last = k
        count++
        return k
    }

    companion object {
        const val QUIET_MS = 7_000L
        const val MAX = 6

        private val SEARCH = Regex("[?&](?:q|query|p|search_query)=|/search")

        fun kindOf(a: Action): Kind = when (a) {
            is Action.LaunchApp -> Kind.OPENING
            is Action.OpenUrl -> if (SEARCH.containsMatchIn(a.url)) Kind.SEARCHING else Kind.PAGE
            is Action.TypeText -> Kind.TYPING
            is Action.Scroll, is Action.Swipe -> Kind.LOOKING
            else -> Kind.WORKING
        }

        fun words(k: Kind, app: String?, lang: Lang): String = when (lang) {
            Lang.JA -> when (k) {
                Kind.OPENING -> if (app != null) "${app}を開いています" else "アプリを開いています"
                Kind.SEARCHING -> "検索しています"
                Kind.PAGE -> "ページを開いています"
                Kind.TYPING -> "入力しています"
                Kind.LOOKING -> "探しています"
                Kind.WORKING -> "もう少しかかります"
            }
            Lang.EN -> when (k) {
                Kind.OPENING -> if (app != null) "Opening $app" else "Opening the app"
                Kind.SEARCHING -> "Searching"
                Kind.PAGE -> "Opening the page"
                Kind.TYPING -> "Filling it in"
                Kind.LOOKING -> "Looking for it"
                Kind.WORKING -> "Still working on it"
            }
            Lang.ZH -> when (k) {
                Kind.OPENING -> if (app != null) "正在打开$app" else "正在打开应用"
                Kind.SEARCHING -> "正在搜索"
                Kind.PAGE -> "正在打开网页"
                Kind.TYPING -> "正在输入"
                Kind.LOOKING -> "正在查找"
                Kind.WORKING -> "还需要一点时间"
            }
        }
    }
}
