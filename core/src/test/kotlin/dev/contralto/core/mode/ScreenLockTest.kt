package dev.contralto.core.mode

import dev.contralto.core.i18n.Lang
import dev.contralto.core.i18n.Messages
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScreenLockTest {
    @Test fun answersRunWhileLocked() {
        assertTrue(ScreenLock.answerOnly("今何時？", Lang.JA))
        assertTrue(ScreenLock.answerOnly("12かける3は？", Lang.JA))
        assertTrue(ScreenLock.answerOnly("バッテリー残量は？", Lang.JA))
        assertTrue(ScreenLock.answerOnly("what time is it", Lang.EN))
        assertTrue(ScreenLock.answerOnly("calculate 2 plus 3 times 4", Lang.EN))
        assertTrue(ScreenLock.answerOnly("现在几点", Lang.ZH))
    }

    @Test fun screenCommandsWaitForTheUnlock() {
        assertFalse(ScreenLock.answerOnly("YouTubeを開いて", Lang.JA))
        assertFalse(ScreenLock.answerOnly("設定でWi-Fiを開いて", Lang.JA))
        assertFalse(ScreenLock.answerOnly("電卓で12かける3を計算して", Lang.JA))
        assertFalse(ScreenLock.answerOnly("ChromeとYouTubeを2画面で開いて", Lang.JA))
        assertFalse(ScreenLock.answerOnly("open YouTube", Lang.EN))
        assertFalse(ScreenLock.answerOnly("打开YouTube", Lang.ZH))
    }

    @Test fun unlockMessagesInEachLanguage() {
        assertEquals("ロックを解除してください。解除したら続けます", Messages.of(Lang.JA).unlockToContinue)
        assertEquals("Please unlock your phone. I'll continue after you unlock it.", Messages.of(Lang.EN).unlockToContinue)
        assertEquals("请解锁手机，解锁后我会继续。", Messages.of(Lang.ZH).unlockToContinue)
        for (l in Lang.entries) assertTrue(Messages.of(l).timedOut.isNotBlank())
    }

    @Test fun aHeldCommandRunsOnlyWithinTheWindow() {
        var now = 1_000L
        val p = PendingCommand<String>({ now })
        assertNull(p.take())
        p.hold("YouTubeを開いて")
        now += 59_000
        assertTrue(p.isPending())
        assertEquals("YouTubeを開いて", p.take())
        assertNull(p.take(), "taken once")

        p.hold("YouTubeを開いて")
        now += 60_001
        assertFalse(p.isPending())
        assertNull(p.take(), "dropped silently after 60 s")
    }

    @Test fun aNewerCommandReplacesTheHeldOne() {
        var now = 0L
        val p = PendingCommand<String>({ now })
        p.hold("YouTubeを開いて")
        now += 50_000
        p.hold("Chromeを開いて")
        now += 50_000 // 100 s after the first, 50 s after the second
        assertEquals("Chromeを開いて", p.take())
        p.hold("x")
        p.clear()
        assertNull(p.take())
    }
}
