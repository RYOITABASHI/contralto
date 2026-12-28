package dev.contralto.core.safety

import dev.contralto.core.Action
import dev.contralto.core.LoopReply
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.ask.AskRoute
import dev.contralto.core.ask.AskRouter
import dev.contralto.core.rules.CommandText

/**
 * Checks what a model says about its own work against what was really on the screens it was shown: the evidence of a "done",
 * the quotes and numbers of an answer. In memory for one command only; never logged.
 */
class SeenTexts {
    private val text = StringBuilder()
    private val numbers = HashSet<String>()
    private val raw = StringBuilder()
    private val amounts = HashSet<Conversions.Quantity>()
    private var last: ScreenSnapshot? = null

    fun add(s: ScreenSnapshot) {
        if (s === last || s.secure) return
        last = s
        var before = ""
        for (t in labels(s)) {
            // "4.04" and "mi" may be two labels side by side.
            if (amounts.size < MAX_AMOUNTS) amounts += Conversions.quantities(t) + Conversions.quantities("$before $t")
            before = t
            if (text.length < MAX_CHARS) text.append(ClaimCheck.key(t))
            if (raw.length < MAX_CHARS) raw.append(CommandText.nfkc(t).lowercase()).append('\n')
            numbers += ClaimCheck.numbers(t)
        }
    }

    fun quotes(q: String): Boolean = ClaimCheck.key(q).let { it.length >= ClaimCheck.MIN_QUOTE && text.contains(it) }
    fun has(number: String): Boolean = number in numbers
    /** The times and distances in [quotes] that really stood on a screen. */
    internal fun amounts(quotes: List<String>): List<Conversions.Quantity> = quotes.flatMap(Conversions::quantities).filter { it in amounts }
    /** [s] stands on a screen literally (an address). */
    fun literally(s: String): Boolean = s.isNotBlank() && raw.contains(CommandText.nfkc(s).lowercase())

    companion object {
        private const val MAX_CHARS = 300_000
        private const val MAX_AMOUNTS = 5_000
        internal fun labels(s: ScreenSnapshot): Sequence<String> = s.nodes.asSequence().filter { it.visibleToUser }
            .flatMap { n -> sequenceOf(n.text, n.contentDescription?.takeIf { it != n.text }) }.filterNotNull().filter { it.isNotBlank() }
    }
}

object ClaimCheck {
    const val MIN_QUOTE = 2

    /** For comparing quotes: spaces, punctuation, case and width do not count. */
    fun key(s: String): String = CommandText.fold(s)

    private val NUMBER = Regex("\\d+(?:,\\d{3})*(?:\\.\\d+)?")
    /** A number as a value: 1,200 = 1200, 05 = 5, 3.50 = 3.5. */
    fun numbers(s: String): List<String> = NUMBER.findAll(CommandText.nfkc(s)).map { m ->
        val v = m.value.replace(",", "")
        if ('.' in v) v.trimEnd('0').trimEnd('.').trimStart('0').let { if (it.isEmpty() || it.startsWith('.')) "0$it" else it } else v.trimStart('0').ifEmpty { "0" }
    }.toList()

    /** Things the model counted itself (「3件あります」): no screen shows that number. */
    private val COUNTED = Regex("(?<![\\d.,])(\\d{1,2})\\s*(?:つ|件|個|人|名|枚|本|点|種類|通り|か所|箇所|results?|items?|ways|个|条|种)")
    /** The owner asked for a count of things (not for minutes, a distance, a price: those are read, not counted). */
    private val ASKS_COUNT = Regex("いくつ|何(?:件|個|人|名|枚|本|種類|通り|か所|箇所)|" +
        "\\bhow many\\b(?!\\s+(?:(?:more|total)\\s+)?(?:seconds?|minutes?|hours?|days?|weeks?|months?|years?|times|steps?|points?|dollars?|yen|euros?|percent|degrees?|calories|k?m|km|kilomet\\w+|met(?:er|re)s?|miles?|feet|grams?|kg|kilos?|[kmg]b)\\b)|" +
        "\\bcount (?:the|my|all|how many)\\b|几[个条件张项种位]|多少[个条件张项种]", RegexOption.IGNORE_CASE)
    private val BARE_COUNT = Regex("\\d{1,2}[.。]?")
    /** "3" for "how many to-dos…?": counted by the model, so no screen shows it. */
    private fun bareCount(text: String, ownerWords: String): Boolean =
        BARE_COUNT.matches(CommandText.nfkc(text).trim()) && ASKS_COUNT.containsMatchIn(CommandText.nfkc(ownerWords))
    private val AFTERNOON = Regex("午後|夜|夕方|晩|\\bp\\.?m\\b|下午|晚上", RegexOption.IGNORE_CASE)

    /** A question must end with a non-empty Answer; Done only reports work and cannot satisfy the question. */
    fun unanswered(command: String, action: Action): String? {
        if (AskRouter.route(command) == AskRoute.NO) return null
        return when (action) {
            is Action.Done -> "NOT ACCEPTED: answer the question with an answer action"
            is Action.Answer -> if (action.text.isBlank()) "NOT ACCEPTED: the answer is empty" else null
            else -> null
        }
    }

    /** Why a "done" does not count, as a note for the model, or null. Its evidence must be on [now]. */
    fun done(claim: LoopReply, now: ScreenSnapshot): String? {
        val here = SeenTexts().apply { add(now) }
        return when {
            claim.evidence.isEmpty() -> "NOT ACCEPTED: give evidence, an exact text visible on this screen"
            claim.evidence.none(here::quotes) -> "NOT ACCEPTED: that evidence is not in the node list of this screen; copy a text from the list, not from the screenshot"
            else -> null
        }
    }

    private val LOADING = Regex("読み込み中|読込中|ロード中|読み込んでいます|\\b(?:still|is|are) loading\\b|正在加载|加载中", RegexOption.IGNORE_CASE)
    /** The model says itself that what it reports is not there yet. */
    fun stillLoading(summary: String): Boolean = LOADING.containsMatchIn(summary)

    /**
     * Why an answer does not count, or null. It must quote a screen of this command, and every number in it must have been
     * on one (or in the owner's own words), or be a quoted time or distance in another unit ([Conversions]). Marked as general
     * knowledge it needs neither.
     */
    fun answer(text: String, claim: LoopReply, seen: SeenTexts, ownerWords: String): String? {
        if (claim.general) return null
        if (claim.evidence.none(seen::quotes)) return "NOT ACCEPTED: quote as evidence a text from the node list of a screen, not from the screenshot, or find one"
        if (bareCount(text, ownerWords)) return null
        val converted = Conversions.proven(text, seen.amounts(claim.evidence), ownerWords)
        return unseenNumber(text, seen, ownerWords, converted)?.let { "NOT ACCEPTED: the number $it was on no screen; copy numbers as shown, or quote the one time or distance it was converted from" }
    }

    /** A number of [text] that was on no screen and that the owner did not say, or null. */
    fun unseenNumber(text: String, seen: SeenTexts, ownerWords: String, converted: Set<String> = emptySet()): String? {
        val own = numbers(ownerWords).toSet()
        val counted = COUNTED.findAll(CommandText.nfkc(text)).map { it.groupValues[1].trimStart('0') }.toSet()
        val late = AFTERNOON.containsMatchIn(text)
        return numbers(text).firstOrNull { n ->
            val i = n.toIntOrNull()
            !(seen.has(n) || n in own || n in counted || n in converted || (late && i != null && i in 1..11 && seen.has("${i + 12}")) ||
                (i != null && i in 13..23 && seen.has("${i - 12}")))
        }
    }
}

/**
 * Where a web address may come from once private screens (mail, chat…) were read in the same command: a page or a message
 * could ask the model to open an address that carries what it read. Then only a search, an address that stands on a screen
 * or that the owner said, or the bare front page of such a site, is opened.
 */
object AddressGuard {
    private val SEARCH = Regex("^https?://(?:www\\.)?(?:google\\.(?:com|co\\.jp)/search|bing\\.com/search|duckduckgo\\.com/|search\\.yahoo\\.co\\.jp/search)(?:\\?.*)?$", RegexOption.IGNORE_CASE)
    private val ADDRESS = Regex("^(?:https?://)?[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+(?::\\d+)?(?:[/?#]\\S*)?$")

    /** The address [a] would open, or null. An address typed into a browser's bar counts. */
    fun address(a: Action): String? = when (a) {
        is Action.OpenUrl -> a.url
        is Action.TypeText -> a.text.trim().takeIf { ADDRESS.matches(it) && it.contains('.') && !it.contains('@') && it.any(Char::isLetter) }
        else -> null
    }

    fun allows(url: String, seen: SeenTexts, ownerWords: String): Boolean {
        val u = url.trim()
        if (SEARCH.matches(u)) return true
        val bare = u.replace(Regex("^https?://", RegexOption.IGNORE_CASE), "").trimEnd('/')
        return bare.isNotEmpty() && (seen.literally(bare) || CommandText.nfkc(ownerWords).contains(bare, ignoreCase = true))
    }

    const val NOTE = "NOT RUN: open only an address that is on screen, or use a Google search"
}
