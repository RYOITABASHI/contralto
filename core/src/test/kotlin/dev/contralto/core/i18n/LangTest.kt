package dev.contralto.core.i18n

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LangTest {
    @Test fun tags() {
        assertEquals(Lang.JA, Lang.fromTag("ja-JP"))
        assertEquals(Lang.EN, Lang.fromTag("en_GB"))
        assertEquals(Lang.ZH, Lang.fromTag("zh-Hans-CN"))
        assertNull(Lang.fromTag("fr-FR"))
        assertNull(Lang.fromTag(null))
    }

    @Test fun settingDefaultsToJapanese() {
        // Default (owner, 2026-12-18): the device language if ja / en / zh, else English.
        assertEquals(LangSetting.AUTO, LangSetting.parse(null))
        assertEquals(LangSetting.AUTO, LangSetting.parse("klingon"))
        assertEquals(Lang.JA, LangSetting.parse(null).resolve("ja-JP"))
        assertEquals(Lang.EN, LangSetting.parse(null).resolve("fr-FR"))
        assertEquals(Lang.EN, LangSetting.AUTO.resolve(null))
        assertEquals(LangSetting.AUTO, LangSetting.parse("auto"))
        assertEquals(Lang.EN, LangSetting.AUTO.resolve("en-US"))
        assertEquals(Lang.ZH, LangSetting.AUTO.resolve("zh-CN"))
        // A device language Contralto does not speak → Japanese.
        assertEquals(Lang.EN, LangSetting.AUTO.resolve("de-DE"))
        assertEquals(Lang.JA, LangSetting.JA.resolve("en-US"))
    }

    @Test fun kanaIsAlwaysJapanese() {
        for (p in Lang.entries) {
            assertEquals(Lang.JA, LangDetect.decide("設定を開いて", p))
            assertEquals(Lang.JA, LangDetect.decide("YouTubeを開いて", p))
            assertEquals(Lang.JA, LangDetect.decide("ｶﾒﾗ", p)) // half-width katakana
            assertEquals(Lang.JA, LangDetect.decide("「ディスプレイ」を押して", p))
        }
    }

    @Test fun kanjiOnlyFollowsTheSetting() {
        assertEquals(Lang.JA, LangDetect.decide("設定", Lang.JA))
        assertEquals(Lang.ZH, LangDetect.decide("設定", Lang.ZH))
        assertEquals(Lang.ZH, LangDetect.decide("打开设置", Lang.ZH))
        assertEquals(Lang.JA, LangDetect.decide("電卓", Lang.EN))
    }

    @Test fun chineseWinsWithoutKanaWhateverTheSetting() {
        for (p in Lang.entries) {
            // Simplified-only characters.
            assertEquals(Lang.ZH, LangDetect.decide("打开设置", p), p.name)
            assertEquals(Lang.ZH, LangDetect.decide("点击WLAN", p), p.name)
            // Particles: 的 / 了 / 吗 / 呢 / 吧 with only characters Japanese shares.
            assertEquals(Lang.ZH, LangDetect.decide("我的音楽", p), p.name)
            assertEquals(Lang.ZH, LangDetect.decide("是的", p), p.name)
            assertEquals(Lang.ZH, LangDetect.decide("好了", p), p.name)
            assertEquals(Lang.ZH, LangDetect.decide("可以吗", p), p.name)
            assertEquals(Lang.ZH, LangDetect.decide("走吧", p), p.name)
            // Kana: always Japanese, even with a simplified character.
            assertEquals(Lang.JA, LangDetect.decide("设置を開いて", p), p.name)
        }
        // Kanji-only Japanese stays Japanese on the Japanese (and English) setting.
        for (p in listOf(Lang.JA, Lang.EN)) {
            for (s in listOf("設定", "電卓", "終了", "完了", "目的地", "具体的", "写真", "時計", "天気予報", "中止", "一時停止")) {
                assertEquals(Lang.JA, LangDetect.decide(s, p), "$s / $p")
            }
        }
    }

    @Test fun latinIsEnglish() {
        assertEquals(Lang.EN, LangDetect.decide("open settings", Lang.JA))
        assertEquals(Lang.EN, LangDetect.decide("Is Wi-Fi on?", Lang.ZH))
        assertEquals(Lang.EN, LangDetect.decide("ｏｐｅｎ　ｃｈｒｏｍｅ", Lang.JA)) // full-width Latin
        assertEquals(Lang.ZH, LangDetect.decide("打开 Chrome", Lang.ZH))
    }

    @Test fun nothingToGoByIsTheSetting() {
        assertEquals(Lang.ZH, LangDetect.decide("123", Lang.ZH))
        assertEquals(Lang.JA, LangDetect.decide("。", Lang.JA))
        assertEquals(Lang.EN, LangDetect.decide("", Lang.EN))
    }
}
