package dev.contralto.core.wake.enroll

import dev.contralto.core.wake.WakePipeline
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Makes varied copies of one recording, with the recipe of the study (shipref.py `augment`):
 * speed 0.9-1.1, speech level -38..-18 dBFS, a small-room echo half of the time, bundled noise at 0-20 dB SNR 80 % of the
 * time (else a -70 dBFS hiss), 0.6-1.2 s before and 0.25 s after.
 *
 * The lead-in is lengthened when needed so that `minChunks` chunks exist (the live front end works in whole chunks).
 */
class EnrollAugmenter(private val noise: EnrollNoise, private val rng: Random) {
    /** PCM whose length is a whole number of chunks, ending 0.25 s after the clip. */
    fun copyOf(clip: ShortArray, minChunks: Int): ShortArray {
        var x = speed(FloatArray(clip.size) { clip[it] / 32768f }, uniform(0.9, 1.1))
        val source = noise.clips[rng.nextInt(noise.clips.size)].takeIf { rng.nextDouble() < 0.8 }
        val snrDb = uniform(0.0, 20.0)
        val echo = rng.nextDouble() < 0.5
        val lead = uniform(0.6, 1.2)
        val level = db(uniform(-38.0, -18.0))
        if (echo) x = reverb(x, rng)
        val gain = (level / (rms(x) + 1e-9)).toFloat()
        val post = SR / 4
        val chunks = maxOf(minChunks, ((lead * SR).toInt() + x.size + post + CHUNK - 1) / CHUNK)
        val y = FloatArray(chunks * CHUNK)
        val at = y.size - post - x.size
        for (i in x.indices) y[at + i] = x[i] * gain
        if (source == null) {
            val hiss = db(-70.0)
            for (i in y.indices) y[i] += (rng.nextGaussian() * hiss).toFloat()
        } else {
            val from = if (source.size > y.size) rng.nextInt(source.size - y.size) else 0
            var sum = 0.0
            for (i in y.indices) { val v = source[(from + i) % source.size] / 32768.0; sum += v * v }
            val k = (level / db(snrDb) / (sqrt(sum / y.size) + 1e-9) / 32768.0).toFloat()
            for (i in y.indices) y[i] += source[(from + i) % source.size] * k
        }
        return ShortArray(y.size) { (y[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }
    }

    private fun uniform(a: Double, b: Double) = a + (b - a) * rng.nextDouble()

    companion object {
        private const val SR = WakePipeline.SAMPLE_RATE
        private const val CHUNK = WakePipeline.CHUNK_SAMPLES

        fun db(v: Double) = 10.0.pow(v / 20)

        fun rms(x: FloatArray): Double {
            var s = 0.0
            for (v in x) s += v.toDouble() * v
            return sqrt(s / x.size.coerceAtLeast(1))
        }

        /** Faster ([f] > 1) or slower by linear interpolation (pitch moves with it, as in the study). */
        fun speed(x: FloatArray, f: Double): FloatArray {
            val n = (x.size / f).toInt()
            return FloatArray(n) {
                val p = it * f
                val i = p.toInt().coerceAtMost(x.size - 1)
                val j = (i + 1).coerceAtMost(x.size - 1)
                (x[i] + (x[j] - x[i]) * (p - i)).toFloat()
            }
        }

        /** Convolution with 0.25 s of exponentially decaying noise, cut to the input length. */
        fun reverb(x: FloatArray, rng: Random): FloatArray {
            val n = SR / 4
            val rir = DoubleArray(n) { rng.nextGaussian() * exp(-6.9 * it / n) }
            rir[0] = 1.0
            return convolve(x, rir.also { r -> val norm = sqrt(r.sumOf { it * it }); for (i in r.indices) r[i] /= norm })
        }

        internal fun convolve(x: FloatArray, h: DoubleArray): FloatArray {
            var size = 1
            while (size < x.size + h.size) size = size shl 1
            // Two real signals in one complex transform (x + ih), then X * H from the spectrum's symmetries.
            val re = DoubleArray(size) { if (it < x.size) x[it].toDouble() else 0.0 }
            val im = DoubleArray(size) { if (it < h.size) h[it] else 0.0 }
            fft(re, im, false)
            val pr = DoubleArray(size); val pi = DoubleArray(size)
            for (k in 0 until size) {
                val m = (size - k) and (size - 1)
                val xr = (re[k] + re[m]) / 2; val xi = (im[k] - im[m]) / 2
                val hr = (im[k] + im[m]) / 2; val hi = (re[m] - re[k]) / 2
                pr[k] = xr * hr - xi * hi; pi[k] = xr * hi + xi * hr
            }
            fft(pr, pi, true)
            return FloatArray(x.size) { pr[it].toFloat() }
        }

        private fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) { val a = re[i]; re[i] = re[j]; re[j] = a; val b = im[i]; im[i] = im[j]; im[j] = b }
            }
            var len = 2
            while (len <= n) {
                val half = len / 2
                val ang = (if (inverse) 2 else -2) * PI / len
                for (k in 0 until half) {
                    val wr = cos(ang * k); val wi = sin(ang * k)
                    var i = k
                    while (i < n) {
                        val q = i + half
                        val tr = re[q] * wr - im[q] * wi; val ti = re[q] * wi + im[q] * wr
                        re[q] = re[i] - tr; im[q] = im[i] - ti
                        re[i] += tr; im[i] += ti
                        i += len
                    }
                }
                len = len shl 1
            }
            if (inverse) for (i in 0 until n) { re[i] /= n.toDouble(); im[i] /= n.toDouble() }
        }
    }
}
