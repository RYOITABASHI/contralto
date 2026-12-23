package dev.contralto.core.i18n

import java.text.Normalizer

/**
 * The app's public name, Contralto, when a command addresses it: 「コントラルト、設定を開いて」, "Contralto, open
 * settings", "Hey Contralto open settings", 「Contralto，打开设置」. [strip] removes the name (and a greeting in front of
 * it) from the start of a command, in every language, before the language is decided and before any rule sees it.
 *
 * Only at the start. The Latin name must be a whole word ("contraltos" is not the name) and not followed by a
 * Japanese particle; the katakana name must not be followed by a particle (「コントラルトの曲を検索」 is about the voice type).
 * A command that is only the name becomes empty (nothing to do). The old internal name "koe" is not handled here: it
 * stays a plain filler of [dev.contralto.core.rules.CommandText.clean], exactly as before.
 */
object AppName {
    private const val SEP = "[\\s、。,.!?！？，：:~〜…]"
    private const val GREETING = "(?:(?:hey|hi|ok|okay|ヘイ|ねえ|ねぇ|嘿|喂)$SEP*)?"
    // Katakana as the Japanese recognizer writes it (with or without the long a), and the hiragana spelling.
    private const val KANA = "(?:コントラルト|コントラアルト|こんとらると)"
    // Particles after the katakana name that make it part of the sentence rather than an address.
    private const val PARTICLE = "(?:の|を|が|は|と|に|で|って|も|へ|や|から|まで|より)"
    private val PREFIX = Regex(
        "^$GREETING(?:(?:contralto|contra alto)(?=$SEP|$)(?!\\s*$PARTICLE)|$KANA(?!$PARTICLE))$SEP*",
        RegexOption.IGNORE_CASE,
    )

    /** [command] without a leading address of the app by name; unchanged when it does not start with the name. */
    fun strip(command: String): String {
        val s = Normalizer.normalize(command, Normalizer.Form.NFKC).trim()
        val m = PREFIX.find(s) ?: return command
        return s.substring(m.range.last + 1).trim()
    }
}
