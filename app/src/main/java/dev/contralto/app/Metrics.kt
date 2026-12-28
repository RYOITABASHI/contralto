package dev.contralto.app

import android.util.Log
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.concurrent.Executors

/**
 * One JSON line per command and per stage, to logcat tag `contralto.metrics` and appended to
 * filesDir/metrics.jsonl. The file is rotated: past [MAX_BYTES] it becomes metrics.jsonl.1 (the previous .1 is
 * deleted) and a new one starts, so at most two files (~2 x 5 MB) are ever kept.
 *
 * PRIVACY: only counts, timings, tiers, outcomes and action *types* go in here. Never put
 * screen text, node text, typed text, answers or screenshots into a metrics line.
 */
class Metrics(
    private val file: File,
    /** Extra fields on every line (execution mode / displayId); counts and ids only, never content. */
    private val tags: (JsonObjectBuilder) -> Unit = {},
) {
    fun emit(kind: String, block: JsonObjectBuilder.() -> Unit) {
        val line = buildJsonObject {
            put("kind", kind)
            put("ts", System.currentTimeMillis())
            tags(this)
            block()
        }.toString()
        Log.i(TAG, line)
        io.execute { runCatching { append(file, line) }.onFailure { Log.w(TAG, "append failed", it) } }
    }

    companion object {
        const val TAG = "contralto.metrics"
        /** Rotate metrics.jsonl past this size (bytes); one previous file is kept. */
        const val MAX_BYTES = 5L * 1024 * 1024

        /** One writer for every Metrics instance (several share filesDir/metrics.jsonl): appends never interleave. */
        private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "contralto-metrics").apply { isDaemon = true } }

        /** Appends [line] to [file], first moving a full file to "<name>.1" (replacing the older one). */
        @Synchronized
        fun append(file: File, line: String, maxBytes: Long = MAX_BYTES) {
            val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
            if (file.exists() && file.length() > 0 && file.length() + bytes.size > maxBytes) {
                val old = File(file.path + ".1")
                if (old.exists()) old.delete()
                if (!file.renameTo(old)) file.delete() // never grow past the cap, even if the rename fails
            }
            file.appendBytes(bytes)
        }
        fun ms(nanos: Long): Double = Math.round(nanos / 100_000.0) / 10.0
    }
}

/** Accumulates per-stage timings for one command and writes the summary line at the end. */
class CommandTrace(private val metrics: Metrics, val cmdId: Long, private val cmdChars: Int) {
    private val startNs = System.nanoTime()
    val stageTotalsNs = LinkedHashMap<String, Long>()
    var tier: String = "none"
    var brainSteps = 0
    /** Steps of a tier-0 command plan (0 = no plan). */
    var planSteps = 0
    /** The settings-page question was asked for this command (at most once). */
    var pageAsked = false
    /** Packages of the screens read for this command: in memory only, for what may be sent to a cloud service (CloudPolicy). */
    val seen = LinkedHashSet<String>()
    var actions = 0
    /** The delete control the owner just said yes to, on its screen: the app's own "really?" right after it is not asked again. */
    var deleteAgreed: Pair<dev.contralto.core.ScreenSnapshot, Int>? = null
    var promptTokens = 0
    var cachedTokens = 0
    var nodes = 0
    /** When the last stage ended (the command's watchdog: no stage for a long time = stuck). */
    @Volatile var lastProgressNs: Long = startNs
        private set

    /** Milliseconds since the last stage ended (or since the command started). */
    fun idleMs(): Long = (System.nanoTime() - lastProgressNs) / 1_000_000

    inline fun <T> stage(name: String, extra: (T) -> Map<String, Number> = { emptyMap() }, block: () -> T): T {
        val t0 = System.nanoTime()
        val r = block()
        val dt = System.nanoTime() - t0
        record(name, dt, extra(r))
        return r
    }

    fun record(name: String, nanos: Long, extra: Map<String, Number> = emptyMap()) {
        stageTotalsNs[name] = (stageTotalsNs[name] ?: 0L) + nanos
        lastProgressNs = System.nanoTime()
        metrics.emit("stage") {
            put("cmd", cmdId)
            put("stage", name)
            put("ms", Metrics.ms(nanos))
            for ((k, v) in extra) put(k, v)
        }
    }

    fun finish(outcome: String) {
        val total = System.nanoTime() - startNs
        metrics.emit("command") {
            put("cmd", cmdId)
            put("cmdChars", cmdChars)
            put("tier", tier)
            put("outcome", outcome)
            put("nodes", nodes)
            put("actions", actions)
            put("brainSteps", brainSteps)
            put("planSteps", planSteps)
            put("promptTokens", promptTokens)
            put("cachedTokens", cachedTokens)
            for ((k, v) in stageTotalsNs) put("${k}Ms", Metrics.ms(v))
            put("totalMs", Metrics.ms(total))
        }
    }

    fun totalMs(): Double = Metrics.ms(System.nanoTime() - startNs)
}
