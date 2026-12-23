package dev.contralto.core.wake.enroll

import dev.contralto.core.wake.WakePipeline
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln1p
import kotlin.math.sqrt

/** Float embeddings of the augmented recordings, and which windows of them are examples. */
class FrameWindows(val frames: FloatArray, val starts: IntArray)

/**
 * L2-regularised logistic regression on 16 x 96 windows, with the objective of the study's scikit-learn model
 * (`LogisticRegression(C = 0.05, class_weight = "balanced")` on standardised features, unregularised intercept), solved
 * with L-BFGS. Bank windows are read as int8 where they lie, so memory does not grow with their number.
 *
 * The result does not depend on the number of threads: work is cut into [SHARDS] fixed parts added up in order.
 */
class LogisticTrainer(
    private val bank: EnrollBank,
    private val positives: FrameWindows,
    private val negatives: FrameWindows,
    private val pool: ExecutorService? = null,
    private val checkpoint: () -> Unit = {},
) {
    private val mean: DoubleArray
    private val sd: DoubleArray

    init {
        require(positives.starts.isNotEmpty()) { "no positive examples" }
        val (m, s) = bank.trainStats()
        mean = m
        sd = DoubleArray(DIM) { s[it] + 1e-3 }
    }

    /** Parameters in standardised units: [N] weights, then the intercept. */
    class Fit(val x: DoubleArray, val iterations: Int, val evaluations: Int)

    /** [bankStarts] with how often each counts ([bankWeights]; hard negatives count more). */
    fun fit(bankStarts: IntArray, bankWeights: FloatArray, from: Fit? = null): Fit {
        require(bankStarts.size == bankWeights.size && bankStarts.size + negatives.starts.size > 0)
        val nPos = positives.starts.size.toDouble()
        val nNeg = negatives.starts.size + bankWeights.sumOf { it.toDouble() }
        val problem = Problem(bankStarts, bankWeights, 0.5 / nPos, 0.5 / nNeg, 1.0 / (C * (nPos + nNeg)))
        return lbfgs(from?.x?.copyOf() ?: DoubleArray(N + 1), problem)
    }

    /** The same function on raw embeddings. */
    fun head(f: Fit): LinearHead {
        val w = FloatArray(N) { (f.x[it] / sd[it % DIM]).toFloat() }
        return LinearHead(w, rawIntercept(f.x).toFloat())
    }

    private fun rawIntercept(x: DoubleArray): Double {
        var b = x[N]
        for (i in 0 until N) b -= x[i] * mean[i % DIM] / sd[i % DIM]
        return b
    }

    /** Mean loss with "balanced" classes ([wPos], [wNeg]: each class adds up to 1/2) plus the penalty. */
    private inner class Problem(val starts: IntArray, val weights: FloatArray, val wPos: Double, val wNeg: Double, val l2: Double) {
        private val grads = Array(SHARDS) { FloatArray(N) }
        private val sums = Array(SHARDS) { DoubleArray(2) } // loss, residual sum

        fun eval(x: DoubleArray, g: DoubleArray): Double {
            checkpoint()
            // z = sum x_j (e_j - mean) / sd + b. Bank: e = int8 * scale; recordings: e as it is.
            val vBank = FloatArray(N) { (x[it] * bank.scale[it % DIM] / sd[it % DIM]).toFloat() }
            val vRaw = FloatArray(N) { (x[it] / sd[it % DIM]).toFloat() }
            val offset = rawIntercept(x)
            shards { s ->
                val grad = grads[s].apply { fill(0f) }
                val acc = sums[s].apply { fill(0.0) }
                val from = (starts.size.toLong() * s / SHARDS).toInt(); val to = (starts.size.toLong() * (s + 1) / SHARDS).toInt()
                for (i in from until to) {
                    val at = starts[i] * DIM
                    val z = offset + dot(vBank, bank.data, at)
                    val w = wNeg * weights[i]
                    val r = w * LinearHead.sigmoid(z)
                    acc[0] += w * softplus(z); acc[1] += r
                    axpy(r.toFloat(), bank.data, at, grad)
                }
            }
            val bankGrad = DoubleArray(N)
            var loss = 0.0; var residual = 0.0
            for (s in 0 until SHARDS) {
                loss += sums[s][0]; residual += sums[s][1]
                for (i in 0 until N) bankGrad[i] += grads[s][i].toDouble()
            }
            val rawGrad = DoubleArray(N)
            for ((set, positive) in listOf(positives to true, negatives to false)) for (t in set.starts) {
                val at = t * DIM
                var z = offset
                for (j in 0 until N) z += (vRaw[j] * set.frames[at + j]).toDouble()
                val r = if (positive) wPos * (LinearHead.sigmoid(z) - 1) else wNeg * LinearHead.sigmoid(z)
                loss += if (positive) wPos * softplus(-z) else wNeg * softplus(z)
                residual += r
                for (j in 0 until N) rawGrad[j] += r * set.frames[at + j]
            }
            var norm = 0.0
            for (i in 0 until N) {
                val d = i % DIM
                g[i] = (bankGrad[i] * bank.scale[d] + rawGrad[i] - residual * mean[d]) / sd[d] + l2 * x[i]
                norm += x[i] * x[i]
            }
            g[N] = residual
            return loss + 0.5 * l2 * norm
        }
    }

    private fun shards(work: (Int) -> Unit) {
        if (pool == null) { for (s in 0 until SHARDS) work(s); return }
        pool.invokeAll(List(SHARDS) { s -> Callable { work(s) } }).forEach { it.get() }
    }

    private fun lbfgs(x: DoubleArray, p: Problem): Fit {
        var g = DoubleArray(N + 1)
        var f = p.eval(x, g)
        var evals = 1
        val ss = ArrayDeque<DoubleArray>(); val ys = ArrayDeque<DoubleArray>()
        var iter = 0
        while (iter < MAX_ITERATIONS && g.maxOf { abs(it) } > TOLERANCE) {
            val d = DoubleArray(N + 1) { -g[it] }
            val alpha = DoubleArray(ss.size)
            for (k in ss.indices.reversed()) {
                alpha[k] = dot(ss[k], d) / dot(ss[k], ys[k])
                for (i in d.indices) d[i] -= alpha[k] * ys[k][i]
            }
            if (ss.isNotEmpty()) {
                val gamma = dot(ss.last(), ys.last()) / dot(ys.last(), ys.last())
                for (i in d.indices) d[i] *= gamma
            }
            for (k in ss.indices) {
                val beta = dot(ys[k], d) / dot(ss[k], ys[k])
                for (i in d.indices) d[i] += (alpha[k] - beta) * ss[k][i]
            }
            val slope = dot(g, d)
            if (slope >= 0) break // numerically at the minimum
            var step = if (ss.isEmpty()) minOf(1.0, 1.0 / sqrt(dot(g, g))) else 1.0
            var moved = false
            for (attempt in 0 until 25) {
                val nx = DoubleArray(N + 1) { x[it] + step * d[it] }
                val ng = DoubleArray(N + 1)
                val nf = p.eval(nx, ng); evals++
                if (nf <= f + 1e-4 * step * slope) {
                    val s = DoubleArray(N + 1) { nx[it] - x[it] }
                    val y = DoubleArray(N + 1) { ng[it] - g[it] }
                    if (dot(s, y) > 1e-12 * dot(y, y)) {
                        ss.addLast(s); ys.addLast(y)
                        if (ss.size > HISTORY) { ss.removeFirst(); ys.removeFirst() }
                    }
                    nx.copyInto(x); g = ng; f = nf; moved = true
                    break
                }
                step *= 0.5
            }
            if (!moved) break
            iter++
        }
        return Fit(x, iter, evals)
    }

    companion object {
        private const val DIM = EnrollBank.DIM
        const val N = WakePipeline.EMB_WINDOW * DIM
        const val C = 0.05
        private const val SHARDS = 8
        private const val MAX_ITERATIONS = 300
        private const val TOLERANCE = 2e-5
        private const val HISTORY = 10

        private fun softplus(z: Double) = if (z > 0) z + ln1p(exp(-z)) else ln1p(exp(z))

        private fun dot(a: DoubleArray, b: DoubleArray): Double { var s = 0.0; for (i in a.indices) s += a[i] * b[i]; return s }

        private fun dot(v: FloatArray, q: ByteArray, at: Int): Float {
            var a = 0f; var b = 0f; var c = 0f; var d = 0f
            var i = 0; var p = at
            while (i < N) {
                a += v[i] * q[p]; b += v[i + 1] * q[p + 1]; c += v[i + 2] * q[p + 2]; d += v[i + 3] * q[p + 3]
                i += 4; p += 4
            }
            return a + b + c + d
        }

        private fun axpy(k: Float, q: ByteArray, at: Int, out: FloatArray) {
            for (i in 0 until N) out[i] += k * q[at + i]
        }

        /** Logits of [head] on bank windows. */
        fun scoreBank(head: LinearHead, bank: EnrollBank, starts: IntArray, checkpoint: () -> Unit = {}): FloatArray {
            val v = FloatArray(N) { head.weights[it] * bank.scale[it % DIM] }
            return FloatArray(starts.size) { if (it % 4096 == 0) checkpoint(); head.bias + dot(v, bank.data, starts[it] * DIM) }
        }
    }
}
