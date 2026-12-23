package dev.contralto.app.brain

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import dev.contralto.app.BrainSettings
import dev.contralto.app.bg.ShizukuShell
import dev.contralto.core.brain.LlamaServerCommand
import dev.contralto.core.brain.LlamaServerHost
import dev.contralto.core.brain.MemoryGuard
import dev.contralto.core.brain.MemoryProbe
import dev.contralto.core.brain.MemorySample
import dev.contralto.core.brain.OnDeviceBrainManager
import dev.contralto.core.brain.OnDeviceRuntime
import dev.contralto.core.brain.OnDeviceStatus
import dev.contralto.core.brain.PidStore
import dev.contralto.core.brain.Psi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URI
import java.util.concurrent.TimeUnit

/** ActivityManager.MemoryInfo plus /proc/pressure/memory (when SELinux lets the app read it). */
class AndroidMemoryProbe(context: Context) : MemoryProbe {
    private val am = context.applicationContext.getSystemService(ActivityManager::class.java)

    override fun sample(): MemorySample? = runCatching {
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val psi = runCatching { File("/proc/pressure/memory").readText() }.getOrNull()
        MemorySample(mi.availMem, mi.totalMem, mi.lowMemory, mi.threshold, Psi.someAvg10(psi))
    }.getOrNull()
}

/** An on-device endpoint is one on this phone: 127.0.0.1 / localhost / ::1. */
fun isOnDevice(url: String): Boolean {
    val host = runCatching { URI(url.substringBefore('#')).host }.getOrNull()?.lowercase()?.trim('[', ']') ?: return false
    return host == "127.0.0.1" || host == "localhost" || host == "::1"
}

/** A server someone else runs (Termux, adb): Contralto neither starts nor stops it; it counts as loaded. */
object ExternalRuntime : OnDeviceRuntime {
    override val isLoaded: Boolean get() = true
    override suspend fun load(): Boolean = true
    override suspend fun unload() {}
}

/**
 * The managed llama-server through the Shizuku shell (shell uid): started in the background, in a session of its own
 * (so it survives a Shizuku server restart; [LlamaServerCommand.launchArgv]), with its output thrown away (no prompt
 * text in any log), checked with `kill -0` and /proc/<pid>/cmdline, stopped by its pid (and its children) only.
 * Contralto never kills other apps.
 */
class ShizukuLlamaHost(private val port: () -> Int) : LlamaServerHost {
    private val http = dev.contralto.app.EndpointGuard.guard(OkHttpClient.Builder())
        .connectTimeout(1, TimeUnit.SECONDS).readTimeout(2, TimeUnit.SECONDS).build()
    private val warmHttp = http.newBuilder().readTimeout(60, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS).build()
    private fun base() = "http://127.0.0.1:${port()}"

    override suspend fun start(command: String): Int? = withContext(Dispatchers.IO) {
        if (ShizukuShell.status() != ShizukuShell.Status.READY) { Log.w(TAG, "Shizuku not ready: cannot start the server"); return@withContext null }
        val r = ShizukuShell.exec(*LlamaServerCommand.launchArgv(command).toTypedArray(), quiet = true)
        r.out.trim().lines().lastOrNull()?.trim()?.toIntOrNull().also { Log.i(TAG, "server started detached (pid $it)") }
    }

    override suspend fun findRunning(marker: String): Int? = withContext(Dispatchers.IO) {
        val port = port()
        ShizukuShell.exec("pgrep", "-f", "port $port", quiet = true).out.lines()
            .mapNotNull { it.trim().toIntOrNull() }
            .firstOrNull { p -> LlamaServerCommand.isServerCmdline(ShizukuShell.exec("cat", "/proc/$p/cmdline", quiet = true).out, marker, port) }
            ?.also { Log.i(TAG, "running server found (pid $it)") }
    }

    override suspend fun shellReady(): Boolean = withContext(Dispatchers.IO) {
        ShizukuShell.status() == ShizukuShell.Status.READY
    }

    override suspend fun isAlive(pid: Int): Boolean = withContext(Dispatchers.IO) {
        ShizukuShell.exec("kill", "-0", "$pid", quiet = true).code == 0
    }

    override suspend fun isOurs(pid: Int, marker: String): Boolean = withContext(Dispatchers.IO) {
        ShizukuShell.exec("cat", "/proc/$pid/cmdline", quiet = true).out.contains(marker)
    }

    override suspend fun stop(pid: Int) = withContext(Dispatchers.IO) {
        ShizukuShell.exec("sh", "-c", "pkill -P $pid; kill $pid", quiet = true)
        Unit
    }

    override suspend fun healthy(): Boolean = withContext(Dispatchers.IO) {
        runCatching { http.newCall(Request.Builder().url("${base()}/health").build()).execute().use { it.isSuccessful } }.getOrDefault(false)
    }

    override suspend fun warmUp(): Boolean = withContext(Dispatchers.IO) {
        val body = """{"messages":[{"role":"user","content":"OK"}],"max_tokens":1,"temperature":0}"""
            .toRequestBody("application/json".toMediaType())
        runCatching {
            warmHttp.newCall(Request.Builder().url("${base()}/v1/chat/completions").post(body).build()).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    private companion object { const val TAG = "contralto.ondevice" }
}

/** The pid of Contralto's server, kept across service restarts (so Contralto can stop what it started). */
class PrefsPidStore(context: Context) : PidStore {
    private val prefs = context.applicationContext.getSharedPreferences("brain", Context.MODE_PRIVATE)
    override fun load(): Int? = prefs.getInt("onDevicePid", 0).takeIf { it > 0 }
    override fun save(pid: Int?) { prefs.edit().putInt("onDevicePid", pid ?: 0).apply() }
}

/** The on-device brain's status for the settings screen (set by the service, read by MainActivity). */
object OnDeviceBoard {
    @Volatile var status: OnDeviceStatus? = null
    @Volatile var listener: ((OnDeviceStatus) -> Unit)? = null
    fun post(s: OnDeviceStatus) { status = s; listener?.invoke(s) }
}

/** PowerManager thermal status (0 none … 6 shutdown); 0 when unknown. */
fun thermalStatus(context: Context): Int =
    runCatching { context.getSystemService(android.os.PowerManager::class.java).currentThermalStatus }.getOrDefault(0)

/** Everything the on-device endpoint needs, owned by the service: the shared guard and the managed server. */
class OnDeviceSupport(
    context: Context,
    private val settings: BrainSettings,
    onEvent: (event: String, reason: String?) -> Unit,
    onLoadStart: () -> Unit,
) {
    private val app = context.applicationContext

    /** For a loopback endpoint Contralto does not manage (Termux, adb): the old memory check, unchanged. */
    val guard = MemoryGuard(
        AndroidMemoryProbe(context),
        floorBytes = { settings.memoryFloorMb.toLong() * 1024 * 1024 },
        psiMax = { settings.psiMax.toDouble() },
    )

    private val probe = AndroidMemoryProbe(context)

    val manager = OnDeviceBrainManager(
        host = ShizukuLlamaHost { settings.onDevicePort },
        settings = {
            val cmd = settings.onDeviceCommand
            OnDeviceBrainManager.Settings(
                enabled = settings.onDeviceEnabled || settings.onDeviceStartCommand.isNotBlank(),
                command = cmd.orEmpty(),
                marker = settings.onDeviceBinary.ifBlank { "llama-server" },
                loadFloorBytes = settings.onDeviceLoadFloorMb.toLong() * 1024 * 1024,
                psiMax = settings.psiMax.toDouble(),
                idleMs = settings.idleUnloadMin * 60_000L,
            )
        },
        memory = { probe.sample() },
        thermal = { thermalStatus(app) },
        pids = PrefsPidStore(context),
        onLoadStart = onLoadStart,
        onEvent = { e, r -> Log.i(TAG, "on-device $e${r?.let { " ($it)" }.orEmpty()}"); onEvent(e, r) },
        onState = { OnDeviceBoard.post(it) },
    ).also { it.refresh(); OnDeviceBoard.post(it.status) }

    /** [baseUrl] (fragment stripped) is the managed server's address (127.0.0.1:<port>). */
    fun isManaged(baseUrl: String): Boolean {
        val u = runCatching { URI(baseUrl.substringBefore('#')) }.getOrNull() ?: return false
        return isOnDevice(baseUrl) && u.port == settings.onDevicePort
    }

    /** The runtime for an on-device endpoint: Contralto's manager for the managed port, else someone else's server. */
    fun runtimeFor(baseUrl: String): OnDeviceRuntime = if (isManaged(baseUrl)) manager else ExternalRuntime

    /** Per-endpoint gate for FailoverBrain. */
    fun gateFor(baseUrl: String): () -> MemoryGuard.Verdict = if (isManaged(baseUrl)) manager::gate else guard::check

    /** Every 2 s while Contralto's server is up (memory / heat / crash watch), else every 30 s. */
    val tickMs: Long get() = if (manager.ownsServer) 2_000 else 30_000

    private companion object { const val TAG = "contralto.ondevice" }
}
