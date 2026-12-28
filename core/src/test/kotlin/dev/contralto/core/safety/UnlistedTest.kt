package dev.contralto.core.safety

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UnlistedTest {
    private val s = ScreenSnapshot("com.example.app", null, 1000, 2000, listOf(
        UiNode(0, -1, clickable = true, bounds = Bounds(0, 0, 1000, 2000)),
        UiNode(1, 0, text = "Delete", clickable = true, bounds = Bounds(800, 100, 950, 200)),
        UiNode(2, 0, bounds = Bounds(0, 1000, 1000, 1100)),
    ))

    @Test fun onlyWhatIsListedIsKnown() {
        assertFalse(Unlisted.at(Action.Tap(900, 150), s))
        assertTrue(Unlisted.at(Action.Tap(100, 150), s))
        assertTrue(Unlisted.at(Action.LongPress(500, 1050), s)) // a bare container says nothing
        assertFalse(Unlisted.at(Action.ClickNode(1), s))
    }

    @Test fun commandsThatNeedKnowing() {
        for (c in listOf("3時の予定を削除して", "Delete the three recipes", "これを買って", "Remove the last expense", "删除这条", "book a table"))
            assertTrue(Unlisted.risky(c), c)
        for (c in listOf("丸を描いて", "Create a new drawing", "Paste the text into the note", "地図を開いて", "open the notebook"))
            assertFalse(Unlisted.risky(c), c)
    }
}
