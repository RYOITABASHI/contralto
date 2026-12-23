package dev.contralto.core.tts

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Where remote audio is played (AudioTrack in the app, a recorder in tests). Called from one thread. */
interface PcmSink {
    /** Before the first write, and again when a later chunk comes in another format. */
    fun start(format: PcmFormat)
    /** Blocking write (may return early after [stop]). */
    fun write(bytes: ByteArray)
    /** Blocks until everything written has been played, then releases the output (at once after [stop]). */
    fun finish()
    /** Stops at once and drops what is buffered. Any thread; idempotent. */
    fun stop()
}

/**
 * One utterance spoken by the remote TTS server: the text is cut into [chunks] (SentenceChunker), each chunk is one
 * request, played as its audio streams in. The next chunk is requested as soon as the previous one has been fully
 * received (while it still plays), so a long reply has no gaps on a fast server.
 *
 * Fallback rules ([run]'s [Outcome]):
 *  - no first audio within [firstAudioMs] of [run] starting, or any error before it → [Outcome.Fallback] from chunk 0:
 *    the caller speaks the whole text with the system voice;
 *  - a later chunk fails or stalls for [stallMs] → the audio already received is played out, then
 *    [Outcome.Fallback] from that chunk (the caller speaks the rest with the system voice);
 *  - [cancel] (STOP, or a new utterance) → [Outcome.Cancelled], the sink is stopped at once.
 * Blocking: call [run] on a worker thread, once.
 */
class RemoteSpeech(
    private val client: RemoteTtsClient,
    private val sink: PcmSink,
    val chunks: List<String>,
    private val lang: String,
    private val voice: String,
    private val firstAudioMs: Long,
    private val stallMs: Long = maxOf(3_000L, firstAudioMs * 2),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    sealed class Outcome {
        object Completed : Outcome()
        object Cancelled : Outcome()
        /** Speak [rest] with the system voice. [audioPlayed]: some remote audio was heard before the failure. */
        data class Fallback(val fromChunk: Int, val rest: String, val error: RemoteTtsException, val audioPlayed: Boolean) : Outcome()
    }

    private sealed class Item {
        class Format(val format: PcmFormat) : Item()
        class Data(val bytes: ByteArray) : Item()
        object End : Item()
        class Fail(val error: RemoteTtsException) : Item()
    }

    private val cancelled = AtomicBoolean(false)
    /** Set when [run] returns: no more requests (a late prefetch must not start one). */
    private val finished = AtomicBoolean(false)
    private val fetches = arrayOfNulls<Fetch>(chunks.size)
    @Volatile private var runner: Thread? = null

    /** Milliseconds from [run] to the first audio written to the sink (-1 until then). */
    @Volatile var firstAudioAfterMs: Long = -1
        private set

    private inner class Fetch(val index: Int) : Thread("contralto-tts-fetch-$index") {
        val queue = LinkedBlockingQueue<Item>()
        val call = client.call(chunks[index], lang, voice)

        init { isDaemon = true }

        override fun run() {
            try {
                client.open(call).use { stream ->
                    queue.put(Item.Format(stream.format))
                    while (true) {
                        val bytes = stream.read() ?: break
                        if (bytes.isNotEmpty()) queue.put(Item.Data(bytes))
                    }
                }
                queue.put(Item.End)
                startFetch(index + 1) // prefetch: the next chunk synthesizes while this one plays
            } catch (e: RemoteTtsException) {
                queue.put(Item.Fail(e))
            } catch (e: Exception) {
                queue.put(Item.Fail(RemoteTtsClient.classify(e as? java.io.IOException ?: java.io.IOException(e), call)))
            }
        }
    }

    @Synchronized private fun startFetch(i: Int): Fetch? {
        if (i >= chunks.size || cancelled.get() || finished.get()) return null
        return fetches[i] ?: Fetch(i).also { fetches[i] = it; it.start() }
    }

    fun run(): Outcome {
        check(runner == null) { "run() once" }
        runner = Thread.currentThread()
        val start = clock()
        var format: PcmFormat? = null
        var played = false
        try {
            for (i in chunks.indices) {
                val fetch = startFetch(i) ?: return Outcome.Cancelled
                while (true) {
                    if (cancelled.get()) return Outcome.Cancelled
                    val wait = if (played) stallMs else firstAudioMs - (clock() - start)
                    val item = if (wait <= 0) null else try { fetch.queue.poll(wait, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { null }
                    if (cancelled.get()) return Outcome.Cancelled
                    when (item) {
                        null -> {
                            val what = if (played) "stalled for $stallMs ms" else "no audio within $firstAudioMs ms"
                            return fallback(i, RemoteTtsException(RemoteTtsException.Kind.TIMEOUT, "chunk $i: $what"), played)
                        }
                        is Item.Format -> if (item.format != format) {
                            if (format != null) sink.finish()
                            sink.start(item.format); format = item.format
                        }
                        is Item.Data -> {
                            sink.write(item.bytes)
                            if (!played) { played = true; firstAudioAfterMs = clock() - start }
                        }
                        Item.End -> break
                        is Item.Fail -> return if (item.error.kind == RemoteTtsException.Kind.CANCELLED && cancelled.get()) Outcome.Cancelled
                            else fallback(i, item.error, played)
                    }
                }
            }
            if (cancelled.get()) return Outcome.Cancelled
            if (format != null) sink.finish()
            return if (cancelled.get()) Outcome.Cancelled else Outcome.Completed
        } finally {
            finished.set(true)
            cancelFetches()
            if (cancelled.get()) { sink.stop(); sink.finish() } // finish() after stop() only releases
            runner = null
            Thread.interrupted() // a cancel() interrupt must not leak into the worker's next task
        }
    }

    private fun fallback(i: Int, error: RemoteTtsException, played: Boolean): Outcome {
        cancelFetches()
        if (played) sink.finish() // let the audio already received play out before the system voice continues
        return if (cancelled.get()) Outcome.Cancelled
        else Outcome.Fallback(i, SentenceChunker.joinAll(chunks.drop(i)), error, played)
    }

    /** STOP / a newer utterance: from any thread. */
    fun cancel() {
        if (!cancelled.compareAndSet(false, true)) return
        cancelFetches()
        sink.stop()
        runner?.interrupt()
    }

    @Synchronized private fun cancelFetches() {
        for (f in fetches) f?.call?.cancel()
    }
}
