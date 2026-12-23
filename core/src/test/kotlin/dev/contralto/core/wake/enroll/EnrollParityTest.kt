package dev.contralto.core.wake.enroll

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assumptions.assumeTrue

/**
 * Parity with the Python reference (ship/FORMAT.md). The data is not in the repository (noise licence unsettled):
 * set CONTRALTO_ENROLL_SHIP to a copy of the folder; without it these tests are skipped.
 */
class EnrollParityTest {
    private val ship = System.getenv("CONTRALTO_ENROLL_SHIP")?.let { File(it) }?.takeIf { File(it, "golden/golden.json").isFile }
    private val golden by lazy { Json.parseToJsonElement(File(ship, "golden/golden.json").readText()).jsonObject }
    private val bank by lazy { assertNotNull(EnrollBank.read(File(ship, EnrollBank.FILE))) }
    private val clips = listOf("pos_clean", "pos_car0", "pos_cafe", "near_miss")

    private fun floats(name: String): FloatArray {
        val b = ByteBuffer.wrap(File(ship, "golden/$name").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(b.capacity() / 4) { b.getFloat() }
    }
    private fun JsonObject.num(k: String) = getValue(k).jsonPrimitive.float
    private fun head() = LinearHead(floats("blr_w.f32"), golden.getValue("blr").jsonObject.num("bias"))
    private fun logits(h: LinearHead, emb: FloatArray) =
        List(emb.size / 96 - 15) { h.logit(emb.copyOfRange(it * 96, (it + 16) * 96)).toFloat() }

    @Test fun readerStatsAndScorer() {
        assumeTrue(ship != null, "no reference data")
        assertNotNull(EnrollNoise.read(File(ship, EnrollNoise.FILE)))
        val (mu, sd) = bank.trainStats()
        // The reference sums 121,500 float32 rows; that rounding alone moves its means by up to 0.021 (checked in float64).
        floats("mu96.f32").forEachIndexed { i, v -> assertEquals(v, mu[i].toFloat(), 0.03f) }
        floats("sd96.f32").forEachIndexed { i, v -> assertEquals(v, (sd[i] + 1e-3).toFloat(), 0.03f) }
        for (c in clips) {
            val want = floats("${c}_logit.f32"); val got = logits(head(), floats("${c}_emb.f32"))
            assertEquals(want.size, got.size)
            want.forEachIndexed { i, v -> assertEquals(v, got[i], 1e-3f, "$c $i") }
        }
        val w = golden.getValue("bank_windows").jsonObject
        val starts = w.getValue("start_frame").jsonArray.map { it.jsonPrimitive.int }.toIntArray()
        val got = LogisticTrainer.scoreBank(head(), bank, starts)
        w.getValue("logit_blr").jsonArray.forEachIndexed { i, v -> assertEquals(v.jsonPrimitive.float, got[i], 2e-3f) }
    }

    @Test fun thresholdRule() {
        assumeTrue(ship != null, "no reference data")
        val held = bank.windowStarts(train = false, stride = 1)
        val z = LogisticTrainer.scoreBank(head(), bank, held)
        val want = golden.getValue("blr").jsonObject.getValue("thresholds_logit").jsonObject
        val hours = (bank.frames - bank.trainFrames) * 0.08 / 3600
        for ((k, rate) in listOf("1_per_4h" to 1 / 4.0, "1_per_12h" to 1 / 12.0, "1_per_24h" to 1 / 24.0)) {
            val got = EnrollThresholds.logitFor(z, held, hours, rate)
            println("threshold $k: reference ${want.num(k)} kotlin $got")
            assertEquals(want.num(k).toDouble(), got, 0.02, k)
        }
    }

    /** The reference's deterministic fit: 15 positive windows against every 64th bank window. */
    @Test fun trainerOnTheFixture() {
        assumeTrue(ship != null, "no reference data")
        val frames = ArrayList<Float>(); val pos = mutableListOf<Int>()
        for (i in 0 until 5) {
            floats("enroll${i}_emb.f32").forEach { frames += it }
            val end = frames.size / 96
            for (t in end - 18..end - 16) pos += t
        }
        val f = golden.getValue("fixture").jsonObject
        val neg = bank.windowStarts(train = true, stride = 64)
        assertEquals(f.getValue("n_neg").jsonPrimitive.int, neg.size)
        val t = LogisticTrainer(bank, FrameWindows(frames.toFloatArray(), pos.toIntArray()), FrameWindows(FloatArray(0), IntArray(0)))
        val fit = t.fit(neg, FloatArray(neg.size) { 1f })
        val want = f.getValue("max_logit_converged").jsonObject
        val h = t.head(fit)
        for (c in clips) {
            val got = logits(h, floats("${c}_emb.f32")).max()
            println("fixture $c: reference ${want.num(c)} kotlin $got (${fit.iterations} iterations)")
            assertTrue(abs(want.num(c) - got) < 0.1f, "$c ${want.num(c)} $got")
        }
    }
}
