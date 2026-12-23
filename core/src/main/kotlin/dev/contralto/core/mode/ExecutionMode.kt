package dev.contralto.core.mode

import java.text.Normalizer

/**
 * Where a command runs.
 *  - [FOREGROUND]: on the user's screen (display 0), through the accessibility service. "Takes the screen".
 *  - [BACKGROUND]: on a contralto-owned virtual display, so the user's own use of the phone is not disturbed.
 */
enum class ExecutionMode {
    FOREGROUND, BACKGROUND;

    companion object {
        /** The owner's choice, else the visible screen: the background only when a command asks for it. */
        fun orDefault(chosen: ExecutionMode?): ExecutionMode = chosen ?: FOREGROUND

        /** "background" / "foreground" (also "bg" / "fg"), case-insensitive; null for anything else. */
        fun parse(s: String?): ExecutionMode? = when (s?.trim()?.lowercase()) {
            "background", "bg", "back" -> BACKGROUND
            "foreground", "fg", "front" -> FOREGROUND
            else -> null
        }
    }
}

/**
 * Result of [ModePrefix.parse]. [mode] is null when the utterance carried no mode prefix (use the
 * persisted default). [command] is the utterance with the prefix removed.
 */
data class ModeRequest(val mode: ExecutionMode?, val command: String) {
    /** True when the user said which surface to use (an explicit request must never be overridden). */
    val explicit: Boolean get() = mode != null
}

/**
 * Per-command override from a spoken prefix:
 *   「裏で」「バックグラウンドで」「画面そのままで」 (and close variants) → BACKGROUND
 *   「前で」「画面で」 (and close variants) → FOREGROUND
 *   English "in the background," / "on screen," and Chinese 「在后台」「在屏幕上」 likewise (an English prefix must be
 *   followed by a space or a comma, so "on screen keyboard…" is not one).
 * The prefix must be at the very start of the utterance (leading spaces / fillers like 「ねえ」 are
 * not stripped: keep it predictable). Separators after the prefix (spaces, 「、」「,」) are dropped.
 * Only the background is also understood inside or after the command (「設定をバックグラウンドで開いて」, "open Maps in the
 * background"): missing it would take the owner's screen. 「バックグラウンドで動いているアプリ」 is about apps, not a mode.
 */
object ModePrefix {
    private val background = listOf(
        "画面はそのままで", "画面そのままで", "がめんそのままで", "画面そのまま",
        "裏で", "うらで", "ウラで",
    )
    private val foreground = listOf(
        "画面で", "がめんで",
        "前で", "まえで", "表で", "おもてで",
    )
    private val backgroundOther = listOf("in the background", "in background", "在后台", "后台")
    private val foregroundOther = listOf("in the foreground", "on screen", "on the screen", "在屏幕上", "在前台")

    // Longest first, so 「画面そのままで」 wins over 「画面で」-like overlaps.
    private val table: List<Pair<String, ExecutionMode>> =
        (background.map { it to ExecutionMode.BACKGROUND } + foreground.map { it to ExecutionMode.FOREGROUND })
            .sortedByDescending { it.first.length }

    private const val SEPARATORS = " \t　、,，。"

    fun parse(text: String): ModeRequest {
        val trimmed = text.trim { it.isWhitespace() || it == '　' }
        // NFKC only folds half-width forms; it never changes string length for the prefixes above
        // except half-width katakana, so match on the normalized text and cut by the matched length
        // in the normalized text as well.
        val norm = Normalizer.normalize(trimmed, Normalizer.Form.NFKC)
        for ((prefix, mode) in table) {
            if (norm.startsWith(prefix)) {
                val rest = norm.substring(prefix.length).trimStart { it in SEPARATORS }
                return ModeRequest(mode, rest.trimEnd())
            }
        }
        spokenStart.find(norm)?.let { return ModeRequest(ExecutionMode.BACKGROUND, norm.substring(it.range.last + 1).trim { c -> c in SEPARATORS }) }
        val lower = norm.lowercase()
        for ((prefix, mode) in other) {
            if (!lower.startsWith(prefix)) continue
            val next = lower.getOrNull(prefix.length)
            val latin = prefix[0] in 'a'..'z'
            if (latin && next != null && next != ' ' && next != ',') continue
            val rest = norm.substring(prefix.length).trimStart { it in SEPARATORS }
            return ModeRequest(mode, rest.trimEnd())
        }
        for (inside in listOf(spokenInside, englishEnd)) inside.find(norm)?.let {
            return ModeRequest(ExecutionMode.BACKGROUND, norm.removeRange(it.range).trim { c -> c in SEPARATORS })
        }
        return ModeRequest(null, trimmed)
    }

    /** 「バックグラウンド」 as recognizers write it, also with a space or a middle dot, shortened, or in Latin letters. */
    private const val WORD = "(?:バック[ 　・]*グラ(?:ウンド|ンド|ウンロ|ウド)|ばっく[ 　]*ぐら(?:うんど|んど)|background)"
    private const val ABOUT_APPS = "(?![ 　]*(?:動い|動く|動作|実行中|起動中|起動して(?:い)?る|使用中|使って))"
    private val spokenStart = Regex("^$WORD(?:[ 　]*(?:で|にて)$ABOUT_APPS|(?=[、,。])|[ 　]*$)", RegexOption.IGNORE_CASE)
    private val spokenInside = Regex("(?<=[をにはて、, 　])$WORD[ 　]*(?:で|にて)$ABOUT_APPS[、, 　]*", RegexOption.IGNORE_CASE)
    private val englishEnd = Regex("(?<!running|playing|open|apps|app|active|used|working)[, ]+in (?:the )?background(?: please)?[.!]?$", RegexOption.IGNORE_CASE)

    private val other: List<Pair<String, ExecutionMode>> =
        (backgroundOther.map { it to ExecutionMode.BACKGROUND } + foregroundOther.map { it to ExecutionMode.FOREGROUND })
            .sortedByDescending { it.first.length }
}
