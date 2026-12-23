package dev.contralto.core.mode

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SteerTest {
    @Test fun takesWordsOnlyWhileOpenAndOnlySoMany() {
        val s = Steer()
        assertFalse(s.hold()); assertFalse(s.add("大阪のほう"))
        s.open = true
        assertTrue(s.hold()); assertTrue(s.add(" 大阪のほう ")); assertEquals(listOf("大阪のほう"), s.take()); assertFalse(s.has)
        repeat(Steer.MAX - 1) { assertTrue(s.add("$it 番")) }
        assertFalse(s.add("もう一つ")); assertFalse(s.hold())
        s.open = false
        assertFalse(s.has)
    }

    @Test fun waitsWhileTheOwnerSpeaksAndNeverDuringAQuestion() = runBlocking {
        val s = Steer().apply { open = true }
        assertTrue(s.hold())
        val waiting = async { s.asking { assertFalse(s.hold(), "the question has the microphone"); "はい" } }
        delay(50)
        assertFalse(waiting.isCompleted)
        s.release()
        assertEquals("はい", waiting.await())
        assertTrue(s.hold())
    }

    @Test fun aStopWordAfterALeadInStillStops() {
        for (w in listOf("やめて", "やっぱりやめて", "いや、ストップ", "actually, stop", "不，停止")) assertTrue(Steer.isStop(w), w)
        for (w in listOf("いや、大阪のほう", "やっぱり明日にして", "ストップウォッチを開いて")) assertFalse(Steer.isStop(w), w)
    }
}
