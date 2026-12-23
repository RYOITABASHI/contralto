package dev.contralto.core.mode

import dev.contralto.core.AppEntry
import dev.contralto.core.Bounds
import dev.contralto.core.mode.Layouts.Arrangement
import dev.contralto.core.mode.Layouts.Request
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LayoutsTest {
    private val maps = "com.google.android.apps.maps"
    private val spotify = "com.spotify.music"
    private val yt = "com.google.android.youtube"
    private val apps = listOf(
        AppEntry("マップ", maps), AppEntry("Spotify", spotify, listOf("スポティファイ")), AppEntry("YouTube", yt, listOf("ユーチューブ")),
        AppEntry("設定", "com.android.settings"), AppEntry("電卓", "com.sec.android.app.popupcalculator"),
    )

    @Test fun phrasings() {
        assertEquals(Request.Split(listOf(maps, spotify), Arrangement.ANY), Layouts.parse("マップとSpotifyを2画面で開いて", apps))
        assertEquals(Request.Split(listOf(maps, yt), Arrangement.SIDE_BY_SIDE), Layouts.parse("左にマップ、右にYouTube", apps))
        assertEquals(Request.Split(listOf(maps, yt), Arrangement.SIDE_BY_SIDE), Layouts.parse("右にユーチューブ、左にマップを開いて", apps))
        assertEquals(Request.Split(listOf(yt, maps), Arrangement.STACKED), Layouts.parse("上にYouTube、下にマップ", apps))
        assertEquals(Request.Split(listOf(maps, spotify), Arrangement.STACKED), Layouts.parse("マップとSpotifyを上下で開いて", apps))
        assertEquals(Request.Split(listOf(maps, spotify, yt), Arrangement.ANY), Layouts.parse("3画面でマップ、Spotify、YouTubeを開いて", apps))
        assertEquals(Request.Popup("com.sec.android.app.popupcalculator"), Layouts.parse("電卓をポップアップで開いて", apps))
        assertEquals(Request.Exit(null), Layouts.parse("2画面をやめて", apps))
        assertEquals(Request.Exit(null), Layouts.parse("全画面にして", apps))
        assertEquals(Request.Exit(maps), Layouts.parse("マップを全画面にして", apps))
        assertTrue(Layouts.parse("ほげとSpotifyを2画面で", apps) is Request.Unknown)
        assertNull(Layouts.parse("設定でディスプレイを開いて", apps))
        assertNull(Layouts.parse("電卓で12かける3を計算して", apps))
        assertNull(Layouts.parse("マップを開いて", apps))
    }

    /** A phone whose launcher list has no entry labelled 設定 / Settings / 设置 (device test, 2026-12-18). */
    private val chrome = "com.android.chrome"
    private val settings = "com.android.settings"
    private val noSettings = listOf(AppEntry("Chrome", chrome), AppEntry("マップ", maps), AppEntry("時計", "com.sec.android.app.clockpackage"))

    @Test fun eachPartOfAPairIsResolvedAndSettingsIsAlwaysThere() {
        val ja = dev.contralto.core.i18n.Lang.JA
        val en = dev.contralto.core.i18n.Lang.EN
        val zh = dev.contralto.core.i18n.Lang.ZH
        assertEquals(Request.Split(listOf(chrome, settings), Arrangement.ANY), Layouts.parse("Chromeと設定を2画面で開いて", noSettings, ja))
        assertEquals(Request.Split(listOf(settings, chrome), Arrangement.ANY), Layouts.parse("せっていとChromeを2画面で開いて", noSettings, ja))
        assertEquals(Request.Split(listOf(chrome, settings), Arrangement.ANY), Layouts.parse("Open Chrome and Settings in split screen", noSettings, en))
        assertEquals(Request.Split(listOf(chrome, settings), Arrangement.ANY), Layouts.parse("把Chrome和设置分屏", noSettings, zh))
        // A system app by its usual name when it is installed under another label.
        assertEquals(Request.Split(listOf("com.sec.android.app.clockpackage", maps), Arrangement.ANY),
            Layouts.parse("時計とマップを2画面で開いて", listOf(AppEntry("Clock", "com.sec.android.app.clockpackage"), AppEntry("マップ", maps)), ja))
        // The unknown part is named, not the whole list.
        assertEquals(Request.Unknown("電卓"), Layouts.parse("設定と電卓を2画面で開いて", noSettings, ja))
        assertEquals(Request.Unknown("ほげ"), Layouts.parse("ほげとSpotifyを2画面で", apps, ja))
        assertEquals(Request.Unknown("Foo"), Layouts.parse("Open Chrome and Foo in split screen", noSettings, en))
        assertEquals(Request.Popup(settings), Layouts.parse("設定をポップアップで開いて", noSettings, ja))
    }

    private val screen = Bounds(0, 0, 1856, 2160)
    private val stack = """RootTask id=4 bounds=[0,0][1856,2160] displayId=0 userId=0
  taskId=7: unknown bounds=[0,0][1856,2160] userId=0 visible=true
  taskId=501: $maps/.Main bounds=[0,0][920,2160] userId=0 visible=true topActivity=x
  taskId=502: $spotify/.Main bounds=[937,0][1856,2160] userId=0 visible=true topActivity=x
RootTask id=9 bounds=[0,0][1856,2160] displayId=17 userId=0
  taskId=600: $yt/.Main bounds=[0,0][1856,2160] userId=0 visible=true
RootTask id=490 bounds=[0,0][1856,2160] displayId=0 userId=0
  taskId=490: $maps/.Old bounds=[0,0][1856,2160] userId=0 visible=false"""

    @Test fun readingAndCheckingTheResult() {
        val s = Layouts.shown(stack)
        assertEquals(listOf(501, 502), s.map { it.taskId }) // display 0, visible, real apps only
        assertEquals(listOf(501, 490), Layouts.tasksOf(stack, maps))
        assertTrue(Layouts.isSplit(s, screen))
        assertEquals(Layouts.Check.Ok, Layouts.check(s, listOf(maps, spotify), Arrangement.ANY, screen))
        assertEquals(Layouts.Check.OtherArrangement(Arrangement.SIDE_BY_SIDE), Layouts.check(s, listOf(maps, spotify), Arrangement.STACKED, screen))
        assertTrue(Layouts.check(s, listOf(spotify, maps), Arrangement.ANY, screen) is Layouts.Check.Failed) // wrong order
        assertTrue(Layouts.check(s, listOf(maps, yt), Arrangement.ANY, screen) is Layouts.Check.Failed) // YouTube not shown
        val pop = listOf(Layouts.Shown(1, "x", screen), Layouts.Shown(2, "calc", Bounds(400, 500, 1200, 1500)))
        assertTrue(Layouts.isPopup(pop, "calc", screen))
        assertTrue(!Layouts.isSplit(pop, screen))
        assertEquals(0, Layouts.position(0)); assertEquals(1, Layouts.position(1))
    }

    @Test fun answersToTheNotSplittableQuestion() {
        assertEquals(Layouts.Fallback.POPUP, Layouts.fallbackAnswer("ポップアップで"))
        assertEquals(Layouts.Fallback.FULLSCREEN, Layouts.fallbackAnswer("全画面でいいよ"))
        assertEquals(Layouts.Fallback.NONE, Layouts.fallbackAnswer("やめておく"))
        assertEquals(Layouts.Fallback.NONE, Layouts.fallbackAnswer(null))
    }

    @Test fun popupToMaximize() {
        val screen = Bounds(0, 0, 1856, 2160)
        val pop = Layouts.Shown(3, "calc", Bounds(400, 500, 1300, 1600))
        val left = Layouts.Shown(1, "maps", Bounds(0, 0, 920, 2160))
        val right = Layouts.Shown(2, "settings", Bounds(937, 0, 1856, 2160))
        val full = Layouts.Shown(4, "home", screen)
        assertEquals(pop, Layouts.popupToMaximize(listOf(pop, full), screen, null))
        assertEquals(pop, Layouts.popupToMaximize(listOf(pop, left, right), screen, "calc"))
        assertEquals(null, Layouts.popupToMaximize(listOf(pop, left, right), screen, "maps"))  // named pane: split exit
        assertEquals(null, Layouts.popupToMaximize(listOf(left, right), screen, null))
        assertEquals(null, Layouts.popupToMaximize(listOf(full), screen, null))
    }
}
