package dev.contralto.core.rules

import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode

/**
 * Buttons hidden behind another button. Files keeps its toolbar under the bar of a selection: "More options" is listed twice
 * and the hidden one opens another menu, and "Search" lies exactly behind "Delete", so a finger meant for the one touches the
 * other (virtual phone, 12-24). They are not shown to a model, not pressed, and not what a safety check judges a point by.
 * Only what the drawing order proves counts; two buttons whose order is not known both stay.
 */
object Covered {
    /** How much of the larger one two buttons of the same name share. */
    private const val SAME_PLACE = 0.8
    /** How much of a button another one hides, and how much larger that one may be: a button, not a sheet or a clickable page. */
    private const val HIDDEN = 0.9
    private const val MAX_TIMES = 3

    /** Ids of the hidden buttons and of what is inside them. */
    fun of(screen: ScreenSnapshot): Set<Int> {
        val buttons = screen.nodes.filter { it.visibleToUser && it.clickable && size(it.bounds) > 0 }
        if (buttons.size < 2) return emptySet()
        val byId = screen.nodes.associateBy { it.id }
        val children by lazy { screen.nodes.groupBy { it.parentId } }
        fun inside(n: UiNode): Sequence<UiNode> = children[n.id].orEmpty().asSequence().flatMap { sequenceOf(it) + inside(it) }
        val out = HashSet<Int>()
        for (back in buttons) for (front in buttons) {
            if (back === front || back.id in out) continue
            val shared = shared(back.bounds, front.bounds)
            if (shared == 0L) continue
            val b = size(back.bounds); val f = size(front.bounds)
            val twin = shared >= SAME_PLACE * maxOf(b, f) && label(back).isNotEmpty() && label(back) == label(front)
            val under = shared >= HIDDEN * b && f <= MAX_TIMES * b
            if (!(twin || under) || !over(front, back, byId)) continue
            // A button without any words over one that has some: then the words belong to both, and they are needed.
            if (label(front).isEmpty() && inside(front).none { it.visibleToUser && label(it).isNotEmpty() }) continue
            out += back.id; inside(back).forEach { out += it.id }
        }
        return out
    }

    /** What a finger at this point meets: the smallest node of [among] there, never a hidden one. */
    fun hit(screen: ScreenSnapshot, x: Int, y: Int, among: (UiNode) -> Boolean = { true }): UiNode? {
        val there = screen.nodes.filter { it.visibleToUser && among(it) && x >= it.bounds.left && x < it.bounds.right && y >= it.bounds.top && y < it.bounds.bottom }
        if (there.size < 2) return there.firstOrNull()
        val hidden = of(screen)
        return there.filter { it.id !in hidden }.minByOrNull { size(it.bounds) }
    }

    private fun label(n: UiNode) = (n.text?.takeIf { it.isNotBlank() } ?: n.contentDescription).orEmpty().trim()
    private fun size(x: Bounds) = x.width.toLong() * x.height

    private fun shared(a: Bounds, b: Bounds): Long {
        val w = minOf(a.right, b.right) - maxOf(a.left, b.left); val h = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        return if (w > 0 && h > 0) w.toLong() * h else 0
    }

    /** [a] is drawn over [b], judged where their branches part. False for parent and child, other windows, or an unknown order. */
    private fun over(a: UiNode, b: UiNode, byId: Map<Int, UiNode>): Boolean {
        fun path(n: UiNode) = generateSequence(n) { byId[it.parentId] }.take(128).toList().asReversed()
        val p = path(a); val q = path(b)
        val at = p.indices.firstOrNull { it >= q.size || p[it].id != q[it].id } ?: return false
        return at > 0 && at < q.size && p[at].drawing > q[at].drawing
    }
}
