package dev.contralto.core.collect

/**
 * Rate limit and dedupe of the screen collector: at most one capture per [minIntervalMs], and a screen whose
 * structural hash equals the previous capture of the same package within [dedupeMs] is not recorded again.
 * Times are a monotonic clock in ms (SystemClock.elapsedRealtime on the device). Thread-safe.
 */
class CollectGate(
    val minIntervalMs: Long = MIN_INTERVAL_MS,
    val dedupeMs: Long = DEDUPE_MS,
) {
    private var lastCaptureMs = Long.MIN_VALUE / 2
    private val lastByPkg = HashMap<String, Pair<String, Long>>()

    /** Ms until a capture may run (0: now). */
    @Synchronized fun waitMs(nowMs: Long): Long = (lastCaptureMs + minIntervalMs - nowMs).coerceAtLeast(0)

    /** A capture runs now (whatever its outcome, it counts for the rate limit). */
    @Synchronized fun captured(nowMs: Long) { lastCaptureMs = nowMs }

    /** True (and remembered) when [hash] of [pkg] is new; false for a repeat within [dedupeMs]. */
    @Synchronized fun fresh(pkg: String, hash: String, nowMs: Long): Boolean {
        val prev = lastByPkg[pkg]
        if (prev != null && prev.first == hash && nowMs - prev.second < dedupeMs) return false
        lastByPkg[pkg] = hash to nowMs
        if (lastByPkg.size > MAX_PACKAGES) lastByPkg.entries.minByOrNull { it.value.second }?.let { lastByPkg.remove(it.key) }
        return true
    }

    @Synchronized fun reset() { lastByPkg.clear(); lastCaptureMs = Long.MIN_VALUE / 2 }

    companion object {
        const val MIN_INTERVAL_MS = 5_000L
        const val DEDUPE_MS = 10 * 60_000L
        /** Quiet time after the last window event before a capture (the screen has settled). */
        const val SETTLE_MS = 1_500L
        /** A screen that never settles (video, animation) is captured after this long anyway. */
        const val MAX_WAIT_MS = 6_000L
        private const val MAX_PACKAGES = 256
    }
}
