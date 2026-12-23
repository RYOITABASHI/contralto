package dev.contralto.core.i18n

import java.text.Normalizer

/**
 * A language Contralto understands and speaks. Japanese is the default and the reference: every other language is added
 * next to it, never by changing it (docs/i18n.md).
 */
enum class Lang(
    /** ISO 639-1 code. */
    val code: String,
    /** BCP 47 tag for the speech recognizer and the TTS voice. */
    val speechTag: String,
) {
    JA("ja", "ja-JP"),
    EN("en", "en-US"),
    /** Simplified Chinese (Mandarin, mainland). Traditional Chinese is not covered yet. */
    ZH("zh", "zh-CN");

    companion object {
        /** "ja", "ja-JP", "en_GB", "zh-Hans-CN", "cmn-Hans-CN" → the language, or null when Contralto does not support it. */
        fun fromTag(tag: String?): Lang? {
            val l = tag?.trim()?.replace('_', '-')?.substringBefore('-')?.lowercase() ?: return null
            if (l == "cmn") return ZH // Mandarin, as some recognizers name it
            return entries.firstOrNull { it.code == l }
        }
    }
}

/**
 * The user's language setting: [AUTO] (the default: the device language when it is ja / en / zh, else English) or a
 * fixed language. A Japanese device is Japanese, exactly as before the setting existed.
 */
enum class LangSetting {
    AUTO, JA, EN, ZH;

    /** The language this setting means on a device whose locale is [deviceTag]. */
    fun resolve(deviceTag: String?): Lang = when (this) {
        AUTO -> Lang.fromTag(deviceTag) ?: Lang.EN
        JA -> Lang.JA
        EN -> Lang.EN
        ZH -> Lang.ZH
    }

    companion object {
        /** Stored name → setting; anything unknown (or nothing stored) is [AUTO], the default. */
        fun parse(stored: String?): LangSetting = entries.firstOrNull { it.name.equals(stored?.trim(), ignoreCase = true) } ?: AUTO
    }
}

/**
 * The language of one utterance, from the characters the recognizer wrote, falling back to the setting.
 *
 *  - Any kana → Japanese (only Japanese writes kana).
 *  - Han characters without kana are ambiguous: 「設定」「電卓」 are Japanese as well as Chinese-looking. The setting
 *    decides (JA → Japanese, ZH → Chinese). With the setting on English, characters only Simplified Chinese uses
 *    (设, 开, 吗, …) make it Chinese; otherwise Japanese.
 *  - Latin letters only (no kana, no Han) → English: "open settings" is English whatever the setting.
 *  - Nothing to go by (digits, punctuation) → the setting.
 */
object LangDetect {
    /** Always [lang]: the decision used where no setting is wired (tests, debug). */
    fun fixed(lang: Lang): (String) -> Lang = { lang }

    /** The app's name in front ([AppName]) does not count: 「コントラルト、open settings」 is English. */
    fun decide(text: String, preferred: Lang): Lang {
        val s = Normalizer.normalize(AppName.strip(text), Normalizer.Form.NFKC)
        var han = false
        var latin = false
        var zhOnly = false
        for ((i, ch) in s.withIndex()) {
            when {
                isKana(ch) -> return Lang.JA
                isHan(ch) -> { han = true; if (ch in SIMPLIFIED_ONLY || isZhParticle(s, i)) zhOnly = true }
                ch in 'a'..'z' || ch in 'A'..'Z' -> latin = true
            }
        }
        return when {
            // Kana-less Chinese reads as Chinese whatever the setting (simplified-only characters or particles);
            // other kanji-only text follows the setting, Japanese unless it is Chinese.
            han -> if (zhOnly || preferred == Lang.ZH) Lang.ZH else Lang.JA
            latin -> Lang.EN
            else -> preferred
        }
    }

    /**
     * A Chinese particle at [i] of kana-less [s]: 吗 呢 吧 嘛 anywhere; 了 not ending a Japanese word (終了, 完了 …);
     * 的 not inside a Japanese word (目的, 標的 …) — that is, after a Han character other than those, before another
     * Han character or at the end (我的设置, 是的).
     */
    private fun isZhParticle(s: String, i: Int): Boolean {
        val ch = s[i]
        if (ch in "吗呢吧嘛") return true
        if (ch != '了' && ch != '的') return false
        val prev = s.getOrNull(i - 1)?.takeIf { isHan(it) } ?: return false
        val next = s.getOrNull(i + 1)
        return when (ch) {
            '了' -> prev !in JA_BEFORE_LIAO
            else -> prev !in JA_BEFORE_DE && (next == null || isHan(next) || !next.isLetterOrDigit())
        }
    }

    /** Japanese words ending in 了: 終了 完了 修了 満了 魅了 未了 校了 読了 投了 議了. */
    private const val JA_BEFORE_LIAO = "終完修満魅未校読投議"
    /** Japanese words with 的 after a kanji: 目的 標的 端的 射的 私的 公的 法的 知的 病的 劇的 質的 量的 静的 動的 性的 美的 … */
    private const val JA_BEFORE_DE = "目標端射私公法知病劇質量静動性美詩史具体比較積極消極基本一全部表面内外感情理論実際効果圧倒経済社会政治技術科学心物数"

    fun isKana(ch: Char): Boolean =
        ch in '\u3041'..'\u309F' || ch in '\u30A0'..'\u30FF' || ch in '\u31F0'..'\u31FF' || ch in '\uFF66'..'\uFF9F'

    fun isHan(ch: Char): Boolean = ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF' || ch in '\uF900'..'\uFAFF'

    /**
     * Common characters written only in Simplified Chinese (Japanese uses a different form or never uses them), so
     * a kana-less utterance with one of them is not Japanese.
     */
    private const val SIMPLIFIED_ONLY =
        "们这个么吗呢吧请给让开关设时钟计网络蓝图视频乐话联录闹调显搜输击页动东车发滚应确认读说问" +
            "钮键标签栏总还对错为长门间无线专业买卖钱银单帮该谁闭启换删从过头边实现进远"
}
