package dev.contralto.app

import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import java.util.concurrent.ConcurrentHashMap

/**
 * Flattens accessibility trees into a [ScreenSnapshot] (pre-order, ids = pre-order index). Several
 * roots (side-by-side panes) are flattened one after another, each with parentId -1.
 * Only nodes visible to the user are included (roots are always included).
 */
object Snapshotter {
    const val MAX_NODES = 2000

    class Result(val snapshot: ScreenSnapshot, val nodes: List<AccessibilityNodeInfo>)

    fun capture(
        root: AccessibilityNodeInfo,
        packageName: String,
        activityName: String?,
        screenWidth: Int,
        screenHeight: Int,
    ): Result = capture(listOf(root), packageName, activityName, screenWidth, screenHeight)

    fun capture(
        roots: List<AccessibilityNodeInfo>,
        packageName: String,
        activityName: String?,
        screenWidth: Int,
        screenHeight: Int,
    ): Result {
        val infos = ArrayList<AccessibilityNodeInfo>(256)
        val out = ArrayList<UiNode>(256)
        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        for (root in roots.asReversed()) stack.addLast(root to -1)
        val r = Rect()
        while (stack.isNotEmpty() && out.size < MAX_NODES) {
            val (n, parent) = stack.removeLast()
            // Skip nodes the user cannot see, with their subtrees (e.g. off-screen web content in
            // Chrome: ~90% of nodes). Saves the binder round trips for their children too.
            if (parent != -1 && !n.isVisibleToUser) continue
            val id = out.size
            n.getBoundsInScreen(r)
            @Suppress("DEPRECATION")
            out += UiNode(
                id = id,
                parentId = parent,
                text = n.text?.toString()?.takeIf { it.isNotEmpty() },
                contentDescription = n.contentDescription?.toString()?.takeIf { it.isNotEmpty() },
                hintText = n.hintText?.toString()?.takeIf { it.isNotEmpty() },
                resourceId = n.viewIdResourceName,
                className = n.className?.toString(),
                bounds = Bounds(r.left, r.top, r.right, r.bottom),
                clickable = n.isClickable,
                longClickable = n.isLongClickable,
                editable = n.isEditable,
                scrollable = n.isScrollable,
                checked = if (n.isCheckable) n.isChecked else null,
                enabled = n.isEnabled,
                visibleToUser = n.isVisibleToUser,
                drawing = n.drawingOrder,
            )
            infos += n
            // push children in reverse so they pop in order (pre-order)
            for (i in n.childCount - 1 downTo 0) {
                val c = runCatching { n.getChild(i) }.getOrNull() ?: continue
                stack.addLast(c to id)
            }
        }
        // Nodes left on the stack (over MAX_NODES) are simply dropped; since API 33 recycle() is a
        // no-op and the GC reclaims AccessibilityNodeInfo, so there is nothing to leak.
        return Result(
            ScreenSnapshot(
                packageName = packageName,
                activityName = activityName,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                nodes = out,
                secure = false,
                capturedAtMs = System.currentTimeMillis(),
            ),
            infos,
        )
    }
}

/**
 * Maps accessibility windows to the Activity shown in them, from TYPE_WINDOW_STATE_CHANGED class names
 * (dialogs / popups / fragments also fire that event, so class names are verified once with [isActivity]).
 *
 * Keyed by **window id**, not only by package: unfolded, Samsung Settings is two-pane (activity embedding),
 * each pane is its own window and rootInActiveWindow returns just the focused pane. "Last activity of the
 * package" was then stale after Back (the pane coming back to front fires no new state change), so the
 * connections pane was labelled `SubSettings` and recipes were recorded against / looked up with the wrong
 * screen signature. [activityFor] prefers the window's own activity and falls back to the package's last one.
 */
class ActivityTracker(private val isActivity: (pkg: String, cls: String) -> Boolean) {
    constructor(pm: PackageManager) : this({ pkg, cls ->
        try { pm.getActivityInfo(ComponentName(pkg, cls), 0); true } catch (_: Exception) { false }
    })

    private val verified = ConcurrentHashMap<String, Boolean>()
    private val lastByPackage = ConcurrentHashMap<String, String>()
    private val byWindow = ConcurrentHashMap<Int, Pair<String, String>>()

    fun onWindowStateChanged(pkg: String, cls: String, windowId: Int = -1) {
        val act = verified.getOrPut("$pkg/$cls") { isActivity(pkg, cls) }
        if (!act) return
        lastByPackage[pkg] = cls
        if (windowId >= 0) {
            byWindow[windowId] = pkg to cls
            if (byWindow.size > MAX_WINDOWS) byWindow.keys.sorted().take(byWindow.size - MAX_WINDOWS).forEach { byWindow.remove(it) }
        }
    }

    /** Activity shown in [windowId] if known for [pkg], else the last activity seen for [pkg]. */
    fun activityFor(pkg: String, windowId: Int = -1): String? =
        byWindow[windowId]?.takeIf { it.first == pkg }?.second ?: lastByPackage[pkg]

    private companion object { const val MAX_WINDOWS = 64 }
}
