package dev.contralto.core.mode

import dev.contralto.core.mode.SettingsPages.Page
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SettingsPagesTest {
    @Test fun pagesByName() {
        mapOf(
            "設定でWi-Fiを開いて" to Page.WIFI, "Wi-Fiの設定を開いて" to Page.WIFI, "Bluetooth設定を開いて" to Page.BLUETOOTH,
            "位置情報の設定を開いて" to Page.LOCATION, "設定でディスプレイを開いて" to Page.DISPLAY,
            "サウンドの設定を開いて" to Page.SOUND, "バッテリーの設定を開いて" to Page.BATTERY,
            "通知の設定を開いて" to Page.NOTIFICATIONS, "設定でアプリを開いて" to Page.APPS, "ストレージの設定を開いて" to Page.STORAGE,
            "モバイルデータの設定を開いて" to Page.MOBILE_DATA, "機内モードの設定を開いて" to Page.AIRPLANE,
            "おやすみモードの設定を開いて" to Page.DND, "日付と時刻の設定を開いて" to Page.DATE,
            "言語の設定を開いて" to Page.LANGUAGE, "ユーザー補助の設定を開いて" to Page.ACCESSIBILITY,
            "設定で位置情報を開いて" to Page.LOCATION, "Wi-Fi設定を表示して" to Page.WIFI,
        ).forEach { (c, want) -> assertEquals(want, SettingsPages.parse(c), c) }
        assertEquals("Wi-Fiの設定を開きました", SettingsPages.opened(Page.WIFI))
    }

    @Test fun notPagesOrToggles() {
        listOf(
            "Wi-Fiをオンにして", "機内モードをオフにして", "Chromeでexample.comを開いて", "YouTubeを開いて",
            "Wi-Fiの状態は？", "画面を見せて", "アプリを開いて", "通知を見せて", "設定を開いて",
        ).forEach { assertNull(SettingsPages.parse(it), it) }
    }

    @Test fun fallbacksWhenAnActionIsMissing() {
        assertEquals("android.settings.WIFI_SETTINGS", SettingsPages.resolve(Page.WIFI) { true })
        assertEquals("android.settings.SOUND_SETTINGS", SettingsPages.resolve(Page.DND) { it == "android.settings.SOUND_SETTINGS" })
        assertEquals("android.settings.WIRELESS_SETTINGS", SettingsPages.resolve(Page.MOBILE_DATA) { it == "android.settings.WIRELESS_SETTINGS" })
        assertNull(SettingsPages.resolve(Page.LANGUAGE) { false })
    }

    @Test fun everyActionOnlyShowsAPage() {
        // An intent with no data and no extras; none that starts an enrolment, an account, a permission request or a change.
        val starts = Regex("ENROLL|ADD_|REQUEST|VOICE_CONTROL|SET_|RESET|DELETE|INSTALL|PROCESS_")
        for (p in Page.entries) for (a in listOf(p.action) + p.fallbacks) {
            kotlin.test.assertFalse(starts.containsMatchIn(a), a)
            kotlin.test.assertTrue(a.startsWith("android.settings.") || a == "android.intent.action.POWER_USAGE_SUMMARY", a)
        }
    }

    @Test fun ourOwnCommandForAPageMeansExactlyThatPage() {
        for (lang in dev.contralto.core.i18n.Lang.entries) for (p in Page.entries)
            assertEquals(p, SettingsPages.requested(SettingsPages.byName(p, lang), lang), "$lang $p")
        assertEquals(Page.WIFI, SettingsPages.requested("設定でWi-Fiを開いて"))
        assertNull(SettingsPages.requested("設定で、このスマホの型番が分かる画面を出して"))
    }

    @Test fun aFallbackIsSaidAsThePageItShows() {
        assertEquals(Page.DISPLAY, SettingsPages.shownBy(Page.TEXT_SIZE, "android.settings.DISPLAY_SETTINGS"))
        assertEquals(Page.TEXT_SIZE, SettingsPages.shownBy(Page.TEXT_SIZE, Page.TEXT_SIZE.action))
        assertEquals(Page.SOUND, SettingsPages.shownBy(Page.DND, "android.settings.SOUND_SETTINGS"))
        assertEquals(Page.MOBILE_DATA, SettingsPages.shownBy(Page.MOBILE_DATA, "android.settings.WIRELESS_SETTINGS"))
        assertEquals("端末情報の設定を開きました", SettingsPages.opened(Page.ABOUT_PHONE))
    }

    @Test fun loopGuard() {
        assertNull(LoopGuard.check(listOf("ClickNode:3"), "Back"))
        assertNull(LoopGuard.check(listOf("Back", "Back"), "ClickNode:4"))
        assertEquals(LoopGuard.Stop.TOO_MANY_BACKS, LoopGuard.check(listOf("Back", "Back"), "Back"))
        // The 2026-12-18 loop: Back, click, Back, click …
        assertEquals(LoopGuard.Stop.BACK_LOOP, LoopGuard.check(listOf("Back", "ClickNode:5", "Back"), "ClickNode:5"))
        assertEquals(LoopGuard.Stop.BACK_LOOP, LoopGuard.check(listOf("ClickNode:5", "Back", "ClickNode:5"), "Back"))
        assertNull(LoopGuard.check(listOf("ClickNode:5", "Back", "ClickNode:7"), "ClickNode:9"))
    }

    // `am stack list` of display 0 as seen on the Fold6 (2026-12-18): Chrome | Settings split, then after
    // 「設定でWi-Fiを開いて」 the older fullscreen Settings task came to the front and hid the split.
    private val split = """
RootTask id=4 bounds=[0,0][1856,2160] displayId=0 userId=0
  taskId=48236: com.android.settings/com.android.settings.Settings bounds=[937,0][1856,2160] userId=0 visible=true topActivity=ComponentInfo{com.android.settings/com.android.settings.Settings}
  taskId=48203: com.android.chrome/com.google.android.apps.chrome.Main bounds=[0,0][920,2160] userId=0 visible=true topActivity=ComponentInfo{com.android.chrome/com.google.android.apps.chrome.Main}
RootTask id=48235 bounds=[0,0][1856,2160] displayId=0 userId=0
  taskId=48235: com.android.settings/com.android.settings.Settings${'$'}WifiSettingsActivity bounds=[0,0][1856,2160] userId=0 visible=false topActivity=ComponentInfo{com.android.settings/x}
""".trimIndent()
    private val hidden = """
RootTask id=48235 bounds=[0,0][1856,2160] displayId=0 userId=0
  taskId=48235: com.android.settings/com.android.settings.Settings${'$'}WifiSettingsActivity bounds=[0,0][1856,2160] userId=0 visible=true topActivity=ComponentInfo{com.android.settings/x}
RootTask id=4 bounds=[0,0][1856,2160] displayId=0 userId=0
  taskId=48236: com.android.settings/com.android.settings.Settings bounds=[937,0][1856,2160] userId=0 visible=false topActivity=ComponentInfo{com.android.settings/x}
  taskId=48203: com.android.chrome/com.google.android.apps.chrome.Main bounds=[0,0][920,2160] userId=0 visible=false topActivity=ComponentInfo{com.android.chrome/x}
""".trimIndent()

    @Test fun paneTaskIsTheSplitsSettingsTask() {
        val before = Layouts.shown(split)
        assertEquals(48236, SettingsPages.paneTask(before, dev.contralto.core.Bounds(937, 0, 1856, 2160)))
        assertEquals(48236, SettingsPages.paneTask(before, null)) // the only Settings task shown
        assertNull(SettingsPages.paneTask(Layouts.shown(hidden), null)) // fullscreen: not a split
    }

    @Test fun splitHiddenByAnotherSettingsTaskIsNotOk() {
        val before = Layouts.shown(split)
        kotlin.test.assertFalse(SettingsPages.stayedInPane(before, Layouts.shown(hidden), 48236))
        // Same tasks in the same places: the page opened in the pane.
        kotlin.test.assertTrue(SettingsPages.stayedInPane(before, Layouts.shown(split), 48236))
    }

    @Test fun paneTaskReplacedOrLayoutMovedIsNotOk() {
        val before = Layouts.shown(split)
        // Another app took the pane's place: not the page opened in the pane.
        val replaced = split.replace("taskId=48236: com.android.settings/com.android.settings.Settings", "taskId=48240: com.example.app/.Main")
        kotlin.test.assertFalse(SettingsPages.stayedInPane(before, Layouts.shown(replaced), 48236))
        // The other pane's app changed: not kept either.
        val otherGone = split.replace("taskId=48203: com.android.chrome/com.google.android.apps.chrome.Main", "taskId=48250: com.example.app/.Main")
        kotlin.test.assertFalse(SettingsPages.stayedInPane(before, Layouts.shown(otherGone), 48236))
        val moved = split.replace("bounds=[937,0][1856,2160]", "bounds=[1200,0][1856,2160]")
        kotlin.test.assertFalse(SettingsPages.stayedInPane(before, Layouts.shown(moved), 48236))
    }

    @Test fun olderSettingsTaskInThePanesPlaceIsOk() {
        // Device, 2026-12-18 (`am start --task 48239`): One UI's deep-link trampoline put the page into the older
        // Settings task 48238, which WMShell moved into the right pane. Split kept, Wi-Fi shown there: ok.
        val before = Layouts.shown("""
RootTask id=4 bounds=[0,0][1856,2160] displayId=0 userId=0
  taskId=48239: com.android.settings/com.android.settings.Settings bounds=[937,0][1856,2160] userId=0 visible=true topActivity=ComponentInfo{com.android.settings/x}
  taskId=48203: com.android.chrome/com.google.android.apps.chrome.Main bounds=[0,0][920,2160] userId=0 visible=true topActivity=ComponentInfo{com.android.chrome/x}
""".trimIndent())
        val after = Layouts.shown("""
RootTask id=4 bounds=[0,0][1856,2160] displayId=0 userId=0
  taskId=48203: com.android.chrome/com.google.android.apps.chrome.Main bounds=[0,0][920,2160] userId=0 visible=true topActivity=ComponentInfo{com.android.settings/x}
  taskId=48238: com.android.settings/com.android.settings.Settings${'$'}WifiSettingsActivity bounds=[937,0][1856,2160] userId=0 visible=true topActivity=ComponentInfo{com.android.settings/x}
""".trimIndent())
        kotlin.test.assertTrue(SettingsPages.stayedInPane(before, after, 48239))
        kotlin.test.assertFalse(SettingsPages.stayedInPane(before, after, 99999)) // unknown pane task: never ok
    }

    @Test fun newSettingsTaskInTheReplacedPanesStageIsOk() {
        // Device, integrate 1e896d0: Chrome (48281, left) | Maps (48282, right), 「設定でWi-Fiを開いて」 into the Maps
        // pane: the trampoline put the page into a NEW task 48283 in the right stage; Maps is still listed there.
        val before = Layouts.shown("""
RootTask id=4 bounds=[0,0][1856,2160] displayId=0 userId=0
  taskId=48281: com.android.chrome/com.google.android.apps.chrome.Main bounds=[0,0][920,2160] userId=0 visible=true topActivity=ComponentInfo{com.android.chrome/x}
  taskId=48282: com.google.android.apps.maps/com.google.android.maps.MapsActivity bounds=[937,0][1856,2160] userId=0 visible=true topActivity=ComponentInfo{com.google.android.apps.maps/x}
""".trimIndent())
        val after = Layouts.shown("""
RootTask id=4 bounds=[0,0][1856,2160] displayId=0 userId=0
  taskId=48281: com.android.chrome/com.google.android.apps.chrome.Main bounds=[0,0][920,2160] userId=0 visible=true topActivity=ComponentInfo{com.android.chrome/x}
  taskId=48283: com.android.settings/com.android.settings.Settings${'$'}WifiSettingsActivity bounds=[937,0][1856,2160] userId=0 visible=true topActivity=ComponentInfo{com.android.settings/x}
  taskId=48282: com.google.android.apps.maps/com.google.android.maps.MapsActivity bounds=[937,0][1856,2160] userId=0 visible=true topActivity=ComponentInfo{com.google.android.apps.maps/x}
""".trimIndent())
        assertEquals(48282, SettingsPages.paneTask(before, dev.contralto.core.Bounds(937, 0, 1856, 2160), "com.google.android.apps.maps"))
        kotlin.test.assertTrue(SettingsPages.stayedInPane(before, after, 48282))
        // Without the stale Maps line too.
        kotlin.test.assertTrue(SettingsPages.stayedInPane(before, after.filter { it.taskId != 48282 }, 48282))
        // The other pane (Chrome) gone or moved: not kept.
        kotlin.test.assertFalse(SettingsPages.stayedInPane(before, after.filter { it.taskId != 48281 }, 48282))
        // A fullscreen Settings on top: the split is hidden.
        val full = after + Layouts.Shown(48290, SettingsPages.SETTINGS, dev.contralto.core.Bounds(0, 0, 1856, 2160))
        kotlin.test.assertFalse(SettingsPages.stayedInPane(before, full, 48282))
        // No Settings task in the pane's place: the page did not land there.
        kotlin.test.assertFalse(SettingsPages.stayedInPane(before, after.filter { it.taskId != 48283 }, 48282))
    }
}
