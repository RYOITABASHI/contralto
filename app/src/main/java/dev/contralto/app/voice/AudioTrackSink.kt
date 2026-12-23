package dev.contralto.app.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import dev.contralto.core.tts.PcmFormat
import dev.contralto.core.tts.PcmSink

/**
 * Plays the remote voice's PCM with the same attributes as the system voice ([Speaker.TTS_USAGE] media /
 * [Speaker.TTS_CONTENT] speech): the media volume controls it, volume 0 is silent. Audio focus is the Speaker's (held
 * for the whole utterance, remote or fallback). One instance per utterance; [stop] from any thread, then [finish]
 * (on the worker) releases the track.
 */
class AudioTrackSink(private val attrs: AudioAttributes) : PcmSink {
    @Volatile private var track: AudioTrack? = null
    @Volatile private var stopped = false
    private var framesWritten = 0L
    private var frameBytes = 2

    override fun start(format: PcmFormat) {
        if (stopped) return
        release()
        val mask = if (format.channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(format.sampleRate).setChannelMask(mask).build()
        val min = AudioTrack.getMinBufferSize(format.sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        // ~250 ms of buffer: small enough that STOP is immediate, large enough to ride out network jitter.
        val size = maxOf(min, format.sampleRate * format.frameBytes / 4)
        track = AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(fmt).setBufferSizeInBytes(size)
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        frameBytes = format.frameBytes
        framesWritten = 0
    }

    override fun write(bytes: ByteArray) {
        val t = track ?: return
        if (stopped) return
        var off = 0
        while (off < bytes.size && !stopped) {
            val n = t.write(bytes, off, bytes.size - off)
            if (n <= 0) return
            off += n
            if (t.playState != AudioTrack.PLAYSTATE_PLAYING && !stopped) t.play()
        }
        framesWritten += off / frameBytes
    }

    override fun finish() {
        val t = track ?: return
        if (!stopped && framesWritten > 0) {
            if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play() // shorter than the buffer: never started
            runCatching { t.stop() } // MODE_STREAM: plays what is buffered, then stops
            // Wait for the last frame (bounded: the audio's own length plus a margin).
            val rate = t.sampleRate.coerceAtLeast(1)
            val deadline = System.currentTimeMillis() + 1000 + framesWritten * 1000 / rate
            try {
                while (!stopped && System.currentTimeMillis() < deadline &&
                    (t.playbackHeadPosition.toLong() and 0xffffffffL) < framesWritten) Thread.sleep(20)
            } catch (_: InterruptedException) { /* cancelled: release now */ }
        }
        release()
    }

    override fun stop() {
        stopped = true
        // pause + flush drop the buffer; stop() also interrupts a write blocked in another thread (native interrupt).
        track?.let { t -> runCatching { t.pause(); t.flush(); t.stop() } }
    }

    private fun release() {
        val t = track ?: return
        track = null
        runCatching { t.stop() }
        t.release()
    }
}
