package dev.contralto.core.safety

import dev.contralto.core.Action
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.rules.ResolverHints

/**
 * Whether a "done" can be true, for a model that gives no evidence of its own ([ClaimCheck.done] checks the others). Only
 * what the screens contradict or never showed counts against it; it does not prove that the right thing was done.
 */
object DoneCheck {
    /**
     * Why the "done" does not count, as a note for the model (30 characters are shown), or null.
     * [ran]: what was executed, each with the screen it was executed on. [now]: the screen after all of it.
     */
    fun why(command: String, ran: List<Pair<ScreenSnapshot, Action>>, lastFailed: Boolean, now: ScreenSnapshot): String? {
        if (lastFailed) return "NOT DONE: last action failed"
        // Nothing readable (a game, a video): it cannot be judged from texts.
        if (now.nodes.none { !it.text.isNullOrBlank() || !it.contentDescription.isNullOrBlank() }) return null
        if (ran.isEmpty()) return if (names(command, now)) null else "NOT DONE: no action was run"
        val last = ran.last().second
        if (last is Action.TypeText && !last.submit && last.text.isNotBlank() && !shows(last.text, now)) return "NOT DONE: typed text not seen"
        if (ran.all { ResolverHints.sameContent(it.first, now) && sameState(it.first, now) }) return "NOT DONE: nothing changed yet"
        return null
    }

    private fun shows(text: String, s: ScreenSnapshot): Boolean {
        val k = ClaimCheck.key(text)
        // A password field shows dots.
        return k.isEmpty() || SeenTexts.labels(s).any { ClaimCheck.key(it).contains(k) } || s.nodes.any { it.editable && it.text?.all { c -> c == '•' } == true }
    }

    /** The command names something that stands on this screen: it may have been there already. */
    private fun names(command: String, s: ScreenSnapshot): Boolean {
        val c = ClaimCheck.key(command)
        return SeenTexts.labels(s).map(ClaimCheck::key).any { it.length >= ClaimCheck.MIN_QUOTE && c.contains(it) }
    }

    /** Switches and selections change without a change of text. */
    private fun sameState(a: ScreenSnapshot, b: ScreenSnapshot): Boolean =
        a.activityName == b.activityName && a.nodes.map { it.checked } == b.nodes.map { it.checked }
}
