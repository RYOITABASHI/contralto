package dev.contralto.core.wake.enroll

import dev.contralto.core.wake.WakeModelSpec
import dev.contralto.core.wake.WakeSensitivity
import java.io.File
import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun ShortArray.silent() = all { it == 0.toShort() }

class ClipCheckTest {
    private fun why(raw: ShortArray) = (ClipCheck.of(raw) as? ClipCheck.Rejected)?.why

    @Test fun trimsToTheStudysMargins() {
        val ok = ClipCheck.of(recording(800)) as ClipCheck.Ok
        assertTrue(abs(ok.speechMs - 800) <= 20, "${ok.speechMs}")
        assertEquals((350 + ok.speechMs + 500) * 16, ok.pcm.size)
        // too little before / after: padded with zeros, same geometry
        val tight = ClipCheck.of(recording(800, startMs = 200, totalMs = 1300)) as ClipCheck.Ok
        assertEquals((350 + tight.speechMs + 500) * 16, tight.pcm.size)
        assertEquals(0, tight.pcm.first()); assertEquals(0, tight.pcm.last())
    }

    @Test fun rejectsWithTheReason() {
        assertEquals(ClipProblem.NO_SPEECH, why(recording(amp = 0)))
        assertEquals(ClipProblem.NO_SPEECH, why(ShortArray(0)))
        assertEquals(ClipProblem.TOO_QUIET, why(recording(amp = 100, hiss = 3)))
        assertEquals(ClipProblem.CLIPPED, why(recording(amp = 60_000)))
        assertEquals(ClipProblem.TOO_NOISY, why(recording(amp = 3000, hiss = 1500)))
        assertEquals(ClipProblem.TOO_SHORT, why(recording(ms = 150)))
        assertEquals(ClipProblem.TOO_LONG, why(recording(ms = 1700)))
        assertEquals(ClipProblem.TOO_SHORT, why(recording(ms = 60))) // a knock
    }

    @Test fun endpointerStopsAfterSpeechOrAtTheLimit() {
        fun stopAt(raw: ShortArray): Int {
            val e = ClipEndpointer()
            for (i in 0 until raw.size / 1280) if (e.push(raw.copyOfRange(i * 1280, (i + 1) * 1280))) return (i + 1) * 80
            return -1
        }
        assertTrue(stopAt(recording(totalMs = 6000)) in 2160..2400)
        assertEquals(5040, stopAt(recording(amp = 0, totalMs = 6000)))
    }
}

class PhraseAdviceTest {
    @Test fun warnings() {
        fun w(t: String, lang: String = "ja") = PhraseAdvice.warnings(t, lang)
        assertEquals(emptySet(), w("ねえコントラルト"))
        assertEquals(setOf(PhraseAdvice.Warning.SHORT), w("アルト"))
        assertEquals(setOf(PhraseAdvice.Warning.SHORT), w("相棒"))
        assertEquals(setOf(PhraseAdvice.Warning.EVERYDAY), w("ありがとう"))
        assertEquals(setOf(PhraseAdvice.Warning.EVERYDAY), w("アリガトー"))
        assertTrue(PhraseAdvice.Warning.EVERYDAY in w("Thank you", "en"))
        assertEquals(emptySet(), w("Hey Contralto", "en"))
        assertEquals(emptySet(), w("小爱同学", "zh"))
        assertTrue(PhraseAdvice.Warning.SHORT in w("你好", "zh"))
    }

    @Test fun clean() {
        assertEquals("ねえ ミナ", PhraseAdvice.clean("  ねえ  ミナ\n"))
        assertNull(PhraseAdvice.clean("  ")); assertNull(PhraseAdvice.clean("!?")); assertNull(PhraseAdvice.clean("あ".repeat(25)))
    }
}

/** The recordings must be gone on every way out. */
class EnrollSessionTest {
    private val result = EnrollResult(LinearHead(FloatArray(1536), 0f), WakeModelSpec.Thresholds(0.9f, 0.8f, 0.7f))

    private fun full() = EnrollSession().apply {
        assertTrue(begin("ねえミナ"))
        for (i in 0 until 5) {
            val raw = recording()
            assertTrue(offer(i, raw) is ClipCheck.Ok)
            assertTrue(raw.silent(), "raw recording wiped")
        }
        assertTrue(complete)
    }
    private fun List<ShortArray>.assertWiped() { assertEquals(5, size); assertTrue(all { it.silent() }, "recordings wiped") }

    @Test fun successWipesAndGoesToVerify() {
        val s = full(); var seen = emptyList<ShortArray>()
        assertTrue(s.train { c, _ -> seen = c; assertTrue(c.none { it.silent() }); result })
        seen.assertWiped(); assertEquals(0, s.recorded)
        assertEquals(EnrollSession.Phase.VERIFY, s.phase)
        s.checked(true); s.checked(false); s.checked(true); s.checked(true)
        assertEquals(listOf(true, false, true), s.verified)
        s.recordAgain()
        assertEquals(EnrollSession.Phase.RECORD, s.phase); assertNull(s.result); assertEquals("ねえミナ", s.text)
    }

    @Test fun failureWipes() {
        val s = full(); var seen = emptyList<ShortArray>()
        assertFailsWith<IllegalStateException> { s.train { c, _ -> seen = c; error("model") } }
        seen.assertWiped(); assertEquals(EnrollSession.Phase.RECORD, s.phase); assertEquals(0, s.recorded)
    }

    @Test fun cancelAndCloseDuringTrainingWipeAndStopTheTrainer() {
        for (close in listOf(false, true)) {
            val s = full(); var seen = emptyList<ShortArray>()
            assertFalse(s.train { c, checkpoint -> seen = c; if (close) s.close() else s.cancelTraining(); checkpoint(); error("not reached") })
            seen.assertWiped(); assertNull(s.result)
            assertEquals(if (close) EnrollSession.Phase.CLOSED else EnrollSession.Phase.RECORD, s.phase)
        }
        // a trainer that finishes without noticing must not bring the result back
        val s = full()
        assertFalse(s.train { _, _ -> s.close(); result })
        assertNull(s.result); assertEquals(EnrollSession.Phase.CLOSED, s.phase)
    }

    @Test fun closeEditAndRejectedOffersWipe() {
        val s = full()
        s.editPhrase()
        assertEquals(EnrollSession.Phase.PHRASE, s.phase); assertEquals(0, s.recorded)
        val t = full(); t.close(); assertEquals(0, t.recorded)
        val raw = recording()
        assertNull(t.offer(0, raw)); assertTrue(raw.silent()) // the recorder finished after the screen closed
        val u = EnrollSession(); u.begin("ねえミナ")
        val bad = recording(ms = 100)
        assertEquals(ClipProblem.TOO_SHORT, (u.offer(0, bad) as ClipCheck.Rejected).why)
        assertTrue(bad.silent()); assertNull(u.speechMs(0))
        assertFalse(u.train { _, _ -> result }) // incomplete
    }

    @Test fun aRejectedRetakeKeepsTheGoodOne() {
        val s = full()
        s.offer(2, recording(ms = 100))
        assertTrue(s.complete); assertEquals(-1, s.nextSlot())
        s.drop(2); assertFalse(s.complete); assertEquals(2, s.nextSlot()); assertNull(s.speechMs(2))
    }
}

class CustomPhraseStoreTest {
    private fun result(seed: Long) = Random(seed).let { r ->
        EnrollResult(LinearHead(FloatArray(1536) { r.nextFloat() }, -2f), WakeModelSpec.Thresholds(0.99f, 0.9f, 0.8f))
    }
    private val shipped = WakeModelSpec(1, WakeModelSpec.Frontend("m.onnx", "e.onnx"), listOf(
        WakeModelSpec.Phrase("ja_contralto", "ja", "コントラルト", "h.onnx", WakeModelSpec.Thresholds(0.9f, 0.8f, 0.7f))))

    @Test fun saveReplaceDelete() = tempDir { d ->
        val store = CustomPhraseStore(d)
        assertNull(store.load())
        store.save("ねえミナ", result(1))
        val p = assertNotNull(store.load())
        assertEquals("ねえミナ", p.text); assertTrue(p.custom); assertTrue(File(d, p.head).isFile)
        store.save("ねえハル", result(2))
        assertEquals("ねえハル", store.load()!!.text)
        // only the description and the head: no audio, no leftovers of the old phrase
        val files = File(d, "custom").listFiles()!!
        assertEquals(2, files.size)
        assertTrue(files.sumOf { it.length() } < 7_000)
        assertFailsWith<IllegalArgumentException> { store.save(" ", result(1)) }
        store.delete()
        assertNull(store.load()); assertFalse(File(d, "custom").exists())
    }

    @Test fun damagedFilesMeanNoPhrase() = tempDir { d ->
        val store = CustomPhraseStore(d)
        store.save("ねえミナ", result(1))
        val head = File(d, store.load()!!.head)
        head.writeBytes(head.readBytes().also { it[100] = (it[100] + 1).toByte() })
        assertNull(store.load())
        File(d, "custom/phrase.json").writeText("""{"version":1,"text":"x","head":"../../x","thresholds":{"low":1,"normal":1,"high":1}}""")
        assertNull(store.load())
    }

    @Test fun pickerAndFallback() = tempDir { d ->
        val store = CustomPhraseStore(d)
        store.save("コントラルト", result(1)) // even with a shipped phrase's text it is its own choice
        val s = shipped.withCustom(store.load())
        assertEquals(listOf("ja_contralto", CustomPhraseStore.ID), s.choices("ja").map { it.id })
        assertTrue(s.resolve(CustomPhraseStore.ID, "ja")!!.custom)
        for (lang in listOf("ja", "en", "zh")) assertEquals("ja_contralto", s.resolve(null, lang)!!.id) // never the default
        assertEquals(0.9f, s.phrase(CustomPhraseStore.ID)!!.thresholds.of(WakeSensitivity.NORMAL))
        store.delete()
        assertEquals("ja_contralto", shipped.withCustom(store.load()).resolve(CustomPhraseStore.ID, "ja")!!.id)
        assertFalse(WakeModelSpec.parse("""{"version":1,"frontend":{"mel":"m","embedding":"e"},"phrases":[{"id":"a","lang":"ja",
            "text":"t","head":"h","custom":true,"thresholds":{"low":0.9,"normal":0.8,"high":0.7}}]}""")!!.phrases[0].custom)
    }
}
