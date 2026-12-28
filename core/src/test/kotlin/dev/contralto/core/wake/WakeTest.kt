package dev.contralto.core.wake

import dev.contralto.core.wake.WakePolicy.AudioMode
import dev.contralto.core.wake.WakePolicy.Reason
import dev.contralto.core.wake.WakePolicy.Signals
import dev.contralto.core.wake.WakePolicy.State
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WakeScorerTest {
    @Test fun firesOnceThenRefractory() {
        val s = WakeScorer(threshold = 0.9f, minFrames = 2, refractoryFrames = 5)
        assertFalse(s.push(0.95f))
        assertTrue(s.push(0.95f))
        repeat(5) { assertFalse(s.push(1f), "refractory frame $it") }
        assertFalse(s.push(1f))
        assertTrue(s.push(1f))
    }

    @Test fun runMustBeConsecutive() {
        val s = WakeScorer(threshold = 0.5f, minFrames = 3)
        listOf(0.6f, 0.6f, 0.4f, 0.6f, 0.6f).forEach { assertFalse(s.push(it)) }
        assertTrue(s.push(0.6f))
    }

    @Test fun resetClearsCooldown() {
        val s = WakeScorer(threshold = 0.5f)
        assertTrue(s.push(0.9f))
        assertFalse(s.push(0.9f))
        s.reset()
        assertTrue(s.push(0.9f))
    }

    @Test fun thresholdValidated() {
        assertFailsWith<IllegalArgumentException> { WakeScorer(threshold = 1.5f) }
        assertFailsWith<IllegalArgumentException> { WakeScorer(threshold = 0.5f, minFrames = 0) }
        assertEquals(25, WakeScorer.REFRACTORY_FRAMES)
    }

    @Test fun sensitivityParse() {
        assertEquals(WakeSensitivity.LOW, WakeSensitivity.parse("low"))
        assertEquals(WakeSensitivity.NORMAL, WakeSensitivity.parse(null))
        assertEquals(WakeSensitivity.NORMAL, WakeSensitivity.parse("loud"))
    }
}

class WakeGateTest {
    private fun tone(amp: Int) = ShortArray(1280) { if (it % 2 == 0) amp.toShort() else (-amp).toShort() }

    @Test fun dbfsLevels() {
        assertEquals(Double.NEGATIVE_INFINITY, WakeGate.dbfs(ShortArray(1280)))
        assertEquals(0.0, WakeGate.dbfs(ShortArray(4) { Short.MIN_VALUE }), 1e-9)
        assertEquals(-20.0, WakeGate.dbfs(tone(3277)), 0.01)
    }

    @Test fun opensWithHangover() {
        val g = WakeGate(openDbfs = -40.0, hangoverFrames = 3)
        assertFalse(g.push(tone(10)))
        assertTrue(g.push(tone(3277))); assertTrue(g.justOpened)
        assertTrue(g.push(tone(10))); assertFalse(g.justOpened)
        assertTrue(g.push(tone(10)))
        assertFalse(g.push(tone(10)))
        assertTrue(g.push(tone(3277))); assertTrue(g.justOpened)
    }
}

class WakePolicyTest {
    @Test fun listensByDefault() = assertEquals(State.Listening, WakePolicy.decide(Signals()))

    @Test fun callWins() {
        val st = WakePolicy.decide(Signals(audioMode = AudioMode.IN_COMMUNICATION, selfSpeaking = true, silenced = true))
        assertEquals(State.Paused(Reason.CALL), st)
        assertTrue(WakePolicy.releasesMic(Reason.CALL))
        assertEquals(2_000, WakePolicy.resumeDelayMs(Reason.CALL))
    }

    @Test fun ringtoneIsNotACall() = assertEquals(State.Listening, WakePolicy.decide(Signals(audioMode = AudioMode.RINGTONE)))

    @Test fun ownVoiceAndBusy() {
        assertEquals(State.Paused(Reason.SELF_BUSY), WakePolicy.decide(Signals(selfSpeaking = true, selfBusy = true)))
        assertEquals(State.Paused(Reason.SELF_SPEAKING), WakePolicy.decide(Signals(selfSpeaking = true)))
        assertTrue(WakePolicy.mayTalkOver("明日は晴れです", prompt = false))
        assertFalse(WakePolicy.mayTalkOver("送信しますか？", prompt = true))
        assertFalse(WakePolicy.mayTalkOver("コントラルトの設定です", prompt = false))
        assertFalse(WakePolicy.releasesMic(Reason.SELF_SPEAKING))
        assertEquals(State.Paused(Reason.SELF_BUSY), WakePolicy.decide(Signals(selfBusy = true)))
        assertTrue(WakePolicy.releasesMic(Reason.SELF_BUSY))
    }

    @Test fun recordingAnOwnPhrasePausesAndFreesTheMic() {
        assertEquals(State.Paused(Reason.ENROLLING), WakePolicy.decide(Signals(enrolling = true)))
        assertEquals(State.Paused(Reason.CALL), WakePolicy.decide(Signals(enrolling = true, audioMode = AudioMode.IN_CALL)))
        assertTrue(WakePolicy.releasesMic(Reason.ENROLLING))
        assertEquals(State.Listening, WakePolicy.decide(Signals(enrolling = false)))
    }

    @Test fun silencedAndProtected() {
        assertEquals(State.Paused(Reason.MIC_IN_USE), WakePolicy.decide(Signals(silenced = true, protectedAppInFront = true)))
        assertEquals(State.Paused(Reason.PROTECTED_APP), WakePolicy.decide(Signals(protectedAppInFront = true)))
    }

    @Test fun screenOff() {
        assertEquals(State.Listening, WakePolicy.decide(Signals(screenOn = false)))
        assertEquals(State.Paused(Reason.SCREEN_OFF), WakePolicy.decide(Signals(screenOn = false, listenWithScreenOff = false)))
    }

    @Test fun powerSaveStopsUnlessDriving() {
        assertEquals(State.Stopped(WakePolicy.Off.POWER_SAVE), WakePolicy.decide(Signals(powerSave = true)))
        assertEquals(State.Stopped(WakePolicy.Off.POWER_SAVE), WakePolicy.decide(Signals(batteryPercent = 15)))
        assertEquals(State.Listening, WakePolicy.decide(Signals(powerSave = true, driving = true)))
    }
}

class WakePipelineTest {
    private class Counting {
        var melCalls = 0; var melInputSize = 0; var embCalls = 0
        val pipe = WakePipeline(
            mel = { s -> melCalls++; melInputSize = s.size; Array(8) { FloatArray(32) { 10f } } },
            embedding = { w -> embCalls++; check(w.size == 76 && w[0].size == 32); FloatArray(96) { w.last()[0] } },
            head = { f -> check(f.size == 16 * 96); f.average().toFloat() / 10f },
        )
    }

    @Test fun warmsUpThenScores() {
        val c = Counting()
        val chunk = ShortArray(1280)
        repeat(WakePipeline.WARMUP_CHUNKS - 1) { assertNull(c.pipe.push(chunk)) }
        val score = c.pipe.push(chunk)
        assertNotNull(score)
        assertEquals(1760, c.melInputSize)
        assertEquals(WakePipeline.WARMUP_CHUNKS, c.melCalls)
        assertEquals(WakePipeline.WARMUP_CHUNKS, c.embCalls)
        // mel 10 -> 10/10 + 2 = 3 in every frame once the initial ones are gone; head = mean / 10
        assertEquals(0.3f, score, 1e-6f)
    }

    @Test fun contextCarriesPreviousSamples() {
        var last: FloatArray? = null
        val p = WakePipeline({ s -> last = s; Array(8) { FloatArray(32) } }, { FloatArray(96) }, { 0f })
        p.push(ShortArray(1280) { 7 })
        p.push(ShortArray(1280) { 9 })
        val l = last!!
        assertEquals(7f, l[0]); assertEquals(7f, l[479]); assertEquals(9f, l[480]); assertEquals(9f, l[1759])
    }

    @Test fun widerWindow() {
        var headSize = 0
        val p = WakePipeline({ Array(8) { FloatArray(32) } }, { FloatArray(96) }, { f -> headSize = f.size; 0.5f }, window = 24)
        repeat(24 + WakePipeline.WARMUP_EXTRA - 1) { assertNull(p.push(ShortArray(1280))) }
        assertEquals(0.5f, p.push(ShortArray(1280)))
        assertEquals(24 * 96, headSize)
        assertFailsWith<IllegalArgumentException> { WakePipeline({ arrayOf() }, { FloatArray(96) }, { 0f }, window = 4) }
    }

    @Test fun rejectsWrongChunk() {
        val p = WakePipeline({ Array(8) { FloatArray(32) } }, { FloatArray(96) }, { 0f })
        assertFailsWith<IllegalArgumentException> { p.push(ShortArray(1000)) }
    }
}

class WakeModelSpecTest {
    private val good = """
        { "version": 1,
          "frontend": { "mel": "melspectrogram.onnx", "embedding": "embedding_model.onnx" },
          "phrases": [
            { "id": "ja_contralto", "lang": "ja", "text": "コントラルト", "head": "head_ja_contralto.onnx",
              "thresholds": { "low": 0.999, "normal": 0.995, "high": 0.98 } },
            { "id": "en_contralto", "lang": "en", "text": "Contralto", "head": "head_en_contralto.onnx",
              "thresholds": { "low": 0.99, "normal": 0.95, "high": 0.9 } } ],
          "extra": "ignored" }
    """.trimIndent()

    @Test fun parsesGood() {
        val s = assertNotNull(WakeModelSpec.parse(good))
        assertEquals(4, s.files().size)
        assertEquals("en_contralto", s.phraseFor("en")?.id)
        assertEquals("ja_contralto", s.phraseFor("zh")?.id)
        assertEquals(0.999f, s.phrase("ja_contralto")!!.thresholds.of(WakeSensitivity.LOW))
        assertEquals(16, s.phrase("ja_contralto")!!.window)
        val w = assertNotNull(WakeModelSpec.parse(good.replace("\"lang\": \"en\",", "\"lang\": \"en\", \"window\": 24,")))
        assertEquals(24, w.phrase("en_contralto")!!.window)
        assertNull(WakeModelSpec.parse(good.replace("\"lang\": \"en\",", "\"lang\": \"en\", \"window\": 200,")))
    }

    private val three = good.replace(""""thresholds": { "low": 0.99, "normal": 0.95, "high": 0.9 } } ],""",
        """"thresholds": { "low": 0.99, "normal": 0.95, "high": 0.9 } },
            { "id": "zh_contralto", "lang": "zh", "text": "Contralto", "head": "head_zh_contralto.onnx",
              "thresholds": { "low": 0.98, "normal": 0.94, "high": 0.9 } },
            { "id": "ja_hey", "lang": "ja", "text": "ねえコントラルト", "head": "head_ja_hey.onnx",
              "thresholds": { "low": 0.99, "normal": 0.97, "high": 0.9 } } ],""")

    @Test fun resolvesSelectedPhraseElseLanguage() {
        val s = assertNotNull(WakeModelSpec.parse(three))
        assertEquals("ja_hey", s.resolve("ja_hey", "en")?.id) // the owner's choice beats the language
        assertEquals("zh_contralto", s.resolve("zh_contralto", "ja")?.id)
        assertEquals("en_contralto", s.resolve(null, "en")?.id) // null = Contralto's language
        assertEquals("ja_contralto", s.resolve(null, "ja")?.id)
        assertEquals("en_contralto", s.resolve("gone_phrase", "en")?.id) // removed from the spec: language phrase
        assertEquals("ja_contralto", s.resolve("gone_phrase", "fr")?.id) // no phrase for the language: the first
        assertEquals(0.94f, s.resolve("zh_contralto", "ja")!!.thresholds.of(WakeSensitivity.NORMAL))
    }

    @Test fun choicesShowEachTextOncePreferringLanguage() {
        val s = assertNotNull(WakeModelSpec.parse(three))
        assertEquals(listOf("ja_contralto", "en_contralto", "ja_hey"), s.choices("ja").map { it.id })
        assertEquals(listOf("ja_contralto", "zh_contralto", "ja_hey"), s.choices("zh").map { it.id })
        assertEquals(listOf("ja_contralto", "en_contralto", "ja_hey"), s.choices("en").map { it.id })
        assertEquals(listOf("コントラルト", "Contralto", "ねえコントラルト"), s.choices("zh").map { it.text })
        assertEquals(2, assertNotNull(WakeModelSpec.parse(good)).choices("ja").size)
    }

    @Test fun rejectsUnsafeOrBad() {
        assertNull(WakeModelSpec.parse(good.replace("head_ja_contralto.onnx", "../../databases/x.onnx")))
        assertNull(WakeModelSpec.parse(good.replace("melspectrogram.onnx", "/sdcard/m.onnx")))
        assertNull(WakeModelSpec.parse(good.replace("\"low\": 0.999", "\"low\": 0.5")))
        assertNull(WakeModelSpec.parse(good.replace("\"version\": 1", "\"version\": 2")))
        assertNull(WakeModelSpec.parse(good.replace("en_contralto\", \"lang", "ja_contralto\", \"lang")))
        assertNull(WakeModelSpec.parse("not json"))
        assertFalse(WakeModelSpec.isSafeName(".hidden"))
        assertTrue(WakeModelSpec.isSafeName("head_ja.onnx"))
    }
}
