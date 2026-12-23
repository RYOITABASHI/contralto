package dev.contralto.app.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import dev.contralto.core.i18n.Lang
import dev.contralto.core.i18n.SpeechLocales
import dev.contralto.core.voice.CommandHearing
import dev.contralto.core.voice.StopWords

/** Availability of fully on-device recognition for the configured language. */
sealed class VoiceStatus {
    /** On-device recognizer exists and the language model is installed (or could not be checked on API < 33). */
    data class Ready(val language: String, val installedLanguages: List<String>) : VoiceStatus()
    /** Recognizer exists but the language model is missing / not downloaded yet. */
    data class ModelMissing(
        val language: String,
        val installed: List<String>,
        val pending: List<String>,
        val supported: List<String>,
    ) : VoiceStatus()
    /** No on-device recognition service on this device. Contralto never falls back to a cloud recognizer. */
    object Unavailable : VoiceStatus()

    fun describe(): String = when (this) {
        is Ready -> "ready ($language, installed=$installedLanguages)"
        is ModelMissing -> "model missing for $language (installed=$installed pending=$pending supported=$supported)"
        Unavailable -> "on-device speech recognition unavailable"
    }
}

interface VoiceListener {
    /** Interim text; may be revised. */
    fun onPartial(text: String)
    /** Final text. [latencyMs] = end-of-speech to final result, or -1 if end-of-speech was not seen. */
    fun onFinal(text: String, latencyMs: Long)
    /** A partial or final result is a stop utterance. Fired at most once per start(). */
    fun onStopWord()
    /** [code] is a SpeechRecognizer.ERROR_* value, or [ERROR_ON_DEVICE_UNAVAILABLE]. */
    fun onError(code: Int, message: String)
}

/**
 * On-device-only speech recognition (API 31+). Never uses the cloud recognizer.
 *
 * THREADING: every method must be called on the main thread (SpeechRecognizer requirement);
 * listener callbacks are delivered on the main thread.
 * Permission: RECORD_AUDIO must already be granted.
 */
class VoiceInput(context: Context, var language: String = "ja-JP") {
    companion object {
        const val ERROR_ON_DEVICE_UNAVAILABLE = -100

        /** The recognizer's own name of a language found on the phone ("cmn-Hans-CN" for Chinese). Main thread only. */
        private val tags = mutableMapOf<Lang, String>()

        /** No on-device model for the language: something the user can put right by downloading it. */
        fun isModelMissing(code: Int): Boolean =
            code == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE || code == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
    }

    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var listener: VoiceListener? = null
    private var stopFired = false
    private var endOfSpeechAt = 0L
    /** Looking up the model's name before listening; [stop] and [cancel] end that too. */
    private var lookingUp = false

    /**
     * Listening for a command, not for the answer to a question: ends by itself when the words stop changing
     * ([CommandHearing]).
     */
    var forCommand = false
    private var hearing: CommandHearing? = null
    /** Words were heard, but no result came of them: ask for them again. */
    var lostWords = false
        private set
    private val main = Handler(Looper.getMainLooper())
    private val finish = Runnable { recognizer?.stopListening() }

    fun isOnDeviceAvailable(): Boolean = SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)

    private fun baseIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
    }

    /**
     * Asynchronously reports whether the language model is installed. On API < 33 the model state
     * cannot be queried, so Ready is returned when the service exists.
     */
    fun status(callback: (VoiceStatus) -> Unit) {
        if (!isOnDeviceAvailable()) { callback(VoiceStatus.Unavailable); return }
        if (Build.VERSION.SDK_INT < 33) { callback(VoiceStatus.Ready(language, emptyList())); return }
        val r = ensureRecognizer() ?: run { callback(VoiceStatus.Unavailable); return }
        r.checkRecognitionSupport(baseIntent(), appContext.mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(s: RecognitionSupport) {
                val installed = s.installedOnDeviceLanguages
                val lang = Lang.fromTag(language)
                val ok = if (lang != null) SpeechLocales.tagIn(lang, installed) != null else installed.any { sameLang(it, language) }
                callback(
                    if (ok) VoiceStatus.Ready(language, installed)
                    else VoiceStatus.ModelMissing(language, installed, s.pendingOnDeviceLanguages, s.supportedOnDeviceLanguages)
                )
            }
            override fun onError(error: Int) {
                // Could not query; assume the service works and let start() surface language errors.
                callback(VoiceStatus.Ready(language, emptyList()))
            }
        })
    }

    fun start(listener: VoiceListener) {
        this.listener = listener
        main.removeCallbacks(finish)
        lostWords = false
        hearing = if (forCommand) CommandHearing() else null
        stopFired = false
        endOfSpeechAt = 0L
        val r = ensureRecognizer()
        if (r == null) {
            listener.onError(
                ERROR_ON_DEVICE_UNAVAILABLE,
                "On-device speech recognition is not available on this device; Contralto will not use the cloud recognizer.",
            )
            return
        }
        val lang = Lang.fromTag(language)
        // Japanese is asked for as it always was; another language by the name its model has on this phone.
        if (lang == null || lang == Lang.JA || Build.VERSION.SDK_INT < 33) { r.startListening(baseIntent()); return }
        tags[lang]?.let { language = it; r.startListening(baseIntent()); return }
        lookingUp = true
        r.checkRecognitionSupport(baseIntent(), appContext.mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(s: RecognitionSupport) {
                val installed = SpeechLocales.tagIn(lang, s.installedOnDeviceLanguages)
                if (installed != null) tags[lang] = installed
                go(installed ?: SpeechLocales.tagIn(lang, s.supportedOnDeviceLanguages))
            }
            override fun onError(error: Int) = go(null)
            private fun go(tag: String?) {
                if (!lookingUp) return
                lookingUp = false
                if (tag != null) language = tag
                r.startListening(baseIntent())
            }
        })
    }

    /** Stop listening and deliver the final result for what was heard so far. */
    fun stop() {
        if (lookingUp) { lookingUp = false; listener?.onFinal("", -1L) } else recognizer?.stopListening()
    }

    /** Abort the current session without a result. */
    fun cancel() { lookingUp = false; main.removeCallbacks(finish); recognizer?.cancel() }

    fun destroy() {
        lookingUp = false
        main.removeCallbacks(finish)
        recognizer?.destroy()
        recognizer = null
        listener = null
    }

    private fun ensureRecognizer(): SpeechRecognizer? {
        recognizer?.let { return it }
        if (!isOnDeviceAvailable()) return null
        return SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext).also {
            it.setRecognitionListener(internalListener)
            recognizer = it
        }
    }

    private fun sameLang(a: String, b: String) =
        a.replace('_', '-').equals(b.replace('_', '-'), ignoreCase = true) ||
            a.substringBefore('-').equals(b.substringBefore('-'), ignoreCase = true)

    private fun fireStopOnce() {
        if (!stopFired) { stopFired = true; listener?.onStopWord() }
    }

    private val internalListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
        override fun onEndOfSpeech() { endOfSpeechAt = SystemClock.elapsedRealtime() }

        override fun onPartialResults(partialResults: Bundle?) {
            val text = firstResult(partialResults) ?: return
            listener?.onPartial(text)
            if (StopWords.isStop(text)) fireStopOnce()
            hearing?.let { h ->
                val now = SystemClock.elapsedRealtime()
                h.partial(text, now)
                main.removeCallbacks(finish)
                if (!stopFired) h.endsInMs(now)?.let { main.postDelayed(finish, it) }
            }
        }

        override fun onResults(results: Bundle?) {
            val now = SystemClock.elapsedRealtime()
            val all = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val text = all?.firstOrNull().orEmpty()
            main.removeCallbacks(finish)
            lostWords = !stopFired && hearing?.lost(text) == true
            logHeard("final", text.length)
            if (all != null && all.any { StopWords.isStop(it) }) fireStopOnce()
            val latency = if (endOfSpeechAt > 0) now - endOfSpeechAt else -1L
            listener?.onFinal(text, latency)
        }

        override fun onError(error: Int) {
            if (isModelMissing(error)) Lang.fromTag(language)?.let { tags.remove(it) }
            main.removeCallbacks(finish)
            logHeard("error $error", 0)
            val noResult = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            lostWords = noResult && !stopFired && hearing?.lost("") == true
            listener?.onError(error, describeError(error))
        }
    }

    /** Lengths only: what was said is never logged. */
    private fun logHeard(end: String, finalChars: Int) {
        hearing?.let { Log.i("contralto.voice", "$end lang=$language partials=${it.partials} heardChars=${it.heard.length} finalChars=$finalChars") }
    }

    private fun firstResult(b: Bundle?): String? =
        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

    private fun describeError(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network timeout"
        SpeechRecognizer.ERROR_NETWORK -> "network error"
        SpeechRecognizer.ERROR_AUDIO -> "audio recording error"
        SpeechRecognizer.ERROR_SERVER -> "recognizer service error"
        SpeechRecognizer.ERROR_CLIENT -> "client error"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "no speech heard"
        SpeechRecognizer.ERROR_NO_MATCH -> "no match"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "recognizer busy"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "RECORD_AUDIO permission missing"
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "too many requests"
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "recognizer service disconnected"
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "language $language not supported by the on-device recognizer"
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "language $language model not installed (see docs/voice.md)"
        SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT -> "cannot check language support"
        SpeechRecognizer.ERROR_CANNOT_LISTEN_TO_DOWNLOAD_EVENTS -> "cannot listen to model download events"
        else -> "unknown error $code"
    }
}
