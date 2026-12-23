package dev.contralto.core.rules

import dev.contralto.core.AppEntry
import dev.contralto.core.i18n.Lang
import dev.contralto.core.voice.StopWords

/**
 * Several installed apps answer to the name the user said (three apps labelled 「YouTube」): ask which one instead of
 * guessing, and remember the answer as the user's alias for that name. Generic: any tier-0 launch whose best
 * candidates tie, not a special case for one app.
 */
object AppChoice {
    const val MAX_OPTIONS = 4

    /** The spoken app name and its tied candidates (2..[MAX_OPTIONS]), or null when the launch is not ambiguous. */
    data class Question(val spoken: String, val candidates: List<AppEntry>, val hints: List<String>)

    sealed interface Answer {
        data class Pick(val index: Int) : Answer
        data object Cancel : Answer
        data object Unclear : Answer
    }

    fun ambiguousLaunch(command: String, apps: List<AppEntry>, lang: Lang = Lang.JA): Question? {
        val target = when (val i = IntentParser.parse(command, lang)) {
            is Intent.Launch -> i.target
            is Intent.Open -> i.target
            else -> return null
        }
        val r = AppMatcher.match(target, apps) as? AppMatcher.Result.Ambiguous ?: return null
        val c = r.candidates.take(MAX_OPTIONS)
        if (c.size < 2) return null
        return Question(target, c, hints(c))
    }

    private val GENERIC = setOf("com", "jp", "co", "net", "org", "android", "app", "apps", "mobile", "client", "the")

    /**
     * A short word per candidate that tells it from the others, from its package name: the first part no other
     * candidate has (com.google.android.youtube / …youtube.tv → "youtube" / "tv"). Falls back to the label + number.
     */
    fun hints(c: List<AppEntry>): List<String> {
        val parts = c.map { a -> a.packageName.lowercase().split('.', '_').filter { it.isNotEmpty() && it !in GENERIC } }
        return c.indices.map { i ->
            val others = parts.indices.filter { it != i }.flatMap { parts[it] }.toSet()
            parts[i].firstOrNull { it !in others }
                ?: parts[i].lastOrNull()
                ?: "${c[i].label} ${i + 1}"
        }
    }

    /**
     * 「YouTube が 3 つあります。1つ目 youtube、2つ目 tv、3つ目 kids。どれにしますか？」 /
     * "There are 3 apps called YouTube: 1, youtube; 2, tv; 3, kids. Which one?"
     */
    fun question(q: Question, lang: Lang = Lang.JA): String {
        val label = q.candidates.first().label
        val n = q.candidates.size
        return when (lang) {
            Lang.JA -> {
                val list = q.candidates.indices.joinToString("、") { i -> "${i + 1}つ目 ${q.hints[i]}" }
                "${label} が ${n} つあります。${list}。どれにしますか？"
            }
            Lang.EN -> {
                val list = q.candidates.indices.joinToString("; ") { i -> "${i + 1}, ${q.hints[i]}" }
                "There are $n apps called $label: $list. Which one?"
            }
            Lang.ZH -> {
                val list = q.candidates.indices.joinToString("，") { i -> "第${i + 1}个 ${q.hints[i]}" }
                "有 $n 个 $label：${list}。要哪一个？"
            }
        }
    }

    private val ORDINALS: List<Pair<Int, List<String>>> = listOf(
        0 to listOf("1", "一", "いち", "ひとつ", "ひと", "最初", "さいしょ", "はじめ", "first", "one", "1st", "首个", "头一个"),
        1 to listOf("2", "二", "に", "ふたつ", "ふた", "second", "two", "2nd", "两", "二个"),
        2 to listOf("3", "三", "さん", "みっつ", "みっ", "third", "three", "3rd"),
        3 to listOf("4", "四", "よん", "し", "よっつ", "よっ", "fourth", "four", "4th"),
    )
    /** "the first one", "number 2", "第二个", "option 3": the words around an ordinal. Never Japanese. */
    private val ORDINAL_FRAME = Regex("^(?:the|number|no|option|第)?(.+?)(?:one|option|app|个|個|项|号)?$")
    private val ORDINAL_SUFFIX = Regex("^(.+?)(?:つめ|つ目|個目|こめ|番目|ばんめ|番|ばん|個|こ|の方|のほう|ほう|方|です|で|の|やつ|st|nd|rd|th)*$")

    /** A spoken (or typed) answer: by position (「1つ目」「2番」「最後」), by the hint word, or a stop word. */
    fun parseAnswer(text: String, q: Question): Answer {
        if (StopWords.isStop(text) || StopWords.isNo(text)) return Answer.Cancel
        val n = StopWords.normalize(text)
        if (n.isEmpty()) return Answer.Unclear
        if (n == StopWords.normalize("最後") || n == StopWords.normalize("さいご") || n == "last" ||
            n == "thelastone" || n == "thelast" || n == "lastone" || n == "最后" || n == "最后一个"
        ) {
            return Answer.Pick(q.candidates.size - 1)
        }
        val core = ORDINAL_SUFFIX.matchEntire(n)?.groupValues?.get(1) ?: n
        for ((i, words) in ORDINALS) {
            if (i >= q.candidates.size) break
            if (words.any { StopWords.normalize(it) == core }) return Answer.Pick(i)
        }
        // English / Chinese frames around the ordinal ("the first one", "number 2", "第二个"): only when the
        // Japanese reading found nothing, so a Japanese answer means what it always meant.
        val framed = ORDINAL_FRAME.matchEntire(n)?.groupValues?.get(1)
        val tries = listOfNotNull(framed, framed?.let { ORDINAL_SUFFIX.matchEntire(it)?.groupValues?.get(1) }).filter { it != core }
        for ((i, words) in ORDINALS) {
            if (i >= q.candidates.size) break
            if (words.any { w -> StopWords.normalize(w) in tries }) return Answer.Pick(i)
        }
        // By word: the hint (or the package's last part) inside the answer, exactly one candidate.
        val keys = q.candidates.indices.map { i ->
            listOf(q.hints[i], q.candidates[i].packageName.substringAfterLast('.')).map { StopWords.normalize(it) }.filter { it.length >= 2 }
        }
        val hits = keys.indices.filter { i -> keys[i].any { n.contains(it) } }
        if (hits.size == 1) return Answer.Pick(hits[0])
        // Several hints inside the answer ("YouTube Music" holds youtube and music): the app the answer names exactly.
        val exact = q.candidates.indices.filter { i ->
            val a = q.candidates[i]
            (listOf(a.label) + a.aliases + AppAliases.forApp(a)).any { StopWords.normalize(it) == n }
        }
        return if (exact.size == 1) Answer.Pick(exact[0]) else Answer.Unclear
    }
}
