package dev.contralto.core.ask

import dev.contralto.core.i18n.Lang
import dev.contralto.core.safety.DefaultSafetyPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The loop with a scripted model on the simulated phone: sources, allow-list, checks and spoken answers. */
class AskLoopTest {
    private val now = FakePhone.NOW
    private val taku = FakeEvent("前田 拓 校了の打ち合わせ", "2026-12-21", "13:00〜14:00")
    private val jun = FakeEvent("前田 純 輸送計画の打ち合わせ", "2026-12-22", "10:00〜11:00")
    private val look = """{"tool":"look_in_mail","args":{}}"""
    private val none = """{"tool":"answer","args":{"none":true}}"""

    /** The mail with a fixed end. */
    private class Mails(private val end: AskEnd, private val text: String = "メールの答え。") : MailReader {
        val asked = ArrayList<String>()
        override suspend fun answer(question: String): AskResult { asked += question; return finish(text, end) }
        override fun finish(text: String, end: AskEnd) = AskResult(text + "（既読）", end, 2, 5, 1, listOf("from mail"))
    }

    private class Script(private val replies: List<String>) : AskModel {
        val seen = ArrayList<List<AskMessage>>()
        override suspend fun reply(messages: List<AskMessage>): String { seen += messages; return replies.getOrElse(seen.size - 1) { """{"tool":"answer","args":{"none":true}}""" } }
        fun last() = seen.last().last().content
    }

    private fun calSource(p: FakePhone) = ScreenCalendarSource(ReadGate(p, DefaultSafetyPolicy(), FakePhone.CAL, true) { now }) { now }

    private suspend fun run(p: FakePhone, q: String, vararg replies: String, lang: Lang = Lang.JA, owner: suspend (String) -> String? = { null }, mail: MailReader? = null): Pair<AskResult, Script> {
        val m = Script(replies.toList())
        return AskLoop(m, mail, calSource(p), lang, now, owner, p::checkStop).run(q) to m
    }

    @Test fun stopAndAnotherAppEndTheWaitForTheServer() = runTest {
        for (reason in listOf(CancellationException("stop"), SourceException(Trouble.SCREEN_CHANGED))) {
            val never = CompletableDeferred<String>()
            var cancelled = false
            var looks = 0
            val m = WatchedModel({ try { never.await() } catch (e: CancellationException) { cancelled = true; throw e } }, 400) { first -> if (!first && ++looks == 2) throw reason }
            val t0 = testScheduler.currentTime
            val e = runCatching { m.reply(emptyList()) }.exceptionOrNull()
            assertEquals(reason::class, assertNotNull(e)::class)
            assertTrue(cancelled)
            assertEquals(800, testScheduler.currentTime - t0)
        }
        val r = AskLoop({ throw SourceException(Trouble.SCREEN_CHANGED) }, null, null, Lang.JA, now, { null }).run("試食会、いつ？")
        assertEquals(AskEnd.TROUBLE, r.end)
        assertTrue("画面が変わった" in r.speech, r.speech)
    }

    @Test fun calendarQuestions() = runTest {
        val es = listOf(FakeEvent("朝会", "2026-12-16", "10:00〜10:15"), FakeEvent("歯医者", "2026-12-17", "17:00〜17:30", "みどり歯科"), FakeEvent("定例MTG", "2026-12-17", "9:00〜9:30"), FakeEvent("帰省", "2026-12-29", "終日")) +
            (18..28).map { FakeEvent("作業$it", "2026-12-$it", "13:00〜14:00") }
        for (style in FakePhone.Style.entries) {
            val p = FakePhone(emptyList(), es, style)
            val (r, m) = run(p, "明日の予定は？", """{"tool":"find_events","args":{"when":"明日"}}""", """{"tool":"answer","args":{"source":["e1","e2"],"field":"list"}}""")
            assertTrue("歯医者" in r.speech && "定例MTG" in r.speech && "朝会" !in r.speech, "$style ${r.speech}")
            assertTrue("2 entries" in m.last(), m.last())
            val (w, _) = run(FakePhone(emptyList(), es, style), "打ち合わせは何時から？", """{"tool":"find_events","args":{"query":"打ち合わせ"}}""", """{"tool":"answer","args":{"source":"e1","field":"time"}}""")
            assertTrue("定例MTG" in w.speech && "9時から9時30分" in w.speech, "$style ${w.speech}")
            assertFalse("ClickNode" in p.actions, "entries are not opened")
        }
    }

    @Test fun aCalendarGridIsNotGuessed() = runTest {
        val (r, _) = run(FakePhone(emptyList(), listOf(FakeEvent("x", "2026-12-17", "9:00")), grid = true), "明日の予定は？", """{"tool":"find_events","args":{"when":"明日"}}""")
        assertTrue("一覧の表示ではない" in r.speech, r.speech)
    }

    @Test fun badDatesRepeatsAndBrokenJson() = runTest {
        val bad = """{"tool":"find_events","args":{"when":"第3月曜"}}"""
        val (r, _) = run(FakePhone(emptyList(), listOf(FakeEvent("x", "2026-12-17", "9:00"))), "第3月曜の予定は？", bad, "no json", bad, bad)
        assertEquals(listOf("date", "format", "repeat"), r.held)
        assertEquals(AskEnd.GAVE_UP, r.end)
        val (limit, _) = AskLoop({ """{"tool":"x${Math.random()}","args":{}}""" }, null, null, Lang.JA, now, { null }).run("予定は？") to 0
        assertEquals(AskLoop.MAX_STEPS, limit.steps)
        val failed = AskLoop({ throw AskModelException("http 500") }, null, null, Lang.JA, now, { null }).run("予定は？")
        assertEquals(AskEnd.MODEL_FAILED, failed.end)
    }

    @Test fun theMailIsAskedOnceAndItsAnswerIsTheEnd() = runTest {
        val m = Mails(AskEnd.ANSWERED)
        val (r, s) = run(FakePhone(emptyList()), "前田さんとの打ち合わせ、いつ？", look, mail = m)
        assertEquals("メールの答え。（既読）", r.speech)
        assertEquals(listOf("前田さんとの打ち合わせ、いつ?"), m.asked)
        assertEquals(listOf(3, 1, listOf("from mail")), listOf(r.steps, s.seen.size, r.held))
        // Named in the question: no other model call decides that.
        val direct = run(FakePhone(emptyList()), "前田さんのメール、いつ来た？", mail = Mails(AskEnd.ANSWERED))
        assertEquals(0, direct.second.seen.size)
        assertEquals(AskEnd.TROUBLE, run(FakePhone(emptyList()), "前田さんとの打ち合わせ、いつ？", look, mail = Mails(AskEnd.TROUBLE)).first.end)
    }

    @Test fun nothingInTheMailGoesOnToTheCalendarAndTheOtherWayRound() = runTest {
        val found = run(FakePhone(emptyList(), listOf(taku)), "前田さんとの打ち合わせ、いつ？", look, """{"tool":"find_events","args":{"query":"前田 打ち合わせ"}}""", """{"tool":"answer","args":{"source":"e1","field":"time"}}""", mail = Mails(AskEnd.NOTHING))
        assertTrue("13時から14時" in found.first.speech && "既読" in found.first.speech, found.first.speech)
        val m = Mails(AskEnd.NOTHING)
        val (r, _) = run(FakePhone(emptyList(), listOf(FakeEvent("歯医者", "2026-12-18", "17:00〜17:30"))), "北極商会との打ち合わせ、いつ？", """{"tool":"find_events","args":{"query":"北極商会 打ち合わせ"}}""", none, look, mail = m)
        assertEquals(AskEnd.NOTHING, r.end)
        assertTrue("メールとカレンダーを探しましたが、見つかりませんでした" in r.speech, r.speech)
        assertEquals(1, m.asked.size)
        assertTrue("none" in r.held)
    }

    @Test fun twoEntriesThatFitMustBeAsked() = runTest {
        var asked = ""
        val (r, _) = run(FakePhone(emptyList(), listOf(taku, jun)), "前田さんとの打ち合わせ、いつ？", """{"tool":"find_events","args":{"query":"前田 打ち合わせ"}}""", """{"tool":"answer","args":{"source":"e1","field":"time"}}""",
            """{"tool":"ask_user","args":{"ids":["e1","e2"]}}""", """{"tool":"answer","args":{"source":"e2","field":"time"}}""", owner = { asked = it; "輸送計画のほう" })
        assertTrue("ambiguous" in r.held)
        assertTrue("校了" in asked && "輸送計画" in asked, asked)
        assertTrue("12月22日" in r.speech, r.speech)
        val (other, _) = run(FakePhone(emptyList(), listOf(jun)), "北極さんとの打ち合わせ、いつ？", """{"tool":"find_events","args":{"query":"打ち合わせ"}}""", *Array(2) { """{"tool":"answer","args":{"source":"e1","field":"time"}}""" })
        assertTrue(other.end == AskEnd.NOTHING && "somebody else" in other.held, other.speech)
    }
}
