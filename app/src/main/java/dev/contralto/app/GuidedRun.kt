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
internal class GuidedRun(val cmdId: Long, private val first: ScreenSnapshot, fresh: Boolean, private val maxMs: Long) {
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
    /** Whose windows are shown was known at the last look. If a full wait did not help, the next ones are short. */
    var windowsKnown = true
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
    var startedIn: String? = if (fresh) SendGuard.openChat(first) else null
        private set
    /** The same app is in front and nothing but text was put in: the chat on the screen is still the one the owner spoke in. */
    private var stayed = fresh

    /** [a] was tried, whether it worked or not. */
    fun did(a: Action) {
        if (a !is Action.TypeText || a.submit) stayed = false
    }

    fun shown(s: ScreenSnapshot) {
        if (s.packageName != first.packageName) stayed = false
        // The first look can miss the title of a chat that is just being drawn. One that was read is never replaced.
        if (stayed && startedIn == null) startedIn = SendGuard.openChat(s)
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
     * The same action for the third time on the same screen without any effect, or a fourth Back in a row. [LoopGuard]'s rhythm (in, back, in,
     * back) would stop the ordinary way of reading two search results one after the other.
     */
    fun loops(a: Action, screen: ScreenSnapshot, done: List<Pair<ScreenSnapshot, Action>>): LoopGuard.Stop? = when {
        a == Action.Back && done.takeLastWhile { it.second == Action.Back }.size >= MAX_BACKS -> LoopGuard.Stop.TOO_MANY_BACKS
        else -> {
            // A press that led somewhere is not a loop by itself: "DELETE" for the third entry, "Next" for the fifth time.
            val same = done.indices.filter { i -> done[i].second == a && ResolverHints.sameContent(done[i].first, screen) }
            if (same.count { !led(it, screen, done) } >= 2 || same.size >= MAX_ROUNDS) LoopGuard.Stop.BACK_LOOP else null
        }
    }

    private fun led(i: Int, now: ScreenSnapshot, done: List<Pair<ScreenSnapshot, Action>>) =
        !ResolverHints.sameContent(done[i].first, done.getOrNull(i + 1)?.first ?: now)

    /**
     * This very button changed the screen before, and only the last press seems to have done nothing: it may have shown the
     * same number twice. One more press is allowed; a button that never did anything is not pressed again.
     */
    fun worksUsually(a: Action, screen: ScreenSnapshot, done: List<Pair<ScreenSnapshot, Action>>): Boolean {
        if (!on || a !is Action.ClickNode) return false
        fun key(s: ScreenSnapshot) = s.nodes.firstOrNull { it.id == a.nodeId }?.let { n -> listOf(s.packageName, n.resourceId, n.className, n.bounds, n.text) }
        val k = key(screen) ?: return false
        return done.indices.any { i -> done[i].second == a && key(done[i].first) == k && led(i, screen, done) }
    }

    /** False: [a] would open an address that could carry what was read in a private app ([AddressGuard]). */
    fun mayOpen(a: Action, screen: ScreenSnapshot, packages: Set<String>, command: String): Boolean {
        if (a !is Action.OpenUrl && !BrowserPolicy.isBrowser(screen.packageName)) return true
        val url = AddressGuard.address(a) ?: return true
        if (packages.all { BrowserPolicy.isBrowser(it) || it.contains("launcher") || it.startsWith("dev.contralto") }) return true
        return AddressGuard.allows(url, seen, ownerWords(command))
    }

    companion object {
        /** The same press from the same screen, even if it always leads somewhere (in, back, in, back). */
        const val MAX_ROUNDS = 8
        /** Reading three results takes about 15 steps, mail to calendar form about 20, filling three long forms from a text 50. */
        const val MAX_STEPS = 60
        /** 60 steps of about 4 s for the model and 1-2 s for the phone, with some room. The owner can stop it at any time. */
        const val MAX_MS = 480_000L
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
