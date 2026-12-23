package dev.contralto.core.wake.enroll

import dev.contralto.core.wake.WakePipeline
import dev.contralto.core.wake.WakeScorer
import dev.contralto.core.wake.WakeStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Random
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val D = EnrollBank.DIM

internal fun bankBytes(frames: Int = 400, starts: List<Int> = listOf(0, 100, 250), train: Int = 250, magic: String = "CWNB",
                       version: Int = 1, dim: Int = D, scale: Float = 0.1f): ByteArray {
    val rng = Random(3)
    val b = ByteBuffer.allocate(24 + 4 * D + 4 * starts.size + frames * D).order(ByteOrder.LITTLE_ENDIAN)
    b.put(magic.toByteArray()); listOf(version, dim, frames, starts.size, train).forEach { b.putInt(it) }
    repeat(D) { b.putFloat(scale) }
    starts.forEach { b.putInt(it) }
    repeat(frames * D) { b.put((rng.nextGaussian() * 20).toInt().coerceIn(-127, 127).toByte()) }
    return b.array()
}

internal fun <T> tempDir(block: (File) -> T): T {
    val d = Files.createTempDirectory("enroll").toFile()
    try { return block(d) } finally { d.deleteRecursively() }
}

/** [ms] of a 300 Hz tone at [amp] inside a recording with a faint hiss. */
internal fun recording(ms: Int = 800, amp: Int = 6000, hiss: Int = 20, startMs: Int = 600, totalMs: Int = 2400): ShortArray {
    val rng = Random(5)
    return ShortArray(totalMs * 16) {
        val v = rng.nextGaussian() * hiss + if (it in startMs * 16 until (startMs + ms) * 16) amp * sin(2 * PI * 300 * it / 16000) else 0.0
        v.toInt().coerceIn(-32768, 32767).toShort()
    }
}

class EnrollBankTest {
    private fun read(b: ByteArray): EnrollBank? = tempDir { d -> EnrollBank.read(File(d, "b").apply { writeBytes(b) }) }

    @Test fun readsAndWindowsStayInsideSegmentsAndSplit() {
        val b = assertNotNull(read(bankBytes()))
        assertEquals(400, b.frames)
        assertEquals((0..84).toList() + (100..234).toList(), b.windowStarts(true, 1).toList())
        assertEquals(listOf(250, 314, 378), b.windowStarts(false, 64).toList())
        // the split cuts a segment in two
        val c = assertNotNull(read(bankBytes(train = 300)))
        assertTrue(c.windowStarts(true, 1).all { it + 16 <= 300 })
        assertEquals(300, c.windowStarts(false, 1).first())
    }

    @Test fun rejectsMalformed() {
        val good = bankBytes()
        assertNull(read(ByteArray(0)))
        assertNull(read(good.copyOf(10)))
        assertNull(read(good.copyOf(good.size - 1)))
        assertNull(read(good + 0))
        assertNull(read(bankBytes(magic = "XXXX")))
        assertNull(read(bankBytes(version = 2)))
        assertNull(read(bankBytes(dim = 95)))
        assertNull(read(bankBytes(train = 0)))
        assertNull(read(bankBytes(train = 400)))
        assertNull(read(bankBytes(starts = listOf(5, 100))))
        assertNull(read(bankBytes(starts = listOf(0, 100, 100))))
        assertNull(read(bankBytes(starts = listOf(0, 400))))
        assertNull(read(bankBytes(scale = Float.NaN)))
        assertNull(read(bankBytes(scale = 0f)))
        val huge = good.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(12, Int.MAX_VALUE) }
        assertNull(read(huge)) // refused before anything that large is allocated
        assertNull(EnrollBank.read(File("no/such/file")))
        tempDir { d ->
            assertTrue(EnrollBank.looksValid(File(d, "g").apply { writeBytes(good) }))
            assertFalse(EnrollBank.looksValid(File(d, "h").apply { writeBytes(good.copyOf(good.size - 1)) }))
        }
    }

    @Test fun noise() = tempDir { d ->
        fun file(n: Int, samples: Int, extra: Int = 0, magic: String = "CWNS") = File(d, "n").apply {
            val b = ByteBuffer.allocate(16 + n * samples * 2 + extra).order(ByteOrder.LITTLE_ENDIAN)
            b.put(magic.toByteArray()).putInt(1).putInt(n).putInt(samples)
            repeat(n * samples) { b.putShort((it % 100).toShort()) }
            writeBytes(b.array())
        }
        val n = assertNotNull(EnrollNoise.read(file(2, 32_050)))
        assertEquals(2, n.clips.size); assertEquals(50, n.clips[1][0])
        assertNull(EnrollNoise.read(file(2, 32_050, extra = 2)))
        assertNull(EnrollNoise.read(file(2, 32_050, magic = "CWNB")))
        assertNull(EnrollNoise.read(file(1, 100)))
        assertNull(EnrollNoise.read(file(0, 32_050)))
    }
}

class LogisticTrainerTest {
    private val bank = tempDir { d -> EnrollBank.read(File(d, "b").apply { writeBytes(bankBytes(1200, listOf(0, 600), 900)) })!! }
    private val none = FrameWindows(FloatArray(0), IntArray(0))

    /** Windows of noise like the bank's, with dimension 7 shifted: separable. */
    private fun positives() = Random(9).let { r ->
        FrameWindows(FloatArray(20 * 16 * D) { (r.nextGaussian() * 2).toFloat() + if (it % D == 7) 6f else 0f }, IntArray(20) { it * 16 })
    }

    @Test fun separatesAndDoesNotDependOnThreads() {
        val starts = bank.windowStarts(true, 4)
        val ones = FloatArray(starts.size) { 1f }
        val t = LogisticTrainer(bank, positives(), none)
        val h = t.head(t.fit(starts, ones))
        val p = positives()
        assertTrue(p.starts.all { h.logit(p.frames.copyOfRange(it * D, (it + 16) * D)) > 0 })
        assertTrue(LogisticTrainer.scoreBank(h, bank, starts).all { it < 0 })
        val pool = Executors.newFixedThreadPool(3)
        try {
            val h2 = LogisticTrainer(bank, positives(), none, pool).let { it.head(it.fit(starts, ones)) }
            assertContentEquals(h.weights, h2.weights); assertEquals(h.bias, h2.bias)
        } finally { pool.shutdownNow() }
    }

    @Test fun aWeightOfTwoEqualsTheWindowTwice() {
        val s = bank.windowStarts(true, 16)
        val t = LogisticTrainer(bank, positives(), none)
        val a = t.head(t.fit(s, FloatArray(s.size) { 2f }.also { it[0] = 1f }))
        val twice = s + s.copyOfRange(1, s.size)
        val b = t.head(t.fit(twice, FloatArray(twice.size) { 1f }))
        for (i in a.weights.indices) assertEquals(a.weights[i], b.weights[i], 2e-3f)
    }

    @Test fun checkpointStopsIt() {
        var n = 0
        val t = LogisticTrainer(bank, positives(), none) { if (++n == 3) throw CancellationException() }
        val s = bank.windowStarts(true, 4)
        assertFailsWith<CancellationException> { t.fit(s, FloatArray(s.size) { 1f }) }
    }
}

class EnrollThresholdsTest {
    @Test fun orderedAndAboveTheHighestHeldOutScoreWhenRare() {
        val r = Random(1)
        val z = FloatArray(45_000) { (r.nextGaussian() * 2 - 8).toFloat() }
        val starts = IntArray(z.size) { it }
        val t = EnrollThresholds.of(z, starts, z.size)
        assertTrue(t.low >= t.normal && t.normal >= t.high && t.high > 0f && t.low < 1f)
        assertTrue(EnrollThresholds.logitFor(z, starts, 1.0, EnrollThresholds.NORMAL_PER_HOUR) >= z.max())
        // hopeless head (everything scores high): still ordered, still a usable float
        val bad = EnrollThresholds.of(FloatArray(45_000) { 60f + it % 3 }, starts, z.size)
        assertTrue(bad.low >= bad.normal && bad.normal >= bad.high && bad.low < 1f)
        // too few points for a line
        assertTrue(EnrollThresholds.of(FloatArray(5) { it.toFloat() }, IntArray(5) { it }, 20).low in 0f..1f)
    }

    @Test fun estimateOnlyMovesThresholdsInsideTheLimits() {
        fun p(logit: Double) = LinearHead.sigmoid(logit).toFloat()
        val starts = IntArray(45_000) { it }
        // scores far below / far above the limits
        val quiet = EnrollThresholds.of(FloatArray(45_000) { -20f - it % 7 }, starts, 45_000)
        assertEquals(p(2.197), quiet.high); assertEquals(p(2.197), quiet.normal); assertEquals(p(3.0), quiet.low)
        val noisy = EnrollThresholds.of(FloatArray(45_000) { 60f + it % 3 }, starts, 45_000)
        assertEquals(p(2.197), noisy.high); assertEquals(p(4.0), noisy.normal); assertEquals(p(5.0), noisy.low)
    }
}

class LinearHeadTest {
    private val head = Random(2).let { r -> LinearHead(FloatArray(1536) { r.nextFloat() - 0.5f }, -1.5f) }

    @Test fun roundTripAndDamage() {
        val b = head.toBytes()
        val h = assertNotNull(LinearHead.parse(b))
        assertContentEquals(head.weights, h.weights); assertEquals(-1.5f, h.bias)
        assertNull(LinearHead.parse(b.copyOf(b.size - 1)))
        assertNull(LinearHead.parse(b.copyOf().also { it[200] = (it[200] + 1).toByte() }))
        assertNull(LinearHead.parse(ByteArray(0)))
    }

    @Test fun worksInThePipeline() {
        val ones = LinearHead(FloatArray(1536) { 1f / 1536 }, 0f)
        val p = WakePipeline({ Array(8) { FloatArray(32) } }, { FloatArray(96) { 2f } }, ones)
        repeat(WakePipeline.WARMUP_CHUNKS - 1) { assertNull(p.push(ShortArray(1280))) }
        assertEquals(LinearHead.sigmoid(2.0).toFloat(), p.push(ShortArray(1280))!!, 1e-5f)
    }
}

class EnrollAudioTest {
    private val noise = EnrollNoise(listOf(ShortArray(48_000) { ((it * 7919) % 2001 - 1000).toShort() }))

    @Test fun speedAndConvolution() {
        val x = FloatArray(1000) { it.toFloat() }
        assertEquals(909, EnrollAugmenter.speed(x, 1.1).size)
        assertEquals(110f, EnrollAugmenter.speed(x, 1.1)[100], 1e-3f)
        val h = DoubleArray(50) { 1.0 / (it + 1) }
        val y = EnrollAugmenter.convolve(x, h)
        for (n in listOf(0, 1, 49, 500, 999)) {
            val want = (0..minOf(n, 49)).sumOf { h[it] * x[n - it] }
            assertEquals(want, y[n].toDouble(), 1e-2)
        }
    }

    @Test fun copiesAreDeterministicWholeChunksAndLongEnough() {
        val clip = recording().copyOfRange(8000, 24_000)
        val a = EnrollAugmenter(noise, Random(1)); val b = EnrollAugmenter(noise, Random(1))
        val levels = mutableListOf<Double>()
        repeat(30) {
            val x = a.copyOf(clip, 28)
            assertContentEquals(x, b.copyOf(clip, 28))
            assertEquals(0, x.size % 1280); assertTrue(x.size >= 28 * 1280)
            levels += EnrollAugmenter.rms(FloatArray(x.size) { x[it] / 32768f })
        }
        assertTrue(levels.max() / levels.min() > 3, "copies must differ in level")
    }
}

class EnrollTrainerTest {
    /** A toy front end: each embedding holds the loudness of the newest mel frames. */
    private val mel = WakePipeline.MelModel { s ->
        Array(8) { f -> val at = s.size - 1280 + f * 160; var e = 0f; for (i in at until at + 160) e += abs(s[i]); FloatArray(32) { e / 16000 } }
    }
    private val emb = WakePipeline.EmbeddingModel { w -> FloatArray(D) { (w[w.size - 1 - it % 8][0] - 2f) * (1 + it % 3) } }

    @Test fun endToEndIsDeterministicCancellableAndReportsProgress() = tempDir { d ->
        val bank = EnrollBank.read(File(d, "b").apply { writeBytes(bankBytes(2000, listOf(0, 1000), 1500, scale = 0.002f)) })!!
        val noise = EnrollNoise(listOf(ShortArray(48_000) { ((it * 7919) % 201 - 100).toShort() }))
        val clips = List(5) { (ClipCheck.of(recording(600 + it * 40)) as ClipCheck.Ok).pcm }
        var last = 0f; var stages = emptyList<EnrollStage>()
        fun run() = EnrollTrainer(mel, emb, bank, noise, copies = 20, progress = { s, p ->
            if (stages.lastOrNull() != s) { stages = stages + s; last = 0f }
            assertTrue(p >= last && p <= 1.0001f); last = p
        }).train(clips)
        val a = run()
        assertEquals(EnrollStage.entries.toList(), stages)
        stages = emptyList()
        val b = run()
        assertContentEquals(a.head.weights, b.head.weights); assertEquals(a.thresholds, b.thresholds)
        var n = 0
        assertFailsWith<CancellationException> {
            EnrollTrainer(mel, emb, bank, noise, copies = 20, checkpoint = { if (++n > 10) throw CancellationException() }).train(clips)
        }
        Unit
    }
}

class WakeStreamTest {
    @Test fun replaysThePreRollAndDetectsOnce() {
        val fed = mutableListOf<Int>()
        val s = WakeStream(WakeScorer(0.5f)) { c -> fed += c[1].toInt(); if (c[1].toInt() == 5000) 0.9f else 0.1f }
        fun chunk(v: Int) = ShortArray(1280) { if (it % 2 == 0) (-v).toShort() else v.toShort() }
        repeat(20) { assertFalse(s.push(chunk(it % 4))) }
        assertTrue(fed.isEmpty()) // silence: the models do not run
        assertTrue(s.push(chunk(5000)))
        assertEquals(13, fed.size); assertEquals(0.9f, s.lastScore)
        assertFalse(s.push(chunk(5000))) // refractory
    }
}
