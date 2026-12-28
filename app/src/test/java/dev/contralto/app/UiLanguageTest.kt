package dev.contralto.app

import dev.contralto.core.i18n.LangSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class UiLanguageTest {
    @Test fun screensFollowTheChosenLanguage() {
        assertNull(LangSettings.uiTag(LangSetting.AUTO)) // Android picks the texts by the device language
        val shown = listOf(LangSetting.JA, LangSetting.EN, LangSetting.ZH).map { Locale.forLanguageTag(LangSettings.uiTag(it)!!).language }
        assertEquals(listOf("ja", "en", "zh"), shown)
    }
}
