package dev.contralto.core.i18n

import dev.contralto.core.mode.ExecutionMode
import dev.contralto.core.mode.ModePrefix
import kotlin.test.Test
import kotlin.test.assertEquals

class ModePrefixLangTest {
    @Test fun englishAndChinesePrefixes() {
        assertEquals(ExecutionMode.BACKGROUND, ModePrefix.parse("In the background, open settings").mode)
        assertEquals("open settings", ModePrefix.parse("in the background open settings").command)
        assertEquals(ExecutionMode.FOREGROUND, ModePrefix.parse("on screen, open YouTube").mode)
        assertEquals(null, ModePrefix.parse("on screenshots tap share").mode)
        assertEquals(ExecutionMode.BACKGROUND, ModePrefix.parse("在后台打开设置").mode)
        assertEquals("打开设置", ModePrefix.parse("在后台，打开设置").command)
        assertEquals(ExecutionMode.FOREGROUND, ModePrefix.parse("在屏幕上打开设置").mode)
        // Japanese as before.
        assertEquals(ExecutionMode.BACKGROUND, ModePrefix.parse("裏で設定を開いて").mode)
        assertEquals(null, ModePrefix.parse("open settings").mode)
    }
}
