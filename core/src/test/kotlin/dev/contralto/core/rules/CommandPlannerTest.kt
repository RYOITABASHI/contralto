package dev.contralto.core.rules

import dev.contralto.core.Action
import dev.contralto.core.Resolution
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommandPlannerTest {
    private val apps = S1Fixtures.apps
    private fun plan(c: String) = CommandPlanner.plan(c, apps)
    private fun rule(c: String, optional: Boolean = false) = PlanStep.Rule(c, optional)
    private val calcPkg = "com.sec.android.app.popupcalculator"

    @Test fun urlInABrowserIsOneRuleWithoutAModel() {
        val r = RuleResolver().resolve("Chromeでexample.comを開いて", S1Fixtures.settings, apps)
        assertIs<Resolution.Resolved>(r)
        assertEquals(listOf<Action>(Action.OpenUrl("https://example.com", "com.android.chrome")), r.actions)
        val r2 = RuleResolver().resolve("https://wikipedia.org/wiki/Android へ移動して", S1Fixtures.settings, apps)
        assertEquals(listOf<Action>(Action.OpenUrl("https://wikipedia.org/wiki/Android", null)), (r2 as Resolution.Resolved).actions)
        // Typing a URL stays typing; an unknown "browser" is left to the brain.
        assertIs<Intent.Type>(IntentParser.parse("example.comと入力して"))
        assertIs<Resolution.NeedsBrain>(RuleResolver().resolve("ふがふがでexample.comを開いて", S1Fixtures.settings, apps))
        // A single URL command needs no plan.
        assertNull(plan("Chromeでexample.comを開いて"))
    }

    @Test fun urlThenQuestionLeavesOnlyTheQuestionToTheBrain() {
        val p = plan("Chromeでexample.comを開いて、このページのタイトルを教えて")!!
        assertEquals(listOf(rule("Chromeでexample.comを開いて"), PlanStep.Brain("このページのタイトルを教えて")), p.steps)
    }

    @Test fun appThenItemThenItem() {
        val p = plan("設定でディスプレイを開いて、画面モードの項目を開いて")!!
        assertEquals(listOf(PlanStep.Act(Action.LaunchApp("com.android.settings")), rule("「ディスプレイ」を押して"), rule("「画面モード」を押して")), p.steps)
        assertTrue(p.ruleOnly)
        val q = plan("時計アプリでストップウォッチのタブを開いて")!!
        assertEquals(listOf(PlanStep.Act(Action.LaunchApp("com.sec.android.app.clockpackage")), rule("「ストップウォッチ」を押して")), q.steps)
        // the quoted label is a literal tap target, even when it looks like a question word or an app name
        assertEquals(Intent.Tap("タイマー"), IntentParser.parse("「タイマー」を押して"))
        assertEquals(Intent.Tap("何でも"), IntentParser.parse("「何でも」を押して"))
    }

    @Test fun laterOpenClauseTapsOnScreenInsteadOfLaunching() {
        val p = plan("時計を開いて、タイマーを開いて")!!
        assertEquals(listOf(rule("時計を開いて"), rule("「タイマー」を押して")), p.steps)
    }

    @Test fun nothingToSplit() {
        for (c in listOf("設定を開いて", "Wi-Fiはオンになってる？", "このページのタイトルを教えて", "戻って", "Wi-Fiの設定を開いて",
            "設定でWi-Fiはオンか教えて", "ネトフリでおすすめを開いて")) assertNull(plan(c), c)
    }

    @Test fun questionFirstGoesToTheBrainWhole() {
        assertNull(plan("このページのタイトルを教えて、それから戻って"))
    }

    @Test fun arithmeticTapsKeysAndReadsTheDisplay() {
        val p = plan("電卓で12かける3を計算して")!!
        assertEquals(listOf(
            PlanStep.Act(Action.LaunchApp(calcPkg)), rule("「クリア」を押して", optional = true),
            rule("「1」を押して"), rule("「2」を押して"), rule("「かける」を押して"), rule("「3」を押して"),
            rule("「イコール」を押して"), PlanStep.ReadCalculator("36"),
        ), p.steps)
        assertEquals(PlanStep.ReadCalculator("25"), plan("電卓で100わる4を計算して")!!.steps.last())
        assertEquals(PlanStep.ReadCalculator("14"), plan("2たす3かける4を計算して")!!.steps.last())
        assertEquals(PlanStep.ReadCalculator("1.5"), plan("計算機で3÷2")!!.steps.last())
        assertEquals(PlanStep.ReadCalculator("-7"), plan("電卓で3ひく10")!!.steps.last())
        assertEquals(PlanStep.ReadCalculator(null), plan("電卓で1わる0")!!.steps.last())
        // not arithmetic: no operator, no calculator, another app
        assertNull(CommandPlanner.arithmetic("電卓で12を計算して", apps))
        assertNull(CommandPlanner.arithmetic("12かける3", apps))
        assertNull(CommandPlanner.arithmetic("設定で12かける3", apps))
        assertNull(plan("電卓を開いて"))
    }

    @Test fun calculatorKeysResolveOnTheRealCalculatorScreen() {
        val calc = S1Fixtures.calculator
        val r = RuleResolver()
        for (k in listOf("「1」を押して", "「2」を押して", "「かける」を押して", "「3」を押して", "「イコール」を押して", "「クリア」を押して", "「わる」を押して")) {
            assertIs<Resolution.Resolved>(r.resolve(k, calc, apps), k)
        }
    }

    @Test fun calculatorDisplayIsRead() {
        assertEquals("36", CalculatorDisplay.read(S1Fixtures.Builder().apply {
            add(text = "電卓入力欄 36", rid = "com.sec.android.app.popupcalculator:id/calc_edt_formula", editable = true)
        }.build()))
        assertEquals("1234.5", CalculatorDisplay.read(S1Fixtures.Builder().apply {
            add(text = "12×3", rid = "x:id/calc_edt_formula", editable = true)
            add(text = "1,234.5", rid = "x:id/calc_tv_result")
        }.build()))
        assertTrue(CalculatorDisplay.same("36", "36.0"))
    }

    @Test fun goalPlace() {
        assertEquals("端末情報", CommandPlanner.goalPlace("端末情報でモデル名を確認する"))
        assertEquals("アラーム", CommandPlanner.goalPlace("アラームのタブで一番上の時刻を読む"))
        assertEquals("ソフトウェア情報", CommandPlanner.goalPlace("ソフトウェア情報を開いてAndroidのバージョンを読む"))
        assertEquals(null, CommandPlanner.goalPlace("次のアラームの時刻を確認する"))
        assertEquals(null, CommandPlanner.goalPlace("アドレス欄に{model}を入力する"))
    }

    @Test fun arithmeticInSentenceForm() {
        val apps = listOf(dev.contralto.core.AppEntry("電卓", "com.sec.android.app.popupcalculator"))
        fun answer(c: String) = (CommandPlanner.plan(c, apps)?.steps?.last() as? PlanStep.ReadCalculator)?.expected
        assertEquals("170", answer("電卓で17に10をかける"))
        assertEquals("8", answer("電卓で5に3を足して"))
        assertEquals("6", answer("電卓で10から4を引いて"))
        assertEquals("25", answer("電卓で100を4で割って"))
        assertNull(CommandPlanner.plan("電卓で履歴を見る", apps)?.steps?.lastOrNull() as? PlanStep.ReadCalculator)
    }
}
