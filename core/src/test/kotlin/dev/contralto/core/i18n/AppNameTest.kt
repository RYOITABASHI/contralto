package dev.contralto.core.i18n

import dev.contralto.core.rules.CommandText
import dev.contralto.core.rules.IntentParser
import kotlin.test.Test
import kotlin.test.assertEquals

/** Commands that address the app by name: the name (and a greeting before it) is not part of the command. */
class AppNameTest {

    @Test fun japaneseAddress() {
        assertEquals("設定を開いて", AppName.strip("コントラルト、設定を開いて"))
        assertEquals("設定を開いて", AppName.strip("コントラルト 設定を開いて"))
        assertEquals("設定を開いて", AppName.strip("コントラルト設定を開いて"))
        assertEquals("裏でWi-Fiの設定を開いて", AppName.strip("ねえコントラルト、裏でWi-Fiの設定を開いて"))
        assertEquals("電卓を開いて", AppName.strip("ヘイ、コントラアルト。電卓を開いて"))
        assertEquals("戻って", AppName.strip("こんとらると、戻って"))
        assertEquals("設定を開いて", AppName.strip("Contralto、設定を開いて"))
    }

    @Test fun englishAddress() {
        assertEquals("open settings", AppName.strip("Contralto, open settings"))
        assertEquals("open settings", AppName.strip("contralto open settings"))
        assertEquals("open settings", AppName.strip("Hey Contralto, open settings"))
        assertEquals("open settings", AppName.strip("OK contralto: open settings"))
        assertEquals("go back", AppName.strip("Contra alto, go back"))
    }

    @Test fun chineseAddress() {
        assertEquals("打开设置", AppName.strip("Contralto，打开设置"))
        assertEquals("打开设置", AppName.strip("嘿 Contralto 打开设置"))
        assertEquals("打开设置", AppName.strip("Ｃｏｎｔｒａｌｔｏ，打开设置")) // full-width, folded by NFKC
    }

    @Test fun nameAloneIsNothingToDo() {
        assertEquals("", AppName.strip("コントラルト"))
        assertEquals("", AppName.strip("Hey Contralto!"))
    }

    @Test fun nameInsideTheSentenceStays() {
        assertEquals("コントラルトの曲を検索して", AppName.strip("コントラルトの曲を検索して"))
        assertEquals("コントラルトを検索", AppName.strip("コントラルトを検索"))
        assertEquals("Contraltoの曲を検索", AppName.strip("Contraltoの曲を検索"))
        assertEquals("Contralto の歌手", AppName.strip("Contralto の歌手"))
        assertEquals("contraltos near me", AppName.strip("contraltos near me"))
        assertEquals("search contralto singers", AppName.strip("search contralto singers"))
        assertEquals("hey open settings", AppName.strip("hey open settings"))
        assertEquals("設定を開いて", AppName.strip("設定を開いて"))
    }

    @Test fun nameDoesNotDecideTheLanguage() {
        assertEquals(Lang.EN, LangDetect.decide("コントラルト、open settings", Lang.JA))
        assertEquals(Lang.JA, LangDetect.decide("Contralto, 設定を開いて", Lang.EN))
        assertEquals(Lang.ZH, LangDetect.decide("Contralto，打开设置", Lang.EN))
    }

    @Test fun rulesSeeTheCommandWithoutTheName() {
        assertEquals(CommandText.clean("設定を開いて"), CommandText.clean("コントラルト、設定を開いて"))
        assertEquals(CommandText.clean("open settings", Lang.EN), CommandText.clean("Hey Contralto, open settings please", Lang.EN))
        assertEquals(CommandText.clean("打开设置", Lang.ZH), CommandText.clean("Contralto，打开设置", Lang.ZH))
        assertEquals(IntentParser.parse("電卓を開いて"), IntentParser.parse("コントラルト、電卓を開いて"))
        assertEquals(IntentParser.parse("open calculator", Lang.EN), IntentParser.parse("Contralto, open calculator", Lang.EN))
        assertEquals(IntentParser.parse("打开计算器", Lang.ZH), IntentParser.parse("Contralto，打开计算器", Lang.ZH))
    }
}
