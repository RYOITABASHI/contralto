package dev.contralto.app.wake

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import dev.contralto.core.wake.WakePipeline
import java.io.File
import java.nio.FloatBuffer

/**
 * onnxruntime-android runtime for the openWakeWord front end (melspectrogram.onnx, embedding_model.onnx; Apache-2.0)
 * and a Contralto-trained head (server/eval/kws/eval_oww.py --export-onnx: input "x" [1, window * 96]; the last output is the
 * class probabilities [1, 2], the wake phrase last). One intra-op thread each:
 * the work is ~10 small inferences per second.
 */
object WakeRuntime {
    const val AVAILABLE = true

    // The library reports usage to Microsoft unless this is set before it is loaded (onnxruntime docs/Privacy.md). Everything
    // that loads it goes through this object.
    init { android.system.Os.setenv("ORT_DISABLE_TELEMETRY", "1", true) }

    fun open(mel: File, embedding: File, head: File, window: Int): WakeDetector {
        val front = OrtFeatures(mel, embedding)
        return try { OrtHead(head).let { OrtWakeDetector(front, it, it, window) } } catch (e: Throwable) { front.close(); throw e }
    }

    /** With a head that runs in Kotlin (the owner's own phrase). */
    fun open(mel: File, embedding: File, head: WakePipeline.HeadModel, window: Int): WakeDetector =
        OrtWakeDetector(OrtFeatures(mel, embedding), head, null, window)

    /** The front end alone (enrollment training). */
    fun features(mel: File, embedding: File): WakeFeatures = OrtFeatures(mel, embedding)
}

private fun sessionOptions() = OrtSession.SessionOptions().apply {
    setIntraOpNumThreads(1); setInterOpNumThreads(1)
    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
}

private class OrtFeatures(melFile: File, embFile: File) : WakeFeatures {
    private val env = OrtEnvironment.getEnvironment()
    private val opts = sessionOptions()
    private val melSession = env.createSession(melFile.path, opts)
    private val embSession = env.createSession(embFile.path, opts)
    private val melIn = melSession.inputNames.first()
    private val embIn = embSession.inputNames.first()

    override val mel = WakePipeline.MelModel { samples ->
        OnnxTensor.createTensor(env, FloatBuffer.wrap(samples), longArrayOf(1, samples.size.toLong())).use { t ->
            melSession.run(mapOf(melIn to t)).use { r ->
                // [time, 1, frames, 32] with time = 1
                @Suppress("UNCHECKED_CAST")
                val out = r[0].value as Array<Array<Array<FloatArray>>>
                out[0][0]
            }
        }
    }

    override val embedding = WakePipeline.EmbeddingModel { window ->
        val buf = FloatBuffer.allocate(WakePipeline.MEL_WINDOW * WakePipeline.MEL_BINS)
        window.forEach { buf.put(it) }
        buf.rewind()
        OnnxTensor.createTensor(env, buf, longArrayOf(1, WakePipeline.MEL_WINDOW.toLong(), WakePipeline.MEL_BINS.toLong(), 1))
            .use { t ->
                embSession.run(mapOf(embIn to t)).use { r ->
                    @Suppress("UNCHECKED_CAST")
                    val out = r[0].value as Array<Array<Array<FloatArray>>> // [1, 1, 1, 96]
                    out[0][0][0]
                }
            }
    }

    override fun close() {
        runCatching { embSession.close() }; runCatching { melSession.close() }; runCatching { opts.close() }
    }
}

private class OrtHead(file: File) : WakePipeline.HeadModel, AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val opts = sessionOptions()
    private val session = env.createSession(file.path, opts)
    private val input = session.inputNames.first()

    override fun score(features: FloatArray): Float =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(features), longArrayOf(1, features.size.toLong())).use { t ->
            session.run(mapOf(input to t)).use { r -> headScore(r[r.size() - 1].value) }
        }

    override fun close() { runCatching { session.close() }; runCatching { opts.close() } }

    /** Probability of the wake phrase: the last value of [1, k] probabilities (or of a [k] vector). */
    private fun headScore(v: Any?): Float = when (v) {
        is Array<*> -> when (val row = v[0]) { is FloatArray -> row.last(); is Float -> row; else -> 0f }
        is FloatArray -> v.last()
        else -> 0f
    }
}

private class OrtWakeDetector(
    private val front: WakeFeatures, head: WakePipeline.HeadModel, private val closeHead: AutoCloseable?, window: Int,
) : WakeDetector {
    private val pipeline = WakePipeline(front.mel, front.embedding, head, window)

    override fun score(chunk: ShortArray): Float? = pipeline.push(chunk)
    override fun reset() = pipeline.reset()
    override fun close() { closeHead?.close(); front.close() }
}
