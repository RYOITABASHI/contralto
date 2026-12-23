package dev.contralto.core.rules

import dev.contralto.core.AppEntry

/**
 * Matches a spoken app name against the installed apps.
 * Ranking: exact > prefix > contains, and the app's own label / user aliases beat built-in aliases
 * ([AppAliases], keyed by package).
 */
object AppMatcher {

    sealed interface Result {
        /** [exact]: the whole label / alias was said, not a part of it. */
        data class Match(val app: AppEntry, val explanation: String, val exact: Boolean = false) : Result
        data class Ambiguous(val candidates: List<AppEntry>, val exact: Boolean = false) : Result
        data object NoMatch : Result
    }

    private val APP_SUFFIX = Regex("(?:アプリ|あぷり|\\s+app|\\s+application|应用程序|应用)$", RegexOption.IGNORE_CASE)

    private const val EXACT = 3
    private const val PREFIX = 2
    private const val CONTAINS = 1

    /**
     * @return the single best app, [Result.Ambiguous] when several apps tie, or [Result.NoMatch].
     */
    fun match(spoken: String, apps: List<AppEntry>): Result {
        val q = matchKey(spoken.trim().replace(APP_SUFFIX, "")).ifEmpty { matchKey(spoken) }
        if (q.isEmpty() || apps.isEmpty()) return Result.NoMatch

        // score = kind * 2 + (1 if own label/alias else 0)
        var best = 0
        val bestApps = LinkedHashMap<String, AppEntry>()
        var bestHow = ""
        for (app in apps) {
            var appBest = 0
            var how = ""
            fun consider(name: String, own: Boolean) {
                val n = matchKey(name)
                if (n.isEmpty()) return
                val kind = when {
                    n == q -> EXACT
                    n.startsWith(q) && q.length >= 2 -> PREFIX
                    q.length >= 2 && n.contains(q) -> CONTAINS
                    n.length >= 2 && q.contains(n) && n.length * 2 >= q.length -> CONTAINS
                    else -> 0
                }
                if (kind == 0) return
                val s = kind * 2 + if (own) 1 else 0
                if (s > appBest) { appBest = s; how = "${kindName(kind)} '${name}'" }
            }
            consider(app.label, true)
            app.aliases.forEach { consider(it, true) }
            AppAliases.forApp(app).forEach { consider(it, false) }

            if (appBest == 0) continue
            if (appBest > best) {
                best = appBest; bestApps.clear(); bestApps[app.packageName] = app; bestHow = how
            } else if (appBest == best) {
                bestApps.putIfAbsent(app.packageName, app)
            }
        }
        // A tie broken by the user: the app whose own alias is exactly what was said (an earlier answer to
        // "which one?", see AppChoice) wins.
        if (bestApps.size > 1) {
            val chosen = bestApps.values.filter { a -> a.aliases.any { matchKey(it) == q } }
            if (chosen.size == 1) return Result.Match(chosen[0], "user choice for '$spoken'", exact = true)
        }
        return when {
            bestApps.isEmpty() -> Result.NoMatch
            bestApps.size == 1 -> Result.Match(bestApps.values.first(), bestHow, exact = best / 2 == EXACT)
            else -> Result.Ambiguous(bestApps.values.toList(), exact = best / 2 == EXACT)
        }
    }

    private fun kindName(k: Int) = when (k) { EXACT -> "exact"; PREFIX -> "prefix"; else -> "contains" }
}
