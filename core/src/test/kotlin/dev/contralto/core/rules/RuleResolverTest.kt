package dev.contralto.core.rules

import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.Bounds
import dev.contralto.core.Direction
import dev.contralto.core.Resolution
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.Tier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RuleResolverTest {
    private val r = RuleResolver()
    private val apps = S1Fixtures.apps
    private val empty = S1Fixtures.Builder().build()

    private fun one(res: Resolution): Action {
        assertIs<Resolution.Resolved>(res, "expected Resolved but was $res")
        assertEquals(Tier.RULES, res.tier)
        assertEquals(1, res.actions.size)
        return res.actions[0]
    }

    private fun brain(res: Resolution): String {
        assertIs<Resolution.NeedsBrain>(res, "expected NeedsBrain but was $res")
        return res.hint
    }

    // ---------------------------------------------------------------- launch

    @Test fun launchesAppsByJapaneseAndEnglishNames() {
        val cases = mapOf(
            "設定を開いて" to "com.android.settings",
            "settings開いて" to "com.android.settings",
            "open settings" to "com.android.settings",
            "カメラ開いて" to "com.sec.android.app.camera",
            "かめらを起動して" to "com.sec.android.app.camera",
            "open camera" to "com.sec.android.app.camera",
            "時計を開いて" to "com.sec.android.app.clockpackage",
            "clock開いて" to "com.sec.android.app.clockpackage",
            "電卓開いて" to "com.sec.android.app.popupcalculator",
            "計算機を起動" to "com.sec.android.app.popupcalculator",
            "calculatorを開いて" to "com.sec.android.app.popupcalculator",
            "クローム開いて" to "com.android.chrome",
            "ユーチューブ開いて" to "com.google.android.youtube",
            "youtubeを開いてください" to "com.google.android.youtube",
            "ギャラリー開いて" to "com.sec.android.gallery3d",
            "ｶﾒﾗ開いて" to "com.sec.android.app.camera",
            "カメラアプリを開いて" to "com.sec.android.app.camera",
            "ラインを開いて" to "jp.naver.line.android",
            "メモ開いて" to "com.example.memo", // user alias exact beats label prefix of the other app
            "カレンダー開いて" to "com.samsung.android.calendar", // own exact label beats built-in alias
        )
        for ((cmd, pkg) in cases) {
            assertEquals(Action.LaunchApp(pkg), one(r.resolve(cmd, empty, apps)), cmd)
        }
    }

    @Test fun englishLabelsMatchJapaneseSpeech() {
        val en = listOf(
            AppEntry("Settings", "com.android.settings"),
            AppEntry("Camera", "com.sec.android.app.camera"),
            AppEntry("Clock", "com.sec.android.app.clockpackage"),
            AppEntry("Calculator", "com.sec.android.app.popupcalculator"),
            AppEntry("Gallery", "com.sec.android.gallery3d"),
        )
        assertEquals(Action.LaunchApp("com.android.settings"), one(r.resolve("設定開いて", empty, en)))
        assertEquals(Action.LaunchApp("com.sec.android.app.camera"), one(r.resolve("カメラ開いて", empty, en)))
        assertEquals(Action.LaunchApp("com.sec.android.app.clockpackage"), one(r.resolve("時計開いて", empty, en)))
        assertEquals(Action.LaunchApp("com.sec.android.app.popupcalculator"), one(r.resolve("電卓開いて", empty, en)))
        assertEquals(Action.LaunchApp("com.sec.android.gallery3d"), one(r.resolve("ギャラリー開いて", empty, en)))
    }

    @Test fun ambiguousAppGoesToBrain() {
        val two = listOf(AppEntry("メモ帳", "a.memo1"), AppEntry("メモアプリ", "a.memo2"))
        assertTrue(brain(r.resolve("メモ開いて", empty, two)).contains("ambiguous"))
    }

    @Test fun unknownAppGoesToBrain() {
        assertTrue(brain(r.resolve("ラジオを起動して", empty, apps)).contains("no app match"))
        assertTrue(brain(r.resolve("ラジオ開いて", empty, apps)).contains("intent=open"))
    }

    @Test fun openFallsBackToOnScreenItem() {
        val s = S1Fixtures.settings
        val a = one(r.resolve("Bluetoothを開いて", s, apps))
        assertIs<Action.ClickNode>(a)
        assertEquals("android.widget.LinearLayout", s.nodes[a.nodeId].className)
    }

    // ---------------------------------------------------------------- tap (real Fold6 Settings dump)

    @Test fun tapUsesClickableAncestorOfTitle() {
        val s = S1Fixtures.settings
        val title = s.nodes.first { it.text == "Wi-Fi" }
        val a = one(r.resolve("Wi-Fiを押して", s, apps))
        assertIs<Action.ClickNode>(a)
        val target = s.nodes[a.nodeId]
        assertTrue(target.clickable)
        assertEquals("android.widget.LinearLayout", target.className, "row, not the switch")
        // target is an ancestor of the title
        var p = title.parentId
        while (p >= 0 && p != target.id) p = s.nodes[p].parentId
        assertEquals(target.id, p)
    }

    @Test fun tapMatchesDespiteZeroWidthSpaceAndKana() {
        val s = S1Fixtures.settings
        val a = one(r.resolve("データ使用量をタップ", s, apps))
        assertIs<Action.ClickNode>(a)
        assertTrue(s.nodes[a.nodeId].clickable)
        val b = one(r.resolve("機内モード押して", s, apps))
        assertIs<Action.ClickNode>(b)
    }

    @Test fun tapByPrefixAndCaseInsensitive() {
        val s = S1Fixtures.settings
        val a = one(r.resolve("bluetooth押して", s, apps))
        assertIs<Action.ClickNode>(a)
        val b = one(r.resolve("tap テザリング", s, apps))
        assertIs<Action.ClickNode>(b)
        val c = one(r.resolve("SIMマネージャー押して", s, apps))
        assertIs<Action.ClickNode>(c)
    }

    @Test fun tapCalculatorButtons() {
        val s = S1Fixtures.calculator
        val seven = one(r.resolve("7押して", s, apps))
        assertEquals("com.sec.android.app.popupcalculator:id/calc_keypad_btn_07", s.nodes[(seven as Action.ClickNode).nodeId].resourceId)
        val zero = one(r.resolve("0を押して", s, apps)) as Action.ClickNode
        assertEquals("com.sec.android.app.popupcalculator:id/calc_keypad_btn_00", s.nodes[zero.nodeId].resourceId)
        val plus = one(r.resolve("+押して", s, apps)) as Action.ClickNode
        assertEquals("com.sec.android.app.popupcalculator:id/calc_keypad_btn_add", s.nodes[plus.nodeId].resourceId)
        val add = one(r.resolve("足し算をタップ", s, apps)) as Action.ClickNode // contentDescription
        assertEquals(plus.nodeId, add.nodeId)
        val hist = one(r.resolve("履歴ボタン押して", s, apps)) as Action.ClickNode // "ボタン" suffix stripped
        assertEquals("com.sec.android.app.popupcalculator:id/calc_handle_btn_history", s.nodes[hist.nodeId].resourceId)
    }

    @Test fun ambiguousNodesGoToBrain() {
        val b = S1Fixtures.Builder()
        b.add(text = "OK", cls = "android.widget.Button", clickable = true, b = Bounds(0, 100, 200, 200))
        b.add(text = "OK", cls = "android.widget.Button", clickable = true, b = Bounds(300, 100, 500, 200))
        assertTrue(brain(r.resolve("OK押して", b.build(), apps)).contains("ambiguous"))
    }

    @Test fun exactBeatsPrefixBeatsContains() {
        val b = S1Fixtures.Builder()
        val contains = b.add(text = "詳細設定", clickable = true)
        val prefix = b.add(text = "設定メニュー", clickable = true)
        val exact = b.add(text = "設定", clickable = true)
        val s = b.build()
        assertEquals(Action.ClickNode(exact), one(r.resolve("設定を押して", s, apps)))
        val s2 = s.copy(nodes = s.nodes.filter { it.id != exact })
        assertEquals(Action.ClickNode(prefix), one(r.resolve("設定を押して", s2, apps)))
        val s3 = s2.copy(nodes = s2.nodes.filter { it.id != prefix })
        assertEquals(Action.ClickNode(contains), one(r.resolve("設定を押して", s3, apps)))
    }

    @Test fun invisibleAndDisabledNodesAreIgnored() {
        val b = S1Fixtures.Builder()
        b.add(text = "保存", clickable = true, visible = false)
        b.add(text = "保存", clickable = true, enabled = false)
        val ok = b.add(text = "保存", clickable = true)
        assertEquals(Action.ClickNode(ok), one(r.resolve("保存を押して", b.build(), apps)))
    }

    @Test fun onScreenPreferredOverOffScreen() {
        val b = S1Fixtures.Builder()
        b.add(text = "次へ", clickable = true, b = Bounds(0, 3000, 300, 3100))
        val on = b.add(text = "次へ", clickable = true, b = Bounds(0, 500, 300, 600))
        assertEquals(Action.ClickNode(on), one(r.resolve("次へ押して", b.build(), apps)))
    }

    @Test fun clearlyLargerTargetWins() {
        val b = S1Fixtures.Builder()
        val big = b.add(desc = "検索", clickable = true, b = Bounds(0, 100, 1000, 300))
        b.add(desc = "検索", clickable = true, b = Bounds(0, 400, 100, 450))
        assertEquals(Action.ClickNode(big), one(r.resolve("検索をタップ", b.build(), apps)))
    }

    @Test fun textBeatsDescriptionOnSameKind() {
        val b = S1Fixtures.Builder()
        val row = b.add(cls = "android.widget.LinearLayout", clickable = true, b = Bounds(0, 100, 1000, 300))
        b.add(row, text = "通知")
        b.add(row, desc = "通知", cls = "android.widget.Switch", clickable = true, b = Bounds(900, 120, 1000, 200))
        assertEquals(Action.ClickNode(row), one(r.resolve("通知を押して", b.build(), apps)))
    }

    @Test fun hintTextMatches() {
        val b = S1Fixtures.Builder()
        val box = b.add(hint = "検索", cls = "android.widget.EditText", clickable = true, editable = true)
        assertEquals(Action.ClickNode(box), one(r.resolve("検索押して", b.build(), apps)))
    }

    @Test fun missingNodeGoesToBrain() {
        assertTrue(brain(r.resolve("ログイン押して", S1Fixtures.settings, apps)).contains("no node match"))
    }

    @Test fun secureScreenNeverTaps() {
        val s = S1Fixtures.settings.copy(secure = true)
        brain(r.resolve("Wi-Fi押して", s, apps))
        brain(r.resolve("abcと入力して", s, apps))
        assertEquals(Action.Back, one(r.resolve("戻って", s, apps)))
    }

    // ---------------------------------------------------------------- back / home / scroll

    @Test fun simpleNavigation() {
        assertEquals(Action.Back, one(r.resolve("戻って", empty, apps)))
        assertEquals(Action.Back, one(r.resolve("戻ってください。", empty, apps)))
        assertEquals(Action.Home, one(r.resolve("ホームに戻って", empty, apps)))
        assertEquals(Action.Home, one(r.resolve("ホーム", empty, apps)))
        assertEquals(Action.Scroll(Direction.DOWN), one(r.resolve("下にスクロール", empty, apps)))
        assertEquals(Action.Scroll(Direction.UP), one(r.resolve("上にスクロールして", empty, apps)))
        assertEquals(Action.Scroll(Direction.DOWN), one(r.resolve("scroll down", empty, apps)))
    }

    // ---------------------------------------------------------------- type

    @Test fun typeIntoOnlyEditableField() {
        val s = S1Fixtures.calculator
        val a = one(r.resolve("123と入力して", s, apps))
        assertIs<Action.TypeText>(a)
        assertEquals("123", a.text)
        assertEquals("com.sec.android.app.popupcalculator:id/calc_edt_formula", s.nodes[a.nodeId!!].resourceId)
    }

    @Test fun typeIntoFocusedWhenSeveralFields() {
        val b = S1Fixtures.Builder()
        b.add(hint = "名前", cls = "android.widget.EditText", editable = true)
        b.add(hint = "メモ", cls = "android.widget.EditText", editable = true)
        assertEquals(Action.TypeText(null, "Hello"), one(r.resolve("type Hello", b.build(), apps)))
    }

    @Test fun typeIntoNamedField() {
        val b = S1Fixtures.Builder()
        b.add(hint = "名前", cls = "android.widget.EditText", editable = true)
        val search = b.add(hint = "検索", cls = "android.widget.EditText", editable = true)
        assertEquals(Action.TypeText(search, "ラーメン"), one(r.resolve("検索欄にラーメンと入力して", b.build(), apps)))
    }

    @Test fun typeWithoutFieldGoesToBrain() {
        brain(r.resolve("こんにちはと入力して", empty, apps))
    }

    // ---------------------------------------------------------------- brain

    @Test fun questionsGoToBrain() {
        for (q in listOf("この画面で一番安いラーメンは何？", "今何時", "天気を教えて", "Wi-Fiはオンになってる？", "what's on screen?")) {
            brain(r.resolve(q, S1Fixtures.settings, apps))
        }
    }

    // ---------------------------------------------------------------- perf

    @Test fun fiveHundredNodeSnapshotIsFast() {
        val s: ScreenSnapshot = S1Fixtures.bigScreen(500)
        assertTrue(s.nodes.size >= 497)
        val cmds = listOf("設定を押して", "設定を開いて", "存在しないボタン押して", "下にスクロール", "いいね 250をタップ", "この画面で一番安いのは？")
        repeat(300) { for (c in cmds) r.resolve(c, s, apps) } // warm-up (JIT)
        val times = ArrayList<Long>()
        repeat(200) {
            for (c in cmds) {
                val t0 = System.nanoTime()
                r.resolve(c, s, apps)
                times += System.nanoTime() - t0
            }
        }
        times.sort()
        val p50 = times[times.size / 2] / 1e6
        val p99 = times[times.size * 99 / 100] / 1e6
        val max = times.last() / 1e6
        println("RuleResolver 500 nodes: p50=%.3f ms p99=%.3f ms max=%.3f ms (n=%d)".format(p50, p99, max, times.size))
        assertTrue(p99 < 20.0, "p99 $p99 ms")
        assertEquals(Action.ClickNode(s.nodes.last().id), one(r.resolve("設定を押して", s, apps)))
    }
}
