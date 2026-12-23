package dev.contralto.core.brain

import dev.contralto.core.Brain
import dev.contralto.core.BrainRequest
import dev.contralto.core.BrainResult

/**
 * The on-device model's lifetime: today a llama-server on 127.0.0.1 that Contralto may start and stop (opt-in), later the
 * JNI `:brain` process. Loaded lazily on first use, unloaded after [IdleUnloader.idleMs] without use and at once on
 * memory pressure (onTrimMemory).
 */
interface OnDeviceRuntime {
    val isLoaded: Boolean
    /** Loads (starts) the model; false when it could not be loaded. */
    suspend fun load(): Boolean
    /** Frees it. Must only ever stop what Contralto itself started. */
    suspend fun unload()
    /** After each request through [OnDeviceBrain]: [ok] false = the endpoint failed (the runtime may check for a crash). */
    suspend fun onRequestResult(ok: Boolean) {}
    /**
     * After a failed [load] or request: a memory reason code when the runtime stopped the model on purpose (memory
     * emergency, trim), so the failure is reported as a memory skip rather than a broken brain; null otherwise.
     */
    fun failureReason(): String? = null
}

/** Tracks use of a runtime and unloads it when idle or when the OS reports memory pressure. */
class IdleUnloader(
    private val runtime: OnDeviceRuntime,
    private val idleMs: () -> Long = { DEFAULT_IDLE_MS },
    private val clock: () -> Long = System::currentTimeMillis,
    private val onUnload: (reason: String) -> Unit = {},
) {
    @Volatile private var lastUse = 0L

    fun touch() { lastUse = clock() }

    /** Call periodically: unloads after [idleMs] without use. True when it unloaded. */
    suspend fun tick(): Boolean {
        if (!runtime.isLoaded || clock() - lastUse < idleMs()) return false
        runtime.unload(); onUnload("idle"); return true
    }

    /** ComponentCallbacks2.onTrimMemory: RUNNING_LOW / RUNNING_CRITICAL, or BACKGROUND and above, unload at once. */
    suspend fun onTrimMemory(level: Int): Boolean {
        if (!runtime.isLoaded || !isPressure(level)) return false
        runtime.unload(); onUnload("trim"); return true
    }

    companion object {
        const val DEFAULT_IDLE_MS = 3 * 60_000L
        // android.content.ComponentCallbacks2 levels (plain ints: core has no Android dependency).
        const val TRIM_MEMORY_RUNNING_LOW = 10
        const val TRIM_MEMORY_RUNNING_CRITICAL = 15
        const val TRIM_MEMORY_UI_HIDDEN = 20
        const val TRIM_MEMORY_BACKGROUND = 40

        fun isPressure(level: Int): Boolean =
            level in TRIM_MEMORY_RUNNING_LOW..TRIM_MEMORY_RUNNING_CRITICAL || level >= TRIM_MEMORY_BACKGROUND
    }
}

/** An on-device endpoint's brain: loads the runtime on first use (and after an unload), marks each use. */
class OnDeviceBrain(
    private val inner: Brain,
    private val runtime: OnDeviceRuntime,
    private val touch: () -> Unit,
) : Brain {
    constructor(inner: Brain, runtime: OnDeviceRuntime, unloader: IdleUnloader) : this(inner, runtime, unloader::touch)

    override val readsImages: Boolean get() = inner.readsImages

    override suspend fun decide(request: BrainRequest): BrainResult {
        touch()
        if (!runtime.isLoaded && !runtime.load()) {
            runtime.failureReason()?.let { throw BrainSkippedException(it) }
            throw BrainException("on-device model could not be loaded")
        }
        try {
            val r = inner.decide(request)
            runtime.onRequestResult(true)
            return r
        } catch (e: BrainException) {
            runtime.onRequestResult(false)
            runtime.failureReason()?.let { throw BrainSkippedException(it) }
            throw e
        } finally {
            touch()
        }
    }
}
