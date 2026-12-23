package dev.contralto.core.wake

/**
 * Streaming openWakeWord-style front end + head, with the three models behind interfaces (onnxruntime on the phone,
 * fakes in tests). Mirrors openwakeword.utils.AudioFeatures streaming:
 * - every 80 ms (1,280 samples at 16 kHz) the mel model gets those samples plus the previous 480 (8 new mel frames
 *   of 32 bins), transformed x / 10 + 2;
 * - the embedding model gets the last 76 mel frames -> one 96-dim embedding per 80 ms;
 * - the head gets the last [window] embeddings (16 = 1.28 s by default) flattened -> a score in [0, 1].
 */
class WakePipeline(
    mel: MelModel,
    embedding: EmbeddingModel,
    private val head: HeadModel,
    val window: Int = EMB_WINDOW,
) {
    init { require(window in 8..64) { "window must be 8..64 embeddings" } }

    fun interface MelModel { fun frames(samples: FloatArray): Array<FloatArray> }
    fun interface EmbeddingModel { fun embed(window: Array<FloatArray>): FloatArray }
    fun interface HeadModel { fun score(features: FloatArray): Float }

    private val front = WakeFrontend(mel, embedding)
    private val embBuf = ArrayDeque<FloatArray>()
    private var warm = 0

    /** Feeds exactly [CHUNK_SAMPLES] samples; returns the head's score, or null while the buffers are filling. */
    fun push(chunk: ShortArray): Float? {
        embBuf.addLast(checkNotNull(front.push(chunk)))
        if (embBuf.size > window) embBuf.removeFirst()
        warm++
        if (warm < window + WARMUP_EXTRA) return null

        val flat = FloatArray(window * EMB_DIM)
        embBuf.forEachIndexed { i, e -> e.copyInto(flat, i * EMB_DIM) }
        return head.score(flat)
    }

    /** Start over (new recording session). The mel history starts as ones, like openWakeWord. */
    fun reset() {
        front.reset()
        embBuf.clear()
        warm = 0
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val CHUNK_SAMPLES = 1_280
        const val CONTEXT_SAMPLES = 480
        const val MEL_BINS = 32
        const val MEL_WINDOW = 76
        const val EMB_DIM = 96
        const val EMB_WINDOW = 16
        /**
         * After [window] embeddings, ~0.5 s more so the mel window holds mostly real audio instead of the initial ones.
         * 6 misses fewer phrases spoken right after the microphone reopens than 10, with no clear rise in false wakes;
         * less than 6 gained nothing (measured 2026-12-19 on synthetic voices).
         */
        const val WARMUP_EXTRA = 6
        const val WARMUP_CHUNKS = EMB_WINDOW + WARMUP_EXTRA
    }
}

/**
 * The frozen front end alone: 80 ms of PCM in, one 96-dim embedding out. [WakePipeline] uses it while listening and the
 * enrollment trainer uses the same code, so training sees exactly the features the phone computes live.
 */
class WakeFrontend(private val mel: WakePipeline.MelModel, private val embedding: WakePipeline.EmbeddingModel) {
    private val tail = FloatArray(WakePipeline.CONTEXT_SAMPLES)
    private val melBuf = ArrayDeque<FloatArray>()

    init { reset() }

    /** [embed] = false only advances the mel history (the expensive embedding model is skipped) and returns null. */
    fun push(chunk: ShortArray, embed: Boolean = true): FloatArray? {
        require(chunk.size == WakePipeline.CHUNK_SAMPLES) { "chunk must be ${WakePipeline.CHUNK_SAMPLES} samples" }
        val input = FloatArray(tail.size + chunk.size)
        tail.copyInto(input)
        for (i in chunk.indices) input[tail.size + i] = chunk[i].toFloat()
        input.copyInto(tail, 0, input.size - tail.size, input.size)
        for (f in mel.frames(input)) {
            melBuf.addLast(FloatArray(f.size) { f[it] / 10f + 2f })
            if (melBuf.size > WakePipeline.MEL_WINDOW) melBuf.removeFirst()
        }
        return if (embed) embedding.embed(melBuf.toTypedArray()) else null
    }

    fun reset() {
        tail.fill(0f)
        melBuf.clear()
        repeat(WakePipeline.MEL_WINDOW) { melBuf.addLast(FloatArray(WakePipeline.MEL_BINS) { 1f }) }
    }
}
