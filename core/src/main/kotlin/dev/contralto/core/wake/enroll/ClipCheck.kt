package dev.contralto.core.wake.enroll

import dev.contralto.core.wake.WakeGate
import dev.contralto.core.wake.WakePipeline
import kotlin.math.abs

/** Why a recording cannot be used (the screen says it in plain words). */
enum class ClipProblem { NO_SPEECH, TOO_QUIET, CLIPPED, TOO_NOISY, TOO_SHORT, TOO_LONG }

sealed class ClipCheck {
    /** [pcm] = the speech only, with 0.35 s before and 0.50 s after it (zeros where the recording is shorter). */
    class Ok(val pcm: ShortArray, val speechMs: Int) : ClipCheck()
    data class Rejected(val why: ClipProblem) : ClipCheck()

    companion object {
        private const val FRAME = WakePipeline.SAMPLE_RATE / 100 // 10 ms
        /** The study's margins: the training windows end up to 0.75 s after the phrase (0.50 s here + 0.25 s added). */
        private const val LEAD_FRAMES = 35
        private const val TAIL_FRAMES = 50
        /** Speech frames must come in runs of this many (a click or a tap on the screen is shorter). */
        private const val MIN_RUN = 4
        const val MIN_MS = 300
        /** The detector sees just under 2 s, margins included; a longer phrase would lose its beginning. */
        const val MAX_MS = 1_500
        /** Below this, the phrase is usable but likely to react to similar words. */
        const val SHORT_WARN_MS = 600
        const val SILENT_DBFS = -60.0
        const val QUIET_DBFS = -45.0
        const val MIN_SNR_DB = 10.0
        private const val CLIP_LEVEL = 32_600
        private const val CLIP_SAMPLES = 16

        /** Finds the speech in a raw recording, judges it and trims it. [raw] is not changed. */
        fun of(raw: ShortArray): ClipCheck {
            val n = raw.size / FRAME
            if (n < MIN_RUN) return Rejected(ClipProblem.NO_SPEECH)
            val buf = ShortArray(FRAME)
            val level = DoubleArray(n) { f -> raw.copyInto(buf, 0, f * FRAME, (f + 1) * FRAME); WakeGate.dbfs(buf).coerceAtLeast(-96.0) }
            buf.fill(0)
            val sorted = level.sortedArray()
            val floor = sorted[n / 10]
            val loud = sorted[n - MIN_RUN]
            if (raw.count { abs(it.toInt()) >= CLIP_LEVEL } >= CLIP_SAMPLES) return Rejected(ClipProblem.CLIPPED)
            if (loud < SILENT_DBFS) return Rejected(ClipProblem.NO_SPEECH)
            if (loud < QUIET_DBFS) return Rejected(ClipProblem.TOO_QUIET)
            if (loud - floor < MIN_SNR_DB) return Rejected(ClipProblem.TOO_NOISY)
            val gate = maxOf(loud - 30, floor + 8)
            var first = -1; var last = -1; var run = 0
            for (f in 0 until n) {
                run = if (level[f] >= gate) run + 1 else 0
                if (run >= MIN_RUN) { if (first < 0) first = f - run + 1; last = f }
            }
            if (first < 0) return Rejected(ClipProblem.NO_SPEECH)
            val ms = (last - first + 1) * 10
            if (ms < MIN_MS) return Rejected(ClipProblem.TOO_SHORT)
            if (ms > MAX_MS) return Rejected(ClipProblem.TOO_LONG)
            val from = (first - LEAD_FRAMES) * FRAME
            val pcm = ShortArray((last + 1 + TAIL_FRAMES) * FRAME - from) { raw.getOrElse(from + it) { 0 } }
            return Ok(pcm, ms)
        }
    }
}

/** Decides when a recording is over: [quietMs] of silence after speech, or the time limit. Fed with 80 ms chunks. */
class ClipEndpointer(private val quietMs: Int = 800, private val maxMs: Int = MAX_RECORD_MS) {
    private var elapsed = 0
    private var floor = Double.MAX_VALUE
    private var peak = -96.0
    private var spoken = 0
    private var quiet = 0

    /** True when recording should stop after this chunk. */
    fun push(chunk: ShortArray): Boolean {
        val db = WakeGate.dbfs(chunk).coerceAtLeast(-96.0)
        elapsed += CHUNK_MS
        floor = minOf(floor, db)
        peak = maxOf(peak, db)
        if (db > -50 && db > floor + 10 && db > peak - 25) { spoken += CHUNK_MS; quiet = 0 } else quiet += CHUNK_MS
        return elapsed >= maxMs || (spoken >= 160 && quiet >= quietMs)
    }

    companion object {
        const val CHUNK_MS = 80
        const val MAX_RECORD_MS = 5_000
    }
}
