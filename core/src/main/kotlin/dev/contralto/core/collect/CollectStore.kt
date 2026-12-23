package dev.contralto.core.collect

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * App-private JSONL store of the screen collector: [dir]/screens-YYYYMMDD.jsonl (UTC day), one record per line.
 * Recording stops for good once the files reach [capBytes] (until [clear]). No network, ever: the files are pulled
 * with adb (server/eval/collect/README.md). Thread-safe; the first call scans [dir] (do it off the main thread).
 */
class CollectStore(val dir: File, val capBytes: Long = CAP_BYTES) {
    data class Status(val samples: Long, val bytes: Long, val lastMs: Long, val full: Boolean)

    private var loaded = false
    private var samples = 0L
    private var bytes = 0L
    private var lastMs = 0L
    /** A record did not fit: recording has stopped (until [clear]). */
    private var capped = false

    private fun files(): List<File> = dir.listFiles { f -> f.isFile && f.name.startsWith(PREFIX) && f.name.endsWith(SUFFIX) }
        ?.sortedBy { it.name }.orEmpty()

    private fun load() {
        if (loaded) return
        samples = 0; bytes = 0; lastMs = 0
        for (f in files()) {
            bytes += f.length()
            lastMs = maxOf(lastMs, f.lastModified())
            f.inputStream().buffered().use { s ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = s.read(buf); if (n < 0) break
                    for (i in 0 until n) if (buf[i] == '\n'.code.toByte()) samples++
                }
            }
        }
        loaded = true
    }

    /**
     * Appends one record line (no newline in [line]); false when it would pass the cap (nothing written).
     * [wallMs] names the day file and is the "last capture" time.
     */
    @Synchronized fun append(line: String, wallMs: Long): Boolean {
        require('\n' !in line)
        load()
        val data = (line + "\n").toByteArray(Charsets.UTF_8)
        if (capped || bytes + data.size > capBytes) { capped = true; return false }
        dir.mkdirs()
        File(dir, fileName(wallMs)).appendBytes(data)
        bytes += data.size; samples++; lastMs = wallMs
        return true
    }

    @Synchronized fun status(): Status { load(); return Status(samples, bytes, lastMs, isFull()) }

    /** True once no further (typical) record fits. */
    @Synchronized fun full(): Boolean { load(); return isFull() }

    private fun isFull() = capped || bytes >= capBytes - MIN_RECORD

    /** Deletes every record file. */
    @Synchronized fun clear(): Int {
        val fs = files()
        fs.forEach { it.delete() }
        loaded = false
        capped = false
        load()
        return fs.size
    }

    companion object {
        const val CAP_BYTES = 50L * 1024 * 1024
        const val PREFIX = "screens-"
        const val SUFFIX = ".jsonl"
        /** Below this much room left the store counts as full (a record is rarely smaller). */
        const val MIN_RECORD = 512L

        fun fileName(wallMs: Long): String =
            PREFIX + SimpleDateFormat("yyyyMMdd", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(wallMs)) + SUFFIX
    }
}
