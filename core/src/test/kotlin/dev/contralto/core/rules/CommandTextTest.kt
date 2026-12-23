package dev.contralto.core.rules

import kotlin.test.Test
import kotlin.test.assertEquals

class CommandTextTest {
    @Test fun cleanStripsFillersAndPoliteness() {
        assertEquals("設定を開いて", CommandText.clean("えーと、設定を開いてください。"))
        assertEquals("カメラ開いて", CommandText.clean("ちょっとカメラ開いてくれる？"))
        assertEquals("戻って", CommandText.clean("あの、戻ってお願いします！"))
        assertEquals("ホーム", CommandText.clean("ホームお願い"))
        assertEquals("open settings", CommandText.clean("OK open settings please."))
    }

    @Test fun cleanKeepsCaseAndKana() {
        assertEquals("Hello Worldと入力して", CommandText.clean("Hello Worldと入力して"))
    }

    @Test fun nfkcFoldsWidth() {
        assertEquals("ABC123カメラ", CommandText.nfkc("ＡＢＣ１２３ｶﾒﾗ"))
    }

    @Test fun foldIsKanaAndCaseInsensitive() {
        assertEquals(CommandText.fold("カメラ"), CommandText.fold("かめら"))
        assertEquals(CommandText.fold("ｶﾒﾗ"), CommandText.fold("カメラ"))
        assertEquals(CommandText.fold("YouTube"), CommandText.fold("ｙｏｕｔｕｂｅ"))
        assertEquals("wifi", CommandText.fold("Wi-Fi"))
        assertEquals("かれんだー", CommandText.fold("カレンダー"))
    }

    @Test fun foldRemovesZeroWidthCharacters() {
        // Real Samsung Settings label contains U+200B.
        assertEquals(CommandText.fold("データ使用量"), CommandText.fold("データ​使用量"))
    }

    @Test fun commandKeyEqualForVariants() {
        assertEquals(CommandText.commandKey("カメラを開いて"), CommandText.commandKey("えっと、かめらを開いてください。"))
        assertEquals(CommandText.commandKey("Open Settings"), CommandText.commandKey("open settings please"))
    }

    @Test fun matchKeyFallsBackForSymbols() {
        assertEquals("+", matchKey("+"))
        assertEquals("", matchKey("  "))
    }
}
