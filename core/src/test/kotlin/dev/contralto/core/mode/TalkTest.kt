package dev.contralto.core.mode

import dev.contralto.core.Action
import dev.contralto.core.i18n.Lang
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TalkTest {
    @Test fun keepsTheLastFewForAWhile() {
        var now = 1_000L
        val t = Talk { now }
        assertTrue(t.recent().isEmpty())
        for (i in 1..4) t.add(Exchange("c$i", "a$i"))
        assertEquals(listOf("c2", "c3", "c4"), t.recent().map { it.command })
        now += Talk.KEEP_MS
        assertEquals(3, t.recent().size)
        now += 1
        assertTrue(t.recent().isEmpty())
        t.add(Exchange("x".repeat(900), "y".repeat(900)))
        assertEquals(listOf(Talk.MAX_CHARS, Talk.MAX_CHARS), t.recent().single().let { listOf(it.command.length, it.said.length) })
        t.clear()
        assertTrue(t.recent().isEmpty())
    }

    @Test fun knowsWordsThatNeedTheTalkBefore() {
        for (c in listOf("それを英語で言って", "じゃあ明日は？", "大阪は？", "もう一回やって", "Open it", "And tomorrow?", "What about Osaka?", "Say that in Japanese", "那明天呢？", "再说一遍"))
            assertTrue(Talk.refers(c), c)
        for (c in listOf("Wi-Fiを開いて", "電卓で12かける3を計算して", "東京の天気を教えて", "Open the settings", "Search for a quiet cafe", "Is 2100 a leap year?", "打开设置"))
            assertFalse(Talk.refers(c), c)
    }

    @Test fun progressIsRareAndSaysWhatChanged() {
        val p = Progress()
        val open = Action.LaunchApp("com.x")
        assertNull(p.next(open, 6_999))
        assertEquals(Progress.Kind.OPENING, p.next(open, 7_000))
        assertNull(p.next(open, 7_000))
        assertEquals(Progress.Kind.SEARCHING, p.next(Action.OpenUrl("https://www.google.com/search?q=a"), 7_000))
        assertEquals(Progress.Kind.PAGE, p.next(Action.OpenUrl("https://example.com/a"), 7_000))
        assertEquals(Progress.Kind.WORKING, p.next(Action.Back, 7_000))
        assertNull(p.next(Action.Back, 14_000))
        assertEquals(Progress.Kind.WORKING, p.next(Action.Back, 21_000))
        assertEquals(Progress.Kind.TYPING, p.next(Action.TypeText(1, "secret"), 7_000))
        assertNull(p.next(open, 60_000)) // enough for one command
    }

    @Test fun progressHasWordsInEveryLanguage() {
        for (l in Lang.values()) for (k in Progress.Kind.values()) assertTrue(Progress.words(k, null, l).isNotBlank())
        assertEquals("Chromeを開いています", Progress.words(Progress.Kind.OPENING, "Chrome", Lang.JA))
    }
}

class TalkPromptTest {
    private val screen = dev.contralto.core.ScreenSnapshot("com.x", null, 100, 200, emptyList())
    private fun req(c: String, seen: Set<String> = emptySet()) = dev.contralto.core.BrainRequest(c, screen, null, emptyList(), earlier = listOf(Exchange("塔の高さは？", "108メートル", seen)))

    @Test fun theStrongModelIsToldAlwaysTheSmallOneOnlyWhenNeeded() {
        val b = dev.contralto.core.brain.BrainPrompt; val l = dev.contralto.core.brain.LoopPrompt
        assertTrue("108メートル" in l.taskText(req("天気を教えて"), null))
        assertTrue("108メートル" in b.taskText(req("それを英語で")))
        val plain = req("天気を教えて")
        assertEquals(b.taskText(plain.copy(earlier = emptyList())), b.taskText(plain))
    }
}
