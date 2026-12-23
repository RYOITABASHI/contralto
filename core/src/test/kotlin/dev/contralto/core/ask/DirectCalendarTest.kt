package dev.contralto.core.ask

import kotlinx.coroutines.test.runTest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Invented entries only. */
class DirectCalendarTest {
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val d21 = LocalDate.parse("2026-12-21")
    private fun ms(t: String) = LocalDateTime.parse(t).atZone(tokyo).toInstant().toEpochMilli()
    private fun utc(d: String) = LocalDate.parse(d).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    private fun timed(title: String, a: String, b: String, place: String = "") = CalendarEntry(title, ms(a), ms(b), false, place)
    private fun source(vararg e: CalendarEntry, complete: Boolean = true) = DirectCalendarSource(tokyo, "終日") { _, _ -> CalendarEntries(e.toList(), complete) }
    private suspend fun day(s: CalendarSource, d: LocalDate = d21) = s.find(emptyList(), d, d) { false }

    @Test fun oneDay() = runTest {
        val r = day(source(
            timed("ヨガ", "2026-12-21T18:30", "2026-12-21T19:30"), timed("朝会", "2026-12-21T09:00", "2026-12-21T09:15", "会議室A"),
            timed("前の日", "2026-12-20T09:00", "2026-12-20T10:00"), timed("次の日", "2026-12-22T00:00", "2026-12-22T01:00"),
            CalendarEntry("大掃除", utc("2026-12-21"), utc("2026-12-22"), true), CalendarEntry("前日終日", utc("2026-12-20"), utc("2026-12-21"), true),
        ))
        assertEquals(setOf("朝会 9:00-9:15", "大掃除 終日", "ヨガ 18:30-19:30"), r.events.map { "${it.title} ${it.time}" }.toSet())
        assertEquals(3, r.events.size)
        assertEquals("会議室A", r.events.single { it.title == "朝会" }.place)
        assertTrue(r.reachedEnd && !r.limited)
    }

    @Test fun overMidnightAndSeveralDays() = runTest {
        val s = source(
            timed("夜行バス", "2026-12-20T22:00", "2026-12-21T06:10"), timed("出張", "2026-12-20T09:00", "2026-12-23T17:00"),
            timed("深夜まで", "2026-12-20T20:00", "2026-12-21T00:00"),
        )
        assertEquals(setOf("出張 終日", "夜行バス 0:00-6:10"), day(s).events.map { "${it.title} ${it.time}" }.toSet())
        // Asked for by name: once, with its days.
        val named = s.find(listOf("出張"), LocalDate.parse("2026-12-19"), null) { false }
        assertEquals(listOf("2026-12-20" to "12/20 9:00 - 12/23 17:00"), named.events.filter { it.title == "出張" }.map { it.day.toString() to it.time })
        assertTrue(named.limited)
    }

    @Test fun notReadableIsNotEmpty() = runTest {
        assertFailsWith<SourceException> { day(DirectCalendarSource(tokyo, "終日") { _, _ -> null }) }
        assertEquals(false, day(source(complete = false)).reachedEnd)
    }

    @Test fun spokenInOrderOfTheClock() = runTest {
        val now = LocalDateTime.parse("2026-12-20T09:30")
        val replies = ArrayDeque(listOf("""{"tool":"find_events","args":{"when":"明日"}}""", """{"tool":"answer","args":{"source":["e1","e2"],"field":"list"}}"""))
        val model = object : AskModel { override suspend fun reply(messages: List<AskMessage>) = replies.removeFirst() }
        val s = source(timed("定例", "2026-12-21T13:00", "2026-12-21T14:00"), timed("朝会", "2026-12-21T09:00", "2026-12-21T09:15"))
        val r = AskLoop(model, null, s, dev.contralto.core.i18n.Lang.JA, now, askOwner = { null }).run("明日の予定は？")
        assertEquals(AskEnd.ANSWERED, r.end, r.speech)
        assertTrue(r.speech.indexOf("朝会") in 0 until r.speech.indexOf("定例"), r.speech)
    }

    private class Mails : MailReader {
        var looked = 0
        override suspend fun answer(question: String): AskResult { looked++; return finish("", AskEnd.NOTHING) }
        override fun finish(text: String, end: AskEnd) = AskResult(text, end, 0, 0, 0, emptyList())
    }
    private suspend fun asked(q: String, s: CalendarSource, mails: Mails, event: String, lang: dev.contralto.core.i18n.Lang = dev.contralto.core.i18n.Lang.JA): AskResult {
        val replies = ArrayDeque(listOf("""{"tool":"find_events","args":$event}""", """{"tool":"look_in_mail","args":{}}""") + List(4) { """{"tool":"answer","args":{"none":true}}""" })
        val model = object : AskModel { override suspend fun reply(messages: List<AskMessage>) = replies.removeFirst() }
        return AskLoop(model, mails, s, lang, LocalDateTime.parse("2026-12-20T09:30"), askOwner = { null }).run(q)
    }

    @Test fun aFreeDayIsSaidWithoutOpeningTheMail() = runTest {
        for ((q, e) in listOf("明日の予定は？" to """{"when":"明日"}""", "明日の予定を教えて" to """{"when":"明日"}""", "12月21日のスケジュールは？" to """{"when":"12月21日"}""")) {
            val m = Mails()
            val r = asked(q, source(timed("別の日", "2026-12-23T09:00", "2026-12-23T10:00")), m, e)
            assertEquals(0, m.looked, q)
            assertEquals(AskEnd.NOTHING, r.end, q)
            assertTrue("12月21日" in r.speech && "予定はありません" in r.speech, r.speech)
        }
        val en = Mails()
        assertTrue("nothing" in asked("What is on my calendar tomorrow?", source(), en, """{"when":"tomorrow"}""", dev.contralto.core.i18n.Lang.EN).speech)
        assertEquals(0, en.looked)
    }

    @Test fun otherQuestionsStillGoOnToTheMail() = runTest {
        val m = Mails()
        // A person is named, although the model left the name out.
        asked("明日の高木さんとの予定は？", source(), m, """{"when":"明日"}""")
        assertEquals(1, m.looked)
        // A calendar that is not up to date says nothing about a free day.
        val old = Mails()
        asked("明日の予定は？", source(complete = false), old, """{"when":"明日"}""")
        assertEquals(1, old.looked)
    }

    @Test fun theOwnerMayGoOnUntilAnAppIsOpened() {
        val f = Front(setOf(""), follows = true)
        f.check("a"); f.check("b")
        f.put("mail")
        assertFailsWith<SourceException> { f.check("b") }
        val strict = Front(setOf(""))
        strict.check("a")
        assertFailsWith<SourceException> { strict.check("b") }
    }
}
