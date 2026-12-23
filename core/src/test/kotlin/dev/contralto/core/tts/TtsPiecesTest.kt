package dev.contralto.core.tts

import dev.contralto.core.tts.TtsBreaker.Decision
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TtsPiecesTest {
    @Test fun firstChunkIsTheFirstSentenceAndTheRestAreMerged() {
        val c = SentenceChunker.chunks("設定を開きました。Wi-Fiはオンです。次に何をしますか？")
        assertEquals(listOf("設定を開きました。", "Wi-Fiはオンです。次に何をしますか？"), c)
    }

    @Test fun shortFirstSentenceJoinsTheNext() {
        assertEquals(listOf("はい。開きました。"), SentenceChunker.chunks("はい。開きました。"))
        assertEquals(listOf("OK. Opened settings.", "Anything else?"), SentenceChunker.chunks("OK. Opened settings. Anything else?"))
    }

    @Test fun decimalsDomainsAndRunsOfMarksStayInTheirSentence() {
        assertEquals(listOf("It is 3.5 GB on example.com now.", "Done."), SentenceChunker.sentences("It is 3.5 GB on example.com now. Done."))
        assertEquals(listOf("本当ですか？！", "「はい。」"), SentenceChunker.sentences("本当ですか？！「はい。」"))
        assertEquals(listOf("打开设置。", "好的！"), SentenceChunker.sentences("打开设置。好的！"))
        assertEquals(emptyList(), SentenceChunker.chunks("   "))
    }

    @Test fun overlongSentenceIsCutAtACommaWithinTheLimit() {
        val s = "あ".repeat(70) + "、" + "い".repeat(70) + "。"
        val c = SentenceChunker.chunks(s, maxChars = 100)
        assertEquals(listOf("あ".repeat(70) + "、", "い".repeat(70) + "。"), c)
        assertTrue(SentenceChunker.chunks("x".repeat(250), maxChars = 100).all { it.length <= 100 })
        assertEquals(s, SentenceChunker.joinAll(c))
    }

    @Test fun alignerCarriesSplitSamples() {
        val a = PcmAligner(2)
        assertContentEquals(byteArrayOf(), a.push(byteArrayOf(1), 1))
        assertContentEquals(byteArrayOf(1, 2), a.push(byteArrayOf(2, 3, 9), 2))
        assertContentEquals(byteArrayOf(3, 4, 5, 6), a.push(byteArrayOf(4, 5, 6), 3))
        assertContentEquals(byteArrayOf(), a.push(byteArrayOf(7), 1))
        assertContentEquals(byteArrayOf(7, 8, 9, 10), a.push(byteArrayOf(8, 9, 10), 3))
        val st = PcmAligner(4)
        assertContentEquals(byteArrayOf(), st.push(byteArrayOf(1, 2, 3), 3))
        assertContentEquals(byteArrayOf(1, 2, 3, 4), st.push(byteArrayOf(4, 5), 2))
    }

    @Test fun breakerOpensAfterKFailuresAndRecoversThroughOneProbe() {
        var t = 0L
        val b = TtsBreaker(failures = 2, openMs = 60_000, now = { t })
        assertEquals(Decision.REMOTE, b.decide())
        b.failure()
        assertEquals(Decision.REMOTE, b.decide())
        b.success() // a success resets the count
        b.failure()
        assertEquals(Decision.REMOTE, b.decide())
        b.failure()
        assertEquals(Decision.SYSTEM, b.decide())
        t = 59_999
        assertEquals(Decision.SYSTEM, b.decide())
        t = 60_000
        assertEquals(Decision.SYSTEM_AND_PROBE, b.decide())
        assertEquals(Decision.SYSTEM, b.decide()) // one probe at a time
        b.probed(false)
        t = 119_999
        assertEquals(Decision.SYSTEM, b.decide())
        t = 120_000
        assertEquals(Decision.SYSTEM_AND_PROBE, b.decide())
        b.probed(true)
        assertEquals(Decision.REMOTE, b.decide())
        b.failure()
        assertEquals(Decision.REMOTE, b.decide()) // the count started over
    }

    @Test fun baseUrlForms() {
        for (u in listOf("http://100.64.0.10:8092", "http://100.64.0.10:8092/", "http://100.64.0.10:8092/v1", "http://100.64.0.10:8092/v1/"))
            assertEquals("http://100.64.0.10:8092", RemoteTtsClient.baseOf(u))
    }
}
