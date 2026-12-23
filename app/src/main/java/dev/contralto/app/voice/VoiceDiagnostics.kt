package dev.contralto.app.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import java.util.Locale

/**
 * Builds a human-readable voice report for [language] (Contralto's language setting, BCP 47). Call from the main thread;
 * result is delivered on the main thread.
 */
object VoiceDiagnostics {

    fun report(context: Context, language: String = "ja-JP", onReport: (String) -> Unit) {
        val app = context.applicationContext
        val sb = StringBuilder()
        sb.appendLine("== Speech recognition ==")
        val available = SpeechRecognizer.isOnDeviceRecognitionAvailable(app)
        sb.appendLine("on-device recognition available: $available (API ${Build.VERSION.SDK_INT})")
        val services = app.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .joinToString { it.serviceInfo.packageName }
        sb.appendLine("recognition services visible: ${services.ifEmpty { "(none visible)" }}")

        val input = VoiceInput(app, language)
        input.status { st ->
            sb.appendLine("language $language: ${st.describe()}")
            input.destroy()
            sb.appendLine()
            sb.appendLine("== Text to speech ==")
            val holder = arrayOfNulls<TextToSpeech>(1)
            holder[0] = TextToSpeech(app) { code ->
                val tts = holder[0]
                if (code != TextToSpeech.SUCCESS || tts == null) {
                    sb.appendLine("TTS init failed (status=$code)")
                } else {
                    sb.appendLine("default engine: ${tts.defaultEngine}")
                    sb.appendLine("engines: ${tts.engines.joinToString { it.name }}")
                    val locale = Locale.forLanguageTag(language)
                    val code = locale.language
                    val r = tts.isLanguageAvailable(locale)
                    sb.appendLine("$language availability code: $r (>=0 available, -1 missing data, -2 unsupported)")
                    val voices = runCatching { tts.voices }.getOrNull().orEmpty().filter { it.locale.language == code }
                    val offline = voices.filter { !it.isNetworkConnectionRequired }
                    sb.appendLine("$code voices: ${voices.size}, offline: ${offline.size}")
                    voices.take(12).forEach {
                        sb.appendLine("  ${it.name} q=${it.quality} network=${it.isNetworkConnectionRequired}")
                    }
                    if (offline.isEmpty()) sb.appendLine("WARNING: no offline $code voice; Contralto falls back to the Japanese voice (see docs/voice.md, docs/i18n.md)")
                }
                tts?.shutdown()
                onReport(sb.toString())
            }
        }
    }
}
