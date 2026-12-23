package dev.contralto.app.bg

import android.content.ContentProviderClient
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import android.util.Log
import moe.shizuku.api.BinderContainer
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.ShizukuProvider
import rikka.shizuku.SystemServiceHelper
import java.util.concurrent.TimeUnit

/**
 * Thin Shizuku gate for background mode: status, permission, shell commands (as the shell uid)
 * and Shizuku-wrapped system service proxies.
 *
 * Shell-command and proxy techniques adapted from ClosePaw (Apache-2.0, see NOTICE):
 * ShizukuShellExecutor / ShizukuServiceProxyProvider.
 */
object ShizukuShell {
    private const val TAG = "contralto.shizuku"
    const val REQUEST_CODE = 4711

    /** [message]: for logs. Shown: R.string.shizuku_* (settings), spoken: ModeMessages.shizuku (command language). */
    enum class Status(val message: String) {
        READY("Shizuku: ready"),
        NOT_RUNNING("Shizuku is not running"),
        NO_PERMISSION("Shizuku permission is missing"),
        TOO_OLD("Shizuku is too old (v11 or later is needed)"),
    }

    @Volatile private var bypassDone = false

    /** Hidden-API exemption for the reflective IDisplayManager calls (process-wide, once). */
    fun ensureHiddenApi() {
        if (bypassDone) return
        bypassDone = runCatching { if (Build.VERSION.SDK_INT >= 28) HiddenApiBypass.addHiddenApiExemptions("") }
            .onFailure { Log.w(TAG, "hidden api bypass failed: ${it::class.simpleName}") }.isSuccess
    }

    private val recovery = BinderRecovery(System::currentTimeMillis)
    @Volatile private var appContext: android.content.Context? = null
    @Volatile private var listening = false

    /** All provider / Shizuku-app traffic runs here: a call that starts the ":shizuku" process never blocks a caller. */
    private val worker: Handler by lazy { Handler(HandlerThread("contralto-shizuku").apply { start() }.looper) }

    private val onReceived = Shizuku.OnBinderReceivedListener {
        recovery.onReceived(); Log.i(TAG, "binder received (#${recovery.received})")
    }
    private val onDead = Shizuku.OnBinderDeadListener {
        recovery.onDead(); Log.w(TAG, "binder died (Shizuku server stopped or restarted): recovering in the background")
        startRecoveryLoop()
    }

    /**
     * Call once per process (service / settings screen): follow the binder across Shizuku server restarts. The sticky
     * listener also fires at once when a binder is already there.
     *
     * ShizukuProvider runs in its own process (":shizuku", see [ContraltoShizukuProvider]), so this process is a
     * "non-provider process" in the library's multi-process support: requestBinderForNonProviderProcess registers the
     * receiver for the provider's BINDER_RECEIVED broadcast (sent whenever the Shizuku server pushes a new binder, e.g.
     * after its restart) and pulls the binder the provider already holds. This process then keeps a provider client
     * open ([providerClient]): Android ranks a provider's process by its clients, so ":shizuku" stays as important as
     * this process (not cached, not frozen, not reclaimed first) and the server's push after a restart finds it alive.
     */
    fun init(context: android.content.Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (listening) return
        listening = true
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(onReceived)
            Shizuku.addBinderDeadListener(onDead)
            ShizukuProvider.enableMultiProcessSupport(false)
        }.onFailure { listening = false; Log.w(TAG, "binder listeners: ${it::class.simpleName}"); return }
        worker.post {
            // Once: the library registers a receiver per call. Its provider call may start ":shizuku", so not on main.
            runCatching { ShizukuProvider.requestBinderForNonProviderProcess(ctx) }
                .onFailure { Log.w(TAG, "requestBinderForNonProviderProcess: ${it::class.simpleName}") }
            if (connectProvider(ctx) != null) Log.i(TAG, "keeping the :shizuku provider connected")
        }
    }

    /**
     * Readiness at the moment of use. With no living binder (it died, or never came), ask for it again on the worker
     * (rate-limited; see [attempt]). Off the main thread the caller waits up to [waitMs] for the binder.
     */
    fun ensureBinder(waitMs: Long = 1_000): Boolean {
        if (alive()) { recovery.onAlive(); return true }
        val ctx = appContext ?: return false
        if (recovery.shouldRequest()) {
            Log.i(TAG, "no Shizuku binder${if (recovery.dead) " (died)" else ""}: requesting it again")
            worker.post { attempt(ctx) }
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return false
        val deadline = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < deadline) {
            if (alive()) { recovery.onAlive(); return true }
            Thread.sleep(50)
        }
        return false
    }

    private fun alive(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    /** One recovery attempt (worker thread): ask the Shizuku app (at most every 15 s), then pull from ":shizuku". */
    private fun attempt(ctx: android.content.Context) {
        if (alive()) { recovery.onAlive(); return }
        if (recovery.shouldAskManager()) askShizukuApp(ctx) // first: a slow provider start must not hold it back
        if (pullFromProvider(ctx)) recovery.onAlive()
    }

    private val recoveryLoop = object : Runnable {
        override fun run() {
            val ctx = appContext ?: return
            if (alive()) { recovery.onAlive(); Log.i(TAG, "recovery: binder is back"); return }
            attempt(ctx)
            if (alive()) { recovery.onAlive(); Log.i(TAG, "recovery: binder is back"); return }
            worker.postDelayed(this, recovery.loopDelayMs())
        }
    }

    /** After a binder death: keep trying on the worker (3 s, later 15 s) until the binder is back, uses or not. */
    private fun startRecoveryLoop() {
        if (appContext == null) return
        worker.removeCallbacks(recoveryLoop)
        worker.postDelayed(recoveryLoop, 1_000)
    }

    /** Open (unstable: its death never takes this process down) provider client; reconnected after ":shizuku" died. */
    @Volatile private var providerClient: ContentProviderClient? = null

    private fun authority(ctx: android.content.Context) = "${ctx.packageName}.shizuku"

    /** Worker thread only. Acquiring the client starts ":shizuku" when it is not running. */
    private fun connectProvider(ctx: android.content.Context): ContentProviderClient? {
        providerClient?.let { return it }
        val c = runCatching { ctx.contentResolver.acquireUnstableContentProviderClient(authority(ctx)) }
            .onFailure { Log.w(TAG, "pull: provider connect -> error ${it::class.simpleName}") }.getOrNull()
        if (c == null) Log.w(TAG, "pull: provider connect -> none (no provider)")
        providerClient = c
        return c
    }

    private fun dropProvider() {
        providerClient?.let { runCatching { it.close() } }
        providerClient = null
    }

    /** ShizukuProvider's getBinder through the held client (worker thread); a dead ":shizuku" is reconnected once. */
    private fun pullFromProvider(ctx: android.content.Context): Boolean {
        val t0 = SystemClock.elapsedRealtime()
        Log.i(TAG, "pull: provider call")
        var reply: Bundle? = null
        var error: Throwable? = null
        for (round in 1..2) {
            val c = connectProvider(ctx) ?: break
            try {
                reply = c.call(authority(ctx), ShizukuProvider.METHOD_GET_BINDER, null, Bundle()); error = null; break
            } catch (e: Throwable) {
                // DeadObjectException: ":shizuku" was killed since the client was opened. Reconnect (restarts it).
                error = e; dropProvider()
            }
        }
        val ms = SystemClock.elapsedRealtime() - t0
        if (error != null) { Log.w(TAG, "pull: provider call -> error ${error::class.simpleName} (${ms} ms)"); return false }
        val binder = reply?.let { r ->
            r.classLoader = BinderContainer::class.java.classLoader
            @Suppress("DEPRECATION")
            runCatching { r.getParcelable<BinderContainer>(EXTRA_BINDER)?.binder }.getOrNull()
        }
        if (binder == null || !binder.pingBinder()) { Log.i(TAG, "pull: provider call -> none (${ms} ms)"); return false }
        Log.i(TAG, "pull: provider call -> got (${ms} ms)")
        return accept(binder, ctx)
    }

    /** Kept until the Shizuku app answers (a oneway transaction, code 1: the binder, then the manager's apk path). */
    @Volatile private var managerReply: Binder? = null

    /** The Shizuku app's exported REQUEST_BINDER receiver (the path `rish` uses): independent of the server's push. */
    private fun askShizukuApp(ctx: android.content.Context) {
        val reply = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code != 1) return super.onTransact(code, data, reply, flags)
                val b = runCatching { data.readStrongBinder() }.getOrNull()
                if (b == null || !b.pingBinder()) { Log.w(TAG, "REQUEST_BINDER answer: none (the Shizuku app has no binder)"); return true }
                Log.i(TAG, "REQUEST_BINDER answer: got")
                if (!alive()) accept(b, ctx)
                return true
            }
        }
        managerReply = reply
        runCatching {
            ctx.sendBroadcast(
                Intent(ACTION_REQUEST_BINDER).setPackage(SHIZUKU_APP)
                    .putExtra("data", Bundle().apply { putBinder("binder", reply) }),
            )
            Log.i(TAG, "REQUEST_BINDER sent to the Shizuku app")
        }.onFailure { Log.w(TAG, "REQUEST_BINDER send -> error ${it::class.simpleName}") }
    }

    /** Only the Shizuku service's binder is taken (its interface descriptor is checked). */
    private fun accept(binder: IBinder, ctx: android.content.Context): Boolean {
        val descriptor = runCatching { binder.interfaceDescriptor }.getOrNull()
        if (descriptor != SHIZUKU_SERVICE) { Log.w(TAG, "not the Shizuku service binder: $descriptor"); return false }
        runCatching { Shizuku.onBinderReceived(binder, ctx.packageName) }
            .onFailure { Log.w(TAG, "onBinderReceived: ${it::class.simpleName}"); return false }
        return alive()
    }

    private const val EXTRA_BINDER = "moe.shizuku.privileged.api.intent.extra.BINDER"
    private const val ACTION_REQUEST_BINDER = "rikka.shizuku.intent.action.REQUEST_BINDER"
    private const val SHIZUKU_APP = "moe.shizuku.privileged.api"
    private const val SHIZUKU_SERVICE = "moe.shizuku.server.IShizukuService"

    fun status(): Status {
        val alive = ensureBinder()
        if (!alive) return Status.NOT_RUNNING
        if (runCatching { Shizuku.isPreV11() }.getOrDefault(true)) return Status.TOO_OLD
        val granted = runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        return if (granted) Status.READY else Status.NO_PERMISSION
    }

    /**
     * Shows Shizuku's own permission dialog (the owner must tap Allow; Contralto never does).
     * No-op when the binder is not running or permission is already granted.
     */
    fun requestPermission(): Boolean {
        if (status() != Status.NO_PERMISSION) return false
        if (runCatching { Shizuku.shouldShowRequestPermissionRationale() }.getOrDefault(false)) {
            // "Deny and don't ask again" in Shizuku: only the Shizuku app can undo it.
            Log.w(TAG, "Shizuku permission permanently denied")
            return false
        }
        return runCatching { Shizuku.requestPermission(REQUEST_CODE); true }.getOrDefault(false)
    }

    fun permanentlyDenied(): Boolean =
        runCatching { Shizuku.pingBinder() && Shizuku.shouldShowRequestPermissionRationale() }.getOrDefault(false)

    class ExecResult(val code: Int, val out: String)

    /**
     * Runs [argv] as the shell uid (no shell parsing). Blocking; call off the main thread.
     * [quiet]: log only the program name (arguments may contain package names of what the user is doing).
     */
    fun exec(vararg argv: String, timeoutMs: Long = 10_000, quiet: Boolean = false): ExecResult {
        val shown = if (quiet) argv.first() else argv.joinToString(" ")
        if (!ensureBinder()) { Log.w(TAG, "no Shizuku binder: $shown"); return ExecResult(-1, "") }
        return try {
            val p = newProcess(arrayOf(*argv))
            val out = StringBuilder()
            val reader = Thread {
                runCatching { p.inputStream.bufferedReader().use { r -> r.lineSequence().forEach { out.appendLine(it) } } }
            }.apply { isDaemon = true; start() }
            if (!waitFor(p, timeoutMs)) {
                p.destroy(); Log.w(TAG, "timeout: $shown"); return ExecResult(-1, "")
            }
            reader.join(500)
            val code = p.exitValue()
            if (code != 0) Log.w(TAG, "exit $code: $shown")
            ExecResult(code, synchronized(out) { out.toString() })
        } catch (e: Exception) {
            Log.w(TAG, "exec failed: $shown: ${e::class.simpleName}")
            ExecResult(-1, "")
        }
    }

    /** Shizuku's newProcess is private in 13.x; reach it reflectively (as ClosePaw does). */
    private fun newProcess(cmd: Array<String>): Process {
        val m = runCatching {
            Shizuku::class.java.getMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        }.getOrNull() ?: Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java,
        )
        m.isAccessible = true
        return m.invoke(null, cmd, null, null) as Process
    }

    /** ShizukuRemoteProcess throws IllegalArgumentException (not IllegalThreadState) while running. */
    private fun waitFor(p: Process, timeoutMs: Long): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        var sleep = 2L
        while (true) {
            try { p.exitValue(); return true } catch (_: IllegalThreadStateException) {
            } catch (e: IllegalArgumentException) { if (e.message?.contains("hasn't exited") != true) throw e }
            if (System.nanoTime() > deadline) return false
            Thread.sleep(sleep); sleep = (sleep * 2).coerceAtMost(20)
        }
    }

    /** IXxx$Stub.asInterface(ShizukuBinderWrapper(service)) for a system service, e.g. "display". */
    fun serviceProxy(service: String, stubClass: String): Any {
        ensureHiddenApi()
        val binder: IBinder = SystemServiceHelper.getSystemService(service)
            ?: throw IllegalStateException("no $service binder")
        return Class.forName(stubClass).getMethod("asInterface", IBinder::class.java)
            .invoke(null, ShizukuBinderWrapper(binder))
            ?: throw IllegalStateException("$stubClass.asInterface returned null")
    }
}

/**
 * When to ask for the Shizuku binder again (pure logic, unit-tested): never while one is alive, at most once per
 * [minIntervalMs] while there is none, so a burst of status() checks does not flood the system.
 */
class BinderRecovery(
    private val clock: () -> Long,
    private val minIntervalMs: Long = 2_000,
    private val managerIntervalMs: Long = 15_000,
) {
    /** The binder died and no new one has come yet. */
    @Volatile var dead = false
        private set
    @Volatile var received = 0
        private set
    @Volatile private var lastRequest = Long.MIN_VALUE / 2
    @Volatile private var lastManagerAsk = Long.MIN_VALUE / 2
    @Volatile private var deadAt = Long.MIN_VALUE / 2

    fun onReceived() { dead = false; received++ }
    fun onDead() { dead = true; deadAt = clock(); lastRequest = Long.MIN_VALUE / 2 } // ask at the very next use
    fun onAlive() { dead = false }

    /** No living binder at a use: true = request it now. */
    fun shouldRequest(): Boolean {
        val now = clock()
        if (now - lastRequest < minIntervalMs) return false
        lastRequest = now
        return true
    }

    /** Background recovery after a death: every 3 s for the first minute, then every 15 s. */
    fun loopDelayMs(): Long = if (clock() - deadAt < 60_000) 3_000 else 15_000

    /** During a request: true = also ask the Shizuku app (a broadcast to another app, so at most every [managerIntervalMs]). */
    fun shouldAskManager(): Boolean {
        val now = clock()
        if (now - lastManagerAsk < managerIntervalMs) return false
        lastManagerAsk = now
        return true
    }
}
