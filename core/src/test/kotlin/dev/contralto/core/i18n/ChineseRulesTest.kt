package dev.contralto.core.i18n

import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.Direction
import dev.contralto.core.Resolution
import dev.contralto.core.rules.AppChoice
import dev.contralto.core.rules.CommandPlanner
import dev.contralto.core.rules.CommandText
import dev.contralto.core.rules.CrossApp
import dev.contralto.core.rules.Intent
import dev.contralto.core.rules.IntentParser
import dev.contralto.core.rules.PlanStep
import dev.contralto.core.rules.RuleResolver
import dev.contralto.core.rules.S1Fixtures
import dev.contralto.core.safety.BlockedApps
import dev.contralto.core.safety.RiskWords
import dev.contralto.core.safety.ToggleGuard
import dev.contralto.core.safety.UserLimits
import dev.contralto.core.voice.StopWords
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Simplified Chinese tier 0: the same intents as the Japanese and English tests, said in Chinese. */
class ChineseRulesTest {
    private val zh = Lang.ZH
    private fun p(s: String) = IntentParser.parse(s, zh)

    /** A phone whose device language is Simplified Chinese (Samsung labels). */
    private val apps = listOf(
        AppEntry("设置", "com.android.settings"),
        AppEntry("相机", "com.sec.android.app.camera"),
        AppEntry("时钟", "com.sec.android.app.clockpackage"),
        AppEntry("计算器", "com.sec.android.app.popupcalculator"),
        AppEntry("Chrome", "com.android.chrome"),
        AppEntry("YouTube", "com.google.android.youtube"),
        AppEntry("图库", "com.sec.android.gallery3d"),
        AppEntry("日历", "com.samsung.android.calendar"),
        AppEntry("微信", "com.tencent.mm"),
    )
    private val calcPkg = "com.sec.android.app.popupcalculator"
    private val r = RuleResolver { LangDetect.decide(it, Lang.ZH) }
    private val empty = S1Fixtures.Builder().build()

    private fun one(res: Resolution): Action {
        assertIs<Resolution.Resolved>(res, "expected Resolved but was $res")
        return res.actions.single()
    }

    @Test fun cleanStripsChineseFillers() {
        assertEquals("打开设置", CommandText.clean("嗯，请帮我打开设置吧。", zh))
        assertEquals("打开相机", CommandText.clean("你能帮我打开相机吗？", zh))
        assertEquals("返回", CommandText.clean("好的，返回一下，谢谢", zh))
        // 吗 of a question stays.
        assertEquals("WLAN开着吗", CommandText.clean("WLAN开着吗？", zh))
    }

    @Test fun launch() {
        assertEquals(Intent.Open("设置"), p("打开设置"))
        assertEquals(Intent.Open("相机"), p("请打开相机应用"))
        assertEquals(Intent.Launch("时钟"), p("启动时钟"))
        assertEquals(Intent.Open("YouTube"), p("帮我打开 YouTube"))
        assertEquals(Intent.Open("显示"), p("进入显示"))
    }

    @Test fun tap() {
        assertEquals(Intent.Tap("WLAN"), p("点击WLAN"))
        assertEquals(Intent.Tap("确定"), p("点一下确定按钮"))
        assertEquals(Intent.Tap("7"), p("按7"))
        assertEquals(Intent.Tap("声音和振动"), p("点击声音和振动")) // 和 inside a label
        assertEquals(Intent.Tap("计时器"), p("选择计时器标签"))
    }

    @Test fun backAndHome() {
        for (s in listOf("返回", "后退", "返回上一页", "回到上一个页面", "按返回键")) assertEquals(Intent.Back, p(s), s)
        for (s in listOf("回到主屏幕", "回到桌面", "主屏幕", "返回主页", "按主页键")) assertEquals(Intent.Home, p(s), s)
    }

    @Test fun scroll() {
        assertEquals(Intent.Scroll(Direction.DOWN), p("向下滚动"))
        assertEquals(Intent.Scroll(Direction.UP), p("往上滑一点"))
        assertEquals(Intent.Scroll(Direction.DOWN), p("滚动一下"))
        assertEquals(Intent.Scroll(Direction.RIGHT), p("向右滑动"))
        assertEquals(Intent.Scroll(Direction.DOWN), p("往下翻"))
    }

    @Test fun type() {
        assertEquals(Intent.Type("你好"), p("输入你好"))
        assertEquals(Intent.Type("拉面", field = "搜索"), p("在搜索框里输入拉面"))
        assertEquals(Intent.Type("东京", field = "地址"), p("输入东京到地址栏"))
        assertEquals(Intent.Type("早上好"), p("输入“早上好”"))
        assertEquals(Intent.Type("打开设置"), p("输入打开设置"))
        assertEquals(Intent.Type("备忘"), p("输入备忘，但不要发送"))
        assertTrue(UserLimits.forbidsSubmit("输入备忘，但不要发送"))
        assertTrue(UserLimits.forbidsSubmit("填写标题，别按提交"))
        assertFalse(UserLimits.forbidsSubmit("输入备忘"))
    }

    @Test fun openUrl() {
        assertEquals(Intent.OpenUrl("example.com", "Chrome"), p("用Chrome打开example.com"))
        assertEquals(Intent.OpenUrl("example.com", "Chrome"), p("打开example.com用Chrome"))
        assertEquals(Intent.OpenUrl("baidu.com", null), p("打开 baidu.com"))
        val res = r.resolve("用Chrome打开example.com", S1Fixtures.settings, apps)
        assertEquals(listOf<Action>(Action.OpenUrl("https://example.com", "com.android.chrome")), (res as Resolution.Resolved).actions)
    }

    @Test fun questionsTogglesAndMultiStepAreUnknown() {
        for (s in listOf(
            "屏幕上有什么", "WLAN开着吗？", "哪个最便宜", "打开最便宜的拉面店",
            "打开设置然后点WLAN", "打开设置，点击WLAN", "", "。",
            // 打开 = switch on: the brain does it (ToggleGuard allows the switch), tier 0 must not tap the row.
            "打开蓝牙", "打开WLAN", "关闭飞行模式", "关掉微信",
        )) assertIs<Intent.Unknown>(p(s), s)
    }

    @Test fun toggleRequestsAndQuestions() {
        assertTrue(ToggleGuard.asksForChange("打开蓝牙"))
        assertTrue(ToggleGuard.asksForChange("帮我把WLAN关掉"))
        assertTrue(ToggleGuard.asksForChange("开启深色模式"))
        assertTrue(ToggleGuard.asksForChange("调高亮度"))
        assertFalse(ToggleGuard.asksForChange("WLAN开着吗？"))
        assertFalse(ToggleGuard.asksForChange("看看蓝牙是否开启"))
        assertFalse(ToggleGuard.asksForChange("告诉我WLAN是不是开着的"))
        // Opening an app is not a change.
        assertFalse(ToggleGuard.asksForChange("打开设置"))
        assertFalse(ToggleGuard.asksForChange("打开设置看看电池"))
    }

    @Test fun safetyWords() {
        assertNotNull(RiskWords.purchase("立即购买"))
        assertNotNull(RiskWords.purchase("确认付款"))
        assertNotNull(RiskWords.purchase("去结算"))
        assertNotNull(RiskWords.send("发送"))
        assertNotNull(RiskWords.send("发布"))
        assertNull(RiskWords.send("设置"))
        assertTrue(BlockedApps.isBlocked("com.eg.android.AlipayGphone"))
        assertTrue(BlockedApps.isBlocked("com.example.x", "招商银行"))
        assertTrue(BlockedApps.isBlocked("com.unionpay.foo"))
        assertFalse(BlockedApps.isBlocked("com.tencent.mm", "微信"))
    }

    @Test fun resolverLaunchesByChineseLabels() {
        val cases = mapOf(
            "打开设置" to "com.android.settings",
            "打开相机" to "com.sec.android.app.camera",
            "启动计算器" to calcPkg,
            "打开Chrome" to "com.android.chrome",
            "打开图库" to "com.sec.android.gallery3d",
            "打开微信" to "com.tencent.mm",
            // Japanese speech still works on a Chinese phone.
            "設定を開いて" to "com.android.settings",
        )
        for ((cmd, pkg) in cases) assertEquals(Action.LaunchApp(pkg), one(r.resolve(cmd, empty, apps)), cmd)
    }

    @Test fun resolverTapsAndTypes() {
        val b = S1Fixtures.Builder()
        val row = b.add(text = null, clickable = true)
        b.add(parent = row, text = "显示")
        val sound = b.add(text = null, clickable = true)
        b.add(parent = sound, text = "声音和振动")
        val s = b.build()
        assertEquals(Action.ClickNode(row), one(r.resolve("点击显示", s, apps)))
        assertEquals(Action.ClickNode(sound), one(r.resolve("点击声音和振动", s, apps)))
        assertEquals(Action.ClickNode(row), one(r.resolve("打开显示", s, apps))) // not an app → on screen
        assertEquals(Action.Back, one(r.resolve("返回", s, apps)))
        assertEquals(Action.Scroll(Direction.DOWN), one(r.resolve("向下滚动", s, apps)))

        val f = S1Fixtures.Builder()
        f.add(hint = "名称", cls = "android.widget.EditText", editable = true)
        val search = f.add(hint = "搜索", cls = "android.widget.EditText", editable = true)
        assertEquals(Action.TypeText(search, "拉面"), one(r.resolve("在搜索框里输入拉面", f.build(), apps)))
    }

    @Test fun inAppTargetIsNotAnOffScreenItem() {
        val hint = (r.resolve("打开设置里的显示", S1Fixtures.settings, apps) as Resolution.NeedsBrain).hint
        assertFalse(hint.contains("screen-miss"), hint)
    }

    @Test fun leadingApp() {
        assertEquals("com.google.android.youtube", RuleResolver.leadingApp("在YouTube里搜索猫", apps, zh)?.packageName)
        assertEquals("com.android.settings", RuleResolver.leadingApp("在设置中，查看电池电量", apps, zh)?.packageName)
        assertEquals("com.android.chrome", RuleResolver.leadingApp("打开Chrome然后读一下头条", apps, zh)?.packageName)
        assertNull(RuleResolver.leadingApp("在搜索框里输入你好", apps, zh))
    }

    // ---------------------------------------------------------------- plans

    private fun plan(c: String) = CommandPlanner.plan(c, apps, zh)
    private fun rule(c: String, optional: Boolean = false) = PlanStep.Rule(c, optional)

    @Test fun urlThenQuestion() {
        val p = plan("用Chrome打开example.com，然后告诉我页面标题")!!
        assertEquals(listOf(rule("用Chrome打开example.com"), PlanStep.Brain("告诉我页面标题")), p.steps)
        assertNull(plan("用Chrome打开example.com"))
    }

    @Test fun appThenItemThenItem() {
        val p = plan("在设置里打开显示，然后点击屏幕模式")!!
        assertEquals(listOf(PlanStep.Act(Action.LaunchApp("com.android.settings")), rule("「显示」を押して"), rule("「屏幕模式」を押して")), p.steps)
        assertTrue(p.ruleOnly)
        val q = plan("在时钟里，打开秒表标签")!!
        assertEquals(listOf(PlanStep.Act(Action.LaunchApp("com.sec.android.app.clockpackage")), rule("「秒表」を押して")), q.steps)
        val s = plan("打开设置然后点击WLAN")!!
        assertEquals(listOf(rule("打开设置"), rule("「WLAN」を押して")), s.steps)
        val t = plan("打开设置，点击连接，再点击WLAN")!!
        assertEquals(listOf(rule("打开设置"), rule("「连接」を押して"), rule("「WLAN」を押して")), t.steps)
        val u = plan("打开设置里的显示")!!
        assertEquals(listOf(PlanStep.Act(Action.LaunchApp("com.android.settings")), rule("「显示」を押して")), u.steps)
    }

    @Test fun laterOpenClauseTapsOnScreen() {
        assertEquals(listOf(rule("打开时钟"), rule("「计时器」を押して")), plan("打开时钟，然后打开计时器")!!.steps)
    }

    @Test fun nothingToSplit() {
        for (c in listOf("打开设置", "WLAN开着吗？", "告诉我页面标题", "返回", "点击声音和振动", "输入盐和胡椒")) assertNull(plan(c), c)
    }

    @Test fun questionFirstGoesToTheBrainWhole() {
        assertNull(plan("告诉我页面标题，然后返回"))
    }

    @Test fun arithmetic() {
        val p = plan("用计算器算12乘3")!!
        assertEquals(listOf(
            PlanStep.Act(Action.LaunchApp(calcPkg)), rule("「クリア」を押して", optional = true),
            rule("「1」を押して"), rule("「2」を押して"), rule("「かける」を押して"), rule("「3」を押して"),
            rule("「イコール」を押して"), PlanStep.ReadCalculator("36"),
        ), p.steps)
        fun answer(c: String) = (plan(c)?.steps?.last() as? PlanStep.ReadCalculator)?.expected
        assertEquals("25", answer("在计算器里算100除以4"))
        assertEquals("14", answer("计算2加3乘4"))
        assertEquals("1.5", answer("用计算器计算3÷2"))
        assertEquals("-7", answer("3减10等于多少，用计算器算"))
        assertEquals("170", answer("计算一下17乘以10等于多少"))
        // Not arithmetic: no operator, no calculator and no 计算, another app.
        assertNull(answer("用计算器算12"))
        assertNull(answer("12乘3"))
        assertNull(answer("12乘3等于多少"))
        assertNull(answer("在设置里算12乘3"))
        assertNull(plan("打开计算器"))
    }

    @Test fun goalInAnAppRunsWithoutTheBrain() {
        val goal = CommandPlanner.inAppPrefix("计算器", zh) + "算17乘10"
        assertEquals("170", (plan(goal)?.steps?.last() as? PlanStep.ReadCalculator)?.expected)
    }

    @Test fun goalPlace() {
        assertEquals("关于手机", CommandPlanner.goalPlace("在关于手机里读取型号名称", zh))
        assertEquals("闹钟", CommandPlanner.goalPlace("打开闹钟标签，然后读第一个时间", zh))
        assertNull(CommandPlanner.goalPlace("读取下一个闹钟时间", zh))
    }

    // ---------------------------------------------------------------- cross-app

    @Test fun crossApp() {
        assertTrue(CrossApp.isCrossApp("在设置里读取型号名称，然后在Chrome里输入", apps, zh))
        assertTrue(CrossApp.isCrossApp("用微信把图库里的照片发给妈妈", apps, zh))
        assertFalse(CrossApp.isCrossApp("在时钟里打开计时器标签", apps, zh))
        assertFalse(CrossApp.isCrossApp("WLAN开着吗？", apps, zh))
        // 设置闹钟 is "set an alarm", not the Settings app.
        assertFalse(CrossApp.isCrossApp("在时钟里设置闹钟", apps, zh))
        assertFalse(CrossApp.isCrossApp("用计算器算12乘3", apps, zh))
    }

    // ---------------------------------------------------------------- which app? / yes / no

    private val tubes = listOf(
        AppEntry("YouTube", "com.google.android.youtube"),
        AppEntry("YouTube", "com.google.android.youtube.tv"),
        AppEntry("YouTube", "com.google.android.apps.youtube.kids"),
    )

    @Test fun chooser() {
        val q = assertNotNull(AppChoice.ambiguousLaunch("打开YouTube", tubes, zh))
        assertTrue(AppChoice.question(q, zh).contains("YouTube"))
        for ((t, i) in listOf("第一个" to 0, "1" to 0, "第二个" to 1, "2号" to 1, "第三个" to 2, "最后一个" to 2, "kids" to 2)) {
            assertEquals(AppChoice.Answer.Pick(i), AppChoice.parseAnswer(t, q), t)
        }
        assertIs<AppChoice.Answer.Cancel>(AppChoice.parseAnswer("算了", q))
    }

    @Test fun yesNoStop() {
        for (s in listOf("是", "是的", "好的", "可以", "确定", "对")) assertTrue(StopWords.isYes(s), s)
        for (s in listOf("不", "不是", "不要", "不用了", "取消", "不可以")) assertTrue(StopWords.isNo(s), s)
        for (s in listOf("停", "停止", "取消", "等一下", "算了")) assertTrue(StopWords.isStop(s), s)
        for (s in listOf("打开秒表", "停止计时器")) assertFalse(StopWords.isStop(s) || StopWords.isYes(s), s)
    }
}
