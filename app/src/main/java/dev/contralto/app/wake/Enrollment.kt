package dev.contralto.app.wake

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.os.SystemClock
import dev.contralto.app.R
import dev.contralto.core.wake.WakePipeline
import dev.contralto.core.wake.enroll.CustomPhraseStore
import dev.contralto.core.wake.enroll.EnrollBank
import dev.contralto.core.wake.enroll.EnrollNoise
import dev.contralto.core.wake.enroll.EnrollResult
import dev.contralto.core.wake.enroll.EnrollStage
import dev.contralto.core.wake.enroll.EnrollTrainer
import dev.contralto.core.wake.enroll.LinearHead
import java.io.File
import java.util.concurrent.Executors

/** The owner's own wake phrase on this phone: what it needs, training, storing (files/wake/custom/). */
object Enrollment {
    /** Why registering is impossible now (a string resource for the settings row), or null when everything is there. */
    fun problem(context: Context): Int? {
        if (!WakeRuntime.AVAILABLE) return R.string.enroll_no_engine
        val (mel, embedding) = frontend(context) ?: return R.string.enroll_no_engine
        if (!mel.isFile || !embedding.isFile) return R.string.enroll_no_engine
        val dir = WakeSettings.modelDir(context)
        return dataProblem(File(dir, EnrollBank.FILE), File(dir, EnrollNoise.FILE))
    }

    internal fun dataProblem(bank: File, noise: File): Int? = when {
        !bank.isFile || !noise.isFile -> R.string.enroll_no_data
        !EnrollBank.looksValid(bank) || !EnrollNoise.looksValid(noise) -> R.string.enroll_bad_data
        else -> null
    }

    private fun frontend(context: Context): Pair<File, File>? = WakeDetectors.readSpec(context)?.frontend
        ?.let { File(WakeSettings.modelDir(context), it.mel) to File(WakeSettings.modelDir(context), it.embedding) }

    /** Trains on the calling worker thread, at background priority (as are its two helpers). */
    fun train(context: Context, clips: List<ShortArray>, checkpoint: () -> Unit, progress: (EnrollStage, Float) -> Unit): EnrollResult {
        val (mel, embedding) = checkNotNull(frontend(context)) { "no front end" }
        val dir = WakeSettings.modelDir(context)
        val bank = checkNotNull(EnrollBank.read(File(dir, EnrollBank.FILE))) { "bank" }
        val noise = checkNotNull(EnrollNoise.read(File(dir, EnrollNoise.FILE))) { "noise" }
        val pool = Executors.newFixedThreadPool(2) { r ->
            Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "contralto-enroll-fit")
        }
        val before = Process.getThreadPriority(Process.myTid())
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        try {
            return WakeRuntime.features(mel, embedding).use { f ->
                EnrollTrainer(f.mel, f.embedding, bank, noise, pool = pool, checkpoint = checkpoint, progress = progress).train(clips)
            }
        } finally {
            pool.shutdownNow()
            Process.setThreadPriority(before)
        }
    }

    /** The live detector with a head that is not stored yet (the check after training). */
    fun detector(context: Context, head: LinearHead): WakeDetector {
        val (mel, embedding) = checkNotNull(frontend(context)) { "no front end" }
        return WakeRuntime.open(mel, embedding, head, head.window)
    }

    /** Stores the phrase; [select] also switches to it. True when the listening phrase changed (reload the service). */
    fun save(context: Context, text: String, result: EnrollResult, select: Boolean): Boolean =
        save(CustomPhraseStore(WakeSettings.modelDir(context)), WakeSettings(context), text, result, select)

    internal fun save(store: CustomPhraseStore, settings: WakeSettings, text: String, result: EnrollResult, select: Boolean): Boolean {
        store.save(text, result)
        if (select) settings.phraseId = CustomPhraseStore.ID
        return settings.phraseId == CustomPhraseStore.ID
    }

    /** Deletes the phrase; if it was the chosen one, back to automatic. True when the listening phrase changed. */
    fun delete(context: Context): Boolean = delete(CustomPhraseStore(WakeSettings.modelDir(context)), WakeSettings(context))

    internal fun delete(store: CustomPhraseStore, settings: WakeSettings): Boolean {
        val selected = settings.phraseId == CustomPhraseStore.ID
        if (selected) settings.phraseId = null
        store.delete()
        return selected
    }
}

/** Reads the microphone in 80 ms chunks, with the same source and format as [WakeService]. Keeps nothing itself. */
class EnrollMic(private val context: Context) {
    /**
     * Calls [onChunk] (the same array every time) until it returns false. False when the microphone could not be opened
     * or stopped delivering. Waits up to 2 s for the wake listener to let go of it first.
     */
    @SuppressLint("MissingPermission") // checked just before
    fun read(onReady: () -> Unit, onChunk: (ShortArray) -> Boolean): Boolean {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        val until = SystemClock.elapsedRealtime() + 2_000
        while (!WakeService.micFree && SystemClock.elapsedRealtime() < until) SystemClock.sleep(50)
        if (!WakeService.micFree) return false
        val min = AudioRecord.getMinBufferSize(WakePipeline.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, WakePipeline.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, WakePipeline.CHUNK_SAMPLES * 2 * 4))
        }.getOrNull() ?: return false
        val chunk = ShortArray(WakePipeline.CHUNK_SAMPLES)
        try {
            if (rec.state != AudioRecord.STATE_INITIALIZED) return false
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) return false
            onReady()
            while (true) {
                var n = 0
                while (n < chunk.size) {
                    val r = rec.read(chunk, n, chunk.size - n)
                    if (r <= 0) return false
                    n += r
                }
                if (!onChunk(chunk)) return true
            }
        } catch (e: IllegalStateException) {
            return false
        } finally {
            runCatching { rec.stop() }
            rec.release()
            chunk.fill(0)
        }
    }
}
