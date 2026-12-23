package dev.contralto.core.wake.enroll

import dev.contralto.core.wake.WakePipeline
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.exp

/**
 * A head trained on the phone: score = sigmoid(w . features + bias), used by [WakePipeline] like the ONNX heads.
 *
 * File, little-endian: "CWNH", u32 version = 1, u32 window, u32 dim, float32 bias, float32[window * dim], u32 CRC-32 of
 * everything before it.
 */
class LinearHead(val weights: FloatArray, val bias: Float, val window: Int = WakePipeline.EMB_WINDOW) : WakePipeline.HeadModel {
    init {
        require(window in 8..64 && weights.size == window * WakePipeline.EMB_DIM) { "bad head size" }
        require(bias.isFinite() && weights.all { it.isFinite() }) { "bad head values" }
    }

    fun logit(features: FloatArray): Double {
        var z = bias.toDouble()
        for (i in weights.indices) z += weights[i].toDouble() * features[i]
        return z
    }

    override fun score(features: FloatArray): Float = sigmoid(logit(features)).toFloat()

    fun toBytes(): ByteArray {
        val b = ByteBuffer.allocate(size(weights.size)).order(ByteOrder.LITTLE_ENDIAN)
        b.put(MAGIC.toByteArray(Charsets.US_ASCII)).putInt(1).putInt(window).putInt(WakePipeline.EMB_DIM).putFloat(bias)
        weights.forEach { b.putFloat(it) }
        b.putInt(crc(b.array(), b.position()))
        return b.array()
    }

    companion object {
        private const val MAGIC = "CWNH"
        private const val HEADER = 20
        private fun size(n: Int) = HEADER + 4 * n + 4
        private fun crc(b: ByteArray, n: Int) = CRC32().apply { update(b, 0, n) }.value.toInt()

        fun sigmoid(z: Double): Double = 1.0 / (1.0 + exp(-z))

        /** Null for anything malformed or damaged. */
        fun parse(bytes: ByteArray): LinearHead? = runCatching {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            require(b.magic() == MAGIC && b.getInt() == 1)
            val window = b.getInt()
            require(window in 8..64 && b.getInt() == WakePipeline.EMB_DIM)
            val n = window * WakePipeline.EMB_DIM
            require(bytes.size == size(n) && b.getInt(bytes.size - 4) == crc(bytes, bytes.size - 4))
            val bias = b.getFloat()
            LinearHead(FloatArray(n) { b.getFloat() }, bias, window)
        }.getOrNull()
    }
}
