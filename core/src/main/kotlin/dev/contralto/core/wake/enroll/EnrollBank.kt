package dev.contralto.core.wake.enroll

import dev.contralto.core.wake.WakePipeline
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * The bundled negative examples (enroll_bank.bin): front-end embeddings of ordinary speech, one per 80 ms, stored as
 * int8 (value = int8 * scale[d]). They stay int8 in memory (about 17 MB for 4 h); nothing ever expands them to float.
 *
 * Little-endian: "CWNB", u32 version = 1, u32 dim = 96, u32 nFrames, u32 nSegments, u32 nTrainFrames, float32[dim] scale,
 * u32[nSegments] segment start frames, int8[nFrames * dim].
 */
class EnrollBank(
    val scale: FloatArray,
    private val segmentStarts: IntArray,
    /** Frames before this one train the head; the rest only choose its thresholds. */
    val trainFrames: Int,
    val data: ByteArray,
) {
    val frames: Int = data.size / DIM

    init {
        require(scale.size == DIM && scale.all { it.isFinite() && it > 0f }) { "bad scale" }
        require(data.isNotEmpty() && data.size % DIM == 0) { "bad data size" }
        require(segmentStarts.isNotEmpty() && segmentStarts[0] == 0) { "first segment must start at 0" }
        require((1 until segmentStarts.size).all { segmentStarts[it] > segmentStarts[it - 1] } && segmentStarts.last() < frames) { "bad segments" }
        require(trainFrames in 1 until frames) { "bad train split" }
    }

    /** First frames of the [window]-frame windows in the training (or held-out) part; none crosses a segment or the split. */
    fun windowStarts(train: Boolean, stride: Int, window: Int = WakePipeline.EMB_WINDOW): IntArray {
        val from = if (train) 0 else trainFrames
        val to = if (train) trainFrames else frames
        val out = IntArray((to - from) / stride + segmentStarts.size + 1)
        var n = 0
        for (s in segmentStarts.indices) {
            val b = minOf(if (s + 1 < segmentStarts.size) segmentStarts[s + 1] else frames, to)
            var t = maxOf(segmentStarts[s], from)
            while (t + window <= b) { out[n++] = t; t += stride }
        }
        return out.copyOf(n)
    }

    /** Mean and standard deviation of each dimension over the training part (real units). */
    fun trainStats(): Pair<DoubleArray, DoubleArray> {
        val sum = LongArray(DIM); val sq = LongArray(DIM)
        var p = 0
        repeat(trainFrames) { for (d in 0 until DIM) { val v = data[p++].toInt(); sum[d] += v.toLong(); sq[d] += (v * v).toLong() } }
        val mean = DoubleArray(DIM) { sum[it].toDouble() / trainFrames }
        val sd = DoubleArray(DIM) { sqrt((sq[it].toDouble() / trainFrames - mean[it] * mean[it]).coerceAtLeast(0.0)) * scale[it] }
        return DoubleArray(DIM) { mean[it] * scale[it] } to sd
    }

    companion object {
        const val FILE = "enroll_bank.bin"
        const val DIM = WakePipeline.EMB_DIM
        private const val HEADER = 24
        /** 24 h of frames (~104 MB): anything larger is a broken header, not a bank for a phone. */
        private const val MAX_FRAMES = 1_080_000

        /** Null (never an exception) for a missing, truncated or malformed file. */
        fun read(file: File): EnrollBank? = runCatching {
            file.inputStream().buffered(1 shl 16).use { read(it, file.length()) }
        }.getOrNull()

        /** Header and size only: cheap enough for a settings row. */
        fun looksValid(file: File): Boolean = runCatching {
            file.inputStream().use { header(DataInputStream(it), file.length()) }; true
        }.getOrDefault(false)

        private class Header(val frames: Int, val segments: Int, val train: Int)

        private fun header(d: DataInputStream, length: Long): Header {
            val b = d.le(HEADER)
            require(b.magic() == "CWNB") { "magic" }
            require(b.getInt() == 1) { "version" }
            require(b.getInt() == DIM) { "dim" }
            val h = Header(b.getInt(), b.getInt(), b.getInt())
            require(h.frames in 2..MAX_FRAMES && h.segments in 1..h.frames && h.train in 1 until h.frames) { "counts" }
            require(length == HEADER + 4L * DIM + 4L * h.segments + h.frames.toLong() * DIM) { "size" }
            return h
        }

        internal fun read(input: InputStream, length: Long): EnrollBank {
            val d = DataInputStream(input)
            val h = header(d, length)
            val s = d.le(4 * DIM)
            val scale = FloatArray(DIM) { s.getFloat() }
            val g = d.le(4 * h.segments)
            val starts = IntArray(h.segments) { g.getInt() }
            val data = ByteArray(h.frames * DIM).also { d.readFully(it) }
            return EnrollBank(scale, starts, h.train, data)
        }
    }
}

/** Background noise to mix into the recordings (enroll_noise.bin): "CWNS", u32 version = 1, u32 nClips, u32 samplesPerClip, int16 PCM. */
class EnrollNoise(val clips: List<ShortArray>) {
    init { require(clips.isNotEmpty() && clips.all { it.size >= WakePipeline.SAMPLE_RATE * 2 }) { "noise clips too short" } }

    companion object {
        const val FILE = "enroll_noise.bin"
        private const val HEADER = 16

        fun read(file: File): EnrollNoise? = runCatching {
            DataInputStream(file.inputStream().buffered(1 shl 16)).use { d ->
                val (n, samples) = header(d, file.length())
                EnrollNoise(List(n) { val b = d.le(samples * 2); ShortArray(samples) { b.getShort() } })
            }
        }.getOrNull()

        fun looksValid(file: File): Boolean = runCatching {
            file.inputStream().use { header(DataInputStream(it), file.length()) }; true
        }.getOrDefault(false)

        private fun header(d: DataInputStream, length: Long): Pair<Int, Int> {
            val b = d.le(HEADER)
            require(b.magic() == "CWNS") { "magic" }
            require(b.getInt() == 1) { "version" }
            val n = b.getInt(); val samples = b.getInt()
            require(n in 1..32 && samples in WakePipeline.SAMPLE_RATE * 2..WakePipeline.SAMPLE_RATE * 120) { "counts" }
            require(length == HEADER + 2L * n * samples) { "size" }
            return n to samples
        }
    }
}

internal fun DataInputStream.le(bytes: Int): ByteBuffer =
    ByteBuffer.wrap(ByteArray(bytes).also { readFully(it) }).order(ByteOrder.LITTLE_ENDIAN)

internal fun ByteBuffer.magic(): String = String(ByteArray(4).also { get(it) }, Charsets.US_ASCII)
