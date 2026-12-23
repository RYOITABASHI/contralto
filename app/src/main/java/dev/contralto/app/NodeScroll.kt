package dev.contralto.app

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import dev.contralto.core.Bounds
import dev.contralto.core.Direction
import dev.contralto.core.rules.ScrollOrder
import kotlinx.coroutines.delay

/** Scrolls through accessibility actions, checking that something moved ([ScrollOrder]). Used by both executors. */
object NodeScroll {
    /** [done]: an action was accepted. [area]: the first choice's bounds, for the finger-swipe fallback (null = no scrollable). */
    class Result(val done: Boolean, val how: String, val area: Rect?)

    suspend fun run(nodes: List<AccessibilityNodeInfo>, dir: Direction): Result {
        val scrollables = nodes.filter { it.isScrollable && it.isVisibleToUser }
        val areas = scrollables.map {
            val r = Rect().also(it::getBoundsInScreen)
            ScrollOrder.Area(Bounds(r.left, r.top, r.right, r.bottom), it.className?.toString())
        }
        val order = ScrollOrder.order(areas, vertical = dir == Direction.DOWN || dir == Direction.UP)
        if (order.isEmpty()) return Result(false, "", null)
        var accepted: String? = null
        for (i in order) {
            val n = scrollables[i]
            val before = look(n)
            val how = perform(n, dir) ?: continue
            // The last choice needs no check: the caller compares the screens.
            if (i == order.last() || moved(n, before)) return Result(true, how, null)
            accepted = how
        }
        if (accepted != null) return Result(true, accepted, null) // everything is at its end
        return Result(false, "", Rect().also(scrollables[order.first()]::getBoundsInScreen))
    }

    private fun perform(n: AccessibilityNodeInfo, dir: Direction): String? {
        val directional = when (dir) {
            Direction.DOWN -> AccessibilityAction.ACTION_SCROLL_DOWN
            Direction.UP -> AccessibilityAction.ACTION_SCROLL_UP
            Direction.LEFT -> AccessibilityAction.ACTION_SCROLL_LEFT
            Direction.RIGHT -> AccessibilityAction.ACTION_SCROLL_RIGHT
        }
        if (n.actionList.any { it.id == directional.id } && n.performAction(directional.id)) return "scroll(directional)"
        val fb = if (dir == Direction.DOWN || dir == Direction.RIGHT)
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        return if (n.performAction(fb)) "scroll(fwd/back)" else null
    }

    private suspend fun moved(n: AccessibilityNodeInfo, before: List<Any?>): Boolean {
        repeat(MOVE_CHECKS) {
            delay(MOVE_CHECK_MS)
            n.refresh()
            if (look(n) != before) return true
        }
        return false
    }

    /** Where the first rows are: identity and position only, nothing is read from them. */
    private fun look(n: AccessibilityNodeInfo): List<Any?> = (0 until minOf(n.childCount, MAX_ROWS)).map { i ->
        n.getChild(i)?.let { c -> Rect().also(c::getBoundsInScreen) to c.hashCode() }
    }

    private const val MAX_ROWS = 8
    private const val MOVE_CHECKS = 5
    private const val MOVE_CHECK_MS = 80L
}
