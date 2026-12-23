package dev.contralto.app.wake

import android.content.SharedPreferences
import dev.contralto.core.wake.WakeSensitivity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class WakeSettingsTest {
    @Test fun phraseIdPersistsAndNullMeansLanguage() {
        val prefs = MemoryPrefs()
        val s = WakeSettings(prefs)
        assertNull(s.phraseId) // fresh install: the phrase for Contralto's language
        s.phraseId = "ja_hey"
        assertEquals("ja_hey", WakeSettings(prefs).phraseId) // a new instance (another screen / the service) sees it
        assertEquals("ja_hey", prefs.getString("phrase", null))
        s.phraseId = null // 「言語に合わせる（自動）」
        assertNull(WakeSettings(prefs).phraseId)
        assertFalse(prefs.contains("phrase"))
        s.phraseId = "  "
        assertNull(s.phraseId)
    }

    @Test fun otherWakeSettingsKeepTheirValues() {
        val prefs = MemoryPrefs()
        val s = WakeSettings(prefs)
        s.sensitivity = WakeSensitivity.HIGH
        s.phraseId = "en_contralto"
        assertEquals(WakeSensitivity.HIGH, WakeSettings(prefs).sensitivity)
        assertEquals("en_contralto", WakeSettings(prefs).phraseId)
    }
}

/** In-memory SharedPreferences (unit tests run on the JVM without Android's implementation). */
internal class MemoryPrefs : SharedPreferences {
    private val map = mutableMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = map.toMutableMap()
    override fun getString(key: String, defValue: String?) = map[key] as String? ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: MutableSet<String>?) = map[key] as MutableSet<String>? ?: defValues
    override fun getInt(key: String, defValue: Int) = map[key] as Int? ?: defValue
    override fun getLong(key: String, defValue: Long) = map[key] as Long? ?: defValue
    override fun getFloat(key: String, defValue: Float) = map[key] as Float? ?: defValue
    override fun getBoolean(key: String, defValue: Boolean) = map[key] as Boolean? ?: defValue
    override fun contains(key: String) = key in map
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val puts = mutableMapOf<String, Any?>()
        private val removes = mutableSetOf<String>()
        private var clear = false
        override fun putString(key: String, value: String?) = apply { puts[key] = value }
        override fun putStringSet(key: String, values: MutableSet<String>?) = apply { puts[key] = values }
        override fun putInt(key: String, value: Int) = apply { puts[key] = value }
        override fun putLong(key: String, value: Long) = apply { puts[key] = value }
        override fun putFloat(key: String, value: Float) = apply { puts[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { puts[key] = value }
        override fun remove(key: String) = apply { removes += key }
        override fun clear() = apply { clear = true }
        override fun commit(): Boolean {
            if (clear) map.clear()
            removes.forEach { map.remove(it) }
            for ((k, v) in puts) if (v == null) map.remove(k) else map[k] = v // Android: a null value removes the key
            return true
        }
        override fun apply() { commit() }
    }
}
