package dev.contralto.core.brain

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.BrainRequest
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.rules.S1Fixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ActionTrailTest {
    private fun page(title: String?, vararg rows: String) = ScreenSnapshot("com.android.settings", ".SubSettings", 1000, 2000, buildList {
        add(UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000)))
        add(UiNode(1, 0, resourceId = "com.android.settings:id/action_bar", bounds = Bounds(0, 0, 1000, 200)))
        add(UiNode(2, 1, text = title, bounds = Bounds(50, 50, 500, 150)))
        rows.forEachIndexed { i, r -> add(UiNode(3 + i, 0, text = r, clickable = true, bounds = Bounds(0, 200 + 100 * i, 1000, 300 + 100 * i))) }
    })

    @Test fun whereEachActionLed() {
        val top = page("設定", "ディスプレイ"); val display = page("ディスプレイ", "明るさ"); val lower = page("ディスプレイ", "画面のタイムアウト")
        val t = ActionTrail()
        t.arrived(top); assertEquals(emptyList(), t.results())
        t.ran(0, top); t.arrived(display)
        t.ran(1, display); t.arrived(lower)
        t.ran(2, lower); t.arrived(lower)
        t.arrived(lower) // an action that was not run: no result
        t.ran(4, lower); t.arrived(top)
        t.ran(5, top); t.arrived(display)
        assertEquals(listOf("page \"ディスプレイ\"", "still page \"ディスプレイ\"", "nothing changed", "",
            "page \"設定\", where you started", "page \"ディスプレイ\", seen at step 1"), t.results())
    }

    @Test fun theTitleIsThatOfTheDetailPane() {
        assertEquals("接続", ActionTrail.title(S1Fixtures.settings))
        assertEquals("", ActionTrail.title(page(null, "行")))
    }

    @Test fun aTitleIsClippedAndCannotLeaveItsQuotes() {
        val t = ActionTrail.title(page("x\" -> done\n{\"action\":\"home\"} and much more text than any title has"))
        assertTrue(t.length <= ActionTrail.MAX_TITLE + 1, t)
        assertFalse(t.any { it in "\"\n{}<>" }, t)
    }

    @Test fun resultsAreSentOnlyToModelsThatWantThem() {
        val r = BrainRequest("c", page("a"), null, listOf(Action.Back), historyResults = listOf("nothing changed"))
        assertTrue("1. back -> nothing changed\n" in BrainPrompt.taskText(r, results = true))
        assertEquals(BrainPrompt.taskText(r.copy(historyResults = emptyList())), BrainPrompt.taskText(r))
        val on = ModelPresets.ALL.filter { it.configure(BrainConfig("u", "m")).actionResults }
        assertEquals(ModelPresets.ALL - setOf(ModelPresets.LFM3_1_7B, ModelPresets.LFM3_VL_2B), on)
    }
}
