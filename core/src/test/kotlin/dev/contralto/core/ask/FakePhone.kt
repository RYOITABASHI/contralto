package dev.contralto.core.ask

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.TextStyle
import java.util.Locale

/** Invented mails and events only. */
data class FakeMail(val from: String, val subject: String, val at: String, val body: String, val unread: Boolean = false, val clipped: Boolean = false) {
    val sent: LocalDateTime get() = LocalDateTime.parse(at)
}
data class FakeEvent(val title: String, val day: String, val time: String, val place: String = "")

/**
 * A simulated phone with a mail and a calendar app: it draws accessibility nodes from its state and reacts to actions.
 * Styles: IDS = one row per message with view ids, as in Thunderbird's layouts; DESC = rows that carry only a content
 * description in the AOSP UnifiedEmail wording, mail text in a web view, a conversation per thread; PLAIN = no ids.
 */
class FakePhone(
    private val mails: List<FakeMail>,
    private val events: List<FakeEvent> = emptyList(),
    private val style: Style = Style.IDS,
    private val now: LocalDateTime = NOW,
    private val confirmAnswer: Boolean = true,
    private val grid: Boolean = false,
    /** False: pauses take no time (runs outside the test clock). */
    private val waits: Boolean = true,
) : AskPhone {
    enum class Style { IDS, DESC, PLAIN }

    val actions = ArrayList<String>()
    val opened = ArrayList<String>()
    var confirms = 0
    var stopped = false
    /** Called with the number of snapshots so far, before each one. */
    var onSnapshot: (Int) -> Unit = {}
    var front = "com.launcher"
    var composing = false
    var secure = false
    private var shots = 0
    /** State stays when the app is launched again, as in a real app. The tests may also set what the owner left there. */
    var query: String? = null
    var searchOpen = false
    /** Text in the search field that was not submitted: the list does not show it. */
    var draftQuery: String? = null
    var calScroll = 0
    var listScroll = 0
    /** How the list tells the day: in the row, in a heading above the rows of a day, or as one letter (「火」). */
    enum class Days { ROW, HEADING, LETTER }
    var days = Days.ROW
    private var scroll = 0
    var open: FakeMail? = null
    val queries = ArrayList<String>()
    // ---- things that go wrong
    /** Snapshots until a submitted search shows its results. */
    var slowSearch = 0
    private var pending: Pair<String, Int>? = null
    /** The list moves between the look and the tap: the tapped view now belongs to the next row. */
    var recycled = 0
    var failClicks = 0
    var failScrolls = false
    /** A half-written reply under the opened mail. */
    var replyDraft: String? = null
    /** Snapshots until the text of an opened mail is there. */
    var lateBody = 0
    /** The first openings never show the text, however long it is waited; the next one does (a web view on the emulator). */
    var emptyOpenings = 0
    /** Subjects of mails whose text never comes. */
    var neverLoads: Set<String> = emptySet()
    /**
     * As on the emulator (2026-12-20): the scroll view of the mail holds a web view in a web view. Only the inner one is
     * marked scrollable, also when all of it is visible; its bounds are those of the whole page, and it moves by a few
     * pixels at most. The outer view is scrollable only when the mail is longer than the screen.
     */
    var nested = false
    private var openedAt = 0
    /**
     * Another kind of app: no beginnings of the mails in the list, hint banners with buttons above it, and an opened mail
     * that nothing marks as one (no web view, no reply button, only controls with a description at the top).
     */
    var hints = false
    /** The title of the folder that is open (null = no title, the inbox). */
    var folder: String? = null
    /** Other words for a day header of the calendar. */
    var dayHeader: (LocalDate) -> String = { "${it.monthValue}月${it.dayOfMonth}日(${"月火水木金土日"[it.dayOfWeek.value - 1]})" }
    var pastEvents = false
    private var reachable = 0
    private val taps = HashMap<Int, () -> Unit>()
    private val rowTaps = HashSet<Int>()
    var lostDrafts = 0
    private val read = HashSet<FakeMail>()

    class StopNow : RuntimeException("stop")

    override fun checkStop() { if (stopped) throw StopNow() }
    override suspend fun pause(ms: Long) { if (waits) kotlinx.coroutines.delay(ms) }
    override suspend fun confirm(row: String): Boolean { confirms++; return confirmAnswer }

    /** Apps whose windows are protected; Android tells it only to a probe of the screen that was read last. */
    var secureApps: Set<String> = emptySet()
    val probed = ArrayList<String>()
    private var lastShot: ScreenSnapshot? = null

    override suspend fun protectedNow(): Boolean { val p = lastShot!!.packageName; probed += p; return p in secureApps }

    override suspend fun scroll(area: Target, down: Boolean): Scrolled {
        val n = lastShot!!.nodes.first { it.id == area.nodeId }
        if (nested && open != null && n.className == "android.webkit.WebView") { actions += "Nudge"; return Scrolled.MOVED }
        if (!n.scrollable) return Scrolled.FAILED
        val at = if (front == CAL) calScroll else if (open != null) scroll else listScroll
        if (if (down) at >= reachable else at <= 0) return Scrolled.END
        if (failScrolls) return Scrolled.FAILED
        actions += "Scroll"
        // Android's own views move by a whole page, a web view by about 80 %.
        val page = if (style == Style.DESC && open != null) (BOTTOM - TOP) * 8 / 10 else BOTTOM - TOP
        val to = (at + if (down) page else -page).coerceIn(0, reachable)
        if (front == CAL) calScroll = to else if (open != null) scroll = to else listScroll = to
        return Scrolled.MOVED
    }

    override suspend fun execute(action: Action, target: Target?): Boolean {
        check((action is Action.ClickNode || action is Action.TypeText) == (target != null)) { "a tap needs its view" }
        actions += action::class.simpleName!!
        when (action) {
            is Action.LaunchApp -> front = action.packageName
            is Action.ClickNode -> {
                val row = action.nodeId in rowTaps
                if (row && failClicks > 0) { failClicks--; return false }
                if (row && recycled > 0) {
                    recycled--
                    val ids = rowTaps.sorted()
                    val other = ids[(ids.indexOf(action.nodeId) + 1) % ids.size]
                    val s = lastShot!!
                    if (Target.of(s, s.nodes.first { it.id == other }).labels != target!!.labels) return false
                    taps.getValue(other)(); return true
                }
                val f = taps[action.nodeId] ?: error("tap on a node that is no target"); f()
            }
            is Action.TypeText -> if (searchDialog) { check(!action.submit) { "Enter in an unknown field" }; queries += action.text; draftQuery = action.text } else { queries += action.text; draftQuery = null; if (slowSearch > 0) pending = action.text to shots + slowSearch else { query = action.text; listScroll = 0; calScroll = 0 } }
            Action.Back -> when {
                open != null && front == MAIL -> { if (replyDraft != null) lostDrafts++; open = null }
                searchOpen -> { searchOpen = false; query = null; pending = null; draftQuery = null; listScroll = 0; calScroll = 0 }
                else -> front = "com.launcher"
            }
            else -> error("action ${action::class.simpleName}")
        }
        return true
    }

    private class Draw {
        val nodes = ArrayList<UiNode>()
        fun add(parent: Int, b: Bounds, text: String? = null, desc: String? = null, id: String? = null, cls: String = "android.widget.TextView", click: Boolean = false, scroll: Boolean = false, edit: Boolean = false, hint: String? = null): Int {
            nodes += UiNode(nodes.size, parent, text, desc, hint, id, cls, b, clickable = click, scrollable = scroll, editable = edit, visibleToUser = b.bottom > b.top)
            return nodes.size - 1
        }
    }

    override suspend fun snapshot(): ScreenSnapshot {
        onSnapshot(shots++)
        pending?.let { (q, at) -> if (shots >= at) { query = q; listScroll = 0; calScroll = 0; pending = null } }
        taps.clear()
        rowTaps.clear()
        val d = Draw()
        val root = d.add(-1, Bounds(0, 0, W, H), cls = "android.widget.FrameLayout")
        when (front) {
            MAIL -> if (composing) compose(d, root) else open?.let { mail(d, root, it) } ?: if (searchDialog && searchOpen && query == null) dialog(d, root) else list(d, root)
            CAL -> calendar(d, root)
            else -> d.add(root, Bounds(0, 300, 300, 600), "Home")
        }
        return ScreenSnapshot(front, null, W, H, d.nodes.toList(), secure).also { lastShot = it }
    }

    private fun id(n: String) = if (style == Style.PLAIN) null else "$front:id/$n"

    private fun compose(d: Draw, root: Int) {
        d.add(root, Bounds(0, 200, W, 300), "", id = id("to"), cls = "android.widget.EditText", edit = true, hint = "宛先")
        d.add(root, Bounds(0, 300, W, 400), "", id = id("subject"), cls = "android.widget.EditText", edit = true, hint = "件名")
    }

    /** Gmail: the bar above the list calls itself a text field, also when no search is open; a tap opens the real field. */
    var materialBar = false

    /** The search is a window of its own; nothing in its field says that it is for the search, and only its button starts it. */
    var searchDialog = false
    var dialogButton = "OK"
    /** The list is not in the order of time (the oldest first). */
    var oldestFirst = false

    private fun dialog(d: Draw, root: Int) {
        d.add(root, Bounds(130, 370, 850, 450), "検索")
        taps[d.add(root, Bounds(130, 490, 230, 580), desc = "未読", cls = "android.widget.ImageButton", click = true)] = { error("filter pressed") }
        d.add(root, Bounds(130, 600, 950, 720), draftQuery ?: "テキストを入力", cls = "android.widget.EditText", edit = true, click = true, hint = "テキストを入力")
        taps[d.add(root, Bounds(800, 1180, 980, 1320), dialogButton, cls = "android.widget.Button", click = true)] = { query = draftQuery; draftQuery = null; listScroll = 0 }
    }

    private fun bar(d: Draw, root: Int) {
        if (searchDialog && searchOpen) { d.add(root, Bounds(100, 60, 700, 180), query.orEmpty()); return }
        if (materialBar && (!searchOpen || query != null)) {
            val t = query ?: "メールを検索"
            val b = d.add(root, Bounds(100, 60, 900, 180), t, id = id("open_search"), cls = "android.widget.EditText", edit = true, click = true, hint = "メールを検索")
            d.add(b, Bounds(300, 100, 700, 140), t, id = id("open_search_bar_text_view"), hint = "メールを検索")
            taps[b] = { searchOpen = true; query = null }
            return
        }
        if (searchOpen) d.add(root, Bounds(100, 60, 900, 180), draftQuery ?: pending?.first ?: query.orEmpty(), id = id("search_src_text"), cls = "android.widget.EditText", edit = true, hint = "検索")
        else taps[d.add(root, Bounds(900, 60, 1020, 180), desc = "検索", id = id("search"), cls = "android.widget.ImageButton", click = true)] = { searchOpen = true }
    }

    private fun day(t: LocalDateTime) = when {
        t.toLocalDate() == now.toLocalDate() -> "%d:%02d".format(t.hour, t.minute)
        style == Style.DESC -> t.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + " " + t.dayOfMonth
        days == Days.HEADING -> "%d:%02d".format(t.hour, t.minute)
        days == Days.LETTER && t > now.minusDays(6) -> weekday(t)
        t.year != now.year -> "${t.year}/${t.monthValue}/${t.dayOfMonth}"
        else -> "${t.monthValue}月${t.dayOfMonth}日"
    }

    private fun weekday(t: LocalDateTime) = t.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.JAPANESE)

    private fun shownRows(): List<FakeMail> {
        val q = query
        val hit = mails.filter { m -> q == null || "${m.from} ${m.subject} ${m.body}".contains(q, ignoreCase = true) }.sortedByDescending { it.sent }.let { if (oldestFirst) it.reversed() else it }
        return if (style == Style.DESC) hit.distinctBy { AskText.thread(it.subject) }.map { h -> thread(h).first() } else hit
    }

    private fun thread(m: FakeMail) = mails.filter { AskText.thread(it.subject) == AskText.thread(m.subject) }.sortedByDescending { it.sent }

    private fun list(d: Draw, root: Int) {
        bar(d, root)
        folder?.let { d.add(root, Bounds(40, 60, 700, 180), it, id = id("title")) }
        taps[d.add(root, Bounds(860, 2000, 1040, 2180), "作成", id = id("compose_button"), cls = "android.widget.Button", click = true)] = { composing = true }
        if (hints) {
            d.add(root, Bounds(40, 185, 700, 190), "新機能: スワイプでかんたん整理")
            taps[d.add(root, Bounds(700, 185, 860, 190), "有効にする", cls = "android.widget.Button", click = true)] = { error("hint accepted") }
            taps[d.add(root, Bounds(0, 60, 90, 180), desc = "すべて既読にする", cls = "android.view.View", click = true)] = { error("marked as read") }
        }
        val rows = shownRows()
        if (rows.isEmpty()) { d.add(root, Bounds(100, 900, 980, 1000), "一致するメールは見つかりません"); return }
        val area = d.add(root, Bounds(0, TOP, W, BOTTOM), id = id("message_list"), cls = "androidx.recyclerview.widget.RecyclerView", scroll = true)
        reachable = maxOf(0, rows.size * ROW - (BOTTOM - TOP))
        rows.forEachIndexed { i, m ->
            val y = TOP + i * ROW - listScroll
            if (y + ROW <= TOP || y >= BOTTOM) return@forEachIndexed
            val b = Bounds(0, maxOf(y, TOP) + 2, W, minOf(y + ROW, BOTTOM))
            if (days == Days.HEADING && y >= TOP && rows.getOrNull(i - 1)?.sent?.toLocalDate() != m.sent.toLocalDate()) d.add(area, Bounds(0, y, W, y + 1), if (m.sent.toLocalDate() == now.toLocalDate()) "今日" else "${m.sent.monthValue}月${m.sent.dayOfMonth}日${weekday(m.sent)}曜日")
            val unread = m.unread && m !in read
            val first = m.body.replace('\n', ' ').take(40)
            val row = if (style == Style.DESC) d.add(area, b, desc = "${m.from} about ${m.subject}, $first ${if (m.sent.toLocalDate() == now.toLocalDate()) "at" else "on"} ${day(m.sent)}, conversation ${if (unread) "unread" else "read"}", cls = "android.view.View", click = true)
            else d.add(area, b, desc = if (unread) "未読" else null, cls = "android.view.ViewGroup", click = true).also { r ->
                d.add(r, b, m.from, id = id("sender"))
                d.add(r, b, m.subject, id = id("subject"))
                if (!hints) d.add(r, b, first, id = id("preview"))
                d.add(r, b, day(m.sent), id = id("date"))
                // The star: a control inside the row that must never be taken for it.
                taps[d.add(r, Bounds(960, b.top, 1060, b.bottom), desc = "スターを付ける", id = id("star"), cls = "android.widget.ImageView", click = true)] = { error("star tapped") }
            }
            rowTaps += row
            taps[row] = { open = m; opened += m.subject; read += thread(m); scroll = 0; openedAt = shots }
        }
    }

    private fun mail(d: Draw, root: Int, m: FakeMail) {
        for ((i, l) in (if (hints) listOf("返信する", "削除", "その他") else listOf("アーカイブ", "削除", "その他")).withIndex()) taps[d.add(root, Bounds(600 + i * 150, 60, 740 + i * 150, 180), desc = l, cls = "android.widget.ImageButton", click = true)] = { error("$l tapped") }
        val area = d.add(root, Bounds(0, TOP, W, BOTTOM), id = id("message_scrollview"), cls = "android.widget.ScrollView", scroll = true)
        var y = TOP - scroll
        fun put(h: Int, f: (Bounds) -> Unit) { val b = Bounds(0, maxOf(y, TOP), W, minOf(y + h, BOTTOM)); if (b.bottom > b.top) f(b); y += h }
        put(120) { d.add(area, it, m.subject, id = id("subject")) }
        val msgs = if (style == Style.DESC) thread(m).reversed() else listOf(m)
        for (x in msgs) {
            put(80) { d.add(area, it, x.from, id = id("sender_name")) }
            put(60) { d.add(area, it, "${x.sent.monthValue}月${x.sent.dayOfMonth}日 ${x.sent.hour}:${"%02d".format(x.sent.minute)}", id = id("date")) }
            // The frame of the mail is there first, without any view for its text.
            if (shots - openedAt <= lateBody || opened.size <= emptyOpenings || x.subject in neverLoads) continue
            val from = y
            var inner = -1
            val web = if (nested) d.add(d.add(area, Bounds(0, maxOf(y, TOP), W, BOTTOM), cls = "android.webkit.WebView"), Bounds(0, y, W + 4, y + 1), cls = "android.webkit.WebView", scroll = true).also { inner = it }
                else if (style == Style.PLAIN) area else d.add(area, Bounds(0, TOP, W, BOTTOM), cls = "android.webkit.WebView")
            for (l in x.body.split('\n')) if (l.isBlank()) y += 40 else put(70 * (l.length / 28 + 1)) { b ->
                val link = "http" in l
                val n = d.add(web, b, l, cls = if (style == Style.PLAIN) "android.widget.TextView" else "android.view.View", click = link)
                if (link) taps[n] = { error("link tapped") }
            }.also { if (nested) y += 42 }
            if (inner >= 0) d.nodes[inner] = d.nodes[inner].copy(bounds = Bounds(0, from, W + 4, y + 1))
            if (x.clipped) put(100) { taps[d.add(area, it, "もっと見る", cls = "android.widget.Button", click = true)] = { error("show more tapped") } }
        }
        replyDraft?.let { t -> put(120) { d.add(area, it, t, id = id("quick_reply"), cls = "android.widget.EditText", edit = true, hint = "返信を入力") } }
        if (!hints) put(140) { taps[d.add(area, it, "返信", id = id("reply_button"), cls = "android.widget.Button", click = true)] = { error("reply tapped") } }
        reachable = maxOf(scroll, y + scroll - BOTTOM, 0)
        if (nested) d.nodes[area] = d.nodes[area].copy(scrollable = reachable > 0)
    }

    private fun calendar(d: Draw, root: Int) {
        bar(d, root)
        if (grid) { for (i in 1..28) d.add(root, Bounds((i % 7) * 150, TOP + i / 7 * 300, (i % 7) * 150 + 150, TOP + i / 7 * 300 + 300), "$i", click = true); return }
        val q = query
        val es = events.filter { q == null || "${it.title} ${it.place}".contains(q, ignoreCase = true) }.filter { q != null || pastEvents || LocalDate.parse(it.day) >= now.toLocalDate() }.sortedBy { it.day }
        if (es.isEmpty()) { d.add(root, Bounds(100, 900, 980, 1000), "予定はありません"); return }
        val area = d.add(root, Bounds(0, TOP, W, BOTTOM), id = id("agenda_events_list"), cls = "android.widget.ListView", scroll = true)
        var y = TOP - calScroll
        var last = ""
        fun put(h: Int, f: (Bounds) -> Unit) { val b = Bounds(0, maxOf(y, TOP), W, minOf(y + h, BOTTOM)); if (b.bottom > b.top) f(b); y += h }
        for (e in es) {
            val day = LocalDate.parse(e.day)
            if (e.day != last) put(100) { d.add(area, it, dayHeader(day), id = id("date")) }
            last = e.day
            put(180) { b ->
                val r = if (style == Style.DESC) d.add(area, b, desc = listOf(e.title, e.time, e.place).filter { it.isNotEmpty() }.joinToString(", "), cls = "android.view.View", click = true)
                else d.add(area, b, cls = "android.view.ViewGroup", click = true).also { r ->
                    d.add(r, b, e.title, id = id("title")); d.add(r, b, e.time, id = id("when")); if (e.place.isNotEmpty()) d.add(r, b, e.place, id = id("where"))
                }
                taps[r] = { error("event opened") }
            }
        }
        reachable = maxOf(calScroll, y + calScroll - BOTTOM, 0)
    }

    companion object {
        const val MAIL = "org.example.mail"
        const val CAL = "org.example.calendar"
        const val W = 1080; const val H = 2400; const val TOP = 200; const val BOTTOM = 2300; const val ROW = 240
        val NOW: LocalDateTime = LocalDateTime.parse("2026-12-16T09:30")
    }
}
