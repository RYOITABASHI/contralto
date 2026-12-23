package dev.contralto.core.voice

import java.text.Normalizer

/**
 * Pure-Kotlin classifier for short spoken control utterances: stop / yes / no.
 *
 * Matching is deliberately strict (whole utterance must be a control phrase,
 * optionally with fillers and a polite suffix) so that real commands such as
 * 「ストップウォッチを開いて」 or 「アラームを止めて」 are never mistaken for a stop.
 * Partial recognizer results ("ストッ", "") are ignored: only complete words match.
 */
object StopWords {

    /** Lowercase, NFKC, katakana to hiragana, drop everything except letters/digits/prolonged-sound mark. */
    fun normalize(text: String): String {
        val nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase()
        val sb = StringBuilder(nfkc.length)
        for (ch in nfkc) {
            val c = if (ch in 'ァ'..'ヶ') (ch.code - 0x60).toChar() else ch
            if (c == 'ー' || Character.isLetterOrDigit(c)) sb.append(c)
        }
        return sb.toString()
    }

    private val fillers = listOf(
        "ねえ", "ねぇ", "あの", "えっと", "えーと", "ちょっと", "いったん", "一旦", "いますぐ", "今すぐ", "すぐ",
        "もう", "はやく", "早く", "いや", "あ", "えー", "おい",
    )
    private val suffixes = listOf(
        "ください", "くださーい", "くださいよ", "よ", "ね", "って", "てよ", "して", "してください", "です", "でーす",
        "please", "it", "now", "pls", "thanks", "thankyou",
        "吧", "了", "啊", "呀", "一下",
    )

    private fun build(cores: List<String>, allowSuffix: Boolean = true): Regex {
        val f = fillers.joinToString("|") { Regex.escape(it) }
        val c = cores.joinToString("|") { Regex.escape(it) }
        val s = suffixes.joinToString("|") { Regex.escape(it) }
        val suffixPart = if (allowSuffix) "(?:$s)?" else ""
        return Regex("^(?:$f)*(?:$c)+$suffixPart$")
    }

    private val stopRegex = build(
        listOf(
            "すとっぷ", "すとーっぷ", "すとっぷ", "とめて", "止めて", "とまって", "止まって", "止まれ", "とまれ",
            "やめて", "やめろ", "やめ", "止め", "ちゅうし", "中止", "きゃんせる", "まって", "待って", "待て", "まて",
            "stop", "cancel", "halt", "wait", "abort", "nevermind", "forgetit", "holdon",
            "停", "停止", "停下", "停下来", "取消", "等一下", "等等", "算了", "别动",
        )
    )

    private val yesRegex = build(
        listOf(
            "はい", "うん", "ええ", "うんうん", "はいはい", "おねがい", "お願い", "おねがいします", "お願いします",
            "おねがいね", "お願いね", "いいよ", "いいですよ", "いいです", "いいね", "どうぞ", "おっけー", "おーけー", "おっけ",
            "おけ", "ok", "okay", "yes", "yeah", "yep", "sure", "そうして", "そう", "ほんとうにおねがい",
            "yup", "goahead", "doit", "confirm", "correct", "right", "affirmative", "pleasedo", "ofcourse",
            "是", "是的", "好", "好的", "对", "对的", "可以", "行", "确认", "确定", "没问题",
        )
    )

    private val noRegex = build(
        listOf(
            "いいえ", "いえ", "いや", "いやだ", "だめ", "ダメ".lowercase(), "だめです", "だめだ", "ちがう", "違う",
            "やめて", "やめとく", "やめておく", "やめます", "しないで", "きゃんせる", "no", "nope", "cancel", "stop", "のー",
            "のーせんきゅー", "けっこうです", "結構です",
            "nah", "nothanks", "dont", "donot", "notnow", "negative",
            "不", "不是", "不要", "不用", "不行", "不对", "不可以", "不好", "别", "算了", "取消",
        )
    )

    /** True when the whole utterance is a stop word (ストップ, 止めて, やめて, 中止, キャンセル, 待って, stop, cancel ...). */
    fun isStop(text: String): Boolean = stopRegex.matches(normalize(text))

    /** True for spoken agreement (はい, うん, お願い, いいよ, OK, yes ...). */
    fun isYes(text: String): Boolean = yesRegex.matches(normalize(text))

    /** True for spoken refusal (いいえ, だめ, やめて, no ...). Note: やめて / stop / cancel are both stop and no. */
    fun isNo(text: String): Boolean = noRegex.matches(normalize(text))
}
