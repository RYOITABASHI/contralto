package dev.contralto.core.rules

import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode

/**
 * Finds the node to click for a spoken label.
 *
 * Candidates are visible, enabled nodes whose text / contentDescription / hintText matches
 * (exact > prefix > contains). A non-clickable match is redirected to its nearest clickable
 * ancestor. A target with zero-area bounds or lying entirely off screen is unusable (Chrome reports
 * web links as [0,0][0,0]; there is no point to tap) and is reported as [Result.Unusable], never matched.
 * Ties are broken by: clickable, match kind, field (text > description > hint), then nesting and
 * size; anything still tied is reported as ambiguous.
 *
 * Spoken symbols (プラス → "+" / 足し算, see [ScreenAliases]) are tried only when the literal label
 * finds nothing.
 */
class NodeMatcher(private val screen: ScreenSnapshot) {

    sealed interface Result {
        data class Match(val node: UiNode, val explanation: String) : Result
        data class Ambiguous(val candidates: List<UiNode>) : Result
        data object NoMatch : Result
        /** Only zero-area / off-screen nodes matched: nothing can be tapped. */
        data class Unusable(val count: Int) : Result
    }

    private val byId: Map<Int, UiNode> = HashMap<Int, UiNode>(screen.nodes.size * 2).also { m ->
        screen.nodes.forEach { m[it.id] = it }
    }

    private data class Cand(
        val target: UiNode,
        val kind: Int,
        val fieldRank: Int,
        val clickable: Boolean,
        val how: String,
    ) {
        /** Higher is better. */
        val key: Int get() = (if (clickable) 100 else 0) + kind * 10 + fieldRank
    }

    fun find(label: String): Result {
        val r = findKey(matchKey(label), label)
        if (r is Result.Match || r is Result.Ambiguous) return r
        var fallback = r
        // "OKボタン" → "OK", "保存ボタン" → "保存"
        val stripped = label.replace(SUFFIX, "")
        val base = if (stripped != label && stripped.isNotBlank()) stripped else label
        if (base != label) {
            val r2 = findKey(matchKey(base), base)
            if (r2 is Result.Match || r2 is Result.Ambiguous) return r2
            if (r2 is Result.Unusable) fallback = r2
        }
        // Spoken symbol: プラス → "+" / "足し算"
        for (alt in ScreenAliases.candidates(base)) {
            val r3 = findKey(matchKey(alt), "$base→$alt")
            if (r3 is Result.Match) return r3
            if (r3 is Result.Unusable && fallback is Result.NoMatch) fallback = r3
        }
        return fallback
    }

    private fun findKey(q: String, label: String): Result {
        if (q.isEmpty()) return Result.NoMatch
        val best = HashMap<Int, Cand>()
        val unusable = HashSet<Int>()
        for (n in screen.nodes) {
            if (!n.visibleToUser || !n.enabled) continue
            val k = bestField(n, q) ?: continue
            val (kind, field) = k
            val clickTarget = clickableSelfOrAncestor(n)
            val target = clickTarget ?: n
            if (!tappable(target)) { unusable += target.id; continue }
            val c = Cand(
                target = target,
                kind = kind,
                fieldRank = field,
                clickable = clickTarget != null,
                how = "${kindName(kind)} ${fieldName(field)} match on node ${n.id}" +
                    if (target.id != n.id) " -> clickable ancestor ${target.id}" else "",
            )
            val prev = best[target.id]
            if (prev == null || c.key > prev.key) best[target.id] = c
        }
        if (best.isEmpty()) return if (unusable.isEmpty()) Result.NoMatch else Result.Unusable(unusable.size)

        val topKey = best.values.maxOf { it.key }
        var top = best.values.filter { it.key == topKey }
        if (top.size == 1) return Result.Match(top[0].target, top[0].how + " for '$label'")

        // Nested targets (e.g. a row and a widget inside it) → keep the outermost one.
        val ids = top.map { it.target.id }.toSet()
        top = top.filter { c -> !hasAncestorIn(c.target, ids) }
        if (top.size == 1) return Result.Match(top[0].target, top[0].how + " (outermost of nested) for '$label'")

        // Prefer a clearly larger target (≥ 2x the area of every other).
        val sorted = top.sortedByDescending { area(it.target) }
        if (area(sorted[0].target) >= 2L * area(sorted[1].target) && area(sorted[1].target) >= 0) {
            return Result.Match(sorted[0].target, sorted[0].how + " (largest) for '$label'")
        }
        return Result.Ambiguous(sorted.map { it.target })
    }

    /** Best (kind, field) over text / description / hint, or null. */
    private fun bestField(n: UiNode, q: String): Pair<Int, Int>? {
        var bestKind = 0
        var bestField = 0
        fun check(v: String?, field: Int) {
            if (v.isNullOrBlank()) return
            val s = matchKey(v)
            val kind = when {
                s == q -> 3
                s.startsWith(q) && (q.length >= 2 || s.length <= 3) -> 2
                q.length >= 2 && s.contains(q) -> 1
                else -> 0
            }
            if (kind > bestKind || (kind == bestKind && kind > 0 && field > bestField)) {
                bestKind = kind; bestField = field
            }
        }
        check(n.text, 3)
        check(n.contentDescription, 2)
        check(n.hintText, 1)
        return if (bestKind == 0) null else bestKind to bestField
    }

    fun clickableSelfOrAncestor(n: UiNode): UiNode? {
        var cur: UiNode? = n
        var guard = 0
        while (cur != null && guard++ < 64) {
            if (cur.clickable && cur.enabled && cur.visibleToUser) return cur
            cur = if (cur.parentId >= 0) byId[cur.parentId] else null
        }
        return null
    }

    private fun hasAncestorIn(n: UiNode, ids: Set<Int>): Boolean {
        var p = if (n.parentId >= 0) byId[n.parentId] else null
        var guard = 0
        while (p != null && guard++ < 64) {
            if (p.id in ids) return true
            p = if (p.parentId >= 0) byId[p.parentId] else null
        }
        return false
    }

    /** Positive area and at least partly on screen. */
    fun tappable(n: UiNode): Boolean {
        val b = n.bounds
        if (b.width <= 0 || b.height <= 0) return false
        return b.right > 0 && b.bottom > 0 && b.left < screen.screenWidth && b.top < screen.screenHeight
    }

    private fun area(n: UiNode): Long = n.bounds.width.coerceAtLeast(0).toLong() * n.bounds.height.coerceAtLeast(0)

    private companion object {
        val SUFFIX = Regex(
            "(?:ボタン|ぼたん|アイコン|リンク|タブ|メニュー|項目|\\s+button|\\s+icon|\\s+tab|\\s+link|\\s+option|" +
                "按钮|图标|链接|选项卡|标签页|菜单|选项)$",
            RegexOption.IGNORE_CASE,
        )
    }

    private fun kindName(k: Int) = when (k) { 3 -> "exact"; 2 -> "prefix"; else -> "contains" }
    private fun fieldName(f: Int) = when (f) { 3 -> "text"; 2 -> "description"; else -> "hint" }
}
