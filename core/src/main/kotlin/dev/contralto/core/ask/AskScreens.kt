package dev.contralto.core.ask

import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.rules.CommandText
import java.time.LocalDate
import java.time.LocalDateTime

/** Parents and children of the views of one screen. */
class ScreenTree(val screen: ScreenSnapshot) {
    private val byId = screen.nodes.associateBy { it.id }
    private val children = screen.nodes.groupBy { it.parentId }

    fun parent(n: UiNode): UiNode? = if (n.parentId >= 0) byId[n.parentId] else null
    fun ancestors(n: UiNode): Sequence<UiNode> = generateSequence(parent(n)) { parent(it) }.take(64)
    fun inside(n: UiNode, root: UiNode): Boolean = n.id == root.id || ancestors(n).any { it.id == root.id }

    /** [root] and everything below it in pre-order. */
    fun subtree(root: UiNode): List<UiNode> {
        val out = ArrayList<UiNode>()
        fun walk(n: UiNode, depth: Int) {
            if (depth > 64 || out.size > 2000) return
            out += n
            children[n.id]?.forEach { walk(it, depth + 1) }
        }
        walk(root, 0)
        return out
    }
}

/**
 * What code must know about a mail or calendar screen before anything is done on it: search field, text fields, scrolling
 * areas. The entries of a calendar list are read here too, written from the public layouts of Etar (agenda_item, agenda_day).
 * Mails are not: a model reads their screens ([MailByScreen]).
 */
object AskScreens {
    private val I = RegexOption.IGNORE_CASE
    fun label(n: UiNode): String = n.text?.takeIf { it.isNotBlank() } ?: n.contentDescription.orEmpty()
    /** The view's name in the app (never an id of the HTML in a web view, which the sender controls). */
    private fun viewId(n: UiNode): String = n.resourceId?.takeIf { ":id/" in it }?.substringAfter(":id/")?.lowercase().orEmpty()
    fun isWeb(n: UiNode) = n.className?.endsWith("WebView") == true

    private val REPLY = Regex("^(?:reply|reply all|reply to all|forward|返信|全員に返信|転送|回复|全部回复|转发)$", I)
    /** A field that looks for people belongs to a draft or an invitation, not to the search. */
    private val PEOPLE_FIELD = Regex("\\bto\\b|\\bb?cc\\b|recipient|contact|people|guest|invit|宛先|連絡先|ゲスト|収件人|收件人|联系人", I)
    private val NO_RESULT = Regex("見つかりません|見つかりませんでした|一致する.{0,12}(?:ありません|なし)|結果(?:は|が)?(?:ありません|なし)|(?:メール|予定)(?:は|が)?ありません|no (?:results?|matches|messages|mail|events|conversations)\\b|nothing (?:found|here|planned)|没有(?:找到|结果|邮件|日程)|无结果", I)
    private val SEARCH = Regex("search|検索|搜索", I)
    private val NOT_SEARCH = Regex("voice|音声|语音|clear|クリア|消去|清除|close|閉じる|关闭|back|戻る|返回|filter|フィルタ|history|履歴|saved|result|結果|结果", I)

    fun visible(s: ScreenSnapshot) = s.nodes.filter { it.visibleToUser && it.bounds.width > 0 && it.bounds.height > 0 }

    /** Any text field but the search can hold a draft (a quick reply under a mail, an event title). */
    fun composing(s: ScreenSnapshot): Boolean = visible(s).any { it.editable && !isSearchField(it) }

    /** Something on this screen says that a mail is open: a web view of some size, or a reply button. */
    fun mailShown(s: ScreenSnapshot): Boolean = ScreenTree(s).let { t -> visible(s).any { REPLY.matches(label(it).trim()) || isWeb(it) && shown(t, it).height >= s.screenHeight * 0.15 } }

    /** A web view is there but none of its text: it comes later, or never. */
    fun loading(s: ScreenSnapshot): Boolean {
        val tree = ScreenTree(s)
        val webs = visible(s).filter { isWeb(it) }
        return webs.isNotEmpty() && webs.none { w -> tree.subtree(w).any { it.visibleToUser && label(it).isNotBlank() } }
    }

    fun saysEmpty(s: ScreenSnapshot): Boolean = visible(s).any { label(it).length <= 80 && NO_RESULT.containsMatchIn(label(it)) }

    // ---- search control

    fun isSearchField(n: UiNode): Boolean = n.editable && listOfNotNull(viewId(n).replace('_', ' '), n.hintText, n.contentDescription).joinToString(" ").let { SEARCH.containsMatchIn(it) && !PEOPLE_FIELD.containsMatchIn(it) }

    /** What is typed in [field]; a hint that the app reports as text is not. */
    fun typed(field: UiNode): String = field.text?.trim().orEmpty().takeIf { t -> t != field.hintText?.trim() && !(field.hintText.isNullOrBlank() && SEARCH.containsMatchIn(t) && t.length <= 30) }.orEmpty()

    /**
     * The search bar above a list that says it is a text field but only opens the search (Material's SearchBar, as in
     * Gmail 2026-12): it has views inside, which a real text field never has. With a text it shows the query of the results.
     */
    fun isSearchBar(tree: ScreenTree, n: UiNode) = isSearchField(n) && tree.subtree(n).size > 1

    private fun searchBar(s: ScreenSnapshot): UiNode? = ScreenTree(s).let { t -> visible(s).firstOrNull { isSearchBar(t, it) && !inWeb(t, it) } }

    /** Is a search open: its field, or a search bar that shows a query above the results? */
    fun searchShown(s: ScreenSnapshot): Boolean {
        if (searchField(s) != null || searchBar(s)?.let { typed(it).isNotEmpty() } == true) return true
        val tree = ScreenTree(s)
        val area = mainArea(s)
        return visible(s).any { n ->
            !n.editable && !n.text.isNullOrBlank() && n.bounds.top < s.screenHeight / 5 && (area == null || !tree.inside(n, area)) &&
                (sequenceOf(n) + tree.ancestors(n).take(2)).any { "search" in viewId(it) } && !SEARCH.containsMatchIn(n.text!!)
        }
    }

    /** Does [t] name the search itself (not its history or its end)? */
    fun namesSearch(t: String): Boolean = t.length <= 40 && SEARCH.containsMatchIn(t) && !NOT_SEARCH.containsMatchIn(t)

    /** The only text field of [s] if it is empty and does not look for people; null when a mail is open. */
    fun onlyField(s: ScreenSnapshot): UiNode? = visible(s).filter { it.editable }.singleOrNull()?.takeIf { n ->
        !mailShown(s) && !inWeb(ScreenTree(s), n) && typed(n).isEmpty() && !PEOPLE_FIELD.containsMatchIn("${viewId(n).replace('_', ' ')} ${n.hintText.orEmpty()} ${n.contentDescription.orEmpty()}")
    }

    /** The field that takes the text; a bar that only opens the search is none. */
    fun searchField(s: ScreenSnapshot): UiNode? = ScreenTree(s).let { t ->
        visible(s).firstOrNull { isSearchField(it) && !inWeb(t, it) && !isSearchBar(t, it) }
    }

    private fun inWeb(tree: ScreenTree, node: UiNode): Boolean = isWeb(node) || tree.ancestors(node).any(::isWeb)

    /** The button or bar that opens the search: never a row of the list, never in a web view. */
    fun searchButton(s: ScreenSnapshot): UiNode? {
        searchBar(s)?.let { if (it.clickable && it.enabled) return it }
        val tree = ScreenTree(s)
        return visible(s).filter { n ->
            n.clickable && !n.editable && n.enabled && n.bounds.height < s.screenHeight / 6 && !isWeb(n) && tree.ancestors(n).none { isWeb(it) || (it.scrollable && it.bounds.height > s.screenHeight / 2) } &&
                tree.subtree(n).let { sub ->
                    val said = sub.joinToString(" ") { label(it) }
                    sub.size <= 12 && said.length <= 40 && SEARCH.containsMatchIn(said + " " + viewId(n)) && !NOT_SEARCH.containsMatchIn(said + " " + viewId(n).replace("search_bar", ""))
                }
        }.minWithOrNull(compareBy({ ScreenTree(s).subtree(it).joinToString(" ") { c -> label(c) }.length }, { it.bounds.top }))
    }

    // ---- lists

    /** The vertical list or page: the largest scrollable area (a horizontal pager holds it, so the innermost large one). */
    fun mainArea(s: ScreenSnapshot): UiNode? {
        val tree = ScreenTree(s)
        val big = visible(s).filter { (it.scrollable || isWeb(it)) && !it.editable && !isPager(it) }.associateWith { shown(tree, it) }
            .filterValues { it.height >= s.screenHeight * 0.3 && it.width >= s.screenWidth * 0.4 }
        return big.keys.filter { b -> big.none { (n, r) -> n.id != b.id && tree.inside(n, b) && !isWeb(n) && r.height >= big.getValue(b).height * 0.8 } }.maxByOrNull { big.getValue(it).let { r -> r.width.toLong() * r.height } }
    }

    /** The part of [n] that can be seen. A web view reports the bounds of its whole page, far beyond the screen. */
    private fun shown(tree: ScreenTree, n: UiNode): Bounds = tree.ancestors(n).fold(n.bounds) { b, a -> cut(b, a.bounds) }.let { cut(it, Bounds(0, 0, tree.screen.screenWidth, tree.screen.screenHeight)) }
    private fun cut(a: Bounds, b: Bounds): Bounds {
        val l = maxOf(a.left, b.left); val t = maxOf(a.top, b.top)
        return Bounds(l, t, maxOf(l, minOf(a.right, b.right)), maxOf(t, minOf(a.bottom, b.bottom)))
    }

    /** A page in a web view of which nothing is left in that direction, whatever its scrollable mark says. */
    private fun ends(tree: ScreenTree, web: UiNode, down: Boolean): Boolean = shown(tree, web).let { if (down) web.bounds.bottom - it.bottom <= SLOP else it.top - web.bounds.top <= SLOP }

    /** Is there web text in that direction that no scrollable view of [scrollAreas] may bring? */
    fun webGoesOn(s: ScreenSnapshot, down: Boolean): Boolean = ScreenTree(s).let { t -> visible(s).any { isWeb(it) && !ends(t, it, down) } }

    /**
     * The scrollable views that hold the text that is read, innermost first: the last text of an opened mail or of the
     * list. Other areas of the screen are never moved.
     */
    fun scrollAreas(s: ScreenSnapshot, down: Boolean): List<UiNode> {
        val tree = ScreenTree(s)
        val area = mainArea(s)
        val text = visible(s).lastOrNull { !it.editable && label(it).isNotBlank() && !BUTTON.containsMatchIn(it.className.orEmpty()) && (area == null || tree.inside(it, area)) } ?: return emptyList()
        return (sequenceOf(text) + tree.ancestors(text)).filter { it.scrollable && !it.editable && !isPager(it) && if (isWeb(it)) !ends(tree, it, down) else shown(tree, it).height >= s.screenHeight * 0.2 }.toList()
    }
    private val BUTTON = Regex("Button|Chip|CheckBox|Switch|Tab|Spinner|ImageView")

    /** Did the text move between two looks? A few pixels are no scroll. */
    fun moved(a: ScreenSnapshot, b: ScreenSnapshot): Boolean {
        val x = visible(a).filter { label(it).isNotBlank() }; val y = visible(b).filter { label(it).isNotBlank() }
        return x.map(::label) != y.map(::label) || x.indices.any { Math.abs(x[it].bounds.top - y[it].bounds.top) > SLOP }
    }

    private const val SLOP = 24

    private fun isPager(n: UiNode) = n.className?.contains("ViewPager") == true || n.className?.contains("HorizontalScroll") == true || viewId(n).contains("pager")

    private fun wideRows(s: ScreenSnapshot, tree: ScreenTree): List<UiNode> {
        val area = mainArea(s)
        val width = area?.bounds?.width ?: s.screenWidth
        val all = visible(s).filter { n ->
            !n.editable && n.bounds.width >= width * 0.55 && n.bounds.height in (s.screenHeight / 60)..(s.screenHeight / 3) &&
                (area == null || (n.id != area.id && tree.inside(n, area))) && (n.clickable || n.longClickable) && tree.ancestors(n).none { isWeb(it) }
        }
        // The outermost clickable of nested ones is the row.
        return all.filter { n -> tree.ancestors(n).none { a -> all.any { it.id == a.id } } }
    }

    // ---- calendar lists

    private val WEEKDAY_ONLY = Regex("^(?:[月火水木金土日](?:曜日?)?|(?:mon|tue|wed|thu|fri|sat|sun)[a-z]*)$", I)
    private val ALL_DAY = Regex("終日|\\ball[ -]day\\b|全天", I)

    /** "22 火", 「22日(火)」, "Tue 22" in one text. */
    private val DAY_NUMBER = Regex("^(?:(\\d{1,2})日?\\s*[(（]?\\s*([月火水木金土日](?:曜日?)?|(?:mon|tue|wed|thu|fri|sat|sun)[a-z]*)\\s*[)）]?|((?:mon|tue|wed|thu|fri|sat|sun)[a-z]*)[,.]?\\s*(\\d{1,2})|([月火水木金土日])(?:曜日?)?\\s*(\\d{1,2})日?)$", I)
    private val MONTH_HEAD = Regex("^(?:(\\d{4})\\s*年\\s*)?(\\d{1,2})\\s*月$|^(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\.?(?:\\s+(\\d{4}))?$", I)
    private val MONTHS = "jan feb mar apr may jun jul aug sep oct nov dec".split(' ')

    /**
     * One screen of a schedule. [topless]: how many of the first [rows] stand above the first day header, so that their day
     * is not visible. [firstDay], [lastDay]: the first and the latest day that is visible, in a header or on a row.
     */
    data class Agenda(val rows: List<EventRow>, val topless: Int, val firstDay: LocalDate?, val lastDay: LocalDate?)

    fun events(s: ScreenSnapshot, now: LocalDateTime): List<EventRow> = agenda(s, now).rows

    /**
     * Entries of a schedule / agenda / search list. The day is on the row, or in the header above it. A header that is not
     * understood ends the day before it: the entries under it have no day rather than a wrong one.
     */
    fun agenda(s: ScreenSnapshot, now: LocalDateTime): Agenda {
        val tree = ScreenTree(s)
        val area = mainArea(s)
        val rows = eventNodes(s, tree).associateBy { it.id }
        val out = ArrayList<EventRow>()
        val days = ArrayList<LocalDate>()
        var day: LocalDate? = null
        var number: Int? = null
        var weekday: Int? = null
        var month: Pair<Int?, Int>? = null
        var headers = 0
        var topless = 0
        fun header(d: LocalDate?) { day = d; headers++; if (d != null) days += d; number = null; weekday = null }
        for (n in visible(s).filter { area == null || tree.inside(it, area) }) {
            rows[n.id]?.let { r ->
                eventRow(tree, r, day, now)?.let { e ->
                    out += e
                    if (headers == 0 && e.day == null) topless = out.size
                    e.day?.let { days += it }
                }
                return@let
            }
            if (rows.containsKey(n.id) || tree.ancestors(n).any { it.id in rows }) continue
            val t = CommandText.nfkc(label(n)).trim()
            if (t.isEmpty() || t.length > 40) continue
            MONTH_HEAD.find(t)?.let { m ->
                val g = m.groupValues
                month = (g[1] + g[4]).toIntOrNull() to (g[2].toIntOrNull() ?: (MONTHS.indexOf(g[3].lowercase()) + 1))
                header(null)
            }
            if (MONTH_HEAD.matches(t)) continue
            val d = dayOf(t, now, day)
            if (d != null) { header(d); continue }
            // 「22」 next to 「火」, or both in one text.
            val m = DAY_NUMBER.find(t)
            val nr = m?.let { (it.groupValues[1] + it.groupValues[4] + it.groupValues[6]).toInt() } ?: t.toIntOrNull()?.takeIf { it in 1..31 }
            val wd = (m?.let { it.groupValues[2] + it.groupValues[3] + it.groupValues[5] } ?: t.takeIf { WEEKDAY_ONLY.matches(it) })?.let { weekdayOf(it) }
            if (nr != null || wd != null) {
                // The same day said again (a header that stays in place) changes nothing.
                if (number == null && weekday == null && day != null && (nr == null || nr == day!!.dayOfMonth) && (wd == null || wd == day!!.dayOfWeek.value)) continue
                if (nr != null) number = nr
                if (wd != null) weekday = wd
                val a = number; val b = weekday
                if (a != null && b != null) header(numbered(a, b, month, day ?: days.lastOrNull(), now)) else { day = null; headers++ }
                continue
            }
            if (ValueFinder.hasClock(t) || NO_RESULT.containsMatchIn(t) || (listOf(n) + tree.ancestors(n).takeWhile { it.id != area?.id }).any { it.clickable }) continue
            header(null)
        }
        return Agenda(out, topless, days.firstOrNull(), days.maxOrNull())
    }

    private fun weekdayOf(t: String): Int = ("月火水木金土日".indexOf(t[0]).takeIf { it >= 0 } ?: listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun").indexOf(t.take(3).lowercase())) + 1

    /** The day with this number and weekday: in the month of the header above when there is one, else the nearest to the day before it. */
    private fun numbered(number: Int, weekday: Int, month: Pair<Int?, Int>?, near: LocalDate?, now: LocalDateTime): LocalDate? {
        val base = near ?: now.toLocalDate()
        return (-FAR..FAR).map { base.plusDays(it) }
            .filter { it.dayOfMonth == number && it.dayOfWeek.value == weekday && (month == null || it.monthValue == month.second && (month.first == null || it.year == month.first)) }
            .minByOrNull { Math.abs(it.toEpochDay() - base.toEpochDay()) }
    }

    /** How far a date without a year may be away; further ones could be meant either way. */
    private const val FAR = 150L
    private val WITH_YEAR = Regex("\\d{4}\\s*[年/\\-.]|\\b\\d{4}\\b|令和")
    private val RELATIVE_DAY = Regex("^(?:今日|本日|明日|昨日|today|tomorrow|yesterday|今天|明天|昨天)(?:[,、 (・].*)?$", I)

    /** A text that is one date. Without a year: the one nearest to [near] (the day above it) or to now; a weekday must fit. */
    private fun dayOf(t: String, now: LocalDateTime, near: LocalDate? = null): LocalDate? {
        fun one(anchor: LocalDateTime) = runCatching { DateWords.resolve(t, anchor, strict = true) }.getOrNull()?.takeIf { it.allDay && it.end == null }
        if (RELATIVE_DAY.matches(t)) return one(now)?.firstDay
        if (t.none { it.isDigit() } || Regex("^\\d{1,2}\\s*[日号]?(?:\\s|[(（]|$)").containsMatchIn(t) && !Regex("[a-z]{3}", I).containsMatchIn(t)) return null
        return nearest(near ?: now.toLocalDate(), WITH_YEAR.containsMatchIn(t)) { one(it)?.takeIf { s -> !s.relative }?.firstDay }
    }

    private fun nearest(base: LocalDate, year: Boolean, at: (LocalDateTime) -> LocalDate?): LocalDate? {
        if (year) return at(base.atStartOfDay())
        return (-1..1).mapNotNull { at(LocalDate.of(base.year + it, 1, 1).atStartOfDay()) }
            .minByOrNull { Math.abs(it.toEpochDay() - base.toEpochDay()) }?.takeIf { Math.abs(it.toEpochDay() - base.toEpochDay()) <= FAR }
    }

    private fun eventNodes(s: ScreenSnapshot, tree: ScreenTree): List<UiNode> = wideRows(s, tree).filter { n ->
        val t = eventTexts(tree, n).joinToString(" , ")
        ValueFinder.hasClock(t) || ALL_DAY.containsMatchIn(t)
    }

    private fun eventTexts(tree: ScreenTree, n: UiNode): List<String> {
        val texts = tree.subtree(n).filter { it.visibleToUser }.mapNotNull { it.text?.takeIf { t -> t.isNotBlank() } }
        return (texts.ifEmpty { n.contentDescription?.split(Regex("[,、\\n]\\s*(?!\\d{4}\\b)")).orEmpty() }).map { CommandText.nfkc(it).trim() }.filter { it.isNotEmpty() }
    }

    private fun eventRow(tree: ScreenTree, n: UiNode, header: LocalDate?, now: LocalDateTime): EventRow? {
        val sub = tree.subtree(n).filter { it.visibleToUser && !it.text.isNullOrBlank() }
        fun byId(vararg ids: String) = sub.firstOrNull { v -> ids.any { it in viewId(v) } }?.let { CommandText.nfkc(it.text!!).trim() }
        val texts = eventTexts(tree, n)
        val timeText = byId("when", "time") ?: texts.filter { ValueFinder.hasClock(it) || ALL_DAY.containsMatchIn(it) }.minByOrNull { it.length } ?: return null
        val near = header ?: now.toLocalDate()
        val own = texts.firstNotNullOfOrNull { dayOf(it, now, near) } ?: nearest(near, WITH_YEAR.containsMatchIn(timeText)) { a -> runCatching { DateWords.resolve(timeText, a) }.getOrNull()?.takeIf { !it.relative }?.firstDay }
        val rest = texts.filter { it != timeText && dayOf(it, now) == null && !WEEKDAY_ONLY.matches(it) && it.toIntOrNull() == null }
        val title = byId("title", "subject", "summary") ?: rest.firstOrNull() ?: return null
        val place = byId("where", "location", "place") ?: rest.filter { it != title }.firstOrNull { it.length <= 80 && !Regex("@|カレンダー|calendar", I).containsMatchIn(it) }.orEmpty()
        return EventRow(title, own ?: header, timeText, place)
    }
}
