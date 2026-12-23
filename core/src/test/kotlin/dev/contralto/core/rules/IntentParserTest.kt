package dev.contralto.core.rules

import dev.contralto.core.Direction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class IntentParserTest {
    private fun p(s: String) = IntentParser.parse(s)

    @Test fun launch() {
        assertEquals(Intent.Open("設定"), p("設定を開いて"))
        assertEquals(Intent.Open("カメラ"), p("カメラ開けて"))
        assertEquals(Intent.Launch("時計"), p("時計を起動して"))
        assertEquals(Intent.Open("電卓"), p("電卓を開く"))
        assertEquals(Intent.Open("Chrome"), p("open Chrome"))
        assertEquals(Intent.Open("camera"), p("Open the camera app"))
        assertEquals(Intent.Open("ラジオ"), p("ラジオ開いて"))
        assertEquals(Intent.Open("YouTube"), p("えーと YouTube 開いてください"))
    }

    @Test fun tap() {
        assertEquals(Intent.Tap("Wi-Fi"), p("Wi-Fiを押して"))
        assertEquals(Intent.Tap("OKボタン"), p("OKボタンタップして"))
        assertEquals(Intent.Tap("保存"), p("保存をクリック"))
        assertEquals(Intent.Tap("Bluetooth"), p("tap Bluetooth"))
        assertEquals(Intent.Tap("ok"), p("click on the ok button"))
        assertEquals(Intent.Tap("7"), p("7押して"))
        assertEquals(Intent.Tap("OK"), p("OK押して"))
        assertEquals(Intent.Tap("OKボタン"), p("OKボタン押して"))
    }

    @Test fun backAndHome() {
        assertEquals(Intent.Back, p("戻って"))
        assertEquals(Intent.Back, p("前の画面に戻って"))
        assertEquals(Intent.Back, p("戻る"))
        assertEquals(Intent.Back, p("back"))
        assertEquals(Intent.Back, p("Go back."))
        assertEquals(Intent.Home, p("ホーム"))
        assertEquals(Intent.Home, p("ホームに戻って"))
        assertEquals(Intent.Home, p("ホーム画面に戻ってください"))
        assertEquals(Intent.Home, p("go home"))
    }

    @Test fun scroll() {
        assertEquals(Intent.Scroll(Direction.DOWN), p("下にスクロール"))
        assertEquals(Intent.Scroll(Direction.UP), p("上にスクロールして"))
        assertEquals(Intent.Scroll(Direction.DOWN), p("スクロールして"))
        assertEquals(Intent.Scroll(Direction.DOWN), p("scroll down"))
        assertEquals(Intent.Scroll(Direction.UP), p("scroll up"))
        assertEquals(Intent.Scroll(Direction.RIGHT), p("右にスクロール"))
    }

    @Test fun type() {
        assertEquals(Intent.Type("ラーメン"), p("ラーメンと入力して"))
        assertEquals(Intent.Type("こんにちは"), p("「こんにちは」って入力して"))
        assertEquals(Intent.Type("hello world"), p("type hello world"))
        assertEquals(Intent.Type("ラーメン", field = "検索欄"), p("検索欄にラーメンと入力して"))
        assertEquals(Intent.Type("明日に会おう"), p("明日に会おうと入力して"))
        // Typing wins over the verbs inside the text.
        assertEquals(Intent.Type("設定を開いて"), p("設定を開いてと入力して"))
    }

    @Test fun questionsAndMultiStepAreUnknown() {
        assertIs<Intent.Unknown>(p("この画面で一番安いラーメンは何？"))
        assertIs<Intent.Unknown>(p("何が書いてある"))
        assertIs<Intent.Unknown>(p("どれを押せばいい"))
        assertIs<Intent.Unknown>(p("設定を開いてWi-Fiを押して"))
        assertIs<Intent.Unknown>(p("what is on the screen"))
        assertIs<Intent.Unknown>(p("ラーメン屋を探して"))
        assertIs<Intent.Unknown>(p(""))
        assertIs<Intent.Unknown>(p("。"))
    }
}
