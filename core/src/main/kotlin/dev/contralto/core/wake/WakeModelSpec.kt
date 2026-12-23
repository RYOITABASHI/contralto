package dev.contralto.core.wake

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json

/**
 * `wake_models.json`, next to the model files in Contralto's private storage (files/wake/). Not bundled in the APK yet:
 * the owner copies the folder (see docs/wakeword.md). File names must be plain names inside that folder.
 *
 * ```json
 * { "version": 1,
 *   "frontend": { "mel": "melspectrogram.onnx", "embedding": "embedding_model.onnx" },
 *   "phrases": [ { "id": "ja_contralto", "lang": "ja", "text": "コントラルト", "head": "head_ja_contralto.onnx",
 *                  "thresholds": { "low": 0.999, "normal": 0.995, "high": 0.98 } } ] }
 * ```
 */
@Serializable
data class WakeModelSpec(
    val version: Int,
    val frontend: Frontend,
    val phrases: List<Phrase>,
) {
    @Serializable
    data class Frontend(val mel: String, val embedding: String)

    @Serializable
    data class Phrase(
        val id: String,
        val lang: String,
        val text: String,
        val head: String,
        val thresholds: Thresholds,
        /** Embeddings (80 ms each) the head looks at; its input is window * 96 floats. */
        val window: Int = WakePipeline.EMB_WINDOW,
        /** The owner's own phrase (trained on this phone, [withCustom]); never read from wake_models.json. */
        @Transient val custom: Boolean = false,
    )

    /** LOW sensitivity = strictest threshold (fewest false wakes). */
    @Serializable
    data class Thresholds(
        @SerialName("low") val low: Float,
        @SerialName("normal") val normal: Float,
        @SerialName("high") val high: Float,
    ) {
        fun of(s: WakeSensitivity): Float = when (s) {
            WakeSensitivity.LOW -> low
            WakeSensitivity.NORMAL -> normal
            WakeSensitivity.HIGH -> high
        }
    }

    fun phrase(id: String?): Phrase? = phrases.firstOrNull { it.id == id }

    /** The phrase for a language (ja / en / zh), else the first one. */
    fun phraseFor(lang: String): Phrase? = phrases.firstOrNull { it.lang == lang } ?: phrases.firstOrNull()

    /** The owner's choice ([id], from WakeSettings) if the spec still has it, else the phrase for [lang]. */
    fun resolve(id: String?, lang: String): Phrase? = phrase(id) ?: phraseFor(lang)

    /**
     * The phrases the owner can pick from (Contralto's settings): one entry per distinct [Phrase.text], in spec order.
     * When several phrases share a text (e.g. "Contralto" for en and zh), the one for [lang] wins, else the first.
     * The owner's own phrase is always its own entry, even when its text equals a shipped one.
     */
    fun choices(lang: String): List<Phrase> =
        phrases.groupBy { it.custom to it.text }.values.map { same -> same.firstOrNull { it.lang == lang } ?: same.first() }

    /** This spec plus the owner's own phrase, last, so the shipped phrases stay the default for every language. */
    fun withCustom(p: Phrase?): WakeModelSpec =
        if (p == null) this else copy(phrases = phrases.filter { it.id != p.id } + p)

    /** Every file the spec names (all must exist before the detector starts). */
    fun files(): List<String> = listOf(frontend.mel, frontend.embedding) + phrases.map { it.head }

    companion object {
        const val FILE = "wake_models.json"
        private val json = Json { ignoreUnknownKeys = true }
        private val SAFE_NAME = Regex("[A-Za-z0-9._-]{1,80}")

        /** Parses and validates; null (never an exception) for anything malformed or unsafe. */
        fun parse(text: String): WakeModelSpec? {
            val spec = runCatching { json.decodeFromString(serializer(), text) }.getOrNull() ?: return null
            if (spec.version != 1 || spec.phrases.isEmpty()) return null
            if (spec.files().any { !isSafeName(it) }) return null
            if (spec.phrases.map { it.id }.toSet().size != spec.phrases.size) return null
            val okThresholds = spec.phrases.all { p ->
                val t = p.thresholds
                listOf(t.low, t.normal, t.high).all { it in 0f..1f } && t.low >= t.normal && t.normal >= t.high &&
                    p.window in 8..64
            }
            return spec.takeIf { okThresholds }
        }

        fun isSafeName(name: String): Boolean = SAFE_NAME.matches(name) && name != "." && name != ".." && !name.startsWith(".")
    }
}
