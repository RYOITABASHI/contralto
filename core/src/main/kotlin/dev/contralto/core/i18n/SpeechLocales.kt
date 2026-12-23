package dev.contralto.core.i18n

/**
 * Which on-device speech model to listen with. Contralto never uses a cloud recognizer or a network voice
 * (CLAUDE.md); when the model for the wanted language is not on the phone, it listens in one that is.
 */
object SpeechLocales {
    /** Fallback order when the wanted language has no on-device model: Japanese (Contralto's default), English, Chinese. */
    private val ORDER = listOf(Lang.JA, Lang.EN, Lang.ZH)

    /** The recognizer's choice: the language and the exact tag to ask for. */
    data class Choice(val lang: Lang, val tag: String) {
        fun fellBackFrom(wanted: Lang): Boolean = lang != wanted
    }

    /**
     * [installed]: the recognizer's installed on-device languages (BCP 47), or empty / null when it cannot say
     * (API < 33): then [wanted] is tried as it is. An installed regional variant is used as installed
     * ("en-GB" when that is the English model on the phone).
     */
    fun recognizer(wanted: Lang, installed: List<String>?): Choice {
        if (installed.isNullOrEmpty()) return Choice(wanted, wanted.speechTag)
        tagIn(wanted, installed)?.let { return Choice(wanted, it) }
        for (l in ORDER) tagIn(l, installed)?.let { return Choice(l, it) }
        return Choice(wanted, wanted.speechTag)
    }

    /**
     * What the recognizer calls [lang] in its own list [tags], or null when it is not there. Google's calls Mandarin
     * "cmn-Hans-CN", not "zh-CN", so a model is asked for by the name in the list.
     */
    fun tagIn(lang: Lang, tags: List<String>): String? =
        tags.firstOrNull { it.replace('_', '-').equals(lang.speechTag, ignoreCase = true) }
            ?: tags.firstOrNull { Lang.fromTag(it) == lang && !(lang == Lang.ZH && isTraditional(it)) }

    /** zh-TW / zh-HK / zh-Hant: not the Simplified Chinese Contralto supports. */
    private fun isTraditional(tag: String): Boolean {
        val t = tag.replace('_', '-').lowercase()
        return t.contains("hant") || t.endsWith("-tw") || t.endsWith("-hk") || t.endsWith("-mo")
    }
}
