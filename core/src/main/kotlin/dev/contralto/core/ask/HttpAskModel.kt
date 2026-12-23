package dev.contralto.core.ask

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One endpoint the owner configured as a remote AI server. */
data class AskEndpoint(val baseUrl: String, val model: String, val apiKey: String? = null, val thinking: Boolean? = null)

/**
 * The chat client of the ask loop. The endpoints are tried in order until one answers, then that one is kept. The caller
 * passes a [client] that may only reach the owner's own network, and only remote endpoints (never the on-device model).
 * Errors are codes: no request or response text ever leaves this class in an exception.
 */
class HttpAskModel(private val client: OkHttpClient, private val endpoints: List<AskEndpoint>) : AskModel, ChoiceModel {
    private var kept: AskEndpoint? = null

    override suspend fun reply(messages: List<AskMessage>): String = first(messages, 320, null)

    override suspend fun choose(messages: List<AskMessage>, options: List<String>): String? {
        val format = buildJsonObject {
            put("type", "json_schema")
            putJsonObject("json_schema") {
                put("name", "choice")
                put("strict", true)
                putJsonObject("schema") {
                    put("type", "object")
                    putJsonObject("properties") { putJsonObject("answer") { put("type", "string"); putJsonArray("enum") { options.forEach { add(it) } } } }
                    putJsonArray("required") { add("answer") }
                    put("additionalProperties", false)
                }
            }
        }
        val raw = first(messages, 32, format)
        return runCatching { Json.parseToJsonElement(raw.trim()).jsonObject["answer"]!!.jsonPrimitive.contentOrNull }.getOrNull()?.takeIf { it in options }
    }

    private suspend fun first(messages: List<AskMessage>, maxTokens: Int, format: JsonObject?): String {
        var code = "no endpoint"
        for (e in kept?.let { listOf(it) } ?: endpoints) {
            try {
                return post(e, messages, maxTokens, format).also { kept = e }
            } catch (x: AskModelException) { code = x.code }
        }
        throw AskModelException(code)
    }

    private suspend fun post(e: AskEndpoint, messages: List<AskMessage>, maxTokens: Int, format: JsonObject?): String {
        val body = buildJsonObject {
            put("model", e.model)
            put("temperature", 0)
            put("max_tokens", maxTokens)
            format?.let { put("response_format", it) }
            put("cache_prompt", true)
            e.thinking?.let { t -> putJsonObject("chat_template_kwargs") { put("enable_thinking", t) } }
            putJsonArray("messages") { messages.forEach { m -> addJsonObject { put("role", m.role); put("content", m.content) } } }
        }
        val request = Request.Builder().url(e.baseUrl.trimEnd('/') + "/chat/completions").post(body.toString().toRequestBody(JSON))
            .apply { e.apiKey?.takeIf { it.isNotBlank() }?.let { header("Authorization", "Bearer $it") } }.build()
        val (status, text) = call(client.newCall(request))
        if (status !in 200..299) throw AskModelException("http $status")
        return runCatching {
            Json.parseToJsonElement(text).jsonObject["choices"]!!.jsonArray[0].jsonObject["message"]!!.jsonObject["content"]!!.jsonPrimitive.contentOrNull
        }.getOrNull() ?: throw AskModelException("bad response")
    }

    /** Cancelled (the request is dropped at once) when the coroutine is: STOP, or another app in front. */
    private suspend fun call(call: Call): Pair<Int, String> = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(AskModelException("network")) }
            override fun onResponse(call: Call, response: Response) {
                val r = try { response.use { it.code to it.body?.string().orEmpty() } } catch (_: IOException) { null }
                if (!cont.isActive) return
                if (r == null) cont.resumeWithException(AskModelException("network")) else cont.resume(r)
            }
        })
    }

    private companion object { val JSON = "application/json; charset=utf-8".toMediaType() }
}

/**
 * Ends a wait for the server as soon as the owner says STOP or another app comes to the front: [check] runs every
 * [everyMs] next to the call; when it throws, the call is cancelled and the reason is passed on. [check] gets true for
 * the first look, which sets what "the app in front" is.
 */
class WatchedModel(private val inner: AskModel, private val everyMs: Long = 400, private val check: suspend (first: Boolean) -> Unit) : AskModel {
    override suspend fun reply(messages: List<AskMessage>): String = coroutineScope {
        check(true)
        val call = async { inner.reply(messages) }
        // The reason is a value, not a failure: a STOP may be a CancellationException, which a failed child would hide.
        val reason = async {
            var e: Throwable? = null
            while (e == null) { delay(everyMs); e = runCatching { check(false) }.exceptionOrNull() }
            e
        }
        try {
            select { call.onAwait { it }; reason.onAwait { throw it } }
        } finally {
            call.cancel()
            reason.cancel()
        }
    }
}
