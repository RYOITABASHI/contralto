package dev.contralto.core.speech

import dev.contralto.core.i18n.Lang
import java.text.Normalizer

/**
 * Rewrites a reply into a form every TTS engine reads correctly, just before it is spoken (captions and logs keep the
 * original text). Spec and measurements: docs/tts-eval.md; reference implementation and the same case table:
 * server/eval/tts/normalize.py / test_normalize.py.
 *
 * Rules, in order (per language):
 *  1. quote brackets 「」『』“”" removed (ja: 「・」 becomes 「、」); a URL scheme (https://) is dropped (Contralto addition,
 *     not in normalize.py). With [keepQuotes] the brackets stay: the AI server's MioTTS phrases a quote naturally
 *     only when it sees them (owner listening, docs/tts-eval.md round 3: kept 10/10 OK, 「 -> 、 7/10, removed 6/10)
 *  2. thousands separators: 1,234 -> 1234
 *  3. model / part codes (letters and digits mixed, e.g. SM-F956Q): spelled letter by letter, digit by digit
 *  4. domains: "." between Latin letters -> ドット / " dot " / 点
 *  5. reading dictionary for Latin words (whole word, case-insensitive) -- [READINGS]
 *  6. clock times H:MM -> 「H時M分」 / "twelve thirty" / 「十二点三十分」
 *  7. number + unit (GB, km, m, %, ℃ ...) -> unit words; zh % -> 「百分之N」
 *  8. en dates "December 18" -> "December eighteenth"; zh 2 + counter -> 两
 *  9. numbers -> words. ja: decimals always become 漢数字 (every engine misread "3.2"); integers stay digits (the
 *     evaluated configuration: OpenJTalk-style front ends and Google TTS read them well) unless [jaFullNumbers]
 *     (for character-level engines; app setting / debug op "tts:janum:full"). en / zh: always words.
 * Text without Latin letters, digits or the listed symbols comes back unchanged.
 */
object ReadingNormalizer {

    /**
     * Only the app's name in its spoken form (ja: Contralto -> コントラルト), for when the full normalizer is off: the
     * Japanese voice must never spell the Latin name. Other languages: unchanged.
     */
    fun appName(text: String, lang: Lang): String =
        if (lang == Lang.JA) APP_NAME.replace(text, "コントラルト") else text

    private val APP_NAME = Regex("(?i)(?<![A-Za-z])contralto(?![A-Za-z])")

    /** Rule 1's bracket removal alone, for text normalized with keepQuotes that goes to another engine after all. */
    fun dropQuotes(text: String): String = QUOTES.replace(text, "")

    fun normalize(text: String, lang: Lang, jaFullNumbers: Boolean = false, keepQuotes: Boolean = false): String {
        val ja = lang == Lang.JA
        var t = if (ja) text else Normalizer.normalize(text, Normalizer.Form.NFKC)
        // 1. quotes, URL scheme
        if (!keepQuotes) t = QUOTES.replace(t, "")
        if (ja) t = t.replace('・', '、')
        t = SCHEME.replace(t, "")
        // 2. thousands separators
        t = THOUSANDS.replace(t, "")
        // 3. model codes (before the dictionary so "F956Q" stays one code)
        t = CODE.replace(t) { spellCode(it.value, lang) }
        // 4. domains
        val dot = when (lang) { Lang.JA -> "ドット"; Lang.EN -> " dot "; Lang.ZH -> "点" }
        t = DOMAIN_DOT.replace(t, dot)
        // 5. reading dictionary
        val table = READINGS.getValue(lang)
        t = LATIN_WORD.replace(t) { table[it.value.lowercase()] ?: it.value }
        // 6. times
        t = TIME.replace(t) { clock(it.groupValues[1].toInt(), it.groupValues[2].toInt(), lang) }
        // 7. units after numbers
        val units = UNITS.getValue(lang)
        t = NUM_UNIT.replace(t) { m ->
            val num = m.groupValues[1]
            val u = m.groupValues[2]
            when {
                lang == Lang.ZH && u == "%" -> "百分之" + numberWords(num, lang)
                ja && !jaFullNumbers && '.' !in num -> num + units.getValue(u)
                lang == Lang.EN -> numberWords(num, lang) + " " + units.getValue(u)
                else -> numberWords(num, lang) + units.getValue(u)
            }
        }
        // 8. dates / 两
        if (lang == Lang.EN) t = EN_DATE.replace(t) { "${it.groupValues[1]} ${enOrdinal(it.groupValues[2].toInt())}" }
        if (lang == Lang.ZH) t = ZH_TWO.replace(t, "两")
        // 9. remaining numbers
        t = if (ja && !jaFullNumbers) DECIMAL.replace(t) { numberWords(it.value, lang) }
        else NUMBER.replace(t) { numberWords(it.value, lang) }
        return SPACES.replace(t, " ").trim()
    }

    // ---- patterns (ICU-portable: no unescaped braces / brackets outside their syntax)

    private val QUOTES = Regex("[「」『』“”\"]")
    private val SCHEME = Regex("(?i)https?://")
    private val THOUSANDS = Regex("(?<=\\d),(?=\\d{3}(?!\\d))")
    private val CODE = Regex(
        "(?<![A-Za-z0-9])(?=[A-Za-z0-9-]*\\d)(?=[A-Za-z0-9-]*[A-Za-z])[A-Za-z0-9]+(?:-[A-Za-z0-9]+)+(?![A-Za-z0-9])" +
            "|(?<![A-Za-z0-9])[A-Z]+\\d+[A-Z0-9]*(?![A-Za-z0-9])",
    )
    private val DOMAIN_DOT = Regex("(?<=[A-Za-z])\\.(?=[A-Za-z])")
    private val LATIN_WORD = Regex("[A-Za-z]+(?:-[A-Za-z]+)*")
    private val TIME = Regex("(?<![0-9])(\\d{1,2}):(\\d{2})(?![0-9])")
    private val NUM_UNIT = Regex("(\\d+(?:\\.\\d+)?)\\s?(GB|MB|KB|TB|km|kg|cm|ms|m|s|%|℃)(?![A-Za-z])")
    private val EN_DATE = Regex(
        "\\b(January|February|March|April|May|June|July|August|September|October|November|December) (\\d{1,2})\\b",
    )
    private val ZH_TWO = Regex("(?<!\\d)2(?=个|件|条|次|位|张|天|小时)")
    private val DECIMAL = Regex("\\d+\\.\\d+")
    private val NUMBER = Regex("\\d+(?:\\.\\d+)?")
    private val SPACES = Regex("\\s{2,}")

    // ---- tables

    val READINGS: Map<Lang, Map<String, String>> = mapOf(
        Lang.JA to mapOf(
            "wi-fi" to "ワイファイ", "wifi" to "ワイファイ", "wlan" to "ダブリューラン", "bluetooth" to "ブルートゥース",
            "chrome" to "クローム", "youtube" to "ユーチューブ", "line" to "ライン", "google" to "グーグル",
            "gmail" to "ジーメール", "shizuku" to "シズク", "contralto" to "コントラルト", "claude" to "クロード",
            "url" to "ユーアールエル", "nfc" to "エヌエフシー", "gps" to "ジーピーエス", "usb" to "ユーエスビー",
            "app" to "アプリ", "ok" to "オーケー", "android" to "アンドロイド", "galaxy" to "ギャラクシー",
            "fold" to "フォールド", "x" to "エックス", "instagram" to "インスタグラム", "spotify" to "スポティファイ",
            "amazon" to "アマゾン", "pdf" to "ピーディーエフ", "com" to "コム", "jp" to "ジェーピー",
            "www" to "ダブリューダブリューダブリュー", "http" to "エイチティーティーピー",
            "https" to "エイチティーティーピーエス", "example" to "イグザンプル", "tokyo" to "トウキョウ", "wi" to "ワイ",
        ),
        Lang.EN to mapOf(
            "wlan" to "W L A N", "url" to "U R L", "shizuku" to "shi-zoo-koo", "wi-fi" to "Wi-Fi",
        ),
        Lang.ZH to mapOf("wlan" to "W L A N", "wi-fi" to "Wi-Fi", "url" to "U R L"),
    )

    private val UNITS: Map<Lang, Map<String, String>> = mapOf(
        Lang.JA to mapOf(
            "GB" to "ギガバイト", "MB" to "メガバイト", "KB" to "キロバイト", "TB" to "テラバイト", "km" to "キロメートル",
            "m" to "メートル", "cm" to "センチ", "%" to "パーセント", "℃" to "度", "ms" to "ミリ秒", "s" to "秒",
            "kg" to "キログラム",
        ),
        Lang.EN to mapOf(
            "GB" to "gigabytes", "MB" to "megabytes", "KB" to "kilobytes", "TB" to "terabytes", "km" to "kilometers",
            "m" to "meters", "cm" to "centimeters", "%" to "percent", "℃" to "degrees", "ms" to "milliseconds",
            "s" to "seconds", "kg" to "kilograms",
        ),
        Lang.ZH to mapOf(
            "GB" to "G B", "MB" to "M B", "KB" to "K B", "TB" to "T B", "km" to "公里", "m" to "米", "cm" to "厘米",
            "%" to "%", "℃" to "度", "ms" to "毫秒", "s" to "秒", "kg" to "公斤",
        ),
    )

    private val JA_LETTERS = listOf(
        "エー", "ビー", "シー", "ディー", "イー", "エフ", "ジー", "エイチ", "アイ", "ジェー", "ケー", "エル", "エム",
        "エヌ", "オー", "ピー", "キュー", "アール", "エス", "ティー", "ユー", "ブイ", "ダブリュー", "エックス", "ワイ", "ゼット",
    )
    private val JA_DIGITS = listOf("ゼロ", "イチ", "ニー", "サン", "ヨン", "ゴー", "ロク", "ナナ", "ハチ", "キュー")
    private const val KANJI_DIGITS = "〇一二三四五六七八九"
    private const val ZH_DIGITS = "零一二三四五六七八九"
    private val EN_ONES = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
        "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val EN_TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val EN_ORD = mapOf(
        "one" to "first", "two" to "second", "three" to "third", "five" to "fifth", "eight" to "eighth",
        "nine" to "ninth", "twelve" to "twelfth",
    )

    // ---- pieces

    private fun spellCode(code: String, lang: Lang): String {
        val out = code.uppercase().filter { it.isLetterOrDigit() }.map { c ->
            if (c.isDigit()) when (lang) {
                Lang.JA -> JA_DIGITS[c - '0']
                Lang.ZH -> ZH_DIGITS[c - '0'].toString()
                Lang.EN -> c.toString()
            } else if (lang == Lang.JA) JA_LETTERS[c - 'A'] else c.toString()
        }
        return out.joinToString(if (lang == Lang.JA) "・" else " ")
    }

    private fun clock(h: Int, mi: Int, lang: Lang): String = when (lang) {
        Lang.JA -> "${h}時" + if (mi == 0) "" else "${mi}分"
        Lang.ZH -> "${zhInt(h.toLong())}点" + if (mi == 0) "整" else "${zhInt(mi.toLong())}分"
        Lang.EN -> when {
            mi == 0 -> "${enInt(h.toLong())} o'clock"
            mi < 10 -> "${enInt(h.toLong())} oh ${enInt(mi.toLong())}"
            else -> "${enInt(h.toLong())} ${enInt(mi.toLong())}"
        }
    }

    /** "3.2" / "36" -> words in [lang]. Numbers too long for a Long are left as digits. */
    fun numberWords(s: String, lang: Lang): String {
        val i = s.substringBefore('.')
        val f = if ('.' in s) s.substringAfter('.') else null
        val n = i.toLongOrNull()?.takeIf { it < 1_0000_0000_0000_0000L } ?: return s
        val whole = when (lang) { Lang.JA -> jaInt(n); Lang.ZH -> zhInt(n); Lang.EN -> enInt(n) }
        if (f == null) return whole
        return when (lang) {
            Lang.JA -> whole + "点" + f.map { KANJI_DIGITS[it - '0'] }.joinToString("")
            Lang.ZH -> whole + "点" + f.map { ZH_DIGITS[it - '0'] }.joinToString("")
            Lang.EN -> whole + " point " + f.map { EN_ONES[it - '0'] }.joinToString(" ")
        }
    }

    fun jaInt(n0: Long): String {
        if (n0 == 0L) return "零"
        var n = n0
        val sb = StringBuilder()
        for ((big, name) in listOf(1_0000_0000_0000L to "兆", 1_0000_0000L to "億", 1_0000L to "万")) {
            if (n >= big) { sb.append(jaSmall((n / big).toInt())).append(name); n %= big }
        }
        if (n > 0) sb.append(jaSmall(n.toInt()))
        return sb.toString()
    }

    private fun jaSmall(n0: Int): String { // < 10000
        var n = n0
        val sb = StringBuilder()
        for ((v, name) in listOf(1000 to "千", 100 to "百", 10 to "十")) {
            val q = n / v
            n %= v
            if (q > 0) { if (q > 1) sb.append(KANJI_DIGITS[q]); sb.append(name) }
        }
        if (n > 0) sb.append(KANJI_DIGITS[n])
        return sb.toString()
    }

    fun zhInt(n0: Long): String {
        if (n0 == 0L) return "零"
        var n = n0
        val sb = StringBuilder()
        var zero = false
        for ((v, name) in listOf(1_0000_0000L to "亿", 1_0000L to "万")) {
            if (n >= v) {
                sb.append(zhInt(n / v)).append(name)
                n %= v
                zero = n in 1 until v / 10
            }
        }
        var started = false
        for ((v, name) in listOf(1000L to "千", 100L to "百", 10L to "十", 1L to "")) {
            val q = (n / v).toInt()
            n %= v
            if (q > 0) {
                if (zero) { sb.append('零'); zero = false }
                if (!(q == 1 && v == 10L && !started && sb.isEmpty())) sb.append(ZH_DIGITS[q])
                sb.append(name)
                started = true
            } else if (started || sb.isNotEmpty()) {
                zero = n > 0
            }
        }
        return sb.toString()
    }

    fun enInt(n: Long): String = when {
        n < 20 -> EN_ONES[n.toInt()]
        n < 100 -> EN_TENS[(n / 10).toInt()] + if (n % 10 == 0L) "" else " " + EN_ONES[(n % 10).toInt()]
        n < 1000 -> EN_ONES[(n / 100).toInt()] + " hundred" + if (n % 100 == 0L) "" else " " + enInt(n % 100)
        else -> {
            val (v, name) = listOf(1_000_000_000_000L to "trillion", 1_000_000_000L to "billion", 1_000_000L to "million", 1000L to "thousand")
                .first { n >= it.first }
            enInt(n / v) + " " + name + if (n % v == 0L) "" else " " + enInt(n % v)
        }
    }

    fun enOrdinal(n: Int): String {
        val w = enInt(n.toLong()).split(" ").toMutableList()
        val last = w.last()
        w[w.size - 1] = EN_ORD[last] ?: if (last.endsWith("y")) last.dropLast(1) + "ieth" else last + "th"
        return w.joinToString(" ")
    }
}
