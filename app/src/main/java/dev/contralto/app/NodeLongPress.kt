package dev.contralto.app

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * A long press through the element's own accessibility action. An injected finger is not held for a finger everywhere: the
 * system's file manager ignored every one (virtual phone, 2026-12-24). It takes the element the safety checks looked at: the
 * innermost one under the point, or the nearest one around it that can be pressed. Places where the point itself matters
 * (a map, a page, a text) are left to the finger.
 */
internal object NodeLongPress {
    fun run(nodes: List<AccessibilityNodeInfo>, x: Int, y: Int, screenArea: Long, covered: Set<Int>): Boolean {
        val r = Rect()
        fun area(n: AccessibilityNodeInfo): Long { n.getBoundsInScreen(r); return r.width().toLong() * r.height() }
        // The last of the smallest is the innermost one: nodes are listed from the outside in.
        var n: AccessibilityNodeInfo? = nodes.filterIndexed { id, n -> id !in covered && n.isVisibleToUser && r.also(n::getBoundsInScreen).contains(x, y) }.reversed().minByOrNull(::area)
        var depth = 0
        while (n != null && depth++ < MAX_DEPTH) {
            if (n.isEditable || n.className?.contains("WebView") == true || area(n) > screenArea / 3) return false
            if (AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK in n.actionList) return n.refresh() && n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
            if (n.isClickable) return false
            n = n.parent
        }
        return false
    }

    private const val MAX_DEPTH = 6
}
