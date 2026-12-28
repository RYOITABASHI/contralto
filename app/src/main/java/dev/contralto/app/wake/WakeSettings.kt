package dev.contralto.app.wake

import android.content.Context
import android.content.SharedPreferences
import dev.contralto.core.wake.WakeSensitivity
import java.io.File

/** Always-on wake word settings (SharedPreferences "wake"). Off by default: the owner opts in on Contralto's screen. */
class WakeSettings internal constructor(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("wake", Context.MODE_PRIVATE))

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(v) = prefs.edit().putBoolean("enabled", v).apply()

    /** The owner read and accepted the first-run explanation (green mic indicator, battery, privacy). */
    var introAccepted: Boolean
        get() = prefs.getBoolean("intro_accepted", false)
        set(v) = prefs.edit().putBoolean("intro_accepted", v).apply()

    var sensitivity: WakeSensitivity
        get() = WakeSensitivity.parse(prefs.getString("sensitivity", null))
        set(v) = prefs.edit().putString("sensitivity", v.name).apply()

    var listenWithScreenOff: Boolean
        get() = prefs.getBoolean("screen_off", true)
        set(v) = prefs.edit().putBoolean("screen_off", v).apply()

    /** The wake word also works while Contralto speaks or runs a command: it falls silent, holds still and listens. */
    var talkOver: Boolean
        get() = prefs.getBoolean("talk_over", true)
        set(v) = prefs.edit().putBoolean("talk_over", v).apply()

    /**
     * 「呼び方」: a phrase id from wake_models.json; null = the phrase for Contralto's language. An id the spec no longer
     * has falls back to the language phrase ([dev.contralto.core.wake.WakeModelSpec.resolve]).
     */
    var phraseId: String?
        get() = prefs.getString("phrase", null)?.takeIf { it.isNotBlank() }
        set(v) = prefs.edit().apply { if (v.isNullOrBlank()) remove("phrase") else putString("phrase", v) }.apply()

    companion object {
        /**
         * Models live in Contralto's private storage (not bundled yet): files/wake/wake_models.json + the .onnx files it
         * names. Copy with `adb push <dir> /data/local/tmp/wake` then `adb shell run-as dev.contralto.app cp -r
         * /data/local/tmp/wake files/` (debug builds).
         */
        fun modelDir(context: Context): File = File(context.applicationContext.filesDir, "wake")
    }
}
