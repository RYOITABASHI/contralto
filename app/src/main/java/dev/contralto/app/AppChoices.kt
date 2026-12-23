package dev.contralto.app

import android.content.Context

/**
 * The user's answers to "which app did you mean?" (AppChoice): spoken name → package, kept as the user's own alias
 * for that app so the same name is not asked again. Cleared from the settings screen or the debug op choices:clear.
 */
class AppChoices(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("app_choices", Context.MODE_PRIVATE)
    fun all(): Map<String, String> = prefs.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()

    fun remember(spoken: String, packageName: String) {
        prefs.edit().putString(spoken.trim(), packageName).apply()
    }

    /** Forget the choice for [word] (and the other spoken names of the same app); the number of entries removed. */
    fun forget(word: String): Int {
        val keys = dev.contralto.core.rules.ChoiceForget.keys(prefs.all.keys, word)
        if (keys.isNotEmpty()) prefs.edit().apply { keys.forEach { remove(it) } }.apply()
        return keys.size
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    val size: Int get() = prefs.all.size
}
