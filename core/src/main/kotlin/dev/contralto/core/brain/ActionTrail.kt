package dev.contralto.core.brain

import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.cache.ScreenSignature
import dev.contralto.core.rules.ResolverHints

/**
 * Where the actions of one brain loop led, for [dev.contralto.core.BrainRequest.historyResults]: "nothing changed",
 * `"Images" is now on`, `page "Display"`, `page "Settings", seen at step 1`. Computed from the snapshots only. Titles and labels are text of the
 * screen (untrusted, and maybe private): clipped, quoted, and never logged.
 */
class ActionTrail {
    private val results = ArrayList<String>()
    /** Page → the 1-based history step that first showed it (0: where the loop started). */
    private val seen = HashMap<String, Int>()
    private var pending: Pair<Int, ScreenSnapshot>? = null

    /** The action at [index] of the history was executed on [before]; the next [arrived] tells where it led. */
    fun ran(index: Int, before: ScreenSnapshot) { pending = index to before }

    /** The screen the model is about to be asked about. */
    fun arrived(now: ScreenSnapshot) {
        val title = title(now)
        val key = ScreenSignature.of(now) + "|" + title
        val p = pending
        pending = null
        if (p == null) { seen.putIfAbsent(key, 0); return }
        val (index, before) = p
        val name = if (title.isEmpty()) "a page without a title" else "page \"$title\""
        val at = seen[key]
        while (results.size <= index) results += ""
        results[index] = when {
            ResolverHints.sameContent(before, now) -> flips(before, now) ?: "nothing changed"
            key == ScreenSignature.of(before) + "|" + title(before) -> "still $name"
            at == 0 -> "$name, where you started"
            at != null -> "$name, seen at step $at"
            else -> name
        }
        seen.putIfAbsent(key, index + 1)
    }

    fun results(): List<String> = results.toList()

    companion object {
        const val MAX_TITLE = 24
        private const val MAX_FLIPS = 2
        private val TITLE_IDS = setOf("collapsing_appbar_extended_title", "action_bar_title", "toolbar_title")
        private val BAR_IDS = setOf("action_bar", "toolbar")
        private val NOT_PLAIN = Regex("[\\u0000-\\u001f\\u007f-\\u009f\\u200b-\\u200f\\u2028-\\u202e\"\\\\`\\{\\}<>]+")

        /** The page's title: the text in its app bar; with two panes the right one (the detail page). "" when there is none. */
        fun title(s: ScreenSnapshot): String {
            val byId = s.nodes.associateBy { it.id }
            fun inBar(n: UiNode): Boolean {
                var p = byId[n.parentId]
                var guard = 0
                while (p != null && guard++ < 6) {
                    if (suffix(p) in BAR_IDS) return true
                    p = byId[p.parentId]
                }
                return false
            }
            return s.nodes.filter { n ->
                n.visibleToUser && !n.text.isNullOrBlank() && !n.clickable && !n.editable && (suffix(n) in TITLE_IDS || inBar(n))
            }.maxWithOrNull(compareBy<UiNode> { it.bounds.left >= s.screenWidth / 3 }.thenBy { -it.bounds.top }.thenBy { -it.bounds.left })
                ?.let { plain(it.text!!) }.orEmpty()
        }

        /** What was switched between two screens of the same content, or null: the text alone would say "nothing changed". */
        private fun flips(before: ScreenSnapshot, now: ScreenSnapshot): String? {
            val changed = now.nodes.indices.filter { now.nodes[it].checked != null && now.nodes[it].checked != before.nodes[it].checked }
            if (changed.isEmpty()) return null
            // What is on now says more: choosing a radio button also puts another one off.
            val told = changed.map { now.nodes[it] }.sortedByDescending { it.checked == true }.take(MAX_FLIPS)
                .joinToString(", ") { n -> (label(n, now)?.let { "\"$it\"" } ?: "a control without a label") + if (n.checked == true) " is now on" else " is now off" }
            return if (changed.size > MAX_FLIPS) "$told, and ${changed.size - MAX_FLIPS} more" else told
        }

        /** Its own label, else that of the clickable row it stands in; a list or a pane would name another row. */
        private fun label(n: UiNode, s: ScreenSnapshot): String? {
            fun own(x: UiNode) = (x.text ?: x.contentDescription)?.let(::plain)?.takeIf { it.isNotEmpty() }
            own(n)?.let { return it }
            val byId = s.nodes.associateBy { it.id }
            fun up(x: UiNode) = generateSequence(byId[x.parentId]) { byId[it.parentId] }.take(64)
            val row = up(n).firstOrNull { it.clickable } ?: return null
            return own(row) ?: s.nodes.firstOrNull { x -> x.visibleToUser && own(x) != null && up(x).any { it.id == row.id } }?.let(::own)
        }

        private fun suffix(n: UiNode) = n.resourceId?.substringAfterLast('/')

        private fun plain(t: String): String = t.replace(NOT_PLAIN, " ").replace(Regex("\\s+"), " ").trim()
            .let { if (it.length > MAX_TITLE) it.take(MAX_TITLE) + "…" else it }
    }
}
