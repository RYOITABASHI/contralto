package dev.contralto.core.rules

import dev.contralto.core.i18n.AppName
import dev.contralto.core.i18n.Lang
import java.text.Normalizer

/**
 * Japanese-first text normalization shared by the rule resolver, the safety policy and the
 * recipe cache. [clean] strips the fillers of the command's language; [fold] and [commandKey] are language-neutral.
 *
 * - [clean]: what the user meant, with fillers / politeness / punctuation removed. Case and kana
 *   are preserved so it can still be typed into a text field.
 * - [fold]: a matching key. NFKC, lower case, katakana folded to hiragana, zero-width characters,
 *   whitespace and punctuation removed. Never shown to anyone.
 * - [commandKey]: [fold] of [clean]; the stable key for a spoken command.
 */
object CommandText {

    private val ZERO_WIDTH = Regex("[\\u200B-\\u200F\\u2060\\uFEFF\\u00AD]")
    private val WS = Regex("\\s+")

    // Characters dropped by fold(). The long-vowel mark ー is kept on purpose (カレンダー ≠ カレンダ).
    private const val FOLD_DROP_CHARS = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~・･、。「」『』（）【】〜…‥“”‘’！？"

    private const val PUNCT_EDGE = "[\\s。、,.!?！？…‥〜~・「」『』\"'“”]"

    private val LEADING_FILLERS = Regex(
        "^(?:えーと|えーっと|ええと|えっと|えー|あのー|あのさ|あの|うーん|じゃあ|じゃ|それじゃあ|それじゃ|では|ねえ|ねぇ|" +
            "オッケー|おっけー|ちょっと|すみません|すいません|(?:ok|okay|hey|koe|please)(?=[\\s、,.!?！？]))" + PUNCT_EDGE + "*",
        RegexOption.IGNORE_CASE,
    )

    private val TRAILING_POLITE = Regex(
        PUNCT_EDGE + "*(?:くださいな|ください|下さい|くれますか|くれませんか|くれない|くれる|くれ|" +
            "もらえますか|もらえる|もらえない|いただけますか|いただけます|頂けますか|ちょうだい|頂戴|" +
            "お願いします|お願いね|お願い|おねがいします|おねがい|please|plz|ってば|ね|よ)" + PUNCT_EDGE + "*$",
        RegexOption.IGNORE_CASE,
    )

    private val INNER_FILLERS = Regex("ちょっと|えーと|えっと")

    /** What [clean] strips in one language: leading fillers, trailing politeness, fillers anywhere. */
    private class Fillers(val leading: Regex, val trailing: Regex, val inner: Regex, val request: Pair<Regex, String>? = null)

    private val JA = Fillers(LEADING_FILLERS, TRAILING_POLITE, INNER_FILLERS)

    private val EN = Fillers(
        Regex(
            "^(?:(?:um+|uh+|er+|erm|hmm+|so|well|okay|ok|hey|hi|koe|alright|all right|now|please|kindly|just)(?=[\\s,.!?])" +
                "|(?:can|could|would|will)\\s+you(?:\\s+please)?(?=\\s)|i\\s+(?:want|need|would\\s+like)\\s+(?:you\\s+)?to(?=\\s)" +
                "|i'?d\\s+like\\s+(?:you\\s+)?to(?=\\s)|let'?s(?=\\s)|go\\s+ahead\\s+and(?=\\s))" + PUNCT_EDGE + "*",
            RegexOption.IGNORE_CASE,
        ),
        Regex("(?:^|[\\s,.!?]+)(?:please|for me|thanks|thank you|thx|pls|plz)" + PUNCT_EDGE + "*$", RegexOption.IGNORE_CASE),
        Regex("\\b(?:um+|uh+)\\b,?\\s*", RegexOption.IGNORE_CASE),
    )

    /**
     * Simplified Chinese. 吗 / 呢 stay: they make a question (「WLAN开着吗」), which the parser and the safety
     * checks must still see.
     */
    private val ZH = Fillers(
        Regex(
            "^(?:嗯+|呃+|额+|那个|那么|好的|好吧|好|嘿|喂|哈喽|你好|koe|ok|okay|hey|" +
                "请你?|麻烦你?|劳驾|帮我|帮忙|给我|替我|你能不能|你能|你可以|能不能|可不可以|可以|我想要|我想|我要|我需要|我希望你?)" +
                PUNCT_EDGE + "*",
            RegexOption.IGNORE_CASE,
        ),
        Regex(PUNCT_EDGE + "*(?:一下吧|一下|吧|好吗|好不好|可以吗|行吗|行不行|谢谢你?|谢了|多谢|哦|啊|呀|啦|please)" + PUNCT_EDGE + "*$", RegexOption.IGNORE_CASE),
        Regex("嗯+|呃+"),
        // 「你能帮我打开设置吗」 is a request, not a question: drop the 吗 of a 能 / 可以 request.
        Regex("^(?:请问)?\\s*(?:你)?(?:能不能|能否|能|可不可以|可以)(?:帮我|给我)?\\s*(.+?)[吗嘛][?？]?$") to "$1",
    )

    private fun fillers(lang: Lang): Fillers = when (lang) {
        Lang.JA -> JA
        Lang.EN -> EN
        Lang.ZH -> ZH
    }

    /** NFKC + zero-width removal + whitespace collapse. Case preserved. */
    fun nfkc(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFKC).replace(ZERO_WIDTH, "").replace(WS, " ").trim()

    /** Remove the app's name ([AppName]), fillers, politeness and edge punctuation of [lang]. Case and kana preserved. */
    fun clean(command: String, lang: Lang = Lang.JA): String {
        val f = fillers(lang)
        var s = nfkc(AppName.strip(command))
        f.request?.let { (re, to) -> s = s.replace(re, to) }
        var prev: String
        do {
            prev = s
            s = s.replace(f.leading, "")
            s = s.replace(f.trailing, "")
            s = s.trim().trim { it in "。、,.!?！？…〜~ " }
        } while (s != prev && s.isNotEmpty())
        s = s.replace(f.inner, "").replace(WS, " ").trim()
        return s
    }

    /** Matching key: NFKC, lower case, katakana→hiragana, no whitespace / punctuation. */
    fun fold(s: String?): String {
        if (s.isNullOrEmpty()) return ""
        val n = if (isPlainAscii(s)) s else Normalizer.normalize(s, Normalizer.Form.NFKC)
        val sb = StringBuilder(n.length)
        for (ch in n) {
            if (ch in FOLD_DROP_CHARS || Character.isWhitespace(ch) || ch in '\u200B'..'\u200F' ||
                ch == '\u2060' || ch == '\uFEFF' || ch == '\u00AD'
            ) continue
            // Katakana ァ(30A1)..ヶ(30F6) -> hiragana ぁ(3041)..ゖ(3096); ヽヾ -> ゝゞ
            val m = when (ch) {
                in '\u30A1'..'\u30F6', '\u30FD', '\u30FE' -> ch - 0x60
                in 'A'..'Z' -> ch + 32
                else -> if (ch.code < 128) ch else ch.lowercaseChar()
            }
            sb.append(m)
        }
        return sb.toString()
    }

    private fun isPlainAscii(s: String): Boolean {
        for (c in s) if (c.code >= 128) return false
        return true
    }

    /** Stable key for a spoken command (used by the recipe cache). */
    fun commandKey(command: String): String = fold(clean(command))
}

/** [CommandText.fold], falling back to lower-cased NFKC when folding removes everything (e.g. "+"). */
internal fun matchKey(s: String?): String {
    if (s.isNullOrBlank()) return ""
    val f = CommandText.fold(s)
    return f.ifEmpty { CommandText.nfkc(s).lowercase().replace(" ", "") }
}
