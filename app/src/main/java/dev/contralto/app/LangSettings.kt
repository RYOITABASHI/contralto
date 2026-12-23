package dev.contralto.app

import android.content.Context
import android.content.res.Resources
import dev.contralto.core.i18n.Lang
import dev.contralto.core.i18n.LangDetect
import dev.contralto.core.i18n.LangSetting
import java.util.Locale

/**
 * Contralto's language setting (SharedPreferences "lang"): "auto" by default (the device language when it is ja / en / zh,
 * else English), or a fixed language. Read on every command, so a change applies to the next one.
 */
class LangSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("lang", Context.MODE_PRIVATE)

    var setting: LangSetting
        get() = LangSetting.parse(prefs.getString("setting", null))
        set(v) = prefs.edit().putString("setting", v.name).apply()

    /** The setting resolved against the device language: what Contralto listens for and speaks by default. */
    val lang: Lang get() = setting.resolve(deviceTag())

    /** The language of one command: its script, else the setting ([LangDetect.decide]). */
    fun decide(command: String): Lang = LangDetect.decide(command, lang)

    companion object {
        /** The device's (system) language, not the app's. */
        fun deviceTag(): String? = runCatching { Resources.getSystem().configuration.locales[0].toLanguageTag() }.getOrNull()

        /** TTS locale of [lang]; Japanese is exactly the locale Contralto always used. */
        fun ttsLocale(lang: Lang): Locale = if (lang == Lang.JA) Locale.JAPAN else Locale.forLanguageTag(lang.speechTag)
    }
}
