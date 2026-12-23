package dev.contralto.core.brain

import dev.contralto.core.Bounds
import dev.contralto.core.BrainRequest
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BrainPromptTest {
    private val cfg = BrainConfig("http://x/v1", "m")

    private fun text(s: ScreenSnapshot) = BrainPrompt.screenText(BrainRequest("c", s, null, emptyList()), cfg)

    @Test fun clickableRowTakesItsChildLabelsAndTheyAreNotRepeated() {
        val s = ScreenSnapshot("com.android.settings", "S", 1000, 2000, listOf(
            UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000), scrollable = true),
            UiNode(1, 0, bounds = Bounds(0, 100, 1000, 200), clickable = true),
            UiNode(2, 1, text = "ディスプレイ", bounds = Bounds(50, 110, 600, 150)),
            UiNode(3, 1, text = "明るさ、ダークモード", bounds = Bounds(50, 150, 600, 190)),
            UiNode(4, 1, text = "third", bounds = Bounds(50, 190, 600, 199)),
            UiNode(5, 0, contentDescription = "戻る", bounds = Bounds(0, 0, 100, 100), clickable = true),
            UiNode(6, 0, bounds = Bounds(900, 0, 1000, 100), clickable = true),
        ))
        val t = text(s)
        assertTrue("[1]* ディスプレイ / 明るさ、ダークモード @500,75\n" in t, t)
        assertFalse("[2]" in t); assertFalse("[3]" in t)
        assertTrue("[4] third\n" in t, t) // only two child labels are borrowed; the rest stays listed
        assertTrue("[5]* {戻る} @50,25\n" in t, t)
        assertTrue("[6]* @950,25\n" in t, t) // no label at all: the centre, on the 0..1000 grid
        assertTrue("[0] @500,500 | scroll\n" in t, t)
    }

    @Test fun chromeTabStripAndTinyNodesAreDropped() {
        val tabs = (0 until 30).map { UiNode(10 + it, 1, contentDescription = "private tab title $it", bounds = Bounds(0, 94, 1, 95), clickable = true) }
        val s = ScreenSnapshot("com.android.chrome", "ChromeTabbedActivity", 1856, 2160, listOf(
            UiNode(0, -1, bounds = Bounds(0, 0, 1856, 2160)),
            UiNode(1, 0, bounds = Bounds(0, 94, 1856, 2160)),
            UiNode(2, 1, contentDescription = "Visible tab", bounds = Bounds(81, 94, 314, 210), clickable = true),
            UiNode(3, 0, resourceId = "com.android.chrome:id/toolbar_container", bounds = Bounds(0, 210, 1856, 375)),
            UiNode(4, 3, resourceId = "com.android.chrome:id/url_bar", text = "example.com", bounds = Bounds(707, 221, 1150, 360),
                clickable = true, editable = true),
            UiNode(5, 0, text = "Example Domain", bounds = Bounds(321, 931, 1534, 1160)),
        ) + tabs)
        val t = text(s)
        assertFalse("tab" in t.lowercase().replace("tabbed", ""), t)
        assertTrue("[4]* example.com @500,134 | edit\n" in t, t)
        assertTrue("[5] Example Domain\n" in t, t)
    }
}
