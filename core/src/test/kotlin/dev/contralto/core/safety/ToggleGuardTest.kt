package dev.contralto.core.safety

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ToggleGuardTest {
    @Test fun questionsAboutAStateDoNotAskForAChange() {
        for (c in listOf("Wi-Fiはオンになってる？", "Wi-Fiはオンになってる", "Bluetoothは有効ですか", "ダークモードがオンか教えて",
            "Wi-Fiの状態を確認して", "設定でディスプレイを開いて、画面モードの項目を開いて", "時計アプリでストップウォッチのタブを開いて",
            "このページのタイトルを教えて", "電卓で12かける3を計算して", "is wifi on?")) {
            assertFalse(ToggleGuard.asksForChange(c), c)
        }
        for (c in listOf("Wi-Fiをオンにして", "Wi-Fiをオフにしてくれる？", "ダークモードにして", "Bluetoothを切り替えて", "機内モードをオフ",
            "明るさを上げて", "turn wifi off", "Wi-Fi off")) {
            assertTrue(ToggleGuard.asksForChange(c), c)
        }
    }

    // A Samsung Settings row: clickable row, title child, switch child (itself clickable).
    private val screen = ScreenSnapshot("com.android.settings", "S", 1000, 2000, listOf(
        UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000)),
        UiNode(1, 0, bounds = Bounds(0, 100, 1000, 200), clickable = true),
        UiNode(2, 1, text = "Wi-Fi", bounds = Bounds(50, 110, 600, 190)),
        UiNode(3, 1, className = "android.widget.Switch", resourceId = "android:id/switch_widget", contentDescription = "Wi-Fi",
            checked = true, clickable = true, bounds = Bounds(850, 110, 950, 190)),
        UiNode(4, 0, bounds = Bounds(0, 200, 1000, 300), clickable = true),
        UiNode(5, 4, text = "接続", bounds = Bounds(50, 210, 600, 290)),
        UiNode(6, 0, className = "android.widget.SeekBar", bounds = Bounds(0, 400, 1000, 450)),
    ))

    @Test fun askingToSeeAPageIsNotAskingForAChange() {
        for (c in listOf(
            "設定で、画面の文字が小さくて読みにくいのを直せる画面を出して", "文字の大きさを変えられる画面を開いて",
            "設定で、画面の文字が小さくて読みにくいのを直せる画面を出してください", "通知音を選べるページを見せて",
            "明るさを変更できる画面を表示してくれる？", "Show me the screen where I can turn off notifications",
            "Open the page where I can set the ringtone", "打开可以调大字体的页面",
        )) assertFalse(ToggleGuard.asksForChange(c), c)
        for (c in listOf(
            "Wi-Fiをオンにして設定を開いて", "文字を大きくして", "明るさを上げて", "画面を暗くしてから設定を開いて",
            "ダークモードにして", "Turn on Wi-Fi and open the settings", "Turn off Bluetooth",
        )) assertTrue(ToggleGuard.asksForChange(c), c)
    }

    @Test fun theButtonsBesideASliderChangeASettingButTheRowBelowDoesNot() {
        val s = ScreenSnapshot("com.android.settings", "x", 1000, 2000, listOf(
            UiNode(0, -1, className = "android.widget.FrameLayout", bounds = Bounds(0, 0, 1000, 2000)),
            UiNode(1, 0, className = "android.widget.LinearLayout", bounds = Bounds(0, 100, 1000, 300)),
            UiNode(2, 1, contentDescription = "縮小", className = "android.widget.ImageView", clickable = true, bounds = Bounds(0, 150, 100, 250)),
            UiNode(3, 1, className = "android.widget.SeekBar", bounds = Bounds(100, 150, 900, 250)),
            UiNode(4, 1, contentDescription = "拡大", className = "android.widget.ImageView", clickable = true, bounds = Bounds(900, 150, 1000, 250)),
            UiNode(5, 0, text = "フォント", className = "android.widget.TextView", clickable = true, bounds = Bounds(0, 300, 1000, 450)),
        ))
        assertTrue(ToggleGuard.changesSetting(Action.ClickNode(2), s))
        assertTrue(ToggleGuard.changesSetting(Action.ClickNode(4), s))
        assertFalse(ToggleGuard.changesSetting(Action.ClickNode(5), s))
    }

    /** Emulator, Android 15: the real "display size and text" page (two sliders with - / + buttons). */
    @Test fun nothingOnTheRealTextSizePageCanResizeTheText() {
        val s = dev.contralto.core.rules.S1Fixtures.load("aosp15_text_size.json")
        val steppers = s.nodes.filter { it.contentDescription == "縮小" || it.contentDescription == "拡大" }
        val sliders = s.nodes.filter { it.className?.endsWith("SeekBar") == true }
        assertTrue(steppers.size == 4 && sliders.size == 2)
        for (n in steppers + sliders) {
            val x = (n.bounds.left + n.bounds.right) / 2
            val y = (n.bounds.top + n.bounds.bottom) / 2
            assertTrue(ToggleGuard.changesSetting(Action.ClickNode(n.id), s), "click ${n.id}")
            assertTrue(ToggleGuard.changesSetting(Action.Tap(x, y), s), "tap ${n.id}")
            assertTrue(ToggleGuard.changesSetting(Action.LongPress(x, y), s), "long press ${n.id}")
        }
        for (n in sliders) assertTrue(ToggleGuard.changesSetting(Action.Swipe(n.bounds.left + 50, n.bounds.top + 60, n.bounds.right - 50, n.bounds.top + 60), s))
        assertFalse(ToggleGuard.changesSetting(Action.ClickNode(s.nodes.first { it.contentDescription == "上へ移動" }.id), s))
    }

    @Test fun switchesRowsWithSwitchesAndSlidersChangeASetting() {
        assertTrue(ToggleGuard.changesSetting(Action.ClickNode(3), screen))     // the switch
        assertTrue(ToggleGuard.changesSetting(Action.ClickNode(1), screen))     // its row
        assertTrue(ToggleGuard.changesSetting(Action.ClickNode(2), screen))     // the row's title
        assertTrue(ToggleGuard.changesSetting(Action.Tap(900, 150), screen))    // a tap on the switch
        assertTrue(ToggleGuard.changesSetting(Action.Swipe(100, 420, 800, 420), screen)) // the slider
        assertFalse(ToggleGuard.changesSetting(Action.ClickNode(4), screen))    // a plain navigation row
        // Scrolling a list of switch rows is not a change; neither is a click on the list / the root.
        assertFalse(ToggleGuard.changesSetting(Action.Swipe(500, 150, 500, 50), screen))
        assertFalse(ToggleGuard.changesSetting(Action.ClickNode(0), screen))
        assertFalse(ToggleGuard.changesSetting(Action.Tap(500, 1500), screen))
        assertFalse(ToggleGuard.changesSetting(Action.Back, screen))
        assertFalse(ToggleGuard.changesSetting(Action.Scroll(dev.contralto.core.Direction.DOWN), screen))
    }
}
