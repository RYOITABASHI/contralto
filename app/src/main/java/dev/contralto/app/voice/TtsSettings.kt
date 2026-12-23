package dev.contralto.app.voice

import android.content.Context
import dev.contralto.app.EndpointGuard

/**
 * Reading voice settings. Read on every utterance, so a change (settings screen or debug op) takes effect on the next
 * reply.
 *  - Reading normalizer switches for the device A/B (docs/tts-eval.md): debug ops "tts:norm:on|off",
 *    "tts:janum:full|dec".
 *  - Remote voice on the AI server (docs/tts-server.md): settings screen, or debug ops "tts:engine:system|remote",
 *    "tts:url:<url>", "tts:voice:<id>", "tts:timeout:<ms>".
 */
class TtsSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("contralto_tts", Context.MODE_PRIVATE)

    /** Pass replies through ReadingNormalizer before TTS (default on). */
    var normalize: Boolean
        get() = prefs.getBoolean("normalize", true)
        set(v) = prefs.edit().putBoolean("normalize", v).apply()

    /** Japanese integers as 漢数字 too ("full"); default off ("dec": only decimals), the evaluated configuration. */
    var jaFullNumbers: Boolean
        get() = prefs.getBoolean("jaFullNumbers", false)
        set(v) = prefs.edit().putBoolean("jaFullNumbers", v).apply()

    /** Which voice reads replies: the phone's offline system TTS (default) or the AI server's (with fallback). */
    var engine: Engine
        get() = if (prefs.getString("engine", null) == "remote") Engine.REMOTE else Engine.SYSTEM
        set(v) = prefs.edit().putString("engine", if (v == Engine.REMOTE) "remote" else "system").apply()

    /** The TTS server, e.g. http://100.64.0.10:8092 (no built-in address). Callers apply [EndpointGuard]. */
    var remoteUrl: String
        get() = prefs.getString("remoteUrl", "").orEmpty()
        set(v) = prefs.edit().putString("remoteUrl", v.trim()).apply()

    /** The server's voice id ("default" = the server's own default). */
    var voice: String
        get() = prefs.getString("voice", DEFAULT_VOICE)?.takeIf { it.isNotBlank() } ?: DEFAULT_VOICE
        set(v) = prefs.edit().putString("voice", v.trim()).apply()

    /** No first audio within this → the utterance is read by the system voice. */
    var firstAudioMs: Int
        get() = prefs.getInt("firstAudioMs", DEFAULT_FIRST_AUDIO_MS).coerceIn(TIMEOUT_RANGE)
        set(v) = prefs.edit().putInt("firstAudioMs", v.coerceIn(TIMEOUT_RANGE)).apply()

    /** The URL to use now, or null: engine is system, or the URL is empty / not phone / LAN / Tailscale. */
    val remoteEndpoint: String?
        get() = remoteUrl.takeIf { engine == Engine.REMOTE && it.isNotEmpty() && EndpointGuard.isLocal(it) }

    enum class Engine { SYSTEM, REMOTE }

    companion object {
        const val DEFAULT_VOICE = "default"
        const val DEFAULT_FIRST_AUDIO_MS = 1500
        val TIMEOUT_RANGE = 300..5000
    }
}
