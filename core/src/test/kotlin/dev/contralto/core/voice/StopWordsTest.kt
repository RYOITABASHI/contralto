package dev.contralto.core.voice

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StopWordsTest {
    @Test fun stopPositives() {
        listOf(
            "ストップ", "すとっぷ", "ｽﾄｯﾌﾟ", "ストップ！", "ストップ。", " ストップ ", "スト ップ", "止めて", "とめて", "止まって",
            "やめて", "中止", "キャンセル", "きゃんせる", "待って", "待ってください", "ちょっと待って", "ストップストップ",
            "stop", "STOP", "Stop!", "ｓｔｏｐ", "cancel", "stop it", "Stop please", "ストップして", "今すぐ止めて",
            "止めてください", "やめてよ",
        ).forEach { assertTrue(StopWords.isStop(it), "should stop: $it") }
    }

    @Test fun stopNegatives() {
        listOf(
            "", "ストップウォッチを開いて", "ストップウォッチ", "アラームを止めて", "音楽を止めて", "ストッ", "スト", "stopwatch",
            "キャンセルの方法を調べて", "YouTubeを開いて", "待ち合わせ", "中止になった件を調べて", "メールを送って",
            "タイマーをとめて", "ストップモーション",
        ).forEach { assertFalse(StopWords.isStop(it), "should not stop: $it") }
    }

    @Test fun yes() {
        listOf("はい", "はい。", "ハイ", "うん", "お願い", "お願いします", "いいよ", "OK", "ｏｋ", "オッケー", "yes", "Yes!", "いいですよ")
            .forEach { assertTrue(StopWords.isYes(it), "yes: $it") }
        listOf("いいえ", "だめ", "no", "", "はいしんを開いて", "お願いごと").forEach { assertFalse(StopWords.isYes(it), "not yes: $it") }
    }

    @Test fun no() {
        listOf("いいえ", "いや", "だめ", "ダメ", "ダメです", "やめて", "no", "No.", "ちがう", "やめとく")
            .forEach { assertTrue(StopWords.isNo(it), "no: $it") }
        listOf("はい", "yes", "", "ノートを開いて", "だめ元で検索").forEach { assertFalse(StopWords.isNo(it), "not no: $it") }
    }
}
