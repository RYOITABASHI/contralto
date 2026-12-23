package dev.contralto.core.rules

import dev.contralto.core.ScreenSnapshot

/**
 * Grounds a value the brain says it read ("remember") in the screen it was looking at. The model sometimes copies a
 * string with one character wrong (on the device: 7 of 8 characters of a model name right, the exact string in the
 * node text). If exactly one on-screen string is within one edit of the value, the on-screen string is used instead.
 * Never invents text: the result is either the brain's value or a string present on the screen.
 */
object ValueGrounding {
    enum class How { EXACT, SNAPPED, UNVERIFIED, UNMATCHED, TOO_SHORT }

    data class Result(val value: String, val how: How) {
        /** True when the value is not known to be on the screen (the read-back says so). */
        val unverified: Boolean get() = how == How.UNVERIFIED || how == How.UNMATCHED
    }

    /** Below this length one edit is too much of the value (「17」→「18」): such values are only checked, never changed. */
    const val MIN_SNAP_LENGTH = 4
    private const val MAX_SPAN_TOKENS = 4

    /**
     * [preferNodeIds]: nodes the brain was reading, if known; a candidate from one of them wins a tie.
     */
    fun ground(value: String, screen: ScreenSnapshot, preferNodeIds: Set<Int> = emptySet()): Result {
        val v = value.trim()
        if (v.isEmpty()) return Result(value, How.UNMATCHED)
        val texts = screen.nodes.flatMap { n ->
            listOfNotNull(n.text, n.contentDescription).filter { it.isNotBlank() }.map { n.id to it }
        }
        val contained = texts.any { (_, t) -> t.contains(v) }
        if (v.length < MIN_SNAP_LENGTH) return Result(v, if (contained) How.EXACT else How.TOO_SHORT)

        // Candidate strings: runs of whole whitespace-separated tokens of a node text, of about the value's length.
        val found = LinkedHashMap<String, MutableSet<Int>>()
        for ((id, t) in texts) {
            val tokens = t.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            for (i in tokens.indices) {
                val sb = StringBuilder()
                for (j in i until minOf(tokens.size, i + MAX_SPAN_TOKENS)) {
                    if (j > i) sb.append(' ')
                    sb.append(tokens[j])
                    val c = sb.toString()
                    if (c.length > v.length + 1) break
                    if (c == v) return Result(v, How.EXACT) // whole tokens, as shown
                    if (c.length >= v.length - 1 && withinOneEdit(v, c)) found.getOrPut(c) { HashSet() } += id
                }
            }
        }
        return when {
            // A part of a token (a value with a character dropped is also a substring) only counts when nothing on
            // screen is one edit away.
            found.isEmpty() -> Result(v, if (contained) How.EXACT else How.UNMATCHED)
            found.size == 1 -> Result(found.keys.first(), How.SNAPPED)
            else -> {
                val preferred = found.filterValues { ids -> ids.any { it in preferNodeIds } }
                if (preferred.size == 1) Result(preferred.keys.first(), How.SNAPPED) else Result(v, How.UNVERIFIED)
            }
        }
    }

    /** Levenshtein distance ≤ 1 (one substitution, insertion or deletion), exact equality excluded by the caller. */
    internal fun withinOneEdit(a: String, b: String): Boolean {
        if (a == b) return true
        val (s, l) = if (a.length <= b.length) a to b else b to a
        if (l.length - s.length > 1) return false
        var i = 0
        while (i < s.length && s[i] == l[i]) i++
        return if (s.length == l.length) s.substring(i + 1) == l.substring(i + 1) else s.substring(i) == l.substring(i + 1)
    }
}
