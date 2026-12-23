package dev.contralto.app.wake

import android.content.Context
import dev.contralto.core.wake.WakeModelSpec
import dev.contralto.core.wake.WakePipeline
import dev.contralto.core.wake.enroll.CustomPhraseStore
import dev.contralto.core.wake.enroll.LinearHead
import java.io.File

/** One wake phrase's detector: 80 ms of 16 kHz PCM in, a score in [0, 1] out (null while warming up). */
interface WakeDetector : AutoCloseable {
    fun score(chunk: ShortArray): Float?
    fun reset()
}

/** The frozen front end alone, for training the owner's own phrase. */
interface WakeFeatures : AutoCloseable {
    val mel: WakePipeline.MelModel
    val embedding: WakePipeline.EmbeddingModel
}

/** Why the detector could not be created (shown on Contralto's screen and in the notification). */
enum class WakeUnavailable { RUNTIME_NOT_BUILT, NO_MODELS, BAD_SPEC, MISSING_FILE, LOAD_FAILED }

object WakeDetectors {
    sealed class Result {
        data class Ok(val detector: WakeDetector, val phrase: WakeModelSpec.Phrase) : Result()
        data class Unavailable(val why: WakeUnavailable, val detail: String = "") : Result()
    }

    /** Where the model files for a phrase are, without loading them (Contralto's screen shows this). */
    sealed class Located {
        data class Ready(val phrase: WakeModelSpec.Phrase, val files: List<File>) : Located()
        data class Missing(val why: WakeUnavailable, val detail: String = "") : Located()
    }

    fun locate(context: Context, phraseId: String?, lang: String): Located {
        if (!WakeRuntime.AVAILABLE) return Located.Missing(WakeUnavailable.RUNTIME_NOT_BUILT)
        val dir = WakeSettings.modelDir(context)
        val specFile = File(dir, WakeModelSpec.FILE)
        if (!specFile.isFile) return Located.Missing(WakeUnavailable.NO_MODELS, dir.path)
        val spec = readSpec(context) ?: return Located.Missing(WakeUnavailable.BAD_SPEC)
        val phrase = spec.resolve(phraseId, lang) ?: return Located.Missing(WakeUnavailable.BAD_SPEC)
        val files = listOf(spec.frontend.mel, spec.frontend.embedding, phrase.head).map { File(dir, it) }
        files.firstOrNull { !it.isFile }?.let { return Located.Missing(WakeUnavailable.MISSING_FILE, it.name) }
        return Located.Ready(phrase, files)
    }

    /**
     * files/wake/wake_models.json, parsed and validated, plus the owner's own phrase if there is one; null when the file
     * is missing or invalid (the runtime is not needed).
     */
    fun readSpec(context: Context): WakeModelSpec? {
        val specFile = File(WakeSettings.modelDir(context), WakeModelSpec.FILE)
        if (!specFile.isFile) return null
        return runCatching { WakeModelSpec.parse(specFile.readText()) }.getOrNull()
            ?.withCustom(CustomPhraseStore(WakeSettings.modelDir(context)).load())
    }

    /** The text of the phrase the owner chose (else the language phrase), for labels; null without a valid spec. */
    fun phraseText(context: Context, phraseId: String?, lang: String): String? =
        readSpec(context)?.resolve(phraseId, lang)?.text

    /** Reads files/wake/wake_models.json and opens the models for [phraseId] (else the phrase for [lang]). */
    fun open(context: Context, phraseId: String?, lang: String): Result = when (val l = locate(context, phraseId, lang)) {
        is Located.Missing -> Result.Unavailable(l.why, l.detail)
        is Located.Ready -> runCatching {
            val (mel, embedding, head) = l.files
            val detector = if (l.phrase.custom)
                WakeRuntime.open(mel, embedding, requireNotNull(LinearHead.parse(head.readBytes())) { "damaged head" }, l.phrase.window)
            else WakeRuntime.open(mel, embedding, head, l.phrase.window)
            Result.Ok(detector, l.phrase)
        }
            .getOrElse { Result.Unavailable(WakeUnavailable.LOAD_FAILED, it.javaClass.simpleName + ": " + it.message) }
    }
}
