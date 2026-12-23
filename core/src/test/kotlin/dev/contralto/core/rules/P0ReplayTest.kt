package dev.contralto.core.rules

import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.Resolution
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.Tier
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The P0 command set (prototype/commands.py) replayed against the scrubbed Fold6 fixtures
 * (copied from prototype/fixtures into test resources p0/).
 *
 * Apps come from fixtures/apps.json with the prototype's aliases STRIPPED: on the phone AppCatalog
 * supplies launcher labels only, so every spoken form must come from the built-in [AppAliases].
 */
class P0ReplayTest {
    private val json = Json { ignoreUnknownKeys = true }
    private fun res(name: String) = P0ReplayTest::class.java.getResource("/p0/$name")!!.readText(Charsets.UTF_8)
    private fun screen(name: String): ScreenSnapshot = json.decodeFromString(ScreenSnapshot.serializer(), res("$name.json"))

    private val apps: List<AppEntry> =
        json.decodeFromString(ListSerializer(AppEntry.serializer()), res("apps.json")).map { it.copy(aliases = emptyList()) }
    private val home = screen("home_custom_launcher")
    private val settings = screen("settings_top")
    private val calc = screen("calculator")
    private val clock = screen("clock_alarms")
    private val chrome = screen("chrome_example_com")
    private val r = RuleResolver()

    private fun action(cmd: String, s: ScreenSnapshot): Action {
        val res = r.resolve(cmd, s, apps)
        assertIs<Resolution.Resolved>(res, "$cmd: expected Resolved, was $res")
        assertEquals(Tier.RULES, res.tier)
        return res.actions.single()
    }

    private fun hint(cmd: String, s: ScreenSnapshot): String {
        val res = r.resolve(cmd, s, apps)
        assertIs<Resolution.NeedsBrain>(res, "$cmd: expected NeedsBrain, was $res")
        return res.hint
    }

    private fun clicked(cmd: String, s: ScreenSnapshot): Int = (action(cmd, s) as Action.ClickNode).nodeId

    @Test fun launchesWithBuiltInAliasesOnly() {
        val cases = listOf(
            "設定を開いて" to "com.android.settings",
            "時計開いて" to "com.sec.android.app.clockpackage",
            "電卓を起動して" to "com.sec.android.app.popupcalculator",
            "クロームを開いて" to "com.android.chrome",
            "プレイストア開いて" to "com.android.vending",
            "カメラ開いて" to "com.sec.android.app.camera",
            "せっていを開いて" to "com.android.settings",
            "設定アプリを開いて" to "com.android.settings",
            "Ｃｈｒｏｍｅを開いて" to "com.android.chrome",
            "ユーチューブを開いて" to "com.google.android.youtube",
            "地図を開いて" to "com.google.android.apps.maps",
            "マップを開いて" to "com.google.android.apps.maps",
            "ファイルを開いて" to "com.sec.android.app.myfiles",
            "写真を開いて" to "com.sec.android.gallery3d",
            "ブラウザを開いて" to "com.android.chrome",
            "グーグルプレイを開いて" to "com.android.vending",
            "けいさんきを起動して" to "com.sec.android.app.popupcalculator",
        )
        for ((cmd, pkg) in cases) assertEquals(Action.LaunchApp(pkg), action(cmd, home), cmd)
    }

    @Test fun navigationAndScroll() {
        assertEquals(Action.Home, action("ホームに戻って", settings))
        assertEquals(Action.Back, action("戻って", settings))
        assertEquals(Action.Scroll(dev.contralto.core.Direction.DOWN), action("下にスクロール", settings))
        assertEquals(Action.Scroll(dev.contralto.core.Direction.UP), action("上にスクロール", settings))
    }

    @Test fun tapsSettingsRowsByTitle() {
        for (label in listOf("ディスプレイを押して", "サウンドとバイブをタップ")) {
            val id = clicked(label, settings)
            val node = settings.nodes[id]
            assertTrue(node.clickable, label)
        }
    }

    @Test fun clockOverflowByDescription() {
        val id = clicked("他のオプションを押して", clock)
        assertTrue(clock.nodes[id].clickable)
    }

    @Test fun calculatorDigitsAndSpokenSymbols() {
        fun rid(cmd: String) = calc.nodes[clicked(cmd, calc)].resourceId!!.substringAfterLast('/')
        assertEquals("calc_keypad_btn_07", rid("7を押して"))
        assertEquals("calc_keypad_btn_07", rid("ななを押して"))
        assertEquals("calc_keypad_btn_03", rid("三を押して"))
        assertEquals("calc_keypad_btn_add", rid("プラスを押して"))
        assertEquals("calc_keypad_btn_add", rid("たすを押して"))
        assertEquals("calc_keypad_btn_sub", rid("マイナスを押して"))
        assertEquals("calc_keypad_btn_sub", rid("ひくを押して"))
        assertEquals("calc_keypad_btn_mul", rid("かけるを押して"))
        assertEquals("calc_keypad_btn_div", rid("わるを押して"))
        assertEquals("calc_keypad_btn_equal", rid("イコールを押して"))
        assertEquals("calc_keypad_btn_equal", rid("はを押して"))
        assertEquals("calc_keypad_btn_clear", rid("クリアを押して"))
        assertEquals("calc_keypad_btn_dot", rid("小数点を押して"))
        // Literal labels still win over the symbol table.
        assertEquals("calc_keypad_btn_mul", rid("掛け算を押して"))
    }

    @Test fun zeroAreaWebLinkIsNotTapped() {
        val h = hint("Learn moreを押して", chrome)
        assertTrue(h.contains("zero-area"), h)
        // Scrolling would not help: it is in the tree already, just without bounds.
        assertFalse(ResolverHints.scrollMayReveal(h), h)
    }

    @Test fun belowTheFoldItemAsksForScrollRetry() {
        val h = hint("「バッテリー」を開いて", settings)
        assertTrue(ResolverHints.scrollMayReveal(h), h)
        val t = hint("バッテリーを押して", settings)
        assertTrue(ResolverHints.scrollMayReveal(t), t)
    }

    @Test fun brainOnlyCommandsFallThroughWithoutScrollFlags() {
        for (cmd in listOf("このページを要約して", "一番上の記事を開いて", "Wi-Fiはオンになってる？", "明日の天気を教えて")) {
            val h = hint(cmd, home)
            assertFalse(ResolverHints.isScreenMiss(h), "$cmd: $h")
        }
    }

    @Test fun ambiguousAppDoesNotScroll() {
        // Two apps labelled カレンダー (Samsung, Google) on this phone.
        val h = hint("カレンダーを開いて", settings)
        assertFalse(ResolverHints.isScreenMiss(h), h)
    }
}
