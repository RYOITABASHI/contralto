package dev.contralto.core.i18n

import dev.contralto.core.AppEntry
import dev.contralto.core.mode.Driving
import dev.contralto.core.mode.Driving.Nav
import dev.contralto.core.mode.Layouts
import dev.contralto.core.mode.Layouts.Arrangement
import dev.contralto.core.mode.Layouts.Request
import dev.contralto.core.mode.Panes
import dev.contralto.core.mode.DeviceStatus.Query as Q
import dev.contralto.core.mode.SettingsPages.Page as P
import dev.contralto.core.rules.ChoiceForget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** English and Simplified Chinese forms of the split-screen / layout / driving / choice-forget commands and texts. */
class ModePhrasesTest {
    private val maps = "com.google.android.apps.maps"
    private val yt = "com.google.android.youtube"
    private val chrome = "com.android.chrome"
    private val en = listOf(AppEntry("Maps", maps), AppEntry("YouTube", yt), AppEntry("Chrome", chrome), AppEntry("Calendar", "c.cal"))
    private val zh = listOf(AppEntry("地图", maps), AppEntry("YouTube", yt), AppEntry("Chrome", chrome), AppEntry("日历", "c.cal"))

    @Test fun englishLayouts() {
        val l = Lang.EN
        assertEquals(Request.Split(listOf(maps, yt), Arrangement.ANY), Layouts.parse("Open Maps and YouTube in split screen", en, l))
        assertEquals(Request.Split(listOf(maps, yt), Arrangement.SIDE_BY_SIDE), Layouts.parse("YouTube on the right and Maps on the left", en, l))
        assertEquals(Request.Split(listOf(maps, yt), Arrangement.STACKED), Layouts.parse("Maps and YouTube top and bottom", en, l))
        assertEquals(Request.Split(listOf(maps, yt), Arrangement.SIDE_BY_SIDE), Layouts.parse("put Maps and YouTube side by side", en, l))
        assertEquals(Request.Split(listOf(maps, yt, chrome), Arrangement.ANY), Layouts.parse("Maps, YouTube and Chrome in three panes", en, l))
        assertEquals(Request.Popup(yt), Layouts.parse("open YouTube in a pop-up window", en, l))
        assertEquals(Request.Exit(null), Layouts.parse("exit split screen", en, l))
        assertEquals(Request.Exit(null), Layouts.parse("go back to full screen", en, l))
        assertEquals(Request.Exit(maps), Layouts.parse("make Maps full screen", en, l))
        assertEquals(Request.Unknown("Foo"), Layouts.parse("open Foo in a pop-up", en, l))
        assertNull(Layouts.parse("open YouTube", en, l))
        assertNull(Layouts.parse("search for split pea soup", en, l))
        assertEquals(Layouts.Fallback.POPUP, Layouts.fallbackAnswer("a pop-up please", l))
        assertEquals(Layouts.Fallback.FULLSCREEN, Layouts.fallbackAnswer("full screen", l))
        assertEquals(Layouts.Fallback.NONE, Layouts.fallbackAnswer("never mind", l))
    }

    @Test fun chineseLayouts() {
        val l = Lang.ZH
        assertEquals(Request.Split(listOf(maps, yt), Arrangement.ANY), Layouts.parse("把地图和YouTube分屏", zh, l))
        assertEquals(Request.Split(listOf(maps, yt), Arrangement.SIDE_BY_SIDE), Layouts.parse("左边地图，右边YouTube", zh, l))
        assertEquals(Request.Split(listOf(maps, yt), Arrangement.STACKED), Layouts.parse("地图和YouTube上下分屏", zh, l))
        assertEquals(Request.Split(listOf(maps, yt, chrome), Arrangement.ANY), Layouts.parse("三分屏：地图、YouTube、Chrome", zh, l))
        assertEquals(Request.Popup(yt), Layouts.parse("用小窗打开YouTube", zh, l))
        assertEquals(Request.Popup(yt), Layouts.parse("YouTube小窗", zh, l))
        assertEquals(Request.Exit(null), Layouts.parse("退出分屏", zh, l))
        assertEquals(Request.Exit(null), Layouts.parse("恢复全屏", zh, l))
        assertEquals(Request.Exit(maps), Layouts.parse("把地图全屏", zh, l))
        assertNull(Layouts.parse("打开YouTube", zh, l))
        assertEquals(Layouts.Fallback.POPUP, Layouts.fallbackAnswer("小窗", l))
        assertEquals(Layouts.Fallback.FULLSCREEN, Layouts.fallbackAnswer("全屏", l))
    }

    @Test fun englishNavigation() {
        val l = Lang.EN
        assertEquals(Nav.SetDestination("Shinjuku Station"), Driving.parse("Navigate to Shinjuku Station", l))
        assertEquals(Nav.SetDestination("Tokyo Station"), Driving.parse("change the destination to Tokyo Station", l))
        assertEquals(Nav.AddStop("a gas station"), Driving.parse("add a stop at a gas station", l))
        assertEquals(Nav.AvoidTolls, Driving.parse("avoid tolls", l))
        assertEquals(Nav.StopNavigation, Driving.parse("stop navigation", l))
        assertEquals(Nav.StartNavigation, Driving.parse("start navigation", l))
        assertEquals(Nav.Eta, Driving.parse("When will we arrive?", l))
        assertEquals(Nav.NextTurn, Driving.parse("where do I turn?", l))
        assertEquals(Nav.Distance, Driving.parse("How far is it?", l))
        assertEquals(Nav.Route, Driving.parse("which route?", l))
        // "go to" opens screens and apps (tier 0), never navigation.
        assertNull(Driving.parse("go to Wi-Fi settings", l))
        assertNull(Driving.parse("open YouTube", l))
        assertEquals("th", Driving.avoidCodes("avoid tolls and highways", l))
        assertEquals("Take a route that avoids tolls and highways?", Driving.avoidQuestion("th", l))
        assertEquals("Start navigation to Shinjuku?", Driving.destinationQuestion("Shinjuku", false, l))
        assertEquals("Change the destination to Shinjuku?", Driving.confirmQuestion(Nav.SetDestination("Shinjuku"), l))
    }

    @Test fun chineseNavigation() {
        val l = Lang.ZH
        assertEquals(Nav.SetDestination("北京站"), Driving.parse("导航到北京站", l))
        assertEquals(Nav.SetDestination("上海站"), Driving.parse("把目的地改成上海站", l))
        assertEquals(Nav.AddStop("加油站"), Driving.parse("途中去加油站", l))
        assertEquals(Nav.AvoidTolls, Driving.parse("避开收费路", l))
        assertEquals(Nav.StopNavigation, Driving.parse("结束导航", l))
        assertEquals(Nav.StartNavigation, Driving.parse("开始导航", l))
        assertEquals(Nav.Eta, Driving.parse("几点到？", l))
        assertEquals(Nav.NextTurn, Driving.parse("在哪里转弯", l))
        assertEquals(Nav.Distance, Driving.parse("还有多远", l))
        assertEquals(Nav.Route, Driving.parse("走哪条路", l))
        assertNull(Driving.parse("去设置", l))
        assertEquals("th", Driving.avoidCodes("避开收费和高速", l))
        assertEquals("要改为避开收费道路和高速公路的路线吗？", Driving.avoidQuestion("th", l))
        assertEquals("要开始导航到北京站吗？", Driving.destinationQuestion("北京站", false, l))
    }

    @Test fun japaneseIsTheDefault() {
        assertEquals(Nav.SetDestination("新宿駅"), Driving.parse("新宿駅までナビして"))
        assertNull(Driving.parse("Navigate to Shinjuku"))
        assertEquals("新宿駅へのナビを開始しますか？", Driving.destinationQuestion("新宿駅", false))
    }

    @Test fun deviceStatusQuestions() {
        val w = dev.contralto.core.mode.DeviceStatus.Query.WIFI
        val b = dev.contralto.core.mode.DeviceStatus.Query.BLUETOOTH
        fun en(t: String) = dev.contralto.core.mode.DeviceStatus.parse(t, Lang.EN)
        fun zh(t: String) = dev.contralto.core.mode.DeviceStatus.parse(t, Lang.ZH)
        for (t in listOf("Is Wi-Fi on?", "is the wifi connected", "Wi-Fi status", "what's the Wi-Fi status?", "am I connected to Wi-Fi?",
            "check the wifi status")) assertEquals(w, en(t), t)
        for (t in listOf("Is Bluetooth on?", "Bluetooth status", "is bluetooth connected")) assertEquals(b, en(t), t)
        for (t in listOf("turn on Wi-Fi", "open Wi-Fi settings", "Wi-Fi", "turn off bluetooth", "connect to Wi-Fi")) assertNull(en(t), t)
        for (t in listOf("WiFi连上了吗", "WLAN开着吗", "Wi-Fi状态", "无线网络连接了吗", "WiFi是开着的吗")) assertEquals(w, zh(t), t)
        for (t in listOf("蓝牙开了吗", "蓝牙状态", "蓝牙连上了吗")) assertEquals(b, zh(t), t)
        for (t in listOf("打开WLAN", "关闭蓝牙", "打开WiFi设置", "WiFi")) assertNull(zh(t), t)
        assertEquals(w, dev.contralto.core.mode.DeviceStatus.parse("Is Wi-Fi on?")) // the Japanese table also reads Latin "Wi-Fi"
        assertEquals("Wi-Fi is on but not connected to any network", dev.contralto.core.mode.DeviceStatus.wifiAnswer(true, false, Lang.EN))
        assertEquals("蓝牙已关闭", dev.contralto.core.mode.DeviceStatus.bluetoothAnswer(false, Lang.ZH))
        assertEquals("Wi-Fiはオンで、接続されています", dev.contralto.core.mode.DeviceStatus.wifiAnswer(true, true))
    }

    @Test fun moreDeviceStatusQuestions() {
        fun en(t: String) = dev.contralto.core.mode.DeviceStatus.parse(t, Lang.EN)
        fun zh(t: String) = dev.contralto.core.mode.DeviceStatus.parse(t, Lang.ZH)
        val enCases = mapOf(
            "What's the battery level?" to Q.BATTERY, "how much battery is left" to Q.BATTERY, "is the phone charging?" to Q.BATTERY,
            "What time is it?" to Q.TIME, "what's the time" to Q.TIME, "What's the date today?" to Q.DATE, "what day is it" to Q.DATE,
            "What's the volume?" to Q.VOLUME, "is the phone on silent?" to Q.RINGER, "is it on vibrate?" to Q.RINGER,
            "Is airplane mode on?" to Q.AIRPLANE, "is mobile data on" to Q.MOBILE_DATA, "Is location on?" to Q.LOCATION,
            "is do not disturb on?" to Q.DND,
        )
        for ((t, q) in enCases) assertEquals(q, en(t), t)
        for (t in listOf("turn up the volume", "set the volume to 5", "turn on airplane mode", "open battery settings", "mute",
            "what time will we arrive?", "how long until we arrive?", "turn on do not disturb")) assertNull(en(t), t)
        val zhCases = mapOf(
            "电量还有多少？" to Q.BATTERY, "电池还剩多少" to Q.BATTERY, "现在几点" to Q.TIME, "几点了" to Q.TIME, "今天几号" to Q.DATE,
            "今天星期几" to Q.DATE, "音量是多少" to Q.VOLUME, "是静音模式吗" to Q.RINGER, "飞行模式开着吗" to Q.AIRPLANE,
            "移动数据开了吗" to Q.MOBILE_DATA, "定位开着吗" to Q.LOCATION, "勿扰模式开了吗" to Q.DND,
        )
        for ((t, q) in zhCases) assertEquals(q, zh(t), t)
        for (t in listOf("把音量调大", "打开飞行模式", "关闭定位", "几点到", "静音", "打开勿扰模式")) assertNull(zh(t), t)
        val D = dev.contralto.core.mode.DeviceStatus
        assertEquals("Battery at 80%, charging", D.batteryAnswer(80, true, Lang.EN))
        assertEquals("It's 9:05", D.timeAnswer(9, 5, Lang.EN))
        assertEquals("Thursday, December 18", D.dateAnswer(12, 18, 4, Lang.EN))
        assertEquals("今天是12月18日，星期四", D.dateAnswer(12, 18, 4, Lang.ZH))
        assertEquals("Airplane mode is off", D.onOffAnswer(Q.AIRPLANE, false, Lang.EN))
        assertEquals("飞行模式已打开", D.onOffAnswer(Q.AIRPLANE, true, Lang.ZH))
        assertEquals("12月18日、木曜日です", D.dateAnswer(12, 18, 4))
        assertEquals("電池は80%、充電中です", D.batteryAnswer(80, true))
    }

    @Test fun internetArrivalAndBareChangeRequests() {
        fun en(t: String) = dev.contralto.core.mode.DeviceStatus.parse(t, Lang.EN)
        fun zh(t: String) = dev.contralto.core.mode.DeviceStatus.parse(t, Lang.ZH)
        for (t in listOf("is the internet working", "am I online?", "is the internet connected", "check the internet status"))
            assertEquals(Q.INTERNET, en(t), t)
        for (t in listOf("网络通吗", "能上网吗", "网络连上了吗", "有网吗")) assertEquals(Q.INTERNET, zh(t), t)
        // The recogniser drops "?": a bare "X on / off / up" is a change request, a question word keeps it a question.
        for (t in listOf("Wi-Fi off", "wifi on", "airplane mode off", "volume up", "bluetooth off")) assertNull(en(t), t)
        assertEquals(Q.WIFI, en("is wifi on"))
        for (t in listOf("WiFi关掉", "蓝牙打开", "音量大一点", "飞行模式关闭")) assertNull(zh(t), t)
        assertEquals(Q.AIRPLANE, zh("飞行模式关着吗"))
        // Arrival / leaving is navigation, not the clock.
        for (t in listOf("what time will we arrive", "what time do we get there", "when will we arrive")) assertNull(en(t), t)
        for (t in listOf("几点到", "几点到达", "几点出发")) assertNull(zh(t), t)
        assertEquals(Q.TIME, en("what time is it"))
        assertEquals(Q.TIME, zh("现在几点"))
        val D = dev.contralto.core.mode.DeviceStatus
        val wifi = listOf(dev.contralto.core.mode.DeviceStatus.Net(setOf("WIFI")))
        val vpnOnly = listOf(dev.contralto.core.mode.DeviceStatus.Net(setOf("VPN")))
        assertEquals("Connected through Wi-Fi", D.internetAnswer(wifi, Lang.EN))
        assertEquals("没有连接到互联网", D.internetAnswer(vpnOnly, Lang.ZH))
        assertEquals("Wi-Fiでつながっています", D.internetAnswer(wifi))
    }

    @Test fun spokenArithmetic() {
        val A = dev.contralto.core.mode.Arithmetic
        assertEquals("It's 36", A.answer("What's 12 times 3?", Lang.EN))
        assertEquals("It's 15", A.answer("12 plus 3", Lang.EN))
        assertEquals("It's about 3.33", A.answer("what is 10 divided by 3", Lang.EN))
        assertEquals("It's minus 2", A.answer("3 minus 5", Lang.EN))
        assertEquals("You can't divide by zero", A.answer("5 divided by 0", Lang.EN))
        assertEquals("It's 14", A.answer("2 plus 3 times 4", Lang.EN))
        assertNull(A.answer("open the calculator and do 12 times 3", Lang.EN))
        assertNull(A.answer("open YouTube", Lang.EN))
        assertEquals("等于36", A.answer("12乘以3等于多少", Lang.ZH))
        assertEquals("等于15", A.answer("12加3", Lang.ZH))
        assertEquals("等于2.5", A.answer("10除以4", Lang.ZH))
        assertEquals("约等于3.33", A.answer("10除以3是多少？", Lang.ZH))
        assertEquals("等于负2", A.answer("3减5", Lang.ZH))
        assertEquals("不能除以0", A.answer("5除以0", Lang.ZH))
        assertNull(A.answer("用计算器算12乘3", Lang.ZH))
        assertEquals("36です", A.answer("12かける3は？"))
    }

    @Test fun settingsPages() {
        fun en(t: String) = dev.contralto.core.mode.SettingsPages.parse(t, Lang.EN)
        fun zh(t: String) = dev.contralto.core.mode.SettingsPages.parse(t, Lang.ZH)
        assertEquals(P.WIFI, en("Open Wi-Fi settings"))
        assertEquals(P.WIFI, en("open the wifi settings"))
        assertEquals(P.BLUETOOTH, en("show me Bluetooth settings"))
        assertEquals(P.DISPLAY, en("open display settings"))
        assertEquals(P.LOCATION, en("go to location settings"))
        assertEquals(P.SOUND, en("open the settings for sound"))
        assertEquals(P.NOTIFICATIONS, en("open notifications in settings"))
        assertEquals(P.DATE, en("open date and time settings"))
        assertEquals(P.BLUETOOTH, en("open Bluetooth"))
        assertNull(en("open display"))            // generic word without "settings"
        assertNull(en("open settings"))           // the Settings app: tier 0
        assertNull(en("turn on Wi-Fi settings"))
        assertNull(en("open YouTube"))
        assertEquals(P.WIFI, zh("打开WLAN设置"))
        assertEquals(P.BLUETOOTH, zh("打开蓝牙设置"))
        assertEquals(P.BLUETOOTH, zh("打开设置里的蓝牙"))
        assertEquals(P.DISPLAY, zh("打开显示设置"))
        assertEquals(P.SOUND, zh("进入声音设置"))
        assertEquals(P.LOCATION, zh("打开定位设置"))
        assertNull(zh("打开WLAN"))                // a toggle in Chinese
        assertNull(zh("打开蓝牙"))
        assertNull(zh("打开设置"))
        assertEquals("Opened the Wi-Fi settings", dev.contralto.core.mode.SettingsPages.opened(P.WIFI, Lang.EN))
        assertEquals("已打开蓝牙设置", dev.contralto.core.mode.SettingsPages.opened(P.BLUETOOTH, Lang.ZH))
        assertEquals("Wi-Fiの設定を開きました", dev.contralto.core.mode.SettingsPages.opened(P.WIFI))
        assertEquals(P.WIFI, dev.contralto.core.mode.SettingsPages.parse("設定でWi-Fiを開いて"))
    }

    @Test fun forgetChoice() {
        assertEquals("calendar", ChoiceForget.parse("Forget my choice for calendar", Lang.EN))
        assertEquals("calendar", ChoiceForget.parse("forget the calendar choice", Lang.EN))
        assertEquals("calendar", ChoiceForget.parse("ask me again which app to use for the calendar", Lang.EN))
        assertNull(ChoiceForget.parse("open calendar", Lang.EN))
        assertEquals("日历", ChoiceForget.parse("忘记日历的选择", Lang.ZH))
        assertEquals("日历", ChoiceForget.parse("日历用哪个应用，再问我一次", Lang.ZH))
        assertNull(ChoiceForget.parse("打开日历", Lang.ZH))
        assertEquals("カレンダー", ChoiceForget.parse("カレンダーの選択を忘れて"))
    }

    @Test fun paneCues() {
        assertTrue(chrome in Panes.cuePackages("summarize this page", Lang.EN))
        assertTrue("com.google.android.deskclock" in Panes.cuePackages("check the alarm", Lang.EN))
        assertTrue(maps in Panes.cuePackages("what's the ETA", Lang.EN))
        assertTrue(Panes.cuePackages("open YouTube", Lang.EN).isEmpty())
        assertTrue(chrome in Panes.cuePackages("总结这个网页", Lang.ZH))
        assertTrue(maps in Panes.cuePackages("导航还有多久", Lang.ZH))
        assertTrue(chrome in Panes.cuePackages("このページを要約して"))
    }

    @Test fun backgroundNoticeInEachLanguage() {
        val c = Panes.Choice.Background(Panes.NAMED_NOT_SHOWN, linkedSetOf(chrome, yt))
        val label = { p: String -> if (p == chrome) "Chrome" else "YouTube" }
        assertEquals("ChromeとYouTubeは今の画面に見えていないので、バックグラウンドで開きます。画面はこのままです", Panes.backgroundNotice(c, Lang.JA, label))
        assertEquals("I don't see Chrome and YouTube on the screen, so I'll work in the background. Your screen stays as it is",
            Panes.backgroundNotice(c, Lang.EN, label))
        assertEquals("Chrome和YouTube不在当前屏幕上，所以在后台打开，屏幕保持不变", Panes.backgroundNotice(c, Lang.ZH, label))
    }

    @Test fun drivingLimitsAndNavigationGuardSpeakTheCommandLanguage() {
        assertEquals(ModeMessages.En.drivingOnlyNav, ModeMessages.of(Lang.EN).drivingOnlyNav)
        // A worded block reason passes through SafetyReasons unchanged.
        assertEquals(SafetyReasons.Kind.Worded(ModeMessages.Zh.drivingOnlyNav), SafetyReasons.parse(ModeMessages.Zh.drivingOnlyNav))
    }

    private val kana = Regex("[\\u3040-\\u30ff]")
    private val han = Regex("[\\u4e00-\\u9fff]")

    private fun all(m: ModeMessages): List<String> = listOf(
        m.namedNotShown("X"), m.mediaPlaying, m.keepScreen, m.noHomeInPane, m.waitForKeyboard, m.splitEnded,
        m.splitNoPane("p"), m.cannotBackground("p"), m.layoutNeedsScreen, m.showWhileSplit, m.resultShown, m.noResultToShow, m.resultNotShown, m.layoutChanged, m.noVirtualDisplay,
        m.shizuku("READY"), m.shizuku("NOT_RUNNING"), m.shizuku("NO_PERMISSION"), m.shizuku("TOO_OLD"),
        m.hiddenSplit, m.notSplittable, m.noShizukuForLayout, m.keepProtected, m.appNotFound("X"), m.tripleAsk("A", "B", "C"),
        m.cancelled, m.splitDone, m.splitOther(true, false), m.splitOther(false, true), m.keptHiddenSplit, m.couldNotOpen("X"),
        m.openedFullscreen("X"), m.couldNotOpenAny, m.leftAsIs, m.popupOpened("X"), m.popupFailed("X"), m.popupMaximized("X"),
        m.popupMaximizeFailed("X"), m.notSplit, m.splitExited, m.splitExitFailed, m.choiceForgotten("X"), m.choiceNothing("X"),
        m.startNavQuestion("X"), m.changeDestQuestion("X"), m.addStopQuestion("X"), m.avoidQuestion("thf"),
        m.startNavigationQuestion, m.stopNavigationQuestion, m.pressQuestion("X"), m.navStarted("X"), m.navNotStarted,
        m.destUnknown, m.routeChanged, m.navEnded, m.navEndNotFound, m.noMapsOnScreen, m.navUnreadable, m.drivingOnlyNav,
        m.etaFull("5 min", "10:30"), m.etaArrival("10:30"), m.etaMinutes("5 min"), m.remaining("3 km"), m.nextTurn("300 m", "B"),
        m.nextTurn(null, "B"), m.route("X"), m.wifiConnected, m.wifiOnNotConnected, m.wifiOff, m.bluetoothOn, m.bluetoothOff,
        m.battery(50, true), m.loopStopped, m.tooManyBacks, m.settingsNotAvailable, m.settingsPaneLost, m.settingsOpened(dev.contralto.core.mode.SettingsPages.Page.DND), m.internetWifi, m.internetMobile, m.internetNone, m.time(9, 5), m.date(1, 2, 3), m.volume(40), m.volumeMuted, m.ringerNormal, m.ringerVibrate, m.ringerSilent,
        m.onOff(m.airplaneMode, true), m.mobileData, m.location, m.doNotDisturb, m.statusUnknown, m.divByZero, m.arithResult("1", true),
        m.negative("2"),
    )

    @Test fun englishHasNoJapaneseOrChineseAndChineseHasNoKana() {
        all(ModeMessages.En).forEach { assertFalse(kana.containsMatchIn(it) || han.containsMatchIn(it), it) }
        all(ModeMessages.Zh).forEach { assertFalse(kana.containsMatchIn(it), it) }
    }

    @Test fun splitDoneIsThePrefixOfTheOtherArrangementText() {
        for (m in listOf(ModeMessages.Ja, ModeMessages.En, ModeMessages.Zh)) assertTrue(m.splitOther(true, false).startsWith(m.splitDone))
    }

    @Test fun japaneseTextsAreTheOriginals() {
        val m = ModeMessages.Ja
        assertEquals("前の分割画面が残っています。解除して新しく作りますか？", Layouts.HIDDEN_SPLIT)
        assertEquals(m.hiddenSplit, Layouts.HIDDEN_SPLIT)
        assertEquals("キーボードを使い終わったら続けます", Panes.WAIT_FOR_KEYBOARD)
        assertEquals("分割表示が終わったので止めました", Panes.SPLIT_ENDED)
        assertEquals("2画面にしました。この画面の向きでは上下に分けられないので、左右にしました", m.splitOther(true, false))
        assertEquals("有料道路と高速道路を避けるルートにしますか？", m.avoidQuestion("th"))
    }
}
