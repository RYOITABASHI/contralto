package dev.contralto.core.brain

import dev.contralto.core.Brain
import dev.contralto.core.BrainRequest
import dev.contralto.core.BrainResult
import dev.contralto.core.PlanRequest
import dev.contralto.core.Planner
import dev.contralto.core.TaskPlan
import dev.contralto.core.mode.SettingsPages
import java.util.concurrent.ConcurrentHashMap

/**
 * Ordered list of brain endpoints with failover.
 *
 * Each call tries the endpoints in configured order, skipping ones that failed within the last
 * [deadForMs] (they would only cost another connect timeout). A [BrainException] marks the endpoint dead
 * and the next one is tried. If every endpoint is marked dead they are still tried (oldest failure
 * first), because the server may be back. When all fail, the last [BrainException] is rethrown.
 *
 * An endpoint marked [Endpoint.onDevice] is skipped while its gate ([Endpoint.gate], else [memoryGate]) says no
 * (MemoryGuard: memory low; OnDeviceBrainManager: memory or heat); [onSkip] is told (counts-only metrics, one short
 * spoken note). When nothing else is left, [BrainSkippedException]. A skip does not mark the endpoint dead.
 *
 * Remote first, on-device last ([FallbackOrder]): while a remote endpoint is dead the on-device one serves (and is
 * started on demand by [OnDeviceBrain]); once the dead time is over the remote one is tried first again, so a
 * recovered server is preferred and the idle on-device model unloads itself.
 *
 * Screenshots: each endpoint gets only what it can read ([Brain.readsImages]). One that cannot see gets none (its
 * prompt says so); one that can gets the request's, taken only when its turn comes ([BrainRequest.lateScreenshot]) if
 * the endpoint first in line could not see.
 *
 * An endpoint that is not ready ([Endpoint.pass]) or answers with a [BrainPassException] is passed over: the next one is
 * asked, it is not marked dead, and [onServed] gets the reason with the endpoint that answered.
 *
 * The caller is responsible for vetting every endpoint (EndpointGuard in the app) before building this.
 */
class FailoverBrain(
    private val endpoints: List<Endpoint>,
    private val deadForMs: Long = DEFAULT_DEAD_MS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val memoryGate: () -> MemoryGuard.Verdict = { MemoryGuard.Verdict(true, null) },
    private val onSkip: (endpoint: String, reason: String) -> Unit = { _, _ -> },
    /** An on-device endpoint was skipped and a later endpoint answered (the app's short spoken note). */
    private val onSkipServed: (reason: String) -> Unit = {},
    /** Which endpoint answered [decide] or [plan], and why an earlier one was passed over (null: none was). */
    private val onServed: (endpoint: String, passed: BrainPassException?) -> Unit = { _, _ -> },
) : Brain, Planner, PageChooser {
    /**
     * [name] identifies the endpoint (its base URL) in logs; never sent anywhere. [onDevice]: runs on the phone.
     * [gate]: this endpoint's own check (on-device only); null = the shared [memoryGate].
     * [reachable]: a cheap check before connecting (e.g. a Tailscale address and no VPN up); false = fail it at once
     * (marked dead, no connect timeout). [probe]: a short request used by [reprobe] (true = the server answered).
     * [pass]: why this endpoint is not to be asked now (signed out, paused), or null; asked before each call, no network.
     */
    class Endpoint(
        val name: String,
        val brain: Brain,
        val onDevice: Boolean = false,
        val gate: (() -> MemoryGuard.Verdict)? = null,
        val reachable: (() -> Boolean)? = null,
        val probe: (suspend () -> Boolean)? = null,
        val pass: (() -> BrainPassException?)? = null,
    )

    private val deadUntil = ConcurrentHashMap<String, Long>()

    /** Index (in configured order) of the endpoint that answered the last successful call, or -1. */
    @Volatile var lastServedIndex: Int = -1
        private set

    init { require(endpoints.isNotEmpty()) { "no brain endpoints" } }

    val size: Int get() = endpoints.size

    fun isDead(name: String): Boolean = (deadUntil[name] ?: 0L) > clock()

    /** Whether the endpoint next in line can see. One known to be unreachable right now is not the one that will answer. */
    override val readsImages: Boolean
        get() = next().readsImages
    override val worksWhole: Boolean get() = next().worksWhole
    private fun next(): Brain =
        (inOrder().firstOrNull { it.value.reachable?.invoke() != false && it.value.pass?.invoke() == null } ?: endpoints.withIndex().first()).value.brain

    override suspend fun decide(request: BrainRequest): BrainResult {
        var png = request.screenshotPng
        var late = request.lateScreenshot
        return failover { brain ->
            if (brain.readsImages && png == null) { png = late?.invoke(); late = null }
            brain.decide(request.copy(screenshotPng = if (brain.readsImages) png else null, lateScreenshot = null))
        }
    }

    /** Same failover order; endpoints whose brain cannot plan are skipped. */
    override suspend fun plan(request: PlanRequest): TaskPlan = failover({ it is Planner }) { (it as Planner).plan(request) }

    /**
     * Asks the remote endpoints only (the on-device model was never right about NONE), and only those not known to be
     * down: without an answer the normal loop runs, so nothing is waited for twice. Only a failed connection marks an
     * endpoint dead; a slow or strange answer to this question says nothing about the next one.
     */
    override suspend fun choosePage(command: String): SettingsPages.Page? = choosePageFor(command)?.page

    override suspend fun choosePageFor(command: String): PageChoice? {
        for (e in endpoints) {
            val chooser = e.brain as? PageChooser
            if (e.onDevice || chooser == null || isDead(e.name) || e.pass?.invoke() != null) continue
            if (e.reachable?.invoke() == false) { deadUntil[e.name] = clock() + deadForMs; continue }
            try {
                return chooser.choosePageFor(command)
            } catch (ex: BrainException) {
                val c = ex.cause
                if (c is java.net.ConnectException || c is java.net.NoRouteToHostException || c is java.net.UnknownHostException ||
                    (c is java.net.SocketTimeoutException && c.message?.contains("connect") == true)) deadUntil[e.name] = clock() + deadForMs
            }
        }
        return null
    }

    /** Live endpoints in configured order, then the dead ones (oldest failure first). */
    private fun inOrder(eligible: (Brain) -> Boolean = { true }): List<IndexedValue<Endpoint>> {
        val now = clock()
        val (alive, dead) = endpoints.withIndex().filter { eligible(it.value.brain) }.partition { (deadUntil[it.value.name] ?: 0L) <= now }
        return alive + dead.sortedBy { deadUntil[it.value.name] ?: 0L }
    }

    private suspend fun <T> failover(eligible: (Brain) -> Boolean = { true }, op: suspend (Brain) -> T): T {
        val order = inOrder(eligible)
        var last: BrainException? = null
        var skipped: String? = null
        var passed: BrainPassException? = null
        for ((i, e) in order) {
            val no = e.pass?.invoke()
            if (no != null) { passed = no; continue }
            // The on-device gate is asked only when that endpoint's turn comes: while a remote one answers, the
            // on-device one is neither checked nor reported as skipped.
            if (e.onDevice) {
                val v = (e.gate ?: memoryGate)()
                if (!v.ok) { skipped = v.reason ?: "memory"; onSkip(e.name, skipped); continue }
            }
            if (e.reachable?.invoke() == false) {
                deadUntil[e.name] = clock() + deadForMs
                last = BrainException("unreachable without a connection attempt (no VPN for a Tailscale address)")
                continue
            }
            try {
                val r = op(e.brain)
                deadUntil.remove(e.name)
                lastServedIndex = i
                skipped?.let(onSkipServed)
                onServed(e.name, passed)
                return r
            } catch (ex: BrainSkippedException) {
                // The on-device runtime stopped its model for memory mid-request: a skip, not a dead endpoint.
                skipped = ex.reason; onSkip(e.name, ex.reason)
            } catch (ex: BrainPassException) {
                passed = ex
            } catch (ex: BrainException) {
                deadUntil[e.name] = clock() + deadForMs
                last = ex
            }
        }
        if (skipped != null) throw BrainSkippedException(skipped, afterRemoteFailure = last != null)
        if (last == null) throw passed ?: BrainException("no endpoint can do this")
        throw if (endpoints.size == 1) last else BrainException("all ${endpoints.size} brain endpoints failed; last: ${last.message}", last)
    }

    /**
     * The network changed (ConnectivityManager callback): probe every endpoint marked dead that has a [Endpoint.probe]
     * and passes [Endpoint.reachable]; one that answers is alive again at once (not only after [deadForMs]).
     * Returns how many came back.
     */
    suspend fun reprobe(): Int {
        var back = 0
        for (e in endpoints) {
            if (!isDead(e.name)) continue
            val p = e.probe ?: continue
            if (e.reachable?.invoke() == false) continue
            if (runCatching { p() }.getOrDefault(false)) { deadUntil.remove(e.name); back++ }
        }
        return back
    }

    companion object { const val DEFAULT_DEAD_MS = 60_000L }
}

/** The endpoint order for [FailoverBrain]: the configured endpoints as the owner listed them, then Contralto's on-device one. */
object FallbackOrder {
    /**
     * [configured] (already vetted) followed by [managed] (the contralto-managed on-device endpoint, null when it is off),
     * unless the owner already listed the same server (compared without the `#preset` fragment and trailing slash).
     */
    fun endpoints(configured: List<String>, managed: String?): List<String> {
        if (managed == null) return configured
        val key = norm(managed)
        return if (configured.any { norm(it) == key }) configured else configured + managed
    }

    private fun norm(url: String) = url.substringBefore('#').trim().trimEnd('/').lowercase()
}

/** Addresses that only work with Tailscale up: CGNAT 100.64.0.0/10, Tailscale's IPv6 fd7a:115c:a1e0::/48, *.ts.net. */
object Tailnet {
    fun needsTailnet(url: String): Boolean {
        val host = runCatching { java.net.URI(url.substringBefore('#')).host }.getOrNull()?.lowercase()?.trimEnd('.') ?: return false
        if (host.endsWith(".ts.net") && host.length > ".ts.net".length) return true
        if (host.startsWith("[")) return host.trim('[', ']').startsWith("fd7a:115c:a1e0:")
        val parts = host.split('.')
        if (parts.size != 4 || parts.any { p -> p.isEmpty() || p.length > 3 || !p.all { it.isDigit() } }) return false
        val a = parts[0].toInt(); val b = parts[1].toInt()
        return a == 100 && b in 64..127 && parts.all { it.toInt() <= 255 }
    }
}
