package dev.contralto.core.i18n

import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.Resolution
import dev.contralto.core.rules.AppAliases
import dev.contralto.core.rules.AppMatcher
import dev.contralto.core.rules.NodeMatcher
import dev.contralto.core.rules.RuleResolver
import dev.contralto.core.rules.S1Fixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** App names and screen labels in any device language, said in any of Contralto's languages. */
class CrossLocaleMatchTest {
    private val jaPhone = S1Fixtures.apps
    private val enPhone = listOf(
        AppEntry("Settings", "com.android.settings"),
        AppEntry("Clock", "com.sec.android.app.clockpackage"),
        AppEntry("Calculator", "com.sec.android.app.popupcalculator"),
        AppEntry("Gallery", "com.sec.android.gallery3d"),
        AppEntry("Messages", "com.samsung.android.messaging"),
    )
    private val zhPhone = listOf(
        AppEntry("设置", "com.android.settings"),
        AppEntry("相机", "com.sec.android.app.camera"),
        AppEntry("时钟", "com.sec.android.app.clockpackage"),
        AppEntry("计算器", "com.sec.android.app.popupcalculator"),
        AppEntry("Chrome", "com.android.chrome"),
        AppEntry("相册", "com.sec.android.gallery3d"),
        AppEntry("日历", "com.samsung.android.calendar"),
        AppEntry("信息", "com.samsung.android.messaging"),
        AppEntry("微信", "com.tencent.mm"),
    )

    private fun pkg(spoken: String, apps: List<AppEntry>) = (AppMatcher.match(spoken, apps) as? AppMatcher.Result.Match)?.app?.packageName

    @Test fun anyLanguageOnAChinesePhone() {
        for (s in listOf("设置", "Settings", "設定", "せってい")) assertEquals("com.android.settings", pkg(s, zhPhone), s)
        for (s in listOf("计算器", "calculator", "電卓")) assertEquals("com.sec.android.app.popupcalculator", pkg(s, zhPhone), s)
        for (s in listOf("时钟", "闹钟", "秒表", "clock", "stopwatch", "時計", "タイマー")) assertEquals("com.sec.android.app.clockpackage", pkg(s, zhPhone), s)
        for (s in listOf("相册", "gallery", "ギャラリー")) assertEquals("com.sec.android.gallery3d", pkg(s, zhPhone), s)
        for (s in listOf("浏览器", "谷歌浏览器", "クローム")) assertEquals("com.android.chrome", pkg(s, zhPhone), s)
        assertEquals("com.tencent.mm", pkg("WeChat", zhPhone))
        assertEquals("com.samsung.android.messaging", pkg("短信", zhPhone))
    }

    @Test fun anyLanguageOnAnEnglishPhone() {
        for (s in listOf("Settings", "设置", "設定")) assertEquals("com.android.settings", pkg(s, enPhone), s)
        for (s in listOf("alarm", "timer", "秒表", "アラーム")) assertEquals("com.sec.android.app.clockpackage", pkg(s, enPhone), s)
        assertEquals("com.samsung.android.messaging", pkg("text messages", enPhone))
    }

    @Test fun englishAndChineseOnAJapanesePhone() {
        for (s in listOf("settings", "设置")) assertEquals("com.android.settings", pkg(s, jaPhone), s)
        for (s in listOf("calculator", "计算器")) assertEquals("com.sec.android.app.popupcalculator", pkg(s, jaPhone), s)
        assertEquals("com.sec.android.app.clockpackage", pkg("stopwatch", jaPhone))
        assertEquals("com.sec.android.app.camera", pkg("相机", jaPhone))
    }

    @Test fun theDeviceLabelWinsOverBuiltInNames() {
        // An app labelled 计算器 by the user's launcher beats the calculator's built-in names.
        val apps = listOf(AppEntry("计算器", "com.example.calc"), AppEntry("Calculator", "com.sec.android.app.popupcalculator"))
        assertEquals("com.example.calc", pkg("计算器", apps))
        assertEquals("com.sec.android.app.popupcalculator", pkg("Calculator", apps))
    }

    @Test fun unknownPackageFoundByAChineseLabel() {
        assertEquals(AppAliases.forApp(AppEntry("Clock", "com.sec.android.app.clockpackage")), AppAliases.forApp(AppEntry("时钟", "vendor.clock")))
    }

    @Test fun wifiIsWlanOnChineseSettings() {
        val b = S1Fixtures.Builder()
        val row = b.add(clickable = true)
        b.add(parent = row, text = "WLAN")
        val bt = b.add(clickable = true)
        b.add(parent = bt, text = "蓝牙")
        val s = b.build()
        assertEquals(row, (NodeMatcher(s).find("Wi-Fi") as NodeMatcher.Result.Match).node.id)
        assertEquals(row, (NodeMatcher(s).find("无线网") as NodeMatcher.Result.Match).node.id)
        assertEquals(bt, (NodeMatcher(s).find("Bluetooth") as NodeMatcher.Result.Match).node.id)
        val r = RuleResolver { LangDetect.decide(it, Lang.EN) }.resolve("tap Wi-Fi", s, emptyList())
        assertEquals(listOf<Action>(Action.ClickNode(row)), (r as Resolution.Resolved).actions)
    }

    @Test fun calculatorKeysByEnglishAndChineseNames() {
        val calc = S1Fixtures.calculator
        val plus = NodeMatcher(calc).find("+")
        assertIs<NodeMatcher.Result.Match>(plus)
        for (s in listOf("plus", "加", "加号")) assertEquals(plus.node.id, (NodeMatcher(calc).find(s) as NodeMatcher.Result.Match).node.id, s)
        val seven = NodeMatcher(calc).find("7") as NodeMatcher.Result.Match
        assertEquals(seven.node.id, (NodeMatcher(calc).find("seven") as NodeMatcher.Result.Match).node.id)
        assertIs<NodeMatcher.Result.Match>(NodeMatcher(calc).find("equals"))
        assertIs<NodeMatcher.Result.Match>(NodeMatcher(calc).find("等于"))
    }
}
