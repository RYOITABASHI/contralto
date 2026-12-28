package dev.contralto.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import dev.contralto.core.tts.RemoteSpeech
import dev.contralto.core.tts.RemoteTtsClient
import dev.contralto.core.tts.SentenceChunker
import dev.contralto.core.tts.TtsBreaker
import java.util.Locale
import java.util.concurrent.Executors

/**
 * TextToSpeech wrapper (ja-JP by default), preferring an offline voice.
 * THREADING: call from the main thread. speak() before the engine is ready is queued
 * (only the most recent text is kept) and spoken once initialisation finishes.
 *
 * REMOTE VOICE (TtsSettings.engine = REMOTE, docs/tts-server.md): the reply is read by the AI server's TTS and played
 * here through an AudioTrack with the same attributes; focus, silent caption and haptics are decided before the engine
 * is chosen, so they behave the same. No first audio in time / an error → the system voice reads it (same utterance
 * id, so focus is released by the same rule); the circuit breaker skips the server after repeated failures.
 */
class Speaker(context: Context, private val locale: Locale = Locale.JAPAN) {
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    @Volatile var ready = false
        private set
    /** Null until ready; describes the outcome of init (engine, voice, offline or not, problems). */
    @Volatile var statusMessage: String? = null
        private set
    var onReady: ((Boolean) -> Unit)? = null
    private var pending: (() -> Unit)? = null
    private var counter = 0
    /** Media volume 0 / muted: shows what would have been said ([SilentCaption]); prompts also buzz and stay. */
    var onSilent: ((text: String, plan: dev.contralto.core.mode.SilentCaption.Plan) -> Unit)? = null
    /** A prompt (confirmation / chooser) was answered or timed out. */
    var onPromptDone: (() -> Unit)? = null
    private val audio = appContext.getSystemService(AudioManager::class.java)
    private val attrs = AudioAttributes.Builder()
        .setUsage(TTS_USAGE).setContentType(TTS_CONTENT).build()
    /**
     * Transient, may-duck focus while speaking: a video / music in the other split pane (or anywhere) is ducked, never
     * paused by Contralto's speech. Released when the utterance ends.
     */
    private val focus = AudioFocusRequest.Builder(TTS_FOCUS)
        .setAudioAttributes(attrs).setWillPauseWhenDucked(false).setOnAudioFocusChangeListener { }.build()

    init {
        tts = TextToSpeech(appContext) { status ->
            val engine = tts
            if (status != TextToSpeech.SUCCESS || engine == null) {
                statusMessage = "TTS init failed (status=$status)"
                onReady?.invoke(false)
                return@TextToSpeech
            }
            val langResult = engine.setLanguage(locale)
            if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                statusMessage = "TTS language ${locale.toLanguageTag()} unavailable (result=$langResult, engine=${engine.defaultEngine})"
                onReady?.invoke(false)
                return@TextToSpeech
            }
            engine.setAudioAttributes(attrs)
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { if (utteranceId == handoff) handoff = null }
                // Only the CURRENT utterance's end releases focus: QUEUE_FLUSH stops the previous one, and its onStop
                // used to abandon the focus just requested for the new one (no ducking while it spoke, 2026-12-18).
                override fun onDone(utteranceId: String?) { releaseIfCurrent(utteranceId) }
                @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) { releaseIfCurrent(utteranceId) }
                override fun onStop(utteranceId: String?, interrupted: Boolean) { releaseIfCurrent(utteranceId) }
            })
            val voice = pickOfflineVoice(engine)
            if (voice != null) engine.voice = voice
            val chosen = engine.voice
            statusMessage = "engine=${engine.defaultEngine} voice=${chosen?.name} offline=${chosen?.isNetworkConnectionRequired == false}"
            ready = true
            onReady?.invoke(true)
            // A remote utterance fell back before the engine was ready: read the rest now (if still the current one).
            pendingFallback?.let { (id, spoken) -> pendingFallback = null; if (id == current) speakSystem(engine, id, spoken) }
            pending?.let { pending = null; it() }
        }
    }

    private fun pickOfflineVoice(engine: TextToSpeech): Voice? =
        runCatching { engine.voices }.getOrNull().orEmpty()
            .filter { it.locale.language == locale.language && !it.isNetworkConnectionRequired && !it.features.orEmpty().contains("notInstalled") }
            .maxByOrNull { it.quality }

    /** What is being read out may be interrupted by the wake word ([dev.contralto.core.wake.WakePolicy.mayTalkOver]). */
    @Volatile var talkOver = false
        private set

    /** Speaks [text], interrupting anything currently spoken. [prompt]: a question awaiting the owner's answer. */
    fun speak(text: String, prompt: Boolean = false) = speak(text, prompt, null)

    /** Speaks [text] with a voice that works on the phone alone: not the server's, not one that needs the network. Without one, [instead] is said. */
    fun speakOnPhone(text: String, instead: String) = speak(text, false, instead)

    private fun speak(text: String, prompt: Boolean, instead: String?) {
        val wanted = languageOf?.invoke()
        wanted?.let { l -> if (!useLanguage(l)) onLanguageMissing?.invoke(l) }
        val a = audio
        if (a != null) {
            val vol = runCatching { a.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(1)
            val muted = runCatching { a.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(false)
            dev.contralto.core.mode.SilentCaption.plan(vol, muted, prompt)?.let { onSilent?.invoke(text, it) }
        }
        talkOver = dev.contralto.core.wake.WakePolicy.mayTalkOver(text, prompt)
        cancelRemote() // a new utterance interrupts the remote one, like QUEUE_FLUSH does for the system voice
        val lang = wanted ?: voiceLang
        if (instead == null && speakRemote(text, lang)) return
        val engine = tts
        if (!ready || engine == null) { pending = { speak(text, prompt, instead) }; return }
        val id = "contralto-${counter++}"
        current = id
        audio?.requestAudioFocus(focus)
        // Only the spoken form is rewritten (numbers, units, app names, URLs, codes: docs/tts-eval.md); the silent
        // caption above and every log keep the original text. The text's language decides, else the voice's.
        val local = instead == null || runCatching { engine.voice?.isNetworkConnectionRequired == false }.getOrDefault(false)
        engine.speak(spokenForm(if (local) text else instead!!, lang), TextToSpeech.QUEUE_FLUSH, null, id)
    }

    private fun speakSystem(engine: TextToSpeech, id: String, spoken: String) {
        handoff = id
        engine.speak(spoken, TextToSpeech.QUEUE_FLUSH, null, id)
    }

    // ---- remote voice (AI server)

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newCachedThreadPool { r -> Thread(r, "contralto-tts-remote").apply { isDaemon = true } }
    private val breaker = TtsBreaker()
    private var remoteKey: String? = null
    private var remoteClient: RemoteTtsClient? = null
    /** The remote utterance being fetched / played (main thread). */
    private var remote: RemoteSpeech? = null
    /** A fallback handed to the system voice that has not started yet: still "speaking" for [isSpeaking]. */
    @Volatile private var handoff: String? = null
    /** A fallback that came before the system engine was ready: (utterance id, spoken text). */
    private var pendingFallback: Pair<String, String>? = null

    /** Starts [text] on the remote voice if it is configured and the breaker allows; false = use the system voice. */
    private fun speakRemote(text: String, lang: Locale): Boolean {
        val url = ttsSettings.remoteEndpoint ?: return false
        val voice = ttsSettings.voice
        val key = "$url|$voice"
        if (key != remoteKey) { remoteKey = key; remoteClient = RemoteTtsClient(dev.contralto.app.Components.ttsHttp, url); breaker.reset() }
        val client = remoteClient ?: return false
        when (breaker.decide()) {
            TtsBreaker.Decision.REMOTE -> {}
            TtsBreaker.Decision.SYSTEM -> return false
            TtsBreaker.Decision.SYSTEM_AND_PROBE -> {
                worker.execute {
                    val ok = client.health()
                    breaker.probed(ok)
                    Log.i(TAG, "breaker probe ${if (ok) "ok: remote again" else "failed"} -> ${breaker.state()}")
                }
                return false
            }
        }
        val spoken = spokenForm(text, lang, remote = true)
        val chunks = SentenceChunker.chunks(spoken)
        if (chunks.isEmpty()) return false
        val id = "contralto-${counter++}"
        current = id
        if (ready) tts?.stop() // the system voice may still be reading the previous reply
        audio?.requestAudioFocus(focus)
        val r = RemoteSpeech(client, AudioTrackSink(attrs), chunks, lang.language, voice, ttsSettings.firstAudioMs.toLong())
        remote = r
        worker.execute {
            val out = try { r.run() } catch (e: Exception) {
                RemoteSpeech.Outcome.Fallback(0, spoken, dev.contralto.core.tts.RemoteTtsException(
                    dev.contralto.core.tts.RemoteTtsException.Kind.PROTOCOL, e.toString(), e), false)
            }
            when (out) {
                RemoteSpeech.Outcome.Completed -> { breaker.success(); Log.i(TAG, "remote ok first=${r.firstAudioAfterMs}ms chunks=${chunks.size}") }
                RemoteSpeech.Outcome.Cancelled -> Log.i(TAG, "remote cancelled")
                is RemoteSpeech.Outcome.Fallback -> {
                    if (out.error.isServerFailure) breaker.failure()
                    Log.w(TAG, "remote fallback ${out.error.kind} chunk=${out.fromChunk}/${chunks.size} played=${out.audioPlayed}: ${out.error.message} -> breaker ${breaker.state()}")
                }
            }
            main.post { remoteEnded(r, id, out) }
        }
        return true
    }

    private fun remoteEnded(r: RemoteSpeech, id: String, out: RemoteSpeech.Outcome) {
        if (remote !== r) return // stopped, or a newer utterance took over
        remote = null
        if (out !is RemoteSpeech.Outcome.Fallback) { releaseIfCurrent(id); return }
        if (id != current) return
        val engine = tts
        // the remote form keeps quote brackets (MioTTS); the system voice gets them removed as usual
        val rest = dev.contralto.core.speech.ReadingNormalizer.dropQuotes(out.rest)
        if (!ready || engine == null) { pendingFallback = id to rest; return }
        speakSystem(engine, id, rest) // the rest (or all of it) in the system voice; its end releases the focus
    }

    private fun cancelRemote() {
        remote?.let { remote = null; it.cancel() }
        pendingFallback = null
        handoff = null
    }

    @Volatile private var current: String? = null

    private val ttsSettings = TtsSettings(appContext)

    /** [remote]: for the AI server's voice (MioTTS), which keeps quote brackets 「」 (see ReadingNormalizer). */
    private fun spokenForm(text: String, l: Locale, remote: Boolean = false): String {
        val lang = dev.contralto.core.i18n.Lang.fromTag(l.language) ?: return text
        // The Japanese voice says コントラルト even with the normalizer off (it would spell the Latin name).
        if (!ttsSettings.normalize) return dev.contralto.core.speech.ReadingNormalizer.appName(text, lang)
        val full = ttsSettings.jaFullNumbers
        return runCatching { dev.contralto.core.speech.ReadingNormalizer.normalize(text, lang, full, keepQuotes = remote) }.getOrDefault(text)
    }

    private fun releaseIfCurrent(id: String?) {
        if (id == handoff) handoff = null
        if (FocusOwner.releases(current, id)) { current = null; release() }
    }

    private fun release() { audio?.abandonAudioFocusRequest(focus) }

    fun promptDone() { onPromptDone?.invoke() }

    // ---- per-utterance language (i18n): the voice follows the language of the command being answered.

    /** The language to speak the next text in (Contralto: the running command's language); null keeps the voice. */
    var languageOf: (() -> Locale?)? = null
    /** Called once per language with no offline voice; the text is spoken in the current voice. */
    var onLanguageMissing: ((Locale) -> Unit)? = null
    private var voiceLang: Locale = locale
    private val missing = HashSet<String>()

    /**
     * Switches the voice to [l] (an installed offline voice only, never a network one). False, with the voice
     * unchanged, when there is none or the engine is not ready.
     */
    fun useLanguage(l: Locale): Boolean {
        if (l.language == voiceLang.language) return true
        val engine = tts
        if (!ready || engine == null || l.language in missing) return false
        val voice = runCatching { engine.voices }.getOrNull().orEmpty()
            .filter { it.locale.language == l.language && !it.isNetworkConnectionRequired && !it.features.orEmpty().contains("notInstalled") }
            .maxByOrNull { it.quality }
        val before = engine.voice
        if (voice == null || engine.setVoice(voice) != TextToSpeech.SUCCESS) {
            missing += l.language
            if (before != null) engine.voice = before
            return false
        }
        voiceLang = l
        return true
    }

    /** True from the moment a remote reply is requested until it (or its system-voice fallback) has been read. */
    fun isSpeaking(): Boolean = remote != null || handoff != null || tts?.isSpeaking == true

    fun stop() { pending = null; cancelRemote(); tts?.stop(); release() }

    fun shutdown() {
        cancelRemote()
        worker.shutdown()
        tts?.stop()
        release()
        tts?.shutdown()
        tts = null
        ready = false
    }

    companion object {
        private const val TAG = "contralto.tts"
        /**
         * Media usage: the volume keys / media volume control Contralto's voice (media volume at 0 = silent, as the owner
         * expects). USAGE_ASSISTANT has its own volume on One UI and spoke at media volume 0 (regression, 2026-12-18).
         * A navigation-guidance usage may come later for driving mode, only as an explicit setting.
         */
        const val TTS_USAGE = AudioAttributes.USAGE_MEDIA
        const val TTS_CONTENT = AudioAttributes.CONTENT_TYPE_SPEECH
        /** Ducks (never pauses) other audio while speaking. */
        const val TTS_FOCUS = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
    }
}

/** Which utterance's end releases audio focus: only the one being spoken now (pure, unit-tested). */
internal object FocusOwner {
    fun releases(current: String?, ended: String?): Boolean = current != null && ended == current
}
