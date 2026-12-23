package dev.contralto.core.tts

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RemoteSpeechTest {
    private lateinit var server: MockWebServer
    private val http = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()

    @BeforeTest fun up() { server = MockWebServer(); server.start() }
    @AfterTest fun down() { runCatching { server.shutdown() } }

    private class RecordingSink : PcmSink {
        val bytes = ByteArrayOutputStream()
        val formats = ArrayList<PcmFormat>()
        var finished = 0
        @Volatile var stopped = false
        override fun start(format: PcmFormat) { formats += format }
        override fun write(bytes: ByteArray) { this.bytes.write(bytes) }
        override fun finish() { finished++ }
        override fun stop() { stopped = true }
    }

    private fun pcm(n: Int) = ByteArray(n) { (it * 7).toByte() }

    private fun audio(bytes: ByteArray, rate: Int = 44_100, chunk: Int = 1000) = MockResponse()
        .setHeader("Content-Type", "audio/pcm")
        .setHeader("X-Audio-Sample-Rate", rate.toString())
        .setHeader("X-Audio-Channels", "1")
        .setChunkedBody(Buffer().write(bytes), chunk)

    private fun speech(sink: PcmSink, text: String, firstAudioMs: Long = 1500, stallMs: Long = 3000) =
        RemoteSpeech(RemoteTtsClient(http, server.url("/").toString()), sink, SentenceChunker.chunks(text), "ja", "mio", firstAudioMs, stallMs)

    @Test fun streamsChunkedPcmAndSendsTheContractRequest() {
        val data = pcm(10_001) // odd: the last half sample is dropped
        server.enqueue(audio(data, chunk = 333)) // odd chunk size: samples split across chunks
        val sink = RecordingSink()
        val out = speech(sink, "画面を開きました").run()
        assertEquals(RemoteSpeech.Outcome.Completed, out)
        assertEquals(listOf(PcmFormat(44_100, 1)), sink.formats)
        assertContentEquals(data.copyOf(10_000), sink.bytes.toByteArray())
        assertEquals(1, sink.finished)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/tts", req.path)
        val body = Json.parseToJsonElement(req.body.readUtf8()).jsonObject
        assertEquals("画面を開きました", body["text"]!!.jsonPrimitive.content)
        assertEquals("ja", body["lang"]!!.jsonPrimitive.content)
        assertEquals("mio", body["voice"]!!.jsonPrimitive.content)
        assertEquals("pcm16", body["format"]!!.jsonPrimitive.content)
        assertEquals(RemoteTtsClient.PREFERRED_RATE, body["sample_rate"]!!.jsonPrimitive.int)
    }

    @Test fun endpointWithV1SuffixHitsTheSamePath() {
        server.enqueue(audio(pcm(100)))
        RemoteSpeech(RemoteTtsClient(http, server.url("/v1/").toString()), RecordingSink(), listOf("テスト"), "ja", "", 1500).run()
        val req = server.takeRequest()
        assertEquals("/v1/tts", req.path)
        assertTrue(req.body.readUtf8().contains("\"voice\":\"default\""))
    }

    @Test fun noFirstAudioInTimeFallsBackToTheSystemVoiceForTheWholeText() {
        server.enqueue(audio(pcm(1000)).setHeadersDelay(3, TimeUnit.SECONDS))
        val sink = RecordingSink()
        val text = "一つ目の文です。二つ目の文です。"
        val t0 = System.currentTimeMillis()
        val out = speech(sink, text, firstAudioMs = 300).run()
        val took = System.currentTimeMillis() - t0
        assertIs<RemoteSpeech.Outcome.Fallback>(out)
        assertEquals(0, out.fromChunk)
        assertEquals(text, out.rest)
        assertFalse(out.audioPlayed)
        assertEquals(RemoteTtsException.Kind.TIMEOUT, out.error.kind)
        assertTrue(out.error.isServerFailure)
        assertTrue(took < 1500, "fell back after $took ms")
        assertEquals(0, sink.bytes.size())
    }

    @Test fun headersInTimeButNoAudioIsStillATimeout() {
        server.enqueue(audio(pcm(1000)).setBodyDelay(3, TimeUnit.SECONDS))
        val out = speech(RecordingSink(), "テストです", firstAudioMs = 300).run()
        assertIs<RemoteSpeech.Outcome.Fallback>(out)
        assertEquals(RemoteTtsException.Kind.TIMEOUT, out.error.kind)
    }

    @Test fun serverErrorIsAFailureButAnUnsupportedLanguageIsNot() {
        server.enqueue(MockResponse().setResponseCode(503).setBody("loading"))
        val busy = speech(RecordingSink(), "テストです").run()
        assertIs<RemoteSpeech.Outcome.Fallback>(busy)
        assertEquals(RemoteTtsException.Kind.SERVER, busy.error.kind)
        assertTrue(busy.error.isServerFailure)

        server.enqueue(MockResponse().setResponseCode(422).setBody("{\"error\":\"lang zh not supported\"}"))
        val zh = speech(RecordingSink(), "打开设置").run()
        assertIs<RemoteSpeech.Outcome.Fallback>(zh)
        assertEquals(RemoteTtsException.Kind.REJECTED, zh.error.kind)
        assertFalse(zh.error.isServerFailure)
    }

    @Test fun wrongAudioTypeIsAProtocolError() {
        server.enqueue(MockResponse().setHeader("Content-Type", "audio/wav").setBody("RIFF...."))
        val out = speech(RecordingSink(), "テストです").run()
        assertIs<RemoteSpeech.Outcome.Fallback>(out)
        assertEquals(RemoteTtsException.Kind.PROTOCOL, out.error.kind)
        server.enqueue(MockResponse().setHeader("Content-Type", "audio/pcm").setBody("xx"))
        val noRate = speech(RecordingSink(), "テストです").run()
        assertIs<RemoteSpeech.Outcome.Fallback>(noRate)
        assertEquals(RemoteTtsException.Kind.PROTOCOL, noRate.error.kind)
    }

    @Test fun unreachableServerFallsBack() {
        val url = server.url("/").toString()
        server.shutdown()
        val out = RemoteSpeech(RemoteTtsClient(http, url), RecordingSink(), listOf("テスト"), "ja", "", 1500).run()
        assertIs<RemoteSpeech.Outcome.Fallback>(out)
        assertEquals(RemoteTtsException.Kind.UNREACHABLE, out.error.kind)
    }

    @Test fun longReplyIsOneRequestPerChunkAndALaterFailureHandsTheRestToTheSystemVoice() {
        val text = "最初の文です。" + "二番目の文はかなり長くなっています。".repeat(8) + "最後の文です。"
        val chunks = SentenceChunker.chunks(text)
        assertTrue(chunks.size >= 3, chunks.toString())
        server.enqueue(audio(pcm(2000)))
        server.enqueue(audio(pcm(2000)))
        server.enqueue(MockResponse().setResponseCode(500))
        val sink = RecordingSink()
        val out = speech(sink, text).run()
        assertIs<RemoteSpeech.Outcome.Fallback>(out)
        assertEquals(2, out.fromChunk)
        assertTrue(out.audioPlayed)
        assertEquals(SentenceChunker.joinAll(chunks.drop(2)), out.rest)
        assertEquals(4000, sink.bytes.size())
        assertEquals(1, sink.finished) // the received audio plays out before the system voice continues
        assertEquals(chunks[0], Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals(chunks[1], Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test fun aStalledStreamAfterFirstAudioFallsBackFromThatChunk() {
        server.enqueue(audio(pcm(4000), chunk = 1000).throttleBody(1000, 2, TimeUnit.SECONDS))
        val out = speech(RecordingSink(), "止まる文です。", firstAudioMs = 1500, stallMs = 300).run()
        assertIs<RemoteSpeech.Outcome.Fallback>(out)
        assertEquals(0, out.fromChunk)
        assertTrue(out.audioPlayed)
        assertEquals(RemoteTtsException.Kind.TIMEOUT, out.error.kind)
    }

    @Test fun cancelStopsAtOnce() {
        server.enqueue(audio(pcm(4000), chunk = 1000).throttleBody(1000, 1, TimeUnit.SECONDS))
        val sink = RecordingSink()
        val s = speech(sink, "長い返事です。", stallMs = 5000)
        val t = Thread { Thread.sleep(300); s.cancel() }
        t.start()
        val t0 = System.currentTimeMillis()
        assertEquals(RemoteSpeech.Outcome.Cancelled, s.run())
        assertTrue(System.currentTimeMillis() - t0 < 1500)
        assertTrue(sink.stopped)
        t.join()
    }

    @Test fun healthProbe() {
        server.enqueue(MockResponse().setBody("{\"status\":\"ok\"}"))
        assertTrue(RemoteTtsClient(http, server.url("/").toString()).health())
        assertEquals("/v1/health", server.takeRequest().path)
        server.enqueue(MockResponse().setResponseCode(503))
        assertFalse(RemoteTtsClient(http, server.url("/").toString()).health())
    }
}
