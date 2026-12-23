package dev.contralto.core.wake.enroll

import dev.contralto.core.wake.WakeFrontend
import dev.contralto.core.wake.WakeModelSpec
import dev.contralto.core.wake.WakePipeline
import java.util.Random
import java.util.concurrent.ExecutorService

class EnrollResult(val head: LinearHead, val thresholds: WakeModelSpec.Thresholds)

enum class EnrollStage { PREPARE, FIT, CALIBRATE }

/**
 * Trains the owner's own wake phrase from a few recordings (the study's method B-LR, shipref.py): augmented copies as positives;
 * half phrases, noise and the bundled speech bank as negatives; fit, find the bank windows that still score high, fit
 * again with those counted twice more; then thresholds from the part of the bank that was not trained on.
 *
 * Runs on the calling thread ([pool] only helps with the arithmetic). [checkpoint] is called often: it may block (a
 * command is running) or throw (cancelled). Nothing is written anywhere.
 */
class EnrollTrainer(
    mel: WakePipeline.MelModel,
    embedding: WakePipeline.EmbeddingModel,
    private val bank: EnrollBank,
    private val noise: EnrollNoise,
    private val seed: Long = 1,
    private val copies: Int = 240,
    private val pool: ExecutorService? = null,
    private val checkpoint: () -> Unit = {},
    private val progress: (EnrollStage, Float) -> Unit = { _, _ -> },
) {
    private val front = WakeFrontend(mel, embedding)

    fun train(clips: List<ShortArray>): EnrollResult {
        require(clips.isNotEmpty())
        val augment = EnrollAugmenter(noise, Random(seed))
        val rng = Random(seed + 1)
        val perClip = maxOf(1, copies / clips.size)
        val jobs = clips.size * (perClip + PARTIALS) + noise.clips.size * NOISE_JOBS
        var done = 0
        fun step(n: Int = 1) { done += n; progress(EnrollStage.PREPARE, done.toFloat() / jobs) }

        val pos = Collector(); val neg = Collector()
        for (c in clips) {
            repeat(perClip) {
                val pcm = augment.copyOf(c, POSITIVE_FRAMES + MEL_WARM)
                pos.add(embed(pcm, POSITIVE_FRAMES), 1)
                pcm.fill(0)
                step()
            }
            repeat(PARTIALS) { // the first or last half of the phrase alone must not wake
                val cut = (c.size * (0.35 + 0.25 * rng.nextDouble())).toInt()
                val part = if (rng.nextBoolean()) c.copyOfRange(0, cut) else c.copyOfRange(cut, c.size)
                val pcm = augment.copyOf(part, PARTIAL_FRAMES + MEL_WARM)
                neg.add(embed(pcm, PARTIAL_FRAMES), 1)
                part.fill(0); pcm.fill(0)
                step()
            }
        }
        for (n in noise.clips) {
            neg.add(embed(n, n.size / CHUNK - MEL_WARM), 2)
            step(NOISE_JOBS)
        }

        progress(EnrollStage.FIT, 0f)
        val trainer = LogisticTrainer(bank, pos.windows(), neg.windows(), pool, checkpoint)
        val sparse = bank.windowStarts(train = true, stride = 4)
        val first = trainer.fit(sparse, FloatArray(sparse.size) { 1f })
        progress(EnrollStage.FIT, 0.5f)
        val dense = bank.windowStarts(train = true, stride = 1)
        val hard = top(LogisticTrainer.scoreBank(trainer.head(first), bank, dense, checkpoint), dense, HARD)
        val second = trainer.fit(sparse + hard, FloatArray(sparse.size + hard.size) { if (it < sparse.size) 1f else 2f }, first)
        val head = trainer.head(second)

        progress(EnrollStage.CALIBRATE, 0f)
        val held = bank.windowStarts(train = false, stride = 1)
        val th = EnrollThresholds.of(LogisticTrainer.scoreBank(head, bank, held, checkpoint), held, bank.frames - bank.trainFrames)
        progress(EnrollStage.CALIBRATE, 1f)
        return EnrollResult(head, th)
    }

    /** The last [keep] embeddings of [pcm] (the expensive model runs only for those). */
    private fun embed(pcm: ShortArray, keep: Int): FloatArray {
        val n = pcm.size / CHUNK
        val k = keep.coerceIn(1, n)
        val out = FloatArray(k * EnrollBank.DIM)
        val chunk = ShortArray(CHUNK)
        front.reset()
        for (i in 0 until n) {
            if (i % 8 == 0) checkpoint()
            pcm.copyInto(chunk, 0, i * CHUNK, (i + 1) * CHUNK)
            front.push(chunk, embed = i >= n - k)?.copyInto(out, (i - (n - k)) * EnrollBank.DIM)
        }
        front.reset()
        chunk.fill(0)
        return out
    }

    /** Appends clips of frames; windows never cross from one into the next. */
    private class Collector {
        private val parts = mutableListOf<FloatArray>()
        private val starts = mutableListOf<Int>()
        private var frames = 0

        fun add(f: FloatArray, stride: Int) {
            val n = f.size / EnrollBank.DIM
            for (t in 0..n - WakePipeline.EMB_WINDOW step stride) starts += frames + t
            parts += f; frames += n
        }

        fun windows(): FrameWindows {
            val all = FloatArray(frames * EnrollBank.DIM)
            var at = 0
            for (p in parts) { p.copyInto(all, at); at += p.size }
            parts.clear()
            return FrameWindows(all, starts.toIntArray())
        }
    }

    companion object {
        private const val CHUNK = WakePipeline.CHUNK_SAMPLES
        /** The mel history of the first chunks still holds its artificial start. Training skips all of it. */
        private const val MEL_WARM = 10
        /** 3 windows per copy, ending in the last ~240 ms after the phrase. */
        private const val POSITIVE_FRAMES = WakePipeline.EMB_WINDOW + 2
        private const val PARTIALS = 6
        private const val PARTIAL_FRAMES = WakePipeline.EMB_WINDOW + 6
        private const val NOISE_JOBS = 20
        private const val HARD = 3_000

        internal fun top(scores: FloatArray, starts: IntArray, k: Int): IntArray =
            scores.indices.sortedWith(compareByDescending<Int> { scores[it] }.thenBy { it }).take(k).map { starts[it] }.sorted().toIntArray()
    }
}
