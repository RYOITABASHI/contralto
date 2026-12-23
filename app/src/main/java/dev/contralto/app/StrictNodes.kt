package dev.contralto.app

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import dev.contralto.core.Bounds
import dev.contralto.core.ask.Scrolled
import dev.contralto.core.ask.Target
import dev.contralto.core.mode.Panes

/**
 * Accessibility actions for the read-only questions about mail and calendar, used by both executors. Stricter than the
 * ones of ordinary commands: the live view must still be exactly the one that was read (lists recycle their views), no
 * other window may cover it, and there is no tap or swipe on coordinates. When in doubt nothing is done.
 */
object StrictNodes {
    /** The live view of [t] among [nodes] (the latest snapshot's), or null when it is not certainly the same one. */
    fun live(svc: AccessibilityService, nodes: List<AccessibilityNodeInfo>, t: Target): AccessibilityNodeInfo? {
        val n = nodes.getOrNull(t.nodeId) ?: return null
        if (!n.refresh() || !n.isVisibleToUser || !n.isEnabled) return null
        val labels = ArrayList<String>()
        if (!labels(n, labels, 0) || !t.matches(n.className?.toString(), n.viewIdResourceName, labels)) return null
        return n.takeIf { !covered(svc, it) }
    }

    fun click(svc: AccessibilityService, nodes: List<AccessibilityNodeInfo>, t: Target): Boolean {
        val n = live(svc, nodes, t) ?: return false
        return n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    /** The same walk as [Snapshotter]: pre-order, without views that cannot be seen. False when a view is gone. */
    private fun labels(n: AccessibilityNodeInfo, out: ArrayList<String>, depth: Int): Boolean {
        if (depth > MAX_DEPTH || out.size > MAX_LABELS) return false
        out += Target.texts(n.text, n.contentDescription)
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            if (!c.refresh()) return false
            if (c.isVisibleToUser && !labels(c, out, depth + 1)) return false
        }
        return true
    }

    /** Is the middle of [n] under another window? Contralto's own captions take no touches; a keyboard does not change what an action hits. */
    private fun covered(svc: AccessibilityService, n: AccessibilityNodeInfo): Boolean {
        val all = runCatching { svc.windowsOnAllDisplays }.getOrNull() ?: return true
        val windows = (0 until all.size()).map { all.valueAt(it) }.firstOrNull { ws -> ws.any { it.id == n.windowId } } ?: return true
        val mine = windows.first { it.id == n.windowId }
        val b = bounds { n.getBoundsInScreen(it) }
        return windows.any { w ->
            w.layer > mine.layer && w.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
                Panes.covered(b, bounds { w.getBoundsInScreen(it) }) && runCatching { w.root?.packageName?.toString() }.getOrNull() != svc.packageName
        }
    }

    private inline fun bounds(read: (Rect) -> Unit): Bounds = Rect().also(read).let { Bounds(it.left, it.top, it.right, it.bottom) }

    /**
     * One page through the accessibility action of exactly [area]; the caller tries the views around it. Views offer the
     * action only while there is more, so [Scrolled.END] needs a readable view that scrolls up and down and does not
     * offer it. [Scrolled.MOVED] is what the view says; whether the text moved is for the caller to see.
     */
    fun scroll(svc: AccessibilityService, nodes: List<AccessibilityNodeInfo>, area: Target, down: Boolean): Scrolled {
        val n = nodes.getOrNull(area.nodeId) ?: return Scrolled.FAILED
        if (!n.refresh() || n.className?.toString() != area.className || n.viewIdResourceName != area.viewId || covered(svc, n)) return Scrolled.FAILED
        if (SIDEWAYS.any { n.className?.contains(it) == true }) return Scrolled.FAILED
        val offered = n.actionList.map { it.id }.toSet()
        val sideways = AccessibilityAction.ACTION_SCROLL_LEFT.id in offered || AccessibilityAction.ACTION_SCROLL_RIGHT.id in offered
        val ahead = listOf(if (down) AccessibilityAction.ACTION_SCROLL_DOWN.id else AccessibilityAction.ACTION_SCROLL_UP.id) +
            if (sideways) emptyList() else listOf(if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        val action = ahead.firstOrNull { it in offered }
        if (action != null) return if (n.performAction(action)) Scrolled.MOVED else Scrolled.FAILED
        // It says that it scrolls, but not how: not known to be at its end.
        return if (n.isScrollable && offered.none { it in VERTICAL }) Scrolled.FAILED else Scrolled.END
    }

    private val SIDEWAYS = listOf("ViewPager", "HorizontalScrollView")
    private val VERTICAL = setOf(
        AccessibilityAction.ACTION_SCROLL_DOWN.id, AccessibilityAction.ACTION_SCROLL_UP.id,
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
    )
    private const val MAX_DEPTH = 64
    private const val MAX_LABELS = 400
}
