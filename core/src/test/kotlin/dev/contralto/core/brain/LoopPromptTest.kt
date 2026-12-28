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

    /** What was pressed is told in the grid the model works in, and a listed node can be held by its number. */
    @Test fun pointsAreInTheGridBothWays() {
        val s = ScreenSnapshot("com.example.files", null, 1080, 2400, listOf(UiNode(0, -1, text = "song.mp3", bounds = Bounds(600, 700, 966, 870))))
        assertEquals(Action.LongPress(783, 785), ActionParser.parse("""{"action":"long_press","id":0}""", s, true, true))
        val text = LoopPrompt.taskText(BrainRequest("消して", s, null, listOf(Action.LongPress(783, 785), Action.Tap(540, 1200), Action.Swipe(540, 2400, 540, 0))), null)
        assertTrue("long_press 725,327" in text && "tap 500,500" in text && "swipe 500,1000 -> 500,0" in text, text)
    }

    /** A floating "Paste" has no node; the bar under it must not get the tap. A row still does. */
    @Test fun aTapOverABarStaysAPoint() {
        val s = ScreenSnapshot("com.example.notes", null, 1000, 2000, listOf(
            UiNode(0, -1, className = "android.view.ViewGroup", clickable = true, bounds = Bounds(0, 0, 1000, 200)),
            UiNode(1, 0, contentDescription = "Save", clickable = true, bounds = Bounds(800, 0, 1000, 200)),
            UiNode(2, -1, clickable = true, bounds = Bounds(0, 200, 1000, 400)), UiNode(3, 2, text = "memo", bounds = Bounds(0, 200, 300, 400))))
        fun tap(x: Int, y: Int) = ActionParser.parse("""{"action":"tap","x":$x,"y":$y}""", s, true, true)
        assertEquals(Action.Tap(200, 100), tap(200, 50)); assertEquals(Action.ClickNode(1), tap(900, 50)); assertEquals(Action.ClickNode(2), tap(600, 150))
    }

    @Test fun aTapInTheEditorsPageStaysAPoint() {
        val s = ScreenSnapshot("com.example.notes", null, 1000, 2000, listOf(
            UiNode(0, -1, editable = true, clickable = true, bounds = Bounds(0, 200, 1000, 1800)), UiNode(1, -1, editable = true, clickable = true, bounds = Bounds(0, 0, 1000, 150))))
        fun tap(x: Int, y: Int) = ActionParser.parse("""{"action":"tap","x":$x,"y":$y}""", s, true, true)
        assertEquals(Action.Tap(200, 500), tap(200, 250)); assertEquals(Action.ClickNode(1), tap(200, 40))
    }

    /** Typing replaces a whole field, and of a long note the model saw only the beginning. */
    @Test fun addingKeepsAllOfTheOldText() {
        val old = "牛乳\n" + "x".repeat(3000)
        fun field(text: String?, hint: String? = null, more: List<UiNode> = emptyList()) = ScreenSnapshot("com.example.notes", null, 1000, 2000,
            listOf(UiNode(0, -1, text = "メモ", bounds = Bounds(0, 0, 1000, 90)), UiNode(1, -1, text = text, hintText = hint, editable = true, bounds = Bounds(0, 100, 1000, 900))) + more)
        fun type(s: ScreenSnapshot, rest: String) = ActionParser.parse("""{"action":"type_text",$rest}""", s, true, false)
        assertEquals(Action.TypeText(1, "卵\n$old"), type(field(old), """"id":1,"text":"卵\n","add":"start""""))
        assertEquals(Action.TypeText(1, "$old\n卵"), type(field(old), """"id":1,"text":"\n卵","add":"end""""))
        // The only field is meant; a hint is no text; without "add" it is as before.
        assertEquals(Action.TypeText(null, "卵$old"), type(field(old), """"id":null,"text":"卵","add":"start""""))
        assertEquals(Action.TypeText(1, "卵"), type(field("本文", "本文"), """"id":1,"text":"卵","add":"start""""))
        assertEquals(Action.TypeText(1, "卵"), type(field(old), """"id":1,"text":"卵","add":null"""))
        // Done already: not a second time.
        assertEquals(Action.TypeText(1, "Hello, World!\n$old"), type(field("Hello, World!\n$old"), """"id":1,"text":"Hello, World!\n","add":"start""""))
        // Never a guess that could wipe a text.
        val two = field(old, more = listOf(UiNode(2, -1, editable = true, bounds = Bounds(0, 1000, 1000, 1100))))
        for ((s, rest) in listOf(field(old) to """"id":0,"text":"卵","add":"start"""", two to """"text":"卵","add":"end"""", field(old) to """"id":1,"text":"卵","add":"middle""""))
            assertTrue((type(s, rest) as Action.Refuse).invalid, rest)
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
