package dev.contralto.core.rules

import dev.contralto.core.Direction
import dev.contralto.core.i18n.Lang

/** A parsed tier-0 command. Targets are in [CommandText.clean] form (not folded). */
sealed interface Intent {
    data class Launch(val target: String) : Intent
    data class Tap(val target: String) : Intent
    /** Launch-or-tap: "Xを開いて" where X may be an app or an on-screen item. */
    data class Open(val target: String) : Intent
    data object Back : Intent
    data object Home : Intent
    data class Scroll(val direction: Direction) : Intent
    /** [field] is an optional spoken field name ("検索欄に…と入力"). */
    data class Type(val text: String, val field: String? = null) : Intent
    /** "Chromeでexample.comを開いて": [url] as spoken (no scheme added), [app] the optional app named before で. */
    data class OpenUrl(val url: String, val app: String? = null) : Intent
    data class Unknown(val reason: String) : Intent
}

/**
 * One phrase pattern of a language: the whole cleaned command must match [regex]; [build] makes the intent from the
 * match. The first rule of a table that matches decides (its intent may be [Intent.Unknown]: a question, say).
 */
class PhraseRule(val regex: Regex, val build: (MatchResult, TargetCheck) -> Intent)

/**
 * What makes a spoken target (the X of "open X" / "tap X") unusable in one language: a question word, or a verb
 * that shows the command is really several steps.
 */
class TargetCheck(private val question: Regex, private val nestedVerb: Regex, private val maxTarget: Int = 40) {
    /** [raw] as a target for [make], or [Intent.Unknown] when it is empty, too long, a question or several steps. */
    fun target(raw: String, make: (String) -> Intent): Intent {
        val t = unquote(raw.trim())
        if (t.isEmpty()) return Intent.Unknown("empty target")
        if (t.length > maxTarget) return Intent.Unknown("target too long")
        // 「…」 is a literal label (Contralto's own command plans quote what they tap), not a question or a request.
        if (raw.trim().let { it.startsWith("「") && it.endsWith("」") }) return make(t)
        if (question.containsMatchIn(t)) return Intent.Unknown("question")
        if (nestedVerb.containsMatchIn(t)) return Intent.Unknown("multi-step")
        return make(t)
    }
}

/** A language's tier-0 vocabulary: its phrase rules in order and its target checks. */
class IntentTable(val lang: Lang, val rules: List<PhraseRule>, val targets: TargetCheck)

/** Removes one pair of quotes around [s] (「」『』 "" '' “”). Language-neutral. */
internal fun unquote(s: String): String =
    s.trim().removeSurrounding("「", "」").removeSurrounding("『", "』")
        .removeSurrounding("\"").removeSurrounding("'").removeSurrounding("“", "”").trim()

/**
 * Pattern-based, deterministic command parser. No model. The engine is language-neutral: it cleans the command for
 * its language ([CommandText.clean]) and tries that language's [IntentTable] ([IntentTables]) rule by rule.
 */
object IntentParser {
    /** A web address: optional scheme, dotted host with a letter TLD, optional port and path. */
    val URL = Regex("(?:https?://)?(?:[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\\.)+[A-Za-z]{2,}(?::\\d{1,5})?(?:/[A-Za-z0-9._~:/?#@!$&'()*+,;=%-]*)?", RegexOption.IGNORE_CASE)

    /** [command] in [lang] (the caller decides the language: setting + [dev.contralto.core.i18n.LangDetect]). */
    fun parse(command: String, lang: Lang = Lang.JA): Intent {
        val c = CommandText.clean(command, lang)
        if (c.isEmpty()) return Intent.Unknown("empty")
        val table = IntentTables.of(lang)
        for (rule in table.rules) {
            rule.regex.matchEntire(c)?.let { return rule.build(it, table.targets) }
        }
        return Intent.Unknown("no pattern")
    }
}

/** The tier-0 table of each language. */
object IntentTables {
    fun of(lang: Lang): IntentTable = when (lang) {
        Lang.JA -> JaIntents.table
        Lang.EN -> EnIntents.table
        Lang.ZH -> ZhIntents.table
    }
}
