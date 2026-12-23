package dev.contralto.core.i18n

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpeechLocalesTest {
    @Test fun wantedWhenInstalledOrUnknown() {
        assertEquals(SpeechLocales.Choice(Lang.EN, "en-US"), SpeechLocales.recognizer(Lang.EN, listOf("ja-JP", "en-US")))
        assertEquals(SpeechLocales.Choice(Lang.EN, "en-GB"), SpeechLocales.recognizer(Lang.EN, listOf("en-GB")))
        assertEquals(SpeechLocales.Choice(Lang.ZH, "zh-CN"), SpeechLocales.recognizer(Lang.ZH, null))
        assertEquals(SpeechLocales.Choice(Lang.JA, "ja-JP"), SpeechLocales.recognizer(Lang.JA, emptyList()))
    }

    @Test fun aModelIsAskedForByTheRecognizersOwnName() {
        val google = listOf("en-GB", "en-US", "ja-JP", "cmn-Hant-TW", "cmn-Hans-CN")
        assertEquals("cmn-Hans-CN", SpeechLocales.tagIn(Lang.ZH, google))
        assertEquals("en-US", SpeechLocales.tagIn(Lang.EN, google))
        assertEquals(null, SpeechLocales.tagIn(Lang.ZH, listOf("cmn-Hant-TW", "ja-JP")))
        assertEquals(null, SpeechLocales.tagIn(Lang.EN, emptyList()))
    }

    @Test fun fallsBackToAnInstalledLanguage() {
        val c = SpeechLocales.recognizer(Lang.ZH, listOf("en-US", "ja-JP"))
        assertEquals(Lang.JA, c.lang)
        assertTrue(c.fellBackFrom(Lang.ZH))
        // Traditional Chinese is not Simplified Chinese.
        assertEquals(Lang.EN, SpeechLocales.recognizer(Lang.ZH, listOf("zh-TW", "en-US")).lang)
        assertEquals(SpeechLocales.Choice(Lang.ZH, "cmn-Hans-CN"), SpeechLocales.recognizer(Lang.ZH, listOf("cmn-Hans-CN")))
        assertFalse(SpeechLocales.recognizer(Lang.JA, listOf("ja-JP")).fellBackFrom(Lang.JA))
        // Nothing of Contralto's installed: try the wanted one (the recognizer reports the error).
        assertEquals(Lang.EN, SpeechLocales.recognizer(Lang.EN, listOf("fr-FR")).lang)
    }
}
