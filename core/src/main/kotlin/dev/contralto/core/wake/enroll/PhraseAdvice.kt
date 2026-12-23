package dev.contralto.core.wake.enroll

/** Checks on the typed phrase text. Warnings only: the owner decides. */
object PhraseAdvice {
    enum class Warning { SHORT, EVERYDAY }

    const val MAX_CHARS = 24
    /** About 4 morae or fewer reacted to similar words most often in the study. */
    private const val SHORT_MORAE = 4.0

    /** Trimmed, single-spaced text, or null when it is empty, too long or has no letters. */
    fun clean(text: String): String? = text.trim().replace(Regex("\\s+"), " ")
        .takeIf { t -> t.length in 1..MAX_CHARS && t.any { it.isLetter() } && t.none { it.isISOControl() } }

    fun warnings(text: String, lang: String): Set<Warning> = buildSet {
        val t = clean(text) ?: return@buildSet
        if (morae(t, lang) <= SHORT_MORAE) add(Warning.SHORT)
        val n = normalize(t)
        if (EVERYDAY.any { close(n, it) }) add(Warning.EVERYDAY)
    }

    /**
     * Rough spoken length in Japanese morae: kana exactly; a kanji as 2 (Japanese) or 1.3 (Chinese syllable); other
     * scripts 1.5 per vowel group. The recording's real length is checked as well ([ClipCheck.SHORT_WARN_MS]).
     */
    fun morae(text: String, lang: String): Double {
        var m = 0.0; var vowel = false
        for (c in text.lowercase()) {
            val isVowel = c in VOWELS
            m += when {
                c in SMALL_KANA -> 0.0
                c in '\u3041'..'\u3096' || c in '\u30a1'..'\u30fa' || c == 'ー' -> 1.0
                Character.isIdeographic(c.code) -> if (lang == "zh") 1.3 else 2.0
                isVowel && !vowel -> 1.5
                c.isDigit() -> 2.0
                else -> 0.0
            }
            vowel = isVowel
        }
        return m
    }

    /** Lower case, katakana as hiragana, letters and digits only. */
    private fun normalize(t: String) = t.lowercase().map { if (it in '\u30a1'..'\u30f6') it - 0x60 else it }
        .filter { it.isLetterOrDigit() || it == 'ー' }.joinToString("")

    private fun close(a: String, b: String): Boolean = a == b || (minOf(a.length, b.length) >= 4 && distance(a, b) <= 1)

    private fun distance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val cur = IntArray(b.length + 1); cur[0] = i + 1
            for (j in b.indices) cur[j + 1] = minOf(prev[j + 1] + 1, cur[j] + 1, prev[j] + if (a[i] == b[j]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    private const val VOWELS = "aeiouyāáǎàēéěèīíǐìōóǒòūúǔù"
    private const val SMALL_KANA = "ゃゅょぁぃぅぇぉゎャュョァィゥェォヮ"

    /** Things people say all day. */
    private val EVERYDAY = ("おはよう おはようございます こんにちは こんばんは ありがとう ありがとうございます すみません ごめん ごめんなさい " +
        "ごめんね もしもし おやすみ おやすみなさい ただいま おかえり おかえりなさい いただきます ごちそうさま いってきます いってらっしゃい " +
        "おつかれ おつかれさま お疲れ様 おねがい おねがいします お願いします だいじょうぶ 大丈夫 わかった 分かった そうですね そうだね " +
        "なるほど ちょっと ちょっとまって ちょっと待って ほんとう 本当 ほんとに ねえ ねえねえ みんな おかあさん お母さん おとうさん お父さん " +
        "おにいちゃん おねえちゃん ママ パパ でんわ 電話 テレビ ごはん ご飯 コーヒー きょう 今日 あした 明日 きのう 昨日 いま 今 " +
        "hello hi hey heythere goodmorning goodnight goodbye thankyou thanks please sorry excuseme okay ok yes no " +
        "whatsup comeon letsgo waitaminute really mom dad coffee music phone today tomorrow " +
        "你好 您好 早上好 晚上好 晚安 再见 谢谢 谢谢你 对不起 不好意思 没关系 请问 好的 知道了 等一下 怎么了 什么 妈妈 爸爸 电话 今天 " +
        "明天 现在 我们 大家").split(' ').map { normalize(it) }.toSet()
}
