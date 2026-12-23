package dev.contralto.core.brain

import dev.contralto.core.Action
import dev.contralto.core.BrainRequest
import dev.contralto.core.Goal
import dev.contralto.core.PlanRequest
import dev.contralto.core.ScreenSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlanPromptTest {
    @Test fun parsesGoalsWithAppsAndNamesToRemember() {
        val raw = """<think>x</think>```json
{"plan":[{"app":"設定","goal":"端末情報でモデル名を読む","remember":["model"]},
 {"app":null,"goal":"   "},
 {"app":"Chrome","goal":"アドレス欄に{model}を入力する（確定しない）","remember":[]},
 {"app":"null","goal":"結果を言う"}]}
```"""
        assertEquals(listOf(
            Goal("設定", "端末情報でモデル名を読む", listOf("model")),
            Goal("Chrome", "アドレス欄に{model}を入力する（確定しない）"),
            Goal(null, "結果を言う"),
        ), PlanPrompt.parse(raw))
        assertTrue(PlanPrompt.parse("no plan").isEmpty())
        // Seen on the AI server: the final brace missing.
        assertEquals(2, PlanPrompt.parse("""{"plan":[{"app":"時計","goal":"a","remember":["t"]},{"app":"Chrome","goal":"b {t}","remember":[]}]""").size)
        assertEquals(PlanPrompt.MAX_GOALS, PlanPrompt.parse("""{"plan":[${(1..9).joinToString(",") { "{\"goal\":\"g$it\"}" }}]}""").size)
    }

    @Test fun rePlanMessageSaysWhatIsDoneAndWhatFailed() {
        val u = PlanPrompt.user(PlanRequest("c", listOf("a"), listOf("model"), "it did not read model"))
        assertTrue(u.contains("Already done:\n1. a"))
        assertTrue(u.contains("Already remembered: model"))
        assertTrue(u.contains("The last goal failed: it did not read model"))
        assertEquals("Command: c", PlanPrompt.user(PlanRequest("c")))
    }

    @Test fun rememberIsReadFromTheReplyOrItsFirstAction() {
        assertEquals(mapOf("model" to "SM-F956Q"), ActionParser.parseRemember("""{"action":"done","remember":{"model":" SM-F956Q "}}"""))
        assertEquals(mapOf("n" to "42"), ActionParser.parseRemember("""{"actions":[{"action":"done","remember":{"n":42}}]}"""))
        assertTrue(ActionParser.parseRemember("""{"action":"back"}""").isEmpty())
        assertEquals(ActionParser.MAX_VALUE, ActionParser.parseRemember("""{"remember":{"t":"${"x".repeat(500)}"}}""").getValue("t").length)
    }

    @Test fun goalRequestsShowTheGoalTheCommandAndTheNotes() {
        val s = ScreenSnapshot("p", "a", 100, 100, emptyList())
        val plain = BrainPrompt.taskText(BrainRequest("戻って", s, null, emptyList()))
        assertTrue(plain.startsWith("Command: 戻って\n"))
        val g = BrainPrompt.taskText(BrainRequest("アドレス欄にXを入力", s, null, listOf(Action.Back), overall = "全体",
            memory = mapOf("model" to "X"), toRemember = listOf("date")))
        assertTrue(g.contains("Whole command (context): 全体\nCurrent goal: アドレス欄にXを入力\n"), g)
        assertTrue(g.contains("Notes from earlier goals: model=\"X\""), g)
        assertTrue(g.contains("{\"action\":\"done\",\"remember\":{\"date\":\"<value>\"}}"), g)
    }
}
