package dev.contralto.core.mode

import dev.contralto.core.i18n.Lang
import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.SafetyPolicy
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.Verdict
import dev.contralto.core.mode.Driving.Nav
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DrivingTest {
    /** 12-28: "How far was my run?" was answered with "I couldn't read that from the navigation screen". */
    @Test fun aDistanceOrATimeIsAboutTheWayOnlyWhileNavigating() {
        for ((c, lang, nav) in listOf(
            Triple("How far was my run?", Lang.EN, Nav.Distance), Triple("How much time left on the timer? Time left?", Lang.EN, Nav.Eta), Triple("How long until the oven is done?", Lang.EN, Nav.Eta),
            Triple("今日は何キロ走った？", Lang.JA, Nav.Distance), Triple("タイマーはあと何分？", Lang.JA, Nav.Eta), Triple("充電はあとどれくらい？", Lang.JA, Nav.Distance),
            Triple("我今天跑了几公里？", Lang.ZH, Nav.Distance), Triple("计时器还有多久？", Lang.ZH, Nav.Eta),
        )) {
            assertNull(Driving.parse(c, lang, navigating = { false }), c)
            assertEquals(nav, Driving.parse(c, lang, navigating = { true }), c)
        }
        // Clear words for the rest of the way count anywhere.
        for ((c, lang, nav) in listOf(
            Triple("How far to go?", Lang.EN, Nav.Distance), Triple("How far do we have left?", Lang.EN, Nav.Distance), Triple("How long until we arrive?", Lang.EN, Nav.Eta), Triple("What's my ETA?", Lang.EN, Nav.Eta),
            Triple("あと何キロ？", Lang.JA, Nav.Distance), Triple("残りの距離は？", Lang.JA, Nav.Distance), Triple("あと何分で着く？", Lang.JA, Nav.Eta),
            Triple("还有多远？", Lang.ZH, Nav.Distance), Triple("还有几公里？", Lang.ZH, Nav.Distance), Triple("几点到？", Lang.ZH, Nav.Eta),
        )) assertEquals(nav, Driving.parse(c, lang, navigating = { false }), c)
    }

    @Test fun navigationCommands() {
        assertEquals(Nav.Eta, Driving.parse("あと何分で着く？"))
        assertEquals(Nav.Eta, Driving.parse("到着時刻を教えて"))
        assertEquals(Nav.Eta, Driving.parse("到着は何時？"))
        assertEquals(Nav.SetDestination("新宿駅"), Driving.parse("新宿駅までナビして"))
        assertEquals(Nav.SetDestination("新宿駅"), Driving.parse("新宿駅まで案内して"))
        assertEquals(Nav.SetDestination("新宿駅"), Driving.parse("新宿駅に行きたい"))
        assertEquals(Nav.SetDestination("東京駅"), Driving.parse("目的地を東京駅に変えて"))
        assertEquals("新宿駅へのナビを開始しますか？", Driving.destinationQuestion("新宿駅", navigating = false))
        assertEquals("目的地を東京駅に変更しますか？", Driving.destinationQuestion("東京駅", navigating = true))
        assertEquals(Nav.Eta, Driving.parse("何時に着く？"))
        assertEquals(Nav.NextTurn, Driving.parse("次はどこで曲がる？"))
        assertEquals(Nav.Distance, Driving.parse("あと何キロ？"))
        assertEquals(Nav.Route, Driving.parse("ルートを教えて"))
        assertEquals(Nav.NextTurn, Driving.parse("次はどこで曲がる？"))
        assertEquals(Nav.Distance, Driving.parse("あと何キロ？"))
        assertEquals(Nav.SetDestination("東京駅"), Driving.parse("目的地を東京駅に変更して"))
        assertEquals(Nav.AddStop("コンビニ"), Driving.parse("途中でコンビニに寄って"))
        assertEquals(Nav.AddStop("ガソリンスタンド"), Driving.parse("ガソリンスタンドを経由地に追加して"))
        assertEquals(Nav.AvoidTolls, Driving.parse("有料道路を避けて"))
        assertEquals(Nav.StopNavigation, Driving.parse("ナビを終了して"))
        assertNull(Driving.parse("設定でディスプレイを開いて"))
        assertNull(Driving.parse("電卓で12かける3を計算して"))
        assertTrue(Nav.Eta.readOnly && !Nav.StopNavigation.readOnly)
    }

    @Test fun stateChangesAskFirst() {
        assertEquals("目的地を東京駅に変更しますか？", Driving.confirmQuestion(Nav.SetDestination("東京駅")))
        assertEquals("ナビを終了しますか？", Driving.confirmQuestion(Nav.StopNavigation))
        assertNull(Driving.confirmQuestion(Nav.Eta))
    }

    private fun n(id: Int, text: String, top: Int) = UiNode(id, -1, text = text, bounds = Bounds(0, top, 900, top + 100))
    private val navScreen = listOf(
        n(0, "300 m", 50), n(1, "国道1号 方面 右折", 60),
        n(2, "12 分", 1800), n(3, "5.3 km · 13:45 到着", 1850), n(4, "終了", 1900),
    )

    @Test fun readOnlyAnswersComeFromTheMapsNodes() {
        assertEquals("あと12分、13:45に到着予定です", Driving.answer(Nav.Eta, navScreen))
        assertEquals("300m先、国道1号 方面 右折", Driving.answer(Nav.NextTurn, navScreen))
        assertEquals("残りは5.3kmです", Driving.answer(Nav.Distance, navScreen))
        assertNull(Driving.answer(Nav.Eta, listOf(n(0, "検索", 10))))
        assertTrue(Driving.isNavigating(ScreenSnapshot(Driving.MAPS, null, 900, 2160, navScreen)))
        assertTrue(!Driving.isNavigating(ScreenSnapshot("other", null, 900, 2160, navScreen)))
        assertTrue(!Driving.isNavigatingLabels(listOf("検索", "12 分")))
    }

    private val allow = object : SafetyPolicy { override fun check(action: Action, screen: ScreenSnapshot) = Verdict.Allow }
    private val maps = ScreenSnapshot(Driving.MAPS, null, 900, 2160, navScreen.map { if (it.id == 4) it.copy(clickable = true) else it })

    @Test fun neverEndsNavigationWithoutYes() {
        val g = Driving.NavigationGuard(allow) { "ナビを終了して" }
        assertEquals(Verdict.Confirm("ナビを終了しますか？"), g.check(Action.ClickNode(4), maps))
        assertEquals(Verdict.Confirm("ナビを終了しますか？"), Driving.NavigationGuard(allow) { "あと何分？" }.check(Action.Tap(10, 1950), maps))
        assertEquals(Verdict.Allow, g.check(Action.ClickNode(2), maps)) // not a committing control
        // Already confirmed up front: the final tap is not asked again.
        assertEquals(Verdict.Allow, Driving.NavigationGuard(allow, { true }) { "ナビを終了して" }.check(Action.ClickNode(4), maps))
        assertEquals(Verdict.Allow, g.check(Action.ClickNode(4), maps.copy(packageName = "other")))
    }

    @Test fun drivingModeKeepsContraltoInsideMaps() {
        var on = true
        val d = Driving.DrivingLimits(allow) { on }
        val other = ScreenSnapshot("com.android.settings", null, 900, 2160, emptyList())
        assertTrue(d.check(Action.ClickNode(0), other) is Verdict.Block)
        assertTrue(d.check(Action.LaunchApp("com.android.chrome"), maps) is Verdict.Block)
        assertTrue(d.check(Action.Home, maps) is Verdict.Block)
        assertEquals(Verdict.Allow, d.check(Action.Answer("x"), other)) // read-only answers anywhere
        assertEquals(Verdict.Allow, d.check(Action.ClickNode(2), maps))
        on = false
        assertEquals(Verdict.Allow, d.check(Action.ClickNode(0), other))
        assertTrue(Driving.active(Driving.Mode.AUTO, navigating = true) && !Driving.active(Driving.Mode.AUTO, false))
        assertTrue(Driving.active(Driving.Mode.ON, false) && !Driving.active(Driving.Mode.OFF, true))
    }

    @Test fun navigationServiceFromDumpsys() {
        val on = """  * ServiceRecord{244e1c1 u0 com.google.android.apps.maps/com.google.android.libraries.geo.navcore.service.base.NavigationService c:com.google.android.apps.maps}
    intent={cmp=com.google.android.apps.maps/com.google.android.libraries.geo.navcore.service.base.NavigationService}
    isForeground=true foregroundId=1 types=0x00000008"""
        assertTrue(Driving.navigationServiceRunning(on))
        assertTrue(!Driving.navigationServiceRunning(on.replace("isForeground=true", "isForeground=false")))
        assertTrue(!Driving.navigationServiceRunning("  * ServiceRecord{bf1c9c8 u0 com.google.android.apps.maps/androidx.room.MultiInstanceInvalidationService}\n    isForeground=true"))
    }

    @Test fun avoidCodesAndQuestions() {
        assertEquals(Nav.AvoidTolls, Driving.parse("フェリーを避けて"))
        assertEquals("t", Driving.avoidCodes("有料道路を避けて"))
        assertEquals("h", Driving.avoidCodes("高速を使わないで"))
        assertEquals("f", Driving.avoidCodes("フェリーを避けて"))
        assertEquals("高速道路を避けるルートにしますか？", Driving.avoidQuestion("h"))
    }

    @Test fun endNavigationSteps() {
        assertEquals(Driving.EndStep.Exit(4), Driving.endStep(navScreen))
        val search = listOf(
            UiNode(10, -1, contentDescription = "戻る", bounds = Bounds(0, 0, 100, 100), clickable = true),
            UiNode(11, -1, resourceId = "com.google.android.apps.maps:id/search_omnibox_edit_text", editable = true, bounds = Bounds(100, 0, 800, 100)),
            UiNode(12, -1, contentDescription = "閉じる", bounds = Bounds(0, 900, 100, 1000), clickable = true),
        )
        assertEquals(Driving.EndStep.CloseSearch(10), Driving.endStep(search))
        assertEquals(Driving.EndStep.Exit(5), Driving.endStep(search + UiNode(5, -1, resourceId = "x:id/close_navigation_button", bounds = Bounds(0, 1900, 100, 2000))))
        assertNull(Driving.endStep(listOf(UiNode(10, -1, contentDescription = "戻る", bounds = Bounds(0, 0, 100, 100)))))  // no search shown
    }
}
