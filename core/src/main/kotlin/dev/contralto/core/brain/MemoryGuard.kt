package dev.contralto.core.brain

/**
 * Keeps the on-device brain from pushing the phone into low-memory kills (a 4B model on the phone once got Tailscale
 * and other apps killed). Before an on-device endpoint is used, [check] looks at free memory and memory pressure;
 * when either is past its limit the endpoint is skipped (FailoverBrain falls back to the next one, or tier 0 only).
 * Contralto never kills other apps to make room.
 */
class MemoryGuard(
    private val probe: MemoryProbe,
    /** Minimum available memory to run the on-device model (ActivityManager.MemoryInfo.availMem). */
    private val floorBytes: () -> Long = { DEFAULT_FLOOR_BYTES },
    /** Maximum PSI "some avg10" (% of the last 10 s some task stalled on memory) from /proc/pressure/memory. */
    private val psiMax: () -> Double = { DEFAULT_PSI_MAX },
    private val clock: () -> Long = System::currentTimeMillis,
    /** A sample is reused this long (a brain loop asks every step). */
    private val cacheMs: Long = 1_000,
) {
    /** [reason] is a short code for metrics (counts-only): low_avail, low_memory, psi. Null = ok. */
    data class Verdict(val ok: Boolean, val reason: String?)

    private var last: Pair<Long, Verdict>? = null

    @Synchronized
    fun check(): Verdict {
        val now = clock()
        last?.let { (t, v) -> if (now - t < cacheMs) return v }
        val s = probe.sample()
        val v = when {
            s == null -> Verdict(true, null) // unknown: do not block (the OS still has the final word)
            s.lowMemory -> Verdict(false, "low_memory")
            s.availBytes < floorBytes() -> Verdict(false, "low_avail")
            s.psiSomeAvg10 != null && s.psiSomeAvg10 > psiMax() -> Verdict(false, "psi")
            else -> Verdict(true, null)
        }
        last = now to v
        return v
    }

    companion object {
        const val DEFAULT_FLOOR_BYTES = 2L * 1024 * 1024 * 1024
        const val DEFAULT_PSI_MAX = 10.0
    }
}

/** One reading of the device's memory state. [psiSomeAvg10] is null when /proc/pressure/memory is not readable. */
data class MemorySample(
    val availBytes: Long,
    val totalBytes: Long,
    val lowMemory: Boolean,
    val thresholdBytes: Long,
    val psiSomeAvg10: Double? = null,
)

fun interface MemoryProbe { fun sample(): MemorySample? }

object Psi {
    private val SOME = Regex("""^some\s+.*\bavg10=([0-9.]+)""", RegexOption.MULTILINE)

    /** "some avg10=1.23 avg60=… total=…" → 1.23, from the text of /proc/pressure/memory; null if absent. */
    fun someAvg10(text: String?): Double? = text?.let { SOME.find(it)?.groupValues?.get(1)?.toDoubleOrNull() }
}
