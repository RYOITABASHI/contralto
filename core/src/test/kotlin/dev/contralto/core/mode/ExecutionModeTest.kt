package dev.contralto.core.mode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExecutionModeTest {
    @Test fun commandsRunOnTheVisibleScreenUnlessTheOwnerChoseOtherwise() {
        assertEquals(ExecutionMode.FOREGROUND, ExecutionMode.orDefault(null))
        assertEquals(ExecutionMode.BACKGROUND, ExecutionMode.orDefault(ExecutionMode.BACKGROUND))
    }

    @Test fun backgroundAsItIsSpokenAndWritten() {
        mapOf(
            "バックグラウンドで設定を開いて" to "設定を開いて",
            "バック グラウンドで、設定を開いて" to "設定を開いて",
            "バックグランドで設定を開いて" to "設定を開いて",
            "バックグラウンド で 設定を開いて" to "設定を開いて",
            "バックグラウンド、設定を開いて" to "設定を開いて",
            "Backgroundで設定を開いて" to "設定を開いて",
            "バックグラウンド" to "",
            "設定をバックグラウンドで開いて" to "設定を開いて",
            "マップを開いて、バックグラウンドでカフェを探して" to "マップを開いて、カフェを探して",
            "Open Maps and search for cafes in the background." to "Open Maps and search for cafes",
        ).forEach { (input, rest) ->
            val r = ModePrefix.parse(input)
            assertEquals(ExecutionMode.BACKGROUND, r.mode, input)
            assertEquals(rest, r.command, input)
        }
    }

    @Test fun commandsAboutBackgroundAppsAreNotAMode() {
        listOf("バックグラウンドで動いているアプリを見せて", "バックグラウンドアプリを閉じて", "バックグラウンド アプリを閉じて",
            "設定でバックグラウンドの使用量を見せて", "close the apps in the background", "show what is running in the background",
        ).forEach { assertNull(ModePrefix.parse(it).mode, it) }
    }

    @Test fun backgroundPrefixes() {
        mapOf(
            "裏で設定を開いて" to "設定を開いて",
            "裏で、設定を開いて" to "設定を開いて",
            "裏で 時計を開いて" to "時計を開いて",
            "うらで電卓を開いて" to "電卓を開いて",
            "バックグラウンドでChromeを開いて" to "Chromeを開いて",
            "ﾊﾞｯｸｸﾞﾗｳﾝﾄﾞで電卓を開いて" to "電卓を開いて",
            "画面そのままで設定を開いて" to "設定を開いて",
            "画面はそのままで、設定を開いて" to "設定を開いて",
            "  裏で設定を開いて  " to "設定を開いて",
        ).forEach { (input, rest) ->
            val r = ModePrefix.parse(input)
            assertEquals(ExecutionMode.BACKGROUND, r.mode, input)
            assertEquals(rest, r.command, input)
            assertTrue(r.explicit)
        }
    }

    @Test fun foregroundPrefixes() {
        mapOf(
            "前で設定を開いて" to "設定を開いて",
            "まえで設定を開いて" to "設定を開いて",
            "画面で設定を開いて" to "設定を開いて",
            "画面で、時計を開いて" to "時計を開いて",
            "表で電卓を開いて" to "電卓を開いて",
        ).forEach { (input, rest) ->
            val r = ModePrefix.parse(input)
            assertEquals(ExecutionMode.FOREGROUND, r.mode, input)
            assertEquals(rest, r.command, input)
        }
    }

    @Test fun noPrefix() {
        listOf("設定を開いて", "下にスクロール", "戻って", "裏technique", "画面を下にスクロール", "前の画面に戻って", "").forEach {
            val r = ModePrefix.parse(it)
            assertNull(r.mode, it)
            assertEquals(it, r.command)
            assertFalse(r.explicit)
        }
    }

    @Test fun prefixOnly() {
        val r = ModePrefix.parse("裏で")
        assertEquals(ExecutionMode.BACKGROUND, r.mode)
        assertEquals("", r.command)
    }

    @Test fun parseSetting() {
        assertEquals(ExecutionMode.BACKGROUND, ExecutionMode.parse("background"))
        assertEquals(ExecutionMode.BACKGROUND, ExecutionMode.parse(" BG "))
        assertEquals(ExecutionMode.FOREGROUND, ExecutionMode.parse("Foreground"))
        assertNull(ExecutionMode.parse(null))
        assertNull(ExecutionMode.parse("sideways"))
    }
}
