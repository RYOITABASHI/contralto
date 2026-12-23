package dev.contralto.core.rules

import dev.contralto.core.AppEntry
import dev.contralto.core.i18n.Lang

/**
 * Does a command name two or more different apps (「設定で…を見て、Chromeに入力して」, "read this email and add it
 * to my calendar")? Only those go to the plan level; every other command keeps the single-goal brain loop.
 */
object CrossApp {
    /** A name must be at least this long (after [matchKey]) to count, so 1-letter labels never match. */
    private const val MIN_KEY = 2

    /** Kana are folded for matching, so 「確かめられる」 would name the camera (かめら). */
    private const val NOT_CAMERA = "確かめら"

    /**
     * The apps named in [command], one entry per mention, as package sets (an alias shared by several apps, such
     * as ユーチューブ, is one mention). Mentions whose package sets overlap are the same app.
     */
    fun mentions(command: String, apps: List<AppEntry>, lang: Lang = Lang.JA): List<Set<String>> {
        val c = matchKey(command.replace(NOT_CAMERA, "確認"))
        if (c.isEmpty()) return emptyList()
        val words = if (lang != Lang.JA) CommandText.nfkc(command).lowercase() else ""
        // name key -> packages it names
        val hits = LinkedHashMap<String, MutableSet<String>>()
        for (app in apps) {
            val names = buildList { add(app.label); addAll(app.aliases); addAll(AppAliases.forApp(app)) }
            for (n in names) {
                val k = matchKey(n)
                if (k.length < MIN_KEY || (k.all { it.code < 128 } && k.length < 3)) continue
                val named = when (lang) {
                    Lang.JA -> namedAsApp(c, k)
                    Lang.EN -> namedInEnglish(words, c, k)
                    Lang.ZH -> namedInChinese(words, c, k)
                }
                if (named) hits.getOrPut(k) { LinkedHashSet() } += app.packageName
            }
        }
        // A key inside a longer hit is the same mention (「chrome」 in 「googlechrome」).
        val keys = hits.keys.filter { k -> hits.keys.none { o -> o != k && o.length > k.length && o.contains(k) } }
        val out = ArrayList<MutableSet<String>>()
        for (k in keys) {
            val pk = hits.getValue(k)
            val same = out.firstOrNull { it.any(pk::contains) }
            if (same != null) same += pk else out += pk.toMutableSet()
        }
        return out
    }

    private val VERB_AFTER = listOf("して", "する", "した", "しな", "され", "でき").map { matchKey(it) }

    /** [k] occurs in [c] at least once not followed by a verb ending (「アラームを設定して」 is not the Settings app). */
    private fun namedAsApp(c: String, k: String): Boolean {
        var i = c.indexOf(k)
        while (i >= 0) {
            val rest = c.substring(i + k.length)
            if (VERB_AFTER.none { it.isNotEmpty() && rest.startsWith(it) }) return true
            i = c.indexOf(k, i + 1)
        }
        return false
    }

    /**
     * English: a Latin name counts only as whole words ("line" is not in "online", "keep" in "keep going" still is —
     * so short common words are not app names here, see [AppAliases]); spaces / dashes inside the name may vary
     * ("you tube", "wi-fi"). Other names: anywhere in the folded command.
     */
    private fun namedInEnglish(lower: String, c: String, k: String): Boolean {
        if (k.any { it.code >= 128 }) return c.contains(k)
        val pattern = k.map { Regex.escape(it.toString()) }.joinToString("[\\s\\-_.']*")
        return Regex("(?<![a-z0-9])$pattern(?![a-z0-9])").containsMatchIn(lower)
    }

    private val ZH_BEFORE = listOf("在", "用", "打开", "启动", "从", "到", "去", "进入", "回到", "切换到")
    private val ZH_AFTER = listOf("里", "中", "上", "的", "应用", "和", "跟", "与", "然后", "再", "并", "接着", "之后")

    /**
     * Chinese: a Latin name as whole words (like English); a Chinese name where it reads as the app — after 在 / 用 /
     * 打开 …, before 里 / 的 / 然后 …, or at the end — so 「设置闹钟」 (set an alarm) is not the Settings app.
     */
    private fun namedInChinese(lower: String, c: String, k: String): Boolean {
        if (k.all { it.code < 128 }) return namedInEnglish(lower, c, k)
        var i = c.indexOf(k)
        while (i >= 0) {
            val before = c.substring(0, i)
            val after = c.substring(i + k.length)
            if (after.isEmpty() || !dev.contralto.core.i18n.LangDetect.isHan(after[0]) || ZH_AFTER.any(after::startsWith) || ZH_BEFORE.any(before::endsWith)) return true
            i = c.indexOf(k, i + 1)
        }
        return false
    }

    fun isCrossApp(command: String, apps: List<AppEntry>, lang: Lang = Lang.JA): Boolean = mentions(command, apps, lang).size >= 2
}
