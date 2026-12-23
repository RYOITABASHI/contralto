package dev.contralto.core.voice

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CommandHearingTest {
    @Test fun wordsThatStopChangingAreFinished() {
        val h = CommandHearing(1800)
        assertEquals(null, h.endsInMs(0))
        h.partial("", 100)
        assertEquals(null, h.endsInMs(5000))
        h.partial("find", 1000)
        h.partial("find cafes", 2000)
        assertEquals(1800L, h.endsInMs(2000))
        h.partial("find cafes ", 3000) // the same words again: still quiet since 2000
        assertEquals(800L, h.endsInMs(3000))
        assertEquals(0L, h.endsInMs(9000))
    }

    @Test fun wordsWithoutAResultAreLostNotRun() {
        val h = CommandHearing()
        assertFalse(h.lost(""))
        h.partial("open maps and search", 1)
        assertTrue(h.lost(" "))
        assertFalse(h.lost("open maps and search for cafes"))
    }

    @Test fun aPrefixAloneIsNotACommand() {
        for (s in listOf("On screen", "on screen,", "in the background", "画面で", "バックグラウンドで", "バックグラウンド", "バック グラウンドで、")) assertTrue(CommandHearing.isOnlyPrefix(s), s)
        for (s in listOf("on screen open YouTube", "open settings", "", "画面で設定を開いて")) assertFalse(CommandHearing.isOnlyPrefix(s), s)
    }
}
