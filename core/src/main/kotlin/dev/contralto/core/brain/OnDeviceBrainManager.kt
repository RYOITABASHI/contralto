package dev.contralto.core.brain

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the settings screen shows for the on-device brain. */
enum class OnDeviceState { OFF, STOPPED, LOADING, READY, SKIPPED_MEMORY, SKIPPED_THERMAL, FAILED }

/** [reason]: a short code (low_avail, thermal, crash, timeout, backoff, external, …), never screen content. */
data class OnDeviceStatus(val state: OnDeviceState, val reason: String? = null, val retryAt: Long? = null)

/** The platform side of the managed llama-server: the Shizuku shell and 127.0.0.1 HTTP in the app, a fake in tests. */
interface LlamaServerHost {
    /**
     * Starts [command] in the background, detached from the shell that started it (a new session), so it outlives a
     * Shizuku server restart; its pid, or null when it could not be started.
     */
    suspend fun start(command: String): Int?
    suspend fun isAlive(pid: Int): Boolean
    /** [pid] is still a process whose command line contains [marker] (adopting a server Contralto started before a restart). */
    suspend fun isOurs(pid: Int, marker: String): Boolean
    /** Stops [pid] (and its children). Only ever called with a pid Contralto started. */
    suspend fun stop(pid: Int)
    /** GET /health answers 200 (model loaded). */
    suspend fun healthy(): Boolean
    /** One tiny completion with no screen content, so the first real request does not pay the graph setup. */
    suspend fun warmUp(): Boolean
    /**
     * The shell (Shizuku) can run commands right now; checked at the moment of use (its binder may have died and
     * come back). While false, start / isAlive / stop mean nothing: no crash is assumed and nothing is forgotten.
     */
    suspend fun shellReady(): Boolean = true
    /**
     * The pid of a running server that is Contralto's (its command line has [marker] and the managed port), found
     * without a saved pid (e.g. the pid was lost while the shell was down); null when there is none. Shell needed.
     */
    suspend fun findRunning(marker: String): Int? = null
}

/** Where the pid of the server Contralto started is kept, so a restarted service can adopt (and later stop) it. */
interface PidStore {
    fun load(): Int?
    fun save(pid: Int?)
}

/**
 * Owns the contralto-managed on-device brain (a llama-server on 127.0.0.1 started through the Shizuku shell):
 *  - start on demand ([load], called by [OnDeviceBrain] when FailoverBrain reaches the on-device endpoint), wait for
 *    /health, warm up; one instance only (a mutex; a server already answering on the port is used, never stopped);
 *  - gate ([gate], per request): skip at thermal status >= [Settings.maxThermal] (PowerManager SEVERE = 3), and when
 *    memory is short: before a load available memory must be >= [Settings.loadFloorBytes] (3500 MB: a Fold6 normally has only
 *    3.4–4.0 GB available; the 4B model on HTP takes ~3.1 GB and lmkd reclaims cached apps while it loads), while loaded it must stay >= [Settings.runFloorBytes] (1.5 GB) — plus lowMemory and PSI;
 *  - unload ([tick], every few seconds while loaded): idle for [Settings.idleMs], memory risk (LMK) or heat while
 *    loaded, a dead process (crash); [onTrimMemory] at RUNNING_LOW and above (also aborts a load in progress);
 *  - crash / failed start: no restart until a backoff (10 s doubling to 5 min) has passed; the next request restarts
 *    it. A request that succeeds resets the backoff.
 *  - hold ([hold] / [release], one per running command): while a command is in progress the server it already uses is
 *    never stopped for the running floor, PSI, a RUNNING_LOW trim or idleness (a command that loses its brain between
 *    two steps ends in an error). Only an emergency still stops it: available memory below [Settings.emergencyFloorBytes]
 *    (500 MB), the system's lowMemory flag, or a RUNNING_CRITICAL / COMPLETE trim; heat still skips and unloads. The
 *    next request then fails as a memory skip ([failureReason]). A hold expires by itself [HOLD_MAX_MS] after the last
 *    use (a leaked hold never pins the model); the load floor always applies before a start.
 * Logs ([onEvent]) carry event and reason codes only. Contralto never kills other apps to make room.
 */
class OnDeviceBrainManager(
    private val host: LlamaServerHost,
    private val settings: () -> Settings,
    private val memory: () -> MemorySample?,
    private val thermal: () -> Int,
    private val pids: PidStore = MemoryPidStore(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    /** A cold start begins (the app says 「端末内のAIを準備しています」 once). */
    private val onLoadStart: () -> Unit = {},
    /** Counts-only events: start, ready, adopt, external, fail, crash, unload; [reason] a short code. */
    private val onEvent: (event: String, reason: String?) -> Unit = { _, _ -> },
    private val onState: (OnDeviceStatus) -> Unit = {},
) : OnDeviceRuntime {

    data class Settings(
        val enabled: Boolean,
        /** Shell command that runs the server in the foreground ([LlamaServerCommand]); blank = cannot start. */
        val command: String,
        /** Text in the server's /proc/<pid>/cmdline (its binary path), to recognise Contralto's own server after a restart. */
        val marker: String = "llama-server",
        val loadFloorBytes: Long = DEFAULT_LOAD_FLOOR_BYTES,
        val runFloorBytes: Long = DEFAULT_RUN_FLOOR_BYTES,
        /** While a command holds the server: below this it is stopped anyway (lmkd is about to kill the foreground). */
        val emergencyFloorBytes: Long = DEFAULT_EMERGENCY_FLOOR_BYTES,
        val psiMax: Double = MemoryGuard.DEFAULT_PSI_MAX,
        val maxThermal: Int = THERMAL_SEVERE,
        val idleMs: Long = IdleUnloader.DEFAULT_IDLE_MS,
        val loadTimeoutMs: Long = DEFAULT_LOAD_TIMEOUT_MS,
    )

    private val mutex = Mutex()
    @Volatile private var pid: Int? = null
    /** A server answered on the port before Contralto started one: used, never stopped. */
    @Volatile private var external = false
    /** [pid] was adopted while the shell was down (saved pid + healthy port): its command line is checked once it is back. */
    @Volatile private var unverified = false
    @Volatile private var lastUse = 0L
    @Volatile private var failures = 0
    @Volatile private var retryAt = 0L
    @Volatile private var abort: String? = null
    /** Command holds: command id → expiry (renewed by [touch]). */
    private val holds = java.util.concurrent.ConcurrentHashMap<Long, Long>()
    /** Set when the server was stopped (or a load aborted) for memory; reported once by [failureReason]. */
    @Volatile private var stoppedFor: String? = null

    @Volatile var status: OnDeviceStatus = OnDeviceStatus(OnDeviceState.STOPPED)
        private set

    override val isLoaded: Boolean get() = pid != null || external

    /** True while a server Contralto started is up (the service ticks more often then). */
    val ownsServer: Boolean get() = pid != null

    /** A command is in progress (a hold that has not expired). */
    val held: Boolean get() {
        val now = clock()
        holds.entries.removeIf { it.value <= now }
        return holds.isNotEmpty()
    }

    /** A command [id] starts: keep the server it uses until [release] (or [HOLD_MAX_MS] after the last use). */
    fun hold(id: Long) { holds[id] = clock() + HOLD_MAX_MS }

    /** Command [id] ended (also when it failed or was stopped): the running floor and the idle timer apply again. */
    fun release(id: Long) {
        holds.remove(id)
        if (holds.isEmpty()) stoppedFor = null
    }

    private fun set(s: OnDeviceStatus) {
        if (s == status) return
        status = s
        onState(s)
    }

    /** The settings changed (or the service started): OFF when disabled, else what is known. */
    fun refresh() {
        val s = settings()
        if (!s.enabled || s.command.isBlank()) { if (!isLoaded) set(OnDeviceStatus(OnDeviceState.OFF)) }
        else if (status.state == OnDeviceState.OFF) set(OnDeviceStatus(OnDeviceState.STOPPED))
    }

    /**
     * Per-request check for FailoverBrain (synchronous, cheap): thermal, then memory. While loaded only the running
     * floor applies (the model itself takes ~3 GB of the available memory); [tick] unloads on a failed check.
     */
    fun gate(): MemoryGuard.Verdict {
        val s = settings()
        val loaded = isLoaded
        if (thermal() >= s.maxThermal) {
            if (!loaded) set(OnDeviceStatus(OnDeviceState.SKIPPED_THERMAL, "thermal"))
            return MemoryGuard.Verdict(false, "thermal")
        }
        val reason = memoryRisk(s, loaded)
        if (reason != null) {
            if (!loaded) set(OnDeviceStatus(OnDeviceState.SKIPPED_MEMORY, reason))
            return MemoryGuard.Verdict(false, reason)
        }
        if (!loaded && (status.state == OnDeviceState.SKIPPED_MEMORY || status.state == OnDeviceState.SKIPPED_THERMAL)) {
            set(OnDeviceStatus(OnDeviceState.STOPPED))
        }
        return MemoryGuard.Verdict(true, null)
    }

    private fun memoryRisk(s: Settings, loaded: Boolean): String? {
        val m = memory() ?: return null // unknown: do not block (the OS has the final word)
        // A command is using the running server: only an emergency stops it mid-command.
        if (loaded && held) return when {
            m.lowMemory -> "low_memory"
            m.availBytes < s.emergencyFloorBytes -> EMERGENCY
            else -> null
        }
        return when {
            m.lowMemory -> "low_memory"
            m.availBytes < (if (loaded) s.runFloorBytes else s.loadFloorBytes) -> "low_avail"
            m.psiSomeAvg10 != null && m.psiSomeAvg10 > s.psiMax -> "psi"
            else -> null
        }
    }

    /** Marks a use (the idle clock restarts; a hold is renewed). */
    fun touch() {
        val now = clock()
        lastUse = now
        for (k in holds.keys) holds.computeIfPresent(k) { _, until -> maxOf(until, now + HOLD_MAX_MS) }
    }

    /**
     * Why the last load or request failed when Contralto stopped the server on purpose for memory (a memory reason code,
     * for a [BrainSkippedException]); null otherwise. Reported once.
     */
    override fun failureReason(): String? = stoppedFor.also { stoppedFor = null }

    override suspend fun load(): Boolean = mutex.withLock {
        val s = settings()
        if (!s.enabled || s.command.isBlank()) { set(OnDeviceStatus(OnDeviceState.OFF)); return false }
        if (pid != null || external) { touch(); return true }
        abort = null
        stoppedFor = null
        // A server Contralto started before the service restarted: adopt it (Contralto will stop it later), else forget the pid.
        val stored = pids.load()
        val shell = host.shellReady()
        if (stored != null && shell) {
            if (host.isAlive(stored) && host.isOurs(stored, s.marker)) {
                if (host.healthy()) return adopt(stored, null)
                host.stop(stored)
            }
            pids.save(null)
        }
        if (host.healthy()) {
            // Something answers on the managed port: never start a second server. It is Contralto's own when its
            // process is found (the server outlives Shizuku restarts), or, with the shell down, when a pid was saved
            // (its command line is checked by [tick] once the shell is back). Otherwise someone else runs it.
            val own = if (shell) host.findRunning(s.marker) else stored
            if (own != null) return adopt(own, if (shell) "found" else "unverified")
            external = true; touch(); event("external", null); set(OnDeviceStatus(OnDeviceState.READY, "external")); return true
        }
        if (!gate().ok) return false
        // Shizuku is down (e.g. its server restarted and the binder is not back yet): not a start failure, no backoff.
        if (!host.shellReady()) { set(OnDeviceStatus(OnDeviceState.FAILED, "shizuku")); event("fail", "shizuku"); return false }
        if (clock() < retryAt) {
            set(OnDeviceStatus(OnDeviceState.FAILED, "backoff", retryAt)); return false
        }
        set(OnDeviceStatus(OnDeviceState.LOADING))
        onLoadStart()
        event("start", null)
        val t0 = clock()
        val p = host.start(s.command) ?: return fail("start")
        pid = p; pids.save(p)
        while (clock() - t0 < s.loadTimeoutMs) {
            // Loading takes ~3 GB: stop before lmkd starts killing the foreground.
            if (abort == null && (memory()?.availBytes ?: Long.MAX_VALUE) < s.emergencyFloorBytes) abort = EMERGENCY
            abort?.let { why ->
                stopOwned(); set(OnDeviceStatus(OnDeviceState.STOPPED, why)); event("unload", why)
                if (why != "off") stoppedFor = why
                return false
            }
            if (host.healthy()) {
                if (!host.warmUp()) { stopOwned(); return fail("warmup") }
                touch()
                event("ready", null)
                set(OnDeviceStatus(OnDeviceState.READY))
                return true
            }
            if (!host.isAlive(p)) { forgetPid(); return fail("exited") }
            sleep(POLL_MS)
        }
        stopOwned()
        fail("timeout")
    }

    private fun adopt(p: Int, reason: String?): Boolean {
        pid = p; pids.save(p); unverified = reason == "unverified"
        touch(); event("adopt", reason); set(OnDeviceStatus(OnDeviceState.READY)); return true
    }

    override suspend fun unload() { unloadFor("unload") }

    /** Called by [OnDeviceBrain] after each request: success resets the backoff; a failure checks for a crash. */
    override suspend fun onRequestResult(ok: Boolean) {
        if (ok) { failures = 0; retryAt = 0; return }
        val p = pid ?: return
        if (host.shellReady() && !host.isAlive(p)) crashed()
    }

    /**
     * Periodic check (every 2 s while Contralto's server is up, else every 30 s): crash, heat / memory risk, idle.
     * Does nothing while a load is in progress (that load watches for [onTrimMemory] itself).
     */
    suspend fun tick() {
        if (mutex.isLocked) return
        val p = pid
        // Without the shell nothing about the process is known: keep everything until it is back.
        if (p != null && !host.shellReady()) return
        if (p != null && !host.isAlive(p)) { crashed(); return }
        if (p != null && unverified) {
            unverified = false
            // Not Contralto's after all (the saved pid was reused): keep using the server, never stop that process.
            if (!host.isOurs(p, settings().marker)) { forgetPid(); external = true; event("adopt", "not_ours"); return }
        }
        if (p == null) { if (!external) gate(); return } // keeps the status line current
        val holding = held
        val v = gate()
        if (!v.ok) {
            val why = if (v.reason == "thermal") "thermal" else if (holding) EMERGENCY else "memory"
            unloadFor(why)
            if (holding && why != "thermal") stoppedFor = v.reason
            set(OnDeviceStatus(if (why == "thermal") OnDeviceState.SKIPPED_THERMAL else OnDeviceState.SKIPPED_MEMORY, v.reason))
            return
        }
        // A command in progress is never left without its brain for idleness.
        if (!holding && clock() - lastUse >= settings().idleMs) unloadFor("idle")
    }

    /**
     * ComponentCallbacks2.onTrimMemory: unload at RUNNING_LOW / CRITICAL or BACKGROUND+, abort a load in progress.
     * While a command holds the server only RUNNING_CRITICAL and COMPLETE count (an emergency).
     */
    suspend fun onTrimMemory(level: Int): Boolean {
        if (!IdleUnloader.isPressure(level)) return false
        val holding = held
        if (holding && level != IdleUnloader.TRIM_MEMORY_RUNNING_CRITICAL && level < TRIM_MEMORY_COMPLETE) return false
        if (mutex.isLocked) { abort = "trim"; return true }
        if (pid == null) return false
        unloadFor("trim")
        if (holding) stoppedFor = "low_memory"
        return true
    }

    /** The on-device brain was turned off in the settings: stop Contralto's server now. */
    suspend fun disable() {
        if (mutex.isLocked) abort = "off"
        unloadFor("off")
        set(OnDeviceStatus(OnDeviceState.OFF))
    }

    private suspend fun unloadFor(why: String) = mutex.withLock {
        external = false
        if (pid == null) return@withLock
        // Cannot stop it without the shell: keep the pid, the next tick tries again once Shizuku is back.
        if (!host.shellReady()) { event("unload_deferred", why); return@withLock }
        stopOwned()
        event("unload", why)
        set(OnDeviceStatus(OnDeviceState.STOPPED, why))
    }

    private suspend fun stopOwned() {
        val p = pid ?: return
        host.stop(p)
        forgetPid()
    }

    private fun forgetPid() { pid = null; unverified = false; pids.save(null) }

    private fun crashed() {
        forgetPid()
        event("crash", null)
        fail("crash")
    }

    private fun fail(reason: String): Boolean {
        failures++
        retryAt = clock() + backoffMs(failures)
        event("fail", reason)
        set(OnDeviceStatus(OnDeviceState.FAILED, reason, retryAt))
        return false
    }

    private fun event(e: String, reason: String?) = onEvent(e, reason)

    companion object {
        /** PowerManager.THERMAL_STATUS_SEVERE. */
        const val THERMAL_SEVERE = 3
        const val DEFAULT_LOAD_FLOOR_BYTES = 3500L * 1024 * 1024
        /** Phase 2 on the Fold6: below ~1.5 GB available lmkd started killing (Tailscale included). */
        const val DEFAULT_RUN_FLOOR_BYTES = 1536L * 1024 * 1024
        /** While a command holds the server: below this available memory it is stopped anyway. */
        const val DEFAULT_EMERGENCY_FLOOR_BYTES = 500L * 1024 * 1024
        /** A hold ends by itself this long after the last use (above the orchestrator's 180 s stall watchdog). */
        const val HOLD_MAX_MS = 200_000L
        /** Reason code of a stop while held. */
        const val EMERGENCY = "emergency"
        /** ComponentCallbacks2.TRIM_MEMORY_COMPLETE. */
        const val TRIM_MEMORY_COMPLETE = 80
        const val DEFAULT_LOAD_TIMEOUT_MS = 90_000L
        const val POLL_MS = 500L
        const val BACKOFF_BASE_MS = 10_000L
        const val BACKOFF_MAX_MS = 5 * 60_000L

        /** 10 s, 20 s, 40 s … capped at 5 min, for the [n]th consecutive failure (n >= 1). */
        fun backoffMs(n: Int): Long {
            var ms = BACKOFF_BASE_MS
            repeat((n - 1).coerceIn(0, 30)) { ms = (ms * 2).coerceAtMost(BACKOFF_MAX_MS) }
            return ms.coerceAtMost(BACKOFF_MAX_MS)
        }
    }
}

class MemoryPidStore : PidStore {
    @Volatile private var pid: Int? = null
    override fun load(): Int? = pid
    override fun save(pid: Int?) { this.pid = pid }
}

/**
 * The llama-server command line for the on-device brain, as measured in phase 2 (Sico-GUI-4B Q4_0 on Hexagon HTP,
 * llama.cpp b13413 Snapdragon build): HTP0 with `--no-host`, FP16 HMX matmul and FP32 intermediates
 * (GGML_HEXAGON_MM_SELECT=2 GGML_HEXAGON_OPLOWER=0; the defaults drift from the CPU output), nodes only unless the owner
 * names an image file (mmproj),
 * thinking off on the server side, 127.0.0.1 only. The libraries are in `lib/` next to the binary's `bin/` (official
 * archive layout) or next to the binary.
 */
object LlamaServerCommand {
    const val DEFAULT_PORT = 18095

    /** Null when a path is not an absolute file path or the port is out of range (nothing is run then). */
    fun build(binary: String, model: String, port: Int = DEFAULT_PORT, mmproj: String = ""): String? {
        if (!isPath(binary) || !isPath(model) || port !in 1024..65535) return null
        if (mmproj.isNotEmpty() && !isPath(mmproj)) return null
        val binDir = binary.substringBeforeLast('/').ifEmpty { "/" }
        val root = if (binDir.endsWith("/bin")) binDir.removeSuffix("/bin").ifEmpty { "/" } else binDir
        val lib = if (root == binDir) binDir else "$root/lib"
        return "cd ${q(root)} && GGML_HEXAGON_MM_SELECT=2 GGML_HEXAGON_OPLOWER=0 " +
            "LD_LIBRARY_PATH=${q(lib)} ADSP_LIBRARY_PATH=${q(lib)} exec ${q(binary)} -m ${q(model)} " +
            (if (mmproj.isEmpty()) "" else "$MMPROJ${q(mmproj)} ") +
            "-dev HTP0 -ngl 99 --no-host -c 8192 -np 1 -t 6 --jinja " +
            "--chat-template-kwargs '{\"enable_thinking\":false}' --host 127.0.0.1 --port $port"
    }

    private const val MMPROJ = "--mmproj "

    /** The server started by [command] reads screenshots; without an image file it answers a request that has one with an error. */
    fun readsImages(command: String?): Boolean = command?.contains(" $MMPROJ") == true

    /** Absolute, no control characters, no `..` segment, not a directory. */
    fun isPath(p: String): Boolean =
        p.startsWith("/") && !p.endsWith("/") && p.length in 2..512 && p.none { it.isISOControl() } &&
            p.split('/').none { it == ".." }

    /**
     * argv for the Shizuku shell that starts [command] detached and prints its pid: a new session (toybox `setsid`;
     * `nohup` where there is none) with no stdio, so neither a Shizuku server restart nor its process group / session
     * going away takes the server down. `$!` is the server itself: setsid does not fork outside job control and the
     * inner `sh -c` execs the binary. [command] is passed as an argument, never spliced into the script.
     */
    fun launchArgv(command: String): List<String> = listOf("sh", "-c", LAUNCH, "contralto-llama", command)

    const val LAUNCH = "if command -v setsid >/dev/null 2>&1; then d=setsid; else d=nohup; fi; " +
        "\$d sh -c \"\$1\" contralto-llama </dev/null >/dev/null 2>&1 & echo \$!"

    /**
     * A /proc/<pid>/cmdline (NUL-separated) of Contralto's server: it contains [marker] (the binary path) and serves
     * [port] (`--port <port>`).
     */
    fun isServerCmdline(cmdline: String, marker: String, port: Int): Boolean {
        if (marker.isEmpty() || !cmdline.contains(marker)) return false
        val args = cmdline.split('\u0000')
        return args.indices.any { args[it] == "--port" && args.getOrNull(it + 1) == port.toString() }
    }

    /** POSIX single-quoting. */
    fun q(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}
