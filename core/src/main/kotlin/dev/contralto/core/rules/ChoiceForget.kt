package dev.contralto.core.rules

import dev.contralto.core.i18n.Lang
import dev.contralto.core.rules.phrases.ChoicePhrases

/** 「カレンダーの選択を忘れて」: forget the remembered app choice for one spoken word (tier 0, no model). */
object ChoiceForget {
    /** The spoken app word, or null when [command] is not a forget command. */
    fun parse(command: String, lang: Lang = Lang.JA): String? {
        val t = ChoicePhrases.of(lang)
        val c = t.clean(command)
        return t.forget.firstNotNullOfOrNull { it.find(c)?.groupValues?.get(1)?.takeIf(String::isNotBlank) }
    }

    /** The remembered keys to drop for [word]: the same word, or a word of the same app group (カレンダー / calendar). */
    fun keys(saved: Set<String>, word: String): Set<String> =
        saved.filter { k -> matchKey(k) == matchKey(word) || AppAliases.sameGroup(k, word) }.toSet()
}
