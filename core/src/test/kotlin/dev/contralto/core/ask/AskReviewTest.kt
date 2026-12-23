package dev.contralto.core.ask

import dev.contralto.core.i18n.Lang
import dev.contralto.core.safety.DefaultSafetyPolicy
import kotlinx.coroutines.test.runTest
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The findings of the safety review (2026-12-20): state left in the apps, failing taps and scrolls, drafts, dates and zones. */
class AskReviewTest {
    private val now = FakePhone.NOW // Wed 2026-12-16 09:30
    private val none = """{"tool":"answer","args":{"none":true}}"""
    private fun events(w: String? = null, q: String? = null) = """{"tool":"find_events","args":{${listOfNotNull(w?.let { "\"when\":\"$it\"" }, q?.let { "\"query\":\"$it\"" }).joinToString(",")}}}"""
    private fun list(vararg ids: String) = """{"tool":"answer","args":{"source":[${ids.joinToString(",") { "\"$it\"" }}],"field":"list"}}"""

    private val days = (16..31).map { FakeEvent("作業$it", "2026-12-$it", "13:00〜14:00") } + (1..20).map { FakeEvent("年始$it", "2027-01-%02d".format(it), "9:00〜10:00") }

    private class Run(val r: AskResult, val sent: List<String>)

    private suspend fun ask(p: FakePhone, q: String, vararg replies: String, lang: Lang = Lang.JA): Run {
        val sent = ArrayList<String>()
        var i = 0
        val front = Front()
        val model = AskModel { ms -> sent += ms.last().content; replies.getOrElse(i++) { none } }
        val cal = ScreenCalendarSource(ReadGate(p, DefaultSafetyPolicy(), FakePhone.CAL, true, front) { now }) { now }
        return Run(AskLoop(model, null, cal, lang, now, { null }, p::checkStop).run(q), sent)
    }

    @Test fun f01_calendarLeftScrolledForward() = runTest {
        val p = FakePhone(emptyList(), days).apply { front = FakePhone.CAL; calScroll = 4000 }
        val x = ask(p, "明日の予定は？", events("明日"), list("e1"))
        assertTrue("作業17" in x.r.speech, x.r.speech)
    }

    @Test fun f09_aFailedScrollIsNotTheEndOfTheCalendar() = runTest {
        val p = FakePhone(emptyList(), days).apply { failScrolls = true }
        val x = ask(p, "12月30日の予定は？", events("12月30日"), none)
        assertTrue("最後までは読めていません" in x.r.speech, x.r.speech)
    }

    @Test fun twoCalendarQuestionsInARow() = runTest {
        val p = FakePhone(emptyList(), days)
        assertTrue("作業30" in ask(p, "12月30日の予定は？", events("12月30日"), list("e1")).r.speech)
        val x = ask(p, "明日の予定は？", events("明日"), list("e1"))
        assertTrue("作業17" in x.r.speech && "最後までは" !in x.r.speech, x.r.speech)
        val none = ask(p, "12月16日の歯医者は？", events("12月16日", "歯医者"), none, none)
        assertEquals(AskEnd.NOTHING, none.r.end)
        assertFalse("最後までは" in none.r.speech, none.r.speech)
    }

    @Test fun f10_aHeaderThatIsNotUnderstoodEndsTheDayBefore() = runTest {
        val p = FakePhone(emptyList(), days.take(4)).apply { dayHeader = { if (it.dayOfMonth == 18) "冬の特別日 §" else "${it.monthValue}月${it.dayOfMonth}日" } }
        val x = ask(p, "明日の予定は？", events("明日"), list("e1"))
        assertFalse("作業18" in x.sent.joinToString(), x.sent.last())
        assertTrue("作業17" in x.r.speech && "日付の見えない" in x.r.speech, x.r.speech)
    }

    @Test fun f10_pastHeadersStayInThePast() = runTest {
        val past = listOf(FakeEvent("秋祭り", "2026-09-20", "10:00〜12:00"), FakeEvent("健診", "2026-10-01", "9:00〜10:00"))
        for (h in listOf<(LocalDate) -> String>({ "${it.monthValue}月${it.dayOfMonth}日(${"月火水木金土日"[it.dayOfWeek.value - 1]})" }, { "${it.monthValue}月${it.dayOfMonth}日" })) {
            val p = FakePhone(emptyList(), past + days).apply { pastEvents = true; dayHeader = h }
            val e = AskScreens.events(p.apply { front = FakePhone.CAL }.snapshot(), now)
            assertEquals(LocalDate.parse("2026-09-20"), e.first { it.title == "秋祭り" }.day)
        }
    }

    @Test fun later_theDefaultLimitIsSaid() = runTest {
        val far = (16..31).map { FakeEvent("作業$it", "2026-12-$it", "13:00〜14:00") } + (1..28).map { FakeEvent("年始$it", "2027-01-%02d".format(it), "9:00〜10:00") } + FakeEvent("花見", "2027-04-02", "12:00〜15:00")
        val p = FakePhone(emptyList(), far)
        val x = ask(p, "予定を教えて", events(), list("e1", "e2"))
        assertTrue("31日先まで" in x.r.speech, x.r.speech)
    }

    // ---- 2, 6, 8: the search

    private fun shot(name: String) = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        .decodeFromString<dev.contralto.core.ScreenSnapshot>(java.io.File("src/test/resources/mailshots/$name.json").readText())

    private val NAMES = setOf("青木 リサ", "Maple Books", "みなと図書館", "佐野 航", "町内会 事務局")

    /** The layout of Gmail's inbox as recorded on a Fold6 (2026-12-20) with every text masked on the phone; the texts are invented. */
    @Test fun gmailsSearchBarIsNoOpenSearch() {
        val s = shot("gmail-inbox")
        assertEquals(false, AskScreens.searchShown(s))
        assertEquals(null, AskScreens.searchField(s))
        assertTrue(AskScreens.searchButton(s)!!.resourceId!!.endsWith("/open_search"))
        assertTrue(AskScreens.mainArea(s)!!.resourceId!!.endsWith("/thread_list_view"))
        val rows = ScreenLines.of(s).filter { it.kind == ScreenLine.Kind.ROW && it.parts.size > 2 }
        assertEquals(listOf("青木 リサ", "Maple Books", "みなと図書館", "佐野 航", "町内会 事務局"), rows.map { r -> r.parts.first { it in NAMES } })
        assertTrue("会場の下見について" in rows[0].parts && "下見は1月8日(金) 10時からでお願いします。" in rows[0].parts, rows[0].text)
        // With the query of the results in it, the same bar is an open search.
        val q = s.copy(nodes = s.nodes.map { if (it.resourceId?.contains("open_search") == true && it.text != null) it.copy(text = "下見") else it })
        assertEquals(true, AskScreens.searchShown(q))
    }

    @Test fun f05_aFieldForPeopleIsNoSearch() = runTest {
        fun field(hint: String, id: String) = dev.contralto.core.UiNode(1, 0, null, null, hint, "x:id/$id", "android.widget.EditText", dev.contralto.core.Bounds(0, 0, 900, 100), editable = true)
        assertTrue(AskScreens.isSearchField(field("メールを検索", "open_search_view_edit_text")))
        for ((h, i) in listOf("連絡先を検索" to "x", "Search people" to "x", "Search" to "to_recipients", "返信" to "reply")) assertFalse(AskScreens.isSearchField(field(h, i)), h)
    }

    @Test fun f07_f08_namesOfTheQuestion() {
        fun ja(q: String) = AskPeople.named(q, Lang.JA).toList()
        assertEquals(listOf("田中"), ja("青葉商事の田中さんとの打ち合わせ、いつ？"), "the person, not only the company")
        assertEquals(listOf("北極商会"), ja("北極商会との会議は何時？"))
        for (q in listOf("取引先との打ち合わせ、いつ？", "歯医者さんの予約は？", "明日の会議は何時から？", "試食会のメール、誰から？", "お母さんからのメールある？")) assertEquals(emptyList(), ja(q), q)
        assertEquals(setOf("arctic", "trading"), AskPeople.named("When is the meeting with Arctic Trading?", Lang.EN))
        assertEquals(emptySet(), AskPeople.named("What do I have with my dentist on Friday?", Lang.EN))
        assertEquals(setOf("李娜"), AskPeople.named("和李娜的会议是什么时候？", Lang.ZH))
    }

    @Test fun f10_thePhonesOwnZoneCounts() {
        val ny = java.time.ZoneId.of("America/New_York")
        val sent = java.time.LocalDateTime.parse("2026-12-14T10:00")
        val span = ValueFinder.resolve("January 14 at 14:00 JST", sent, ny)!!
        assertEquals("2027-01-14T00:00", span.start.toString())
        assertFalse(ValueFinder.resolve("January 14 at 14:00 EST", sent, ny)!!.zoned)
        assertTrue("your phone's time" in AskSpeech.of(Lang.EN, now.toLocalDate(), ny).homeTime(span.start))
        assertTrue("America/New_York" in AskPrompt.first("x", now, ny) && "Japan time" in AskPrompt.first("x", now))
        // The zone stands elsewhere in the mail: not converted, and said.
        assertTrue(ValueFinder.zoneUnclear("January 14 at 14:00", sent, listOf("All times are Pacific Time.")))
        assertFalse(ValueFinder.zoneUnclear("1月14日 14:00", sent, listOf("時刻は日本時間です。")))
        assertFalse(ValueFinder.zoneUnclear("1月14日 14:00", sent, listOf("Pacific Tradingの件です。")))
    }

    @Test fun recordedMails() {
        fun texts(n: String) = ScreenLines.of(shot(n)).filter { it.kind == ScreenLine.Kind.TEXT }.joinToString("\n") { it.text }
        assertTrue("12月27日" !in texts("ids-re-0.3"), "only the header is there")
        assertTrue("12月27日" in texts("ids-re-2.0"), texts("ids-re-2.0"))
        assertEquals("message_scrollview", AskScreens.mainArea(shot("ids-long-2.0"))!!.resourceId!!.substringAfter("/"))
    }
}
