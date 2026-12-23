package dev.contralto.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ContractsTest {
    private val screen = ScreenSnapshot("p", "a", 100, 100, emptyList())

    @Test fun plainRequestsCarryNoGoalState() {
        val r = BrainRequest("x", screen, null, emptyList())
        assertNull(r.overall)
        assertTrue(r.memory.isEmpty() && r.toRemember.isEmpty())
        assertTrue(BrainResult(Action.Back, "", latencyMs = 1).remember.isEmpty())
    }

    @Test fun goalsAndMemory() {
        val plan = TaskPlan(listOf(Goal("設定", "端末情報でモデル名を読む", listOf("model")), Goal("Chrome", "アドレス欄に{model}を入力")), "", 5)
        assertEquals(listOf("model"), plan.goals[0].remember)
        assertTrue(plan.goals[1].remember.isEmpty())
        val req = BrainRequest("アドレス欄にSM-F956Qを入力", screen, null, emptyList(), overall = "c", memory = mapOf("model" to "SM-F956Q"))
        assertEquals("SM-F956Q", req.memory["model"])
        assertEquals(PlanRequest("c"), PlanRequest("c", emptyList(), emptyList(), null))
    }
}
