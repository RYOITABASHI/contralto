package dev.contralto.core.rules

import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot

/**
 * Machine-readable flags carried in [dev.contralto.core.Resolution.NeedsBrain.hint] (the shared contract has
 * only a string). [RuleResolver] appends ` flags=a,b` as the last token; the orchestrator reads them to
 * decide whether a re-snapshot or a bounded scroll-and-retry is worth trying before asking the brain.
 */
object ResolverHints {
    /** The command names an on-screen target that was not found on this snapshot. */
    const val SCREEN_MISS = "screen-miss"
    /** A scrollable container is on screen, so scrolling may reveal the target. */
    const val SCROLLABLE = "scrollable"

    /** Fewer nodes than this (or a lone popup window) looks like a transient state (P0 failure mode 6). */
    const val TRANSIENT_MAX_NODES = 15

    private val FLAGS = Regex(" flags=([a-z,-]+)$")

    fun flags(hint: String): Set<String> =
        FLAGS.find(hint)?.groupValues?.get(1)?.split(',')?.filter { it.isNotEmpty() }?.toSet().orEmpty()

    fun withFlags(hint: String, flags: Collection<String>): String =
        if (flags.isEmpty()) hint else "$hint flags=${flags.joinToString(",")}"

    /** Target not found on screen. */
    fun isScreenMiss(hint: String): Boolean = SCREEN_MISS in flags(hint)

    /** Target not found on screen, but a scrollable container exists. */
    fun scrollMayReveal(hint: String): Boolean = flags(hint).let { SCREEN_MISS in it && SCROLLABLE in it }

    /** A usable scrollable container (visible, positive area). */
    fun hasScrollable(screen: ScreenSnapshot): Boolean =
        screen.nodes.any { it.scrollable && it.visibleToUser && it.bounds.width > 0 && it.bounds.height > 0 }

    /**
     * Distinct vertical scroll areas worth searching, largest first: visible scrollables at least a quarter of
     * the screen tall, minus ones whose centre lies inside an already chosen (larger) area (nested lists).
     * Two-pane screens yield one area per pane.
     */
    fun scrollAreas(screen: ScreenSnapshot): List<Bounds> {
        val minH = screen.screenHeight / 4
        val out = ArrayList<Bounds>()
        screen.nodes.asSequence()
            .filter { it.scrollable && it.visibleToUser }
            // Clipped to the screen first: a list partly off-screen (a sliding panel) put the swipe at x=-178 (2026-12-18).
            .mapNotNull { onScreen(it.bounds, screen.screenWidth, screen.screenHeight) }
            .filter { it.width > 0 && it.height >= minH }
            .sortedByDescending { it.width.toLong() * it.height }
            .forEach { b -> if (out.none { o -> b.centerX in o.left until o.right && b.centerY in o.top until o.bottom }) out += b }
        return out
    }

    /**
     * A finger swipe up inside [area] (reveals content further down): 40% of its height, slow enough not to
     * fling. A fast 60% swipe on the Fold6 Settings list flung past the rows just below the fold, so the
     * item the retry was looking for never appeared on any snapshot.
     */
    fun swipeUpIn(area: Bounds): dev.contralto.core.Action.Swipe {
        val dy = (area.height * 0.2).toInt()
        return dev.contralto.core.Action.Swipe(area.centerX, area.centerY + dy, area.centerX, area.centerY - dy, 600)
    }

    /** [b] clipped to a [w]x[h] screen; null when nothing of it is on screen (no size known: [b] as is). */
    fun onScreen(b: Bounds, w: Int, h: Int): Bounds? {
        if (w <= 0 || h <= 0) return b
        val l = maxOf(b.left, 0); val t = maxOf(b.top, 0); val r = minOf(b.right, w); val btm = minOf(b.bottom, h)
        return if (l < r && t < btm) Bounds(l, t, r, btm) else null
    }

    /** Inset for a point moved back on screen: clear of the edge-swipe zones (Back at the sides, shade / Home). */
    const val EDGE_X = 0.06
    const val EDGE_Y = 0.08
    /** Shorter than this after clamping: no swipe at all (it would be a tap or nothing). */
    const val MIN_TRAVEL = 48

    /**
     * A swipe with every point on a [w]x[h] screen. Points already on screen are kept exactly (a deliberate edge swipe
     * by the brain stays one); a point off screen is moved inside, clear of the system edge-gesture zones. Null when
     * the swipe is then too short, or both points are beyond the same edge (skipped, never moved onto something else).
     * Used for the resolver's scrolls and the brain's swipes alike, in the executors.
     */
    fun clampSwipe(a: dev.contralto.core.Action.Swipe, w: Int, h: Int): dev.contralto.core.Action.Swipe? {
        if (w <= 0 || h <= 0) return a
        fun on(x: Int, y: Int) = x in 0 until w && y in 0 until h
        if (on(a.x1, a.y1) && on(a.x2, a.y2)) return a
        // Both ends beyond the same edge: the target is not on screen; moving it inside would swipe something else.
        val sameSideOff = (a.x1 < 0 && a.x2 < 0) || (a.x1 >= w && a.x2 >= w) || (a.y1 < 0 && a.y2 < 0) || (a.y1 >= h && a.y2 >= h)
        if (sameSideOff) return null
        val ex = (w * EDGE_X).toInt(); val ey = (h * EDGE_Y).toInt()
        fun cx(x: Int) = if (x in 0 until w) x else x.coerceIn(ex, w - 1 - ex)
        fun cy(y: Int) = if (y in 0 until h) y else y.coerceIn(ey, h - 1 - ey)
        val c = a.copy(x1 = cx(a.x1), y1 = cy(a.y1), x2 = cx(a.x2), y2 = cy(a.y2))
        val dx = (c.x2 - c.x1).toDouble(); val dy = (c.y2 - c.y1).toDouble()
        return c.takeIf { kotlin.math.hypot(dx, dy) >= MIN_TRAVEL }
    }

    /** Same visible text and layout: a scroll did not move anything (end of the list). */
    fun sameContent(a: ScreenSnapshot, b: ScreenSnapshot): Boolean {
        if (a.packageName != b.packageName || a.nodes.size != b.nodes.size) return false
        for (i in a.nodes.indices) {
            val x = a.nodes[i]; val y = b.nodes[i]
            if (x.text != y.text || x.contentDescription != y.contentDescription || x.bounds != y.bounds) return false
        }
        return Look.same(a.look, b.look)
    }

    /** Every switch, tick and chip is as it was. For two screens with the [sameContent]: they change without a change of text. */
    fun sameChecks(a: ScreenSnapshot, b: ScreenSnapshot): Boolean = a.nodes.map { it.checked } == b.nodes.map { it.checked }

    /** Very few nodes, no package (no active window), or only a popup window: worth one re-snapshot. */
    fun looksTransient(screen: ScreenSnapshot): Boolean {
        if (screen.secure) return false
        if (screen.packageName.isEmpty() || screen.nodes.size < TRANSIENT_MAX_NODES) return true
        val root = screen.nodes.firstOrNull { it.parentId < 0 } ?: return true
        return root.className?.contains("Popup", ignoreCase = true) == true
    }
}
