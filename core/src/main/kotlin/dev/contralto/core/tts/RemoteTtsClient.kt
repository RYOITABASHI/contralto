package dev.contralto.core.tts

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Linear PCM, signed 16-bit little-endian, interleaved. */
data class PcmFormat(val sampleRate: Int, val channels: Int = 1) {
    val frameBytes: Int get() = 2 * channels
}

class RemoteTtsException(val kind: Kind, message: String, cause: Throwable? = null) : IOException(message, cause) {
    enum class Kind {
        /** Connection refused / no route / DNS (or refused by the endpoint guard). */
        UNREACHABLE,
        /** No first audio in time, or the stream stalled. */
        TIMEOUT,
        /** 5xx / 408 / 429: the server is up but could not speak now. */
        SERVER,
        /** Other 4xx: this language / voice / text is not offered. The server is fine (no breaker failure). */
        REJECTED,
        /** Not the audio the contract promises (content type, sample rate, channels). */
        PROTOCOL,
        CANCELLED,
    }

    /** Counts toward [TtsBreaker]: the server is unreachable or misbehaving. */
    val isServerFailure: Boolean get() = kind != Kind.REJECTED && kind != Kind.CANCELLED
}

/**
 * Client of Contralto's remote TTS API (contract: docs/tts-server.md). One request per text chunk:
 * `POST {base}/v1/tts {"text","lang","voice","format":"pcm16","sample_rate"}` → 200 with a chunked body of raw PCM
 * (s16le) described by the headers `Content-Type: audio/pcm`, `X-Audio-Sample-Rate`, `X-Audio-Channels`.
 * `GET {base}/v1/health` → 200 when ready (the breaker's recovery probe).
 *
 * The caller vets the endpoint and passes a guarded client (EndpointGuard in the app: phone / LAN / Tailscale only,
 * no redirects). The text is sent as given: Contralto normalizes the reading before this (ReadingNormalizer).
 */
class RemoteTtsClient(private val http: OkHttpClient, endpoint: String) {
    val base: String = baseOf(endpoint)

    /** A not-yet-executed request (so it can be cancelled from another thread). */
    fun call(text: String, lang: String, voice: String, sampleRate: Int = PREFERRED_RATE): Call {
        val body = buildJsonObject {
            put("text", text)
            put("lang", lang)
            put("voice", voice.ifBlank { "default" })
            put("format", "pcm16")
            put("sample_rate", sampleRate)
        }.toString().toRequestBody(JSON)
        return http.newCall(Request.Builder().url("$base/v1/tts").post(body).header("Accept", "audio/pcm").build())
    }

    /** Executes [call] and checks the headers. Blocking; throws [RemoteTtsException]. */
    fun open(call: Call): Stream {
        val response = try { call.execute() } catch (e: IOException) { throw classify(e, call) }
        try {
            if (!response.isSuccessful) {
                val code = response.code
                val kind = if (code >= 500 || code == 408 || code == 429) RemoteTtsException.Kind.SERVER else RemoteTtsException.Kind.REJECTED
                val detail = runCatching { response.body?.source()?.readUtf8(256) }.getOrNull().orEmpty().replace('\n', ' ')
                throw RemoteTtsException(kind, "HTTP $code $detail".trim())
            }
            return Stream(response, formatOf(response))
        } catch (e: Throwable) {
            response.close()
            throw e
        }
    }

    /** GET /v1/health → true on 200. Blocking. */
    fun health(): Boolean = runCatching {
        http.newCall(Request.Builder().url("$base/v1/health").get().build()).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    /** One response's audio. [read] returns whole frames only (a chunk may split a sample anywhere). */
    class Stream internal constructor(private val response: Response, val format: PcmFormat) : Closeable {
        private val source = response.body!!.source()
        private val aligner = PcmAligner(format.frameBytes)
        private val buf = ByteArray(8192)

        /** The next aligned bytes (possibly empty), or null at the end. Throws [RemoteTtsException]. */
        fun read(): ByteArray? {
            while (true) {
                val n = try { source.read(buf) } catch (e: IOException) { throw classify(e, null) }
                if (n < 0) return null
                val out = aligner.push(buf, n)
                if (out.isNotEmpty()) return out
            }
        }

        override fun close() = response.close()
    }

    companion object {
        const val PREFERRED_RATE = 24_000
        private val JSON = "application/json; charset=utf-8".toMediaType()

        /** "http://h:8092", "http://h:8092/", "http://h:8092/v1" → "http://h:8092". */
        fun baseOf(endpoint: String): String {
            val t = endpoint.trim().trimEnd('/')
            return if (t.endsWith("/v1")) t.dropLast(3) else t
        }

        internal fun formatOf(r: Response): PcmFormat {
            val type = r.header("Content-Type").orEmpty().lowercase()
            if (!type.startsWith("audio/pcm")) throw RemoteTtsException(RemoteTtsException.Kind.PROTOCOL, "content type '$type', want audio/pcm")
            val enc = r.header("X-Audio-Format")?.lowercase()
            if (enc != null && enc != "s16le") throw RemoteTtsException(RemoteTtsException.Kind.PROTOCOL, "format $enc, want s16le")
            val rate = r.header("X-Audio-Sample-Rate")?.trim()?.toIntOrNull()
                ?: throw RemoteTtsException(RemoteTtsException.Kind.PROTOCOL, "no X-Audio-Sample-Rate")
            if (rate !in 8_000..48_000) throw RemoteTtsException(RemoteTtsException.Kind.PROTOCOL, "sample rate $rate")
            val ch = r.header("X-Audio-Channels")?.trim()?.toIntOrNull() ?: 1
            if (ch !in 1..2) throw RemoteTtsException(RemoteTtsException.Kind.PROTOCOL, "channels $ch")
            return PcmFormat(rate, ch)
        }

        internal fun classify(e: IOException, call: Call?): RemoteTtsException = when {
            e is RemoteTtsException -> e
            call?.isCanceled() == true -> RemoteTtsException(RemoteTtsException.Kind.CANCELLED, "cancelled", e)
            e is SocketTimeoutException -> RemoteTtsException(RemoteTtsException.Kind.TIMEOUT, e.message ?: "timeout", e)
            e is ConnectException || e is UnknownHostException -> RemoteTtsException(RemoteTtsException.Kind.UNREACHABLE, e.message ?: "unreachable", e)
            e is InterruptedIOException -> RemoteTtsException(RemoteTtsException.Kind.CANCELLED, e.message ?: "interrupted", e)
            else -> RemoteTtsException(RemoteTtsException.Kind.UNREACHABLE, e.message ?: e.javaClass.simpleName, e)
        }
    }
}

/** Re-cuts a byte stream into whole PCM frames, carrying a split frame over to the next chunk. */
class PcmAligner(private val frameBytes: Int) {
    private val carry = ByteArray(frameBytes)
    private var carried = 0

    fun push(src: ByteArray, len: Int): ByteArray {
        val total = carried + len
        val usable = total - total % frameBytes
        val out = ByteArray(usable)
        if (usable > 0) {
            System.arraycopy(carry, 0, out, 0, carried)
            System.arraycopy(src, 0, out, carried, usable - carried)
            val left = total - usable
            System.arraycopy(src, len - left, carry, 0, left)
            carried = left
        } else {
            System.arraycopy(src, 0, carry, carried, len)
            carried = total
        }
        return out
    }
}
