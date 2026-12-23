package dev.contralto.core.brain

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.BrainRequest
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LoopPromptTest {
    private val cfg = BrainConfig(baseUrl = "", model = "", maxNodes = LoopPrompt.MAX_NODES)
    private fun page(texts: List<String>) = ScreenSnapshot("com.android.chrome", null, 1000, 2000,
        texts.mapIndexed { i, t -> UiNode(i, -1, text = t, bounds = Bounds(0, 10 * i, 1000, 10 * i + 9)) })
    private fun req(s: ScreenSnapshot) = BrainRequest("天気を調べて", s, null, emptyList())

    @Test fun aParagraphIsReadableAndAPageIsBounded() {
        val para = "あ".repeat(900)
        assertTrue(LoopPrompt.screenText(req(page(listOf(para))), cfg).contains(para))
        val long = LoopPrompt.screenText(req(page(List(60) { para })), cfg)
        assertTrue(long.length < LoopPrompt.SCREEN_CHARS + 60 * (LoopPrompt.SHORT_CHARS + 20), "${long.length}")
        assertTrue(long.contains("[59]"))
    }

    @Test fun thePlainPromptKnowsNothingOfThis() {
        val s = page(listOf("あ".repeat(900)))
        val plain = BrainConfig(baseUrl = "", model = "")
        assertEquals("Screen: com.android.chrome\nNodes:\n[0] ${"あ".repeat(40)}…\nNo screenshot; use the nodes only.", BrainPrompt.screenText(req(s), plain))
        assertEquals("Command: 天気を調べて\nHistory: (none)\nReply with the next action as one JSON object.", BrainPrompt.taskText(req(s).copy(stepsLeft = 2)))
        // Only when it takes over from a model that wrote some.
        val over = BrainPrompt.taskText(req(s).copy(notes = "found: 晴れ", asked = listOf("どこの？" to "東京")))
        assertTrue(over.contains("Notes so far: found: 晴れ\n") && over.contains("Asked the user: どこの？ Answer: 東京\n"))
    }

    @Test fun notesAnswersAndTheEndAreTold() {
        val t = LoopPrompt.taskText(req(page(emptyList())).copy(notes = "goal: 天気", asked = listOf("どこの？" to "東京"), stepsLeft = 3,
            history = listOf(Action.TypeText(1, "x".repeat(150))), historyNotes = listOf("NOT RUN: that text is already in the field")), "Sunday 2026-12-20 10:00")
        for (p in listOf("Now: Sunday 2026-12-20 10:00", "Your notes: goal: 天気", "The owner answered: 東京", "Only 3 more", "x".repeat(150), "already in the field", "Japanese"))
            assertTrue(t.contains(p), p)
        assertFalse(LoopPrompt.taskText(req(page(emptyList())), null).contains("more replies"))
    }

    @Test fun claimsAreReadFromTheReplyOrItsActions() {
        val a = LoopPrompt.parse("""{"notes":"n","actions":[{"action":"answer","text":"333","source":"screen","evidence":["高さ 333"]}]}""")
        assertEquals("n", a.notes); assertEquals(listOf("高さ 333"), a.evidence); assertFalse(a.general)
        val b = LoopPrompt.parse("""{"action":"click_node","id":3,"to":"田中さん","more":true}""")
        assertEquals("田中さん", b.to); assertTrue(b.more); assertNull(b.ask)
        assertTrue(LoopPrompt.parse("""{"action":"answer","text":"x","source":"general"}""").general)
        assertTrue(LoopPrompt.parse("""{"notes":"n","actions":[{"action":"wait"}]}""").wait); assertFalse(a.wait)
        assertEquals("どちら？", LoopPrompt.parse("""{"actions":[{"action":"ask","question":"どちら？"}]}""").ask)
        assertNull(LoopPrompt.parse("""{"actions":[{"action":"back"},{"action":"ask","question":"どちら？"}]}""").ask)
        assertEquals(dev.contralto.core.LoopReply(), LoopPrompt.parse("not json"))
    }
}
