package dev.contralto.app

import dev.contralto.core.Action
import dev.contralto.core.LoopReply
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.collect.BrowserPolicy
import dev.contralto.core.mode.LoopGuard
import dev.contralto.core.rules.ResolverHints
import dev.contralto.core.safety.AddressGuard
import dev.contralto.core.safety.SeenTexts
import dev.contralto.core.safety.SendGuard

/**
 * What one command needs to remember for a brain that works by the richer contract ([LoopReply]): its notes, what it was
 * shown, whom it asked what, and how much of its allowance is used. Shared by all goals of the command, in memory only and
 * dropped at its end; texts in here are never logged.
 *
 * [on] from the first such answer. Before that, and for a brain that never gives one, nothing here has any effect.
 */
internal class GuidedRun(val cmdId: Long, first: ScreenSnapshot, fresh: Boolean, private val maxMs: Long) {
    var on = false
        private set
    var steps = 0
        private set
    var notes: String? = null
        private set
    val asked = ArrayList<Pair<String, String>>()
    val seen = SeenTexts()
    /** An answer was sent back because no screen supports it. */
    var answerRejected = false
    /** A summary was sent back because of a number that no screen showed. */
    var summaryRejected = false
    /** How often the model waited for a screen to load. */
    var waits = 0
    /** A buying button was already turned down once. */
    var buyRejected = false
    var sent = false
    /** Being stuck was answered with one more try already. */
    var recovered = false
    private var pastMs = 0L
    private var to: String? = null
    private val names = HashMap<String, MutableSet<String>>()
    /** The chat that was open when the owner spoke ("reply to this"). */
    private val startedIn: String? = if (fresh) SendGuard.openChat(first) else null

    fun shown(s: ScreenSnapshot) {
        seen.add(s)
        names.getOrPut(s.packageName) { HashSet() } += SendGuard.names(s)
    }

    fun took(r: LoopReply) {
        on = true
        steps++
        r.notes?.let { notes = it }
        r.to?.let { to = it }
    }

    fun ownerWords(command: String): String = (listOf(command) + asked.map { it.second }).joinToString("\n")

    fun sendContext(command: String, s: ScreenSnapshot) =
        SendGuard.Context(ownerWords(command), to, startedIn, names[s.packageName].orEmpty(), asked.isNotEmpty())

    /** Waiting for the owner's voice does not count. */
    private fun workedMs(trace: CommandTrace): Long =
        (trace.totalMs() - WAITS.sumOf { trace.stageTotalsNs[it] ?: 0L } / 1e6).toLong() - pastMs

    /** The owner added something: a fresh allowance. */
    fun steered(trace: CommandTrace) {
        steps = 0
        pastMs += workedMs(trace)
        recovered = false; answerRejected = false; buyRejected = false
    }

    fun timeUp(trace: CommandTrace) = on && workedMs(trace) >= maxMs
    fun stepsUp() = on && steps >= MAX_STEPS

    /** Told to the model only when the end is near. */
    fun stepsLeft(trace: CommandTrace): Int? =
        if (!on) null else minOf((MAX_STEPS - steps).toLong(), (maxMs - workedMs(trace)) / STEP_MS + 1).toInt().coerceAtLeast(1).takeIf { it <= WARN_AT }

    /**
     * The same action for the third time on the same screen, or a fourth Back in a row. [LoopGuard]'s rhythm (in, back, in,
     * back) would stop the ordinary way of reading two search results one after the other.
     */
    fun loops(a: Action, screen: ScreenSnapshot, done: List<Pair<ScreenSnapshot, Action>>): LoopGuard.Stop? = when {
        a == Action.Back && done.takeLastWhile { it.second == Action.Back }.size >= MAX_BACKS -> LoopGuard.Stop.TOO_MANY_BACKS
        done.count { it.second == a && it.first.packageName == screen.packageName && ResolverHints.sameContent(it.first, screen) } >= 2 -> LoopGuard.Stop.BACK_LOOP
        else -> null
    }

    /** False: [a] would open an address that could carry what was read in a private app ([AddressGuard]). */
    fun mayOpen(a: Action, screen: ScreenSnapshot, packages: Set<String>, command: String): Boolean {
        if (a !is Action.OpenUrl && !BrowserPolicy.isBrowser(screen.packageName)) return true
        val url = AddressGuard.address(a) ?: return true
        if (packages.all { BrowserPolicy.isBrowser(it) || it.contains("launcher") || it.startsWith("dev.contralto") }) return true
        return AddressGuard.allows(url, seen, ownerWords(command))
    }

    companion object {
        /** Reading three results with two scrolls each takes about 15 steps, mail to calendar form about 20. */
        const val MAX_STEPS = 30
        /** 30 steps of about 4 s for the model and 1-2 s for the phone; nobody waits longer for an answer. */
        const val MAX_MS = 180_000L
        private const val STEP_MS = 6_000L
        private const val WARN_AT = 4
        const val MAX_FEEDBACK = 5
        const val MAX_ASKS = 2
        const val MAX_WAITS = 4
        const val WAIT_MS = 1_500L
        private const val MAX_BACKS = 3
        private val WAITS = listOf("confirm", "ask", "choose")
    }
}
