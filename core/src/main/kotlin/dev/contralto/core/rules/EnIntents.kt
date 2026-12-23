package dev.contralto.core.rules

import dev.contralto.core.i18n.Lang

/**
 * English tier-0 phrases: the same intents as [JaIntents] (home, back, scroll, type, open URL, open / launch, tap).
 * Patterns run on [CommandText.clean] output (fillers such as "hey Contralto", "can you", "please" already removed),
 * case-insensitive.
 */
internal object EnIntents {
    private val I = RegexOption.IGNORE_CASE

    private val HOME = Regex(
        "^(?:(?:go|take\\s+me|return|get|jump|head)\\s+)?(?:back\\s+)?(?:to\\s+)?(?:the\\s+)?home(?:\\s+screen|\\s+page)?$" +
            "|^(?:show|open)\\s+(?:the\\s+|my\\s+)?home\\s+screen$" +
            "|^(?:press|tap|hit)\\s+(?:the\\s+)?home(?:\\s+button|\\s+key)?$",
        I,
    )
    private val BACK = Regex(
        "^(?:(?:go|navigate|move|step)\\s+)?back(?:\\s+(?:one|a)?\\s*(?:screen|page|step))?$" +
            "|^(?:go\\s+)?(?:back\\s+)?to\\s+(?:the\\s+)?previous\\s+(?:screen|page)$|^previous\\s+(?:screen|page)$" +
            "|^(?:press|tap|hit)\\s+(?:the\\s+)?back(?:\\s+button|\\s+key)?$|^return$",
        I,
    )
    private const val SOME = "(?:\\s+(?:a\\s+(?:bit|little)|once|some|more|a\\s+page))?"
    private val SCROLL = Regex(
        "^(?:scroll|page)(?:\\s+(up|down|left|right))?$SOME$" +
            "|^(?:scroll|go|move)\\s+(?:further\\s+)?(up|down|left|right)$SOME$" +
            "|^(up|down)$",
        I,
    )

    /** "type hello into the search field" / "enter tokyo in the address bar". */
    private val TYPE_INTO = Regex(
        "^(?:type|enter|input|write|put)\\s+(.+?)\\s+(?:in|into|in\\s+to|on)\\s+(?:the\\s+)?(.{1,20}?)\\s*(?:field|box|bar|input)$",
        I,
    )
    /** "in the search box, type hello". */
    private val INTO_TYPE = Regex(
        "^(?:in|into)\\s+(?:the\\s+)?(.{1,20}?)\\s*(?:field|box|bar|input)\\s*,?\\s*(?:type|enter|input|write)\\s+(.+)$",
        I,
    )
    private val TYPE = Regex("^(?:type|enter|input|write)\\s+(?:in\\s+|out\\s+)?(.+)$", I)
    private val TYPE_LEAD = Regex("^(?:the\\s+)?(?:words?|text|phrase)\\s+", I)
    /** "…, but don't submit": a limit the user added (UserLimits applies it); never part of the text. */
    private val TYPE_LIMIT = Regex(
        "\\s*,?\\s*(?:(?:and|but)\\s+)?(?:don'?t|do\\s+not|without)\\s+(?:submit|send|save|search|press(?:ing)?\\s+enter|hit(?:ting)?\\s+enter|submitting|sending|saving|searching)\\w*(?:\\s+it)?$",
        I,
    )

    private val URL = IntentParser.URL.pattern
    private val OPEN_URL = Regex(
        "^(?:(?:open|go\\s+to|visit|browse(?:\\s+to)?|load|show(?:\\s+me)?|navigate\\s+to)\\s+)?(?:the\\s+)?(?:site\\s+|page\\s+|website\\s+)?($URL)" +
            "(?:\\s+(?:in|on|with|using)\\s+(?:the\\s+)?(.{1,20}?)(?:\\s+app)?)?$",
        I,
    )
    private val IN_APP_OPEN_URL = Regex(
        "^(?:in|on|with|using)\\s+(?:the\\s+)?(.{1,20}?)(?:\\s+app)?\\s*,?\\s+(?:open|go\\s+to|visit|load)\\s+($URL)$",
        I,
    )

    private val LAUNCH = Regex("^launch\\s+(?:the\\s+|my\\s+)?(.+?)(?:\\s+app(?:lication)?)?$", I)
    /**
     * Things that are started, not opened: "start the stopwatch" is done when it runs, not when Clock (its alias) is in
     * front. The brain does these.
     */
    const val NOT_STARTED = "(?!(?:the\\s+|my\\s+|an?\\s+)?(?:\\S+\\s+){0,3}?(?:stopwatch|timer|alarm|countdown|recording|workout)s?\\b)"
    private val OPEN = Regex(
        "^(?:open(?:\\s+up)?|start(?:\\s+up)?(?=\\s+$NOT_STARTED)|run(?=\\s+$NOT_STARTED)|bring\\s+up|pull\\s+up|go\\s+to|switch\\s+to|take\\s+me\\s+to)\\s+" +
            "(?:the\\s+|my\\s+)?(.+?)(?:\\s+app(?:lication)?)?$",
        I,
    )
    private val TAP = Regex(
        "^(?:tap|click|press|select|hit|choose|touch|pick)\\s+(?:on\\s+)?(?:the\\s+)?(.+?)" +
            "(?:\\s+(?:button|icon|tab|option|link|item|menu))?$",
        I,
    )

    /** A target that is a question or needs judgement ("the cheapest one"): the brain decides. */
    private val QUESTION = Regex(
        "\\?|\\b(?:what|what's|whats|where|which|whichever|how|who|when|why|whose|cheapest|most|best|latest|newest|" +
            "oldest|biggest|largest|smallest|nearest|closest)\\b",
        I,
    )
    /** A target that holds another step: "settings and tap Wi-Fi", "X then Y" (not "Sounds and vibration"). */
    private val NESTED = Regex("\\bthen\\b|(?:\\band|,)\\s+(?:then\\s+)?$VERB\\b", I)

    val table = IntentTable(
        Lang.EN,
        listOf(
            PhraseRule(HOME) { _, _ -> Intent.Home },
            PhraseRule(BACK) { _, _ -> Intent.Back },
            PhraseRule(SCROLL) { m, _ ->
                Intent.Scroll(JaIntents.dirEn(m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: "down"))
            },
            // Typing before open / tap: the text may hold any word.
            PhraseRule(TYPE_INTO) { m, _ -> type(m.groupValues[1], m.groupValues[2]) },
            PhraseRule(INTO_TYPE) { m, _ -> type(m.groupValues[2], m.groupValues[1]) },
            PhraseRule(TYPE) { m, _ -> type(m.groupValues[1], null) },
            PhraseRule(OPEN_URL) { m, _ -> Intent.OpenUrl(m.groupValues[1], m.groupValues[2].trim().ifEmpty { null }) },
            PhraseRule(IN_APP_OPEN_URL) { m, _ -> Intent.OpenUrl(m.groupValues[2], m.groupValues[1].trim().ifEmpty { null }) },
            PhraseRule(LAUNCH) { m, t -> t.target(m.groupValues[1]) { Intent.Launch(it) } },
            PhraseRule(OPEN) { m, t -> t.target(m.groupValues[1]) { Intent.Open(it) } },
            PhraseRule(TAP) { m, t -> t.target(m.groupValues[1]) { Intent.Tap(it) } },
        ),
        TargetCheck(QUESTION, NESTED),
    )

    private fun type(rawText: String, field: String?): Intent {
        val text = unquote(rawText.replace(TYPE_LIMIT, "").replace(TYPE_LEAD, ""))
        if (text.isEmpty()) return Intent.Unknown("empty text")
        return Intent.Type(text, field?.trim()?.ifEmpty { null })
    }

    /** Verbs that start a step ("… and tap Wi-Fi", "…, then open Chrome"). Shared with the English planner. */
    const val VERB = "(?:open|tap|click|press|go|type|enter|write|scroll|launch|start|select|choose|search|read|" +
        "tell|show|turn|switch|check|find|play|call|take|set|look|visit|copy|paste|close|return|navigate)"
}
