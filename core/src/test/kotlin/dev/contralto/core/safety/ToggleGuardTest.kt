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

    /** What stopped AndroidWorld tasks on 2026-12-23, and what must still be stopped. */
    @Test fun choicesInATaskAreNoSettingButSwitchesAre() {
        fun node(cls: String, label: String? = null, id: String? = null, checked: Boolean? = false) =
            UiNode(1, 0, text = label, className = cls, resourceId = id?.let { "x:id/$it" }, checked = checked, clickable = true, bounds = Bounds(100, 100, 300, 200))
        fun blocks(n: UiNode, pkg: String = "com.example.expense", activity: String? = "x.Main", work: Boolean = true) =
            ToggleGuard.blocks(Action.ClickNode(1), ScreenSnapshot(pkg, activity, 1000, 2000, listOf(UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000)), n)), false, work)
        val choices = listOf(node("androidx.cardview.widget.CardView", id = "cd_category"), node("android.widget.RadioButton", "毎週"), node("android.widget.CheckBox", "牛乳", "checkbox"),
            node("android.view.View", "15", "material_minute_tv"), node("android.widget.CompoundButton", "PM"), node("android.widget.Button", "MODE LIST", "mode_toggle_button", null),
            node("android.widget.Button", "FILMSTRIP", "filmstrip_toggle_button", null))
        for (n in choices) {
            assertFalse(blocks(n), "$n")
            assertTrue(blocks(n, work = false), "only asked: $n")
            for (p in listOf("com.android.settings", "com.android.systemui", "com.samsung.android.app.settings.bixby", "com.google.android.permissioncontroller", "android", "")) assertTrue(blocks(n, p), "$p $n")
            assertTrue(blocks(n, activity = "com.example.SettingsActivity"), "$n")
        }
        for (n in listOf(node("android.widget.Switch", "通知"), node("com.google.android.material.switchmaterial.SwitchMaterial", "通知"), node("android.widget.ToggleButton", "15"),
            node("android.widget.CheckBox", "同期", "sync_switch"), node("android.view.View", "通知"), node("android.widget.CompoundButton", "通知"),
            node("android.widget.ImageButton", "フラッシュ", "flash_toggle_button", null), node("android.widget.SeekBar", checked = null))) assertTrue(blocks(n), "$n")
    }

    /** Files (AndroidWorld FilesMoveFile): "Images" above the list was taken for a switch. */
    @Test fun filterChipsNarrowAListButNothingElseInARowDoes() {
        fun blocks(cls: String = "android.widget.CompoundButton", row: String? = "search_chip_group", label: String? = "Images", id: String? = null, second: Boolean = true,
            work: Boolean = true, pkg: String = "com.google.android.documentsui", activity: String? = "x.FilesActivity", tap: Boolean = false): Boolean {
            val nodes = listOfNotNull(UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000)), UiNode(1, 0, resourceId = row?.let { "x:id/$it" }, className = "android.widget.LinearLayout", bounds = Bounds(0, 100, 1000, 200)),
                UiNode(2, 1, text = label, className = cls, resourceId = id?.let { "x:id/$it" }, checked = false, clickable = true, bounds = Bounds(0, 100, 200, 200)),
                if (second) UiNode(3, 1, text = "Audio", className = cls, checked = false, clickable = true, bounds = Bounds(210, 100, 400, 200)) else null)
            return ToggleGuard.blocks(if (tap) Action.Tap(100, 150) else Action.ClickNode(2), ScreenSnapshot(pkg, activity, 1000, 2000, nodes), false, work)
        }
        assertFalse(blocks())
        assertFalse(blocks(tap = true))
        assertFalse(blocks(cls = "android.widget.Button", row = "chip_group", pkg = "com.google.android.contacts"))
        assertTrue(blocks(work = false))
        assertTrue(blocks(row = null)); assertTrue(blocks(row = "options")); assertTrue(blocks(second = false)); assertTrue(blocks(label = null))
        assertTrue(blocks(id = "wifi_switch"))
        for (c in listOf("android.widget.Switch", "android.widget.ToggleButton", "android.view.View")) assertTrue(blocks(cls = c), c)
        for (p in listOf("com.android.settings", "com.android.systemui", "")) assertTrue(blocks(pkg = p), p)
        assertTrue(blocks(activity = "x.SettingsActivity"))
    }

    @Test fun aQuestionOrAPageIsNoWork() {
        for (c in listOf("動画を1本撮って", "Take one video.", "支出を追加して", "17時に会議を入れて")) assertTrue(ToggleGuard.asksForWork(c), c)
        for (c in listOf("通知はオンになってる？", "Is dark mode on?", "通知の設定画面を開いて", "アラームは有効ですか")) assertFalse(ToggleGuard.asksForWork(c), c)
    }
}
