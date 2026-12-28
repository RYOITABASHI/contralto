package dev.contralto.core.rules

import dev.contralto.core.AppEntry
import dev.contralto.core.collect.CollectPolicy
import dev.contralto.core.safety.BlockedApps

/**
 * What to open for the brain's launch_app. Models guess package names, so a name that is not installed is resolved
 * against the installed apps, without a model and never by a near match:
 *
 *  1. an installed package as it is (also in another letter case), or the installed app of the same built-in group
 *     ([AppAliases.installedEquivalent]: Google's clock on a Samsung);
 *  2. an app's label or alias written instead of a package (「設定」, "YouTube");
 *  3. the one app the user's command names as an app (「…をカレンダーで…」, "… in Chrome", 「用微信…」).
 *
 * Names must match the whole label / alias ([AppMatcher.Result.Match.exact]): "Google Home" must not open Google.
 * The caller runs the SafetyPolicy on the resolved package. A money / auth app that is not installed is never replaced
 * by the app the command names.
 */
object LaunchResolver {
    sealed interface Result {
        data class Launch(val packageName: String, val how: String) : Result
        /** Nothing is opened. [matches]: how many apps fit (0 = not installed). */
        data class NotOpened(val matches: Int) : Result {
            /** For BrainRequest.historyNotes (the prompt shows the first 30 characters of a note). */
            val note: String get() = if (matches > 1) "NOT OPENED: $matches apps match" else "NOT OPENED: not installed"
        }
    }

    /**
     * @param named the package of the model's launch_app, as written
     * @param command the user's own words (never text read from the screen)
     * @param opened packages already in front or opened for this command: a wrong name next to them means another app,
     *   so step 3 does not open them again
     */
    fun resolve(named: String, command: String, apps: List<AppEntry>, opened: Set<String> = emptySet()): Result {
        val name = named.trim()
        // The app list is not known (yet): nothing to compare with; the launch itself fails if it is missing.
        if (apps.isEmpty() || apps.any { it.packageName == name } || AppAliases.isAlwaysPresent(name)) return Result.Launch(name, "installed")
        apps.filter { it.packageName.equals(name, ignoreCase = true) }.distinctBy { it.packageName }.singleOrNull()
            ?.let { return Result.Launch(it.packageName, "case") }
        AppAliases.installedEquivalent(name, apps)?.let { return Result.Launch(it.packageName, "group") }

        val byLabel = exact(name, apps)
        byLabel.singleOrNull()?.let { return Result.Launch(it.packageName, "label") }
        if (BlockedApps.isBlocked(name, name)) return Result.NotOpened(byLabel.size)

        val byCommand = namedIn(command, apps)
        val one = byCommand.singleOrNull()
        if (one != null && one.packageName !in opened && (byLabel.isEmpty() || byLabel.any { it.packageName == one.packageName })) {
            return Result.Launch(one.packageName, "command")
        }
        return Result.NotOpened(if (byLabel.size > 1) byLabel.size else if (byCommand.size > 1) byCommand.size else 0)
    }

    /**
     * " Similar: Calendar = com.example.calendar.pro": what a name that is not installed may have meant, for the model to
     * choose from; "" when nothing is like it. Never a money or sign-in app.
     */
    fun similarNote(name: String, apps: List<AppEntry>): String {
        val words = CommandText.nfkc(name).lowercase().map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").split(' ').filter { it.length >= 3 && it !in COMMON }.distinct()
        fun score(a: AppEntry): Int = (a.label.lowercase() to a.packageName.lowercase()).let { (l, p) -> words.sumOf { w -> (if (w in l) 2 else 0) + (if (w in p) 1 else 0) } }
        return apps.filterNot { CollectPolicy.isMoneyOrAuth(it.packageName, it.label) }.map { it to score(it) }.filter { it.second > 0 }
            .sortedByDescending { it.second }.take(MAX_SIMILAR).joinToString(", ") { (a, _) -> "${a.label.take(24)} = ${a.packageName}" }
            .let { if (it.isEmpty()) "" else ". Similar: $it" }
    }

    private const val MAX_SIMILAR = 2
    private val COMMON = setOf("com", "org", "net", "app", "apps", "android", "google", "samsung", "mobile")

    /** The installed apps called exactly [name]: none, one, or several that tie. */
    private fun exact(name: String, apps: List<AppEntry>): List<AppEntry> = when (val r = AppMatcher.match(name, apps)) {
        is AppMatcher.Result.Match -> if (r.exact) listOf(r.app) else emptyList()
        is AppMatcher.Result.Ambiguous -> if (r.exact) r.candidates else emptyList()
        AppMatcher.Result.NoMatch -> emptyList()
    }

    /**
     * The installed apps [command] names as an app to work in: the name right before で / を開いて…, or right after
     * in / on / using / open…, 在 / 用 / 打开…. A name elsewhere (「ラインの色」) does not count.
     */
    internal fun namedIn(command: String, apps: List<AppEntry>): List<AppEntry> {
        val c = CommandText.nfkc(command)
        val found = LinkedHashMap<String, AppEntry>()
        fun add(l: List<AppEntry>) = l.forEach { found.putIfAbsent(it.packageName, it) }
        for (m in AFTER_JA.findAll(c)) {
            // The longest name that ends here and does not start inside a word (「オンライン」 is not 「ライン」).
            val end = m.range.first
            (maxOf(0, end - MAX_NAME) until end).firstNotNullOfOrNull { s ->
                if (s > 0 && sameWord(c[s - 1], c[s])) null else exact(c.substring(s, end), apps).ifEmpty { null }
            }?.let(::add)
        }
        for (m in BEFORE_EN.findAll(c)) {
            val words = WORD.findAll(c, m.range.last + 1).take(MAX_WORDS).toList()
            words.indices.reversed().firstNotNullOfOrNull { i ->
                val name = c.substring(words[0].range.first, words[i].range.last + 1)
                if (PHONE_ITSELF.matches(name)) null else exact(name, apps).ifEmpty { null }
            }?.let(::add)
        }
        for (m in BEFORE_ZH.findAll(c)) {
            val start = m.range.last + 1
            (minOf(c.length, start + MAX_NAME) downTo start + 1).firstNotNullOfOrNull { e ->
                if (!AFTER_ZH.matchesAt(c, e)) null else exact(c.substring(start, e), apps).ifEmpty { null }
            }?.let(::add)
        }
        return found.values.toList()
    }

    private fun sameWord(a: Char, b: Char): Boolean = kind(a).let { it != 0 && it == kind(b) }

    private fun kind(c: Char): Int = when (c) {
        in '\u30A0'..'\u30FF' -> 1
        in '\u3041'..'\u309F' -> 2
        in '\u4E00'..'\u9FFF', '々' -> 3
        in 'a'..'z', in 'A'..'Z', in '0'..'9' -> 4
        else -> 0
    }

    private const val MAX_NAME = 20
    private const val MAX_WORDS = 4
    private val AFTER_JA = Regex("(?:アプリ)?(?:で|を開|を起動|を立ち上げ|に切り替え)")
    private val BEFORE_EN = Regex("\\b(?:in|on|using|with|open|launch|start)\\s+(?:(?:the|my)\\s+)?", RegexOption.IGNORE_CASE)
    private val WORD = Regex("[^\\s,.!?]+")
    /** "on my phone" is this phone, not the Phone app. */
    private val PHONE_ITSELF = Regex("phone", RegexOption.IGNORE_CASE)
    private val BEFORE_ZH = Regex("在|用|打开|启动")
    private val AFTER_ZH = Regex("\\s*(?:$|应用|里|中|上|给|搜|查|发|然后|再|并|接着|[，,。])")
}
