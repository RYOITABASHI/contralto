package dev.contralto.core.rules

import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.Verdict
import dev.contralto.core.rules.LaunchResolver.Result.Launch
import dev.contralto.core.rules.LaunchResolver.Result.NotOpened
import dev.contralto.core.safety.DefaultSafetyPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LaunchResolverTest {
    private val settings = AppEntry("設定", "com.android.settings")
    private val youtube = AppEntry("YouTube", "com.google.android.youtube")
    private val music = AppEntry("YouTube Music", "com.google.android.apps.youtube.music")
    private val calendar = AppEntry("カレンダー", "com.samsung.android.calendar")
    private val google = AppEntry("Google", "com.google.android.googlequicksearchbox")
    private val line = AppEntry("LINE", "jp.naver.line.android")
    private val phone = AppEntry("電話", "com.samsung.android.dialer")
    private val wechat = AppEntry("微信", "com.tencent.mm")
    private val paypay = AppEntry("PayPay", "jp.ne.paypay.android.app")
    private val slack = AppEntry("Slack", "com.Slack")
    private val apps = listOf(settings, youtube, music, calendar, google, line, phone, wechat, paypay, slack)

    private fun pkg(named: String, command: String = "", opened: Set<String> = emptySet(), list: List<AppEntry> = apps) =
        (LaunchResolver.resolve(named, command, list, opened) as? Launch)?.packageName

    @Test fun installedPackageIsKept() {
        assertEquals(youtube.packageName, pkg(youtube.packageName, "カレンダーで予定を見て"))
        assertEquals("com.Slack", pkg("com.slack"))
        // Always there, even without a launcher entry; with no app list at all nothing is judged.
        assertEquals("com.android.settings", pkg("com.android.settings", list = listOf(youtube)))
        assertEquals("com.guess", pkg("com.guess", list = emptyList()))
    }

    @Test fun sameGroupStillMaps() = assertEquals(calendar.packageName, pkg("com.google.android.calendar"))

    @Test fun labelOrAliasInsteadOfAPackage() {
        assertEquals(settings.packageName, pkg("設定"))
        assertEquals(settings.packageName, pkg("Settings"))
        assertEquals(youtube.packageName, pkg("YouTube"))
        assertEquals(youtube.packageName, pkg("ユーチューブ"))
        assertEquals(calendar.packageName, pkg("calendar"))
    }

    @Test fun partOfANameIsNotAMatch() {
        assertEquals(NotOpened(0), LaunchResolver.resolve("Google Home", "", apps))
        assertEquals(NotOpened(0), LaunchResolver.resolve("YouTube", "", listOf(music)))
    }

    @Test fun unknownPackageFallsBackToTheAppTheCommandNames() {
        assertEquals(calendar.packageName, pkg("com.calendar.app", "今日の予定をカレンダーで確認して"))
        assertEquals(calendar.packageName, pkg("com.calendar.app", "show my day in Calendar"))
        assertEquals(music.packageName, pkg("com.music.app", "play some jazz on YouTube Music please"))
        assertEquals(wechat.packageName, pkg("com.wechat.app", "用微信给妈妈发消息"))
    }

    @Test fun nothingNamedOrSeveralNamedOpensNothing() {
        val none = LaunchResolver.resolve("com.foo.bar", "何か面白いことをして", apps)
        assertEquals(NotOpened(0), none)
        assertEquals("NOT OPENED: not installed", (none as NotOpened).note)
        assertEquals(NotOpened(2), LaunchResolver.resolve("com.foo.bar", "YouTubeで曲名を見てカレンダーで登録して", apps))
        // Inside another word, or not named as an app.
        assertEquals(NotOpened(0), LaunchResolver.resolve("com.foo.bar", "オンラインで探して", apps))
        assertEquals(NotOpened(0), LaunchResolver.resolve("com.foo.bar", "check the battery on my phone", apps))
    }

    @Test fun twoAppsOfTheSameName() {
        val two = apps + AppEntry("カレンダー", "com.example.calendar")
        val r = LaunchResolver.resolve("カレンダー", "予定を見て", two)
        assertEquals(NotOpened(2), r)
        assertTrue((r as NotOpened).note.length <= 30) // the prompt cuts a note there
        assertEquals(NotOpened(2), LaunchResolver.resolve("com.foo.bar", "カレンダーで予定を見て", two))
    }

    @Test fun aNameThatIsNotInstalledSaysWhatIsLikeIt() {
        val cal = AppEntry("Calendar", "com.simplemobiletools.calendar.pro"); val gallery = AppEntry("Gallery", "com.simplemobiletools.gallery.pro")
        val note = LaunchResolver.similarNote("Simple Calendar Pro", listOf(youtube, gallery, cal, paypay))
        assertTrue(note.startsWith(". Similar: Calendar = ${cal.packageName}"), note)
        assertEquals("", LaunchResolver.similarNote("com.google.foo", apps))
        assertEquals("", LaunchResolver.similarNote("PayPay Card", apps)) // never a payment app
        assertEquals("", LaunchResolver.similarNote("設定", listOf(youtube)))
    }

    @Test fun anAppAlreadyOpenIsNotOpenedAgainForAWrongName() =
        assertEquals(null, pkg("com.memo.app", "YouTubeで見た曲をメモして", opened = setOf(youtube.packageName)))

    @Test fun aBlockedAppStaysBlockedHoweverItIsNamed() {
        val policy = DefaultSafetyPolicy(apps)
        val screen = ScreenSnapshot("com.example.launcher", null, 100, 100, emptyList())
        for ((named, command) in listOf("PayPay" to "", "ペイペイ" to "PayPayで残高を見て", "com.pay.guess" to "PayPayで残高を見て", paypay.packageName to "")) {
            (LaunchResolver.resolve(named, command, apps) as? Launch)?.let {
                assertIs<Verdict.Block>(policy.check(Action.LaunchApp(it.packageName), screen), named)
            }
        }
        assertEquals(paypay.packageName, pkg("PayPay"))
        // A bank that is not installed is not replaced by the app the command names.
        assertEquals(NotOpened(0), LaunchResolver.resolve("com.chase.sig.android", "カレンダーで予定を見て", apps))
    }
}
