package dev.contralto.core.chatgpt

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import java.io.EOFException
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

data class PlanModel(val slug: String, val name: String)

/** A question with a closed list of answers, offered to the model as a function [name] with one argument [field]. */
class PlanChoice(
    val name: String,
    val field: String,
    val options: List<String>,
    /** More closed questions in the same call. */
    val more: Map<String, List<String>> = emptyMap(),
)

class PlanRequestBody(
    val instructions: String,
    /** The Responses API's `input` items. */
    val input: JsonArray,
    val choice: PlanChoice? = null,
)

/** [choice]: the argument the model passed to the offered function, unchecked. The numbers are safe for metrics. */
class PlanReply(val text: String, val choice: String?, val inputTokens: Int?, val cachedTokens: Int?, val outputTokens: Int? = null)

/**
 * POST /v1/responses with the ChatGPT plan's token: always store:false and stream:true; only `response.completed` is an
 * answer. [CloudPolicy] is asked right before every request. Cancelling the coroutine drops the connection at once.
 * Errors are [PlanException]s with codes; no text that was sent or received is ever in one.
 */
class ResponsesClient(
    private val http: OkHttpClient,
    private val token: suspend (rejected: String?) -> String,
    private val label: (String) -> String? = { null },
    private val apiBase: String = PlanProtocol.API,
) {
    private val json = Json { ignoreUnknownKeys = true }
    /** Optional fields the server did not accept for a model: not sent again in this run of the app. */
    private val dropped = ConcurrentHashMap<String, Set<String>>()

    /** The models of this account, in the server's order. */
    suspend fun models(timeoutMs: Long = 15_000): List<PlanModel> = within(timeoutMs) {
        val raw = authorized { Request.Builder().url("$apiBase/models").header("Authorization", "Bearer $it").build() }.second
        raw.error?.let { throw failure(it.status, it.code, it.param) }
        val list = (parse(raw.body)?.get("models") as? JsonArray) ?: throw PlanException(PlanTrouble.OUTAGE, "models_reply")
        list.mapNotNull { it as? JsonObject }.filter { it.str("visibility") == "list" }
            .mapNotNull { m -> m.str("slug")?.takeIf { it.isNotBlank() }?.let { PlanModel(it, m.str("display_name")?.takeIf { n -> n.isNotBlank() } ?: it) } }
    }

    suspend fun run(model: String, request: PlanRequestBody, subject: CloudPolicy.Subject, timeoutMs: Long): PlanReply = within(timeoutMs) {
        // At most one retry per optional field, each with a different body.
        var r: Raw
        while (true) {
            val without = dropped[model].orEmpty()
            val body = body(model, request, without).toString()
            r = authorized { t ->
                // With the token in hand (getting it can take a moment): what is in front now is what counts.
                CloudPolicy.refuse(subject, label)?.let { throw PlanException(PlanTrouble.PRIVATE, it) }
                Request.Builder().url("$apiBase/responses").header("Authorization", "Bearer $t").header("Accept", EVENTS)
                    .post(body.toRequestBody(JSON)).build()
            }.second
            val field = r.error?.takeIf { it.status == 400 }?.param?.substringBefore('.')?.substringBefore('[')
            if (field == null || field !in OPTIONAL || field in without || (field == "tools" && request.choice == null)) break
            dropped[model] = without + field
        }
        r.error?.let { throw failure(it.status, it.code, it.param) }
        r.reply ?: throw PlanException(PlanTrouble.OUTAGE, "no_reply")
    }

    internal fun body(model: String, request: PlanRequestBody, without: Set<String> = emptySet()): JsonObject = buildJsonObject {
        put("model", model)
        put("instructions", request.instructions)
        put("input", request.input)
        put("store", false)
        put("stream", true)
        // Not documented for this service: taken back when refused.
        if ("reasoning" !in without) putJsonObject("reasoning") { put("effort", "low") }
        val c = request.choice
        if (c != null && "tools" !in without) putJsonArray("tools") {
            // Functions have to be in a namespace on this route.
            addJsonObject {
                put("type", "namespace"); put("name", "contralto"); put("description", "Contralto's closed questions")
                putJsonArray("tools") {
                    addJsonObject {
                        put("type", "function"); put("name", c.name); put("description", "Give the answer. Call this exactly once.")
                        putJsonObject("parameters") {
                            put("type", "object")
                            val fields = mapOf(c.field to c.options) + c.more
                            putJsonObject("properties") {
                                fields.forEach { (f, options) -> putJsonObject(f) { put("type", "string"); putJsonArray("enum") { options.forEach { add(it) } } } }
                            }
                            putJsonArray("required") { fields.keys.forEach { add(it) } }
                            put("additionalProperties", false)
                        }
                    }
                }
            }
        }
    }

    // --- the call

    private class Failed(val status: Int, val code: String, val param: String?)
    private class Raw(val body: String, val reply: PlanReply?, val error: Failed?)

    /** One request; after a 401 one more with a new token. */
    private suspend fun authorized(request: suspend (token: String) -> Request): Pair<Int, Raw> {
        val t = token(null)
        val first = send(request(t))
        return if (first.first == 401) send(request(token(t))) else first
    }

    private suspend fun <T> within(ms: Long, block: suspend () -> T): T =
        withTimeoutOrNull(ms) { Box(block()) }?.value ?: throw PlanException(PlanTrouble.TIMEOUT)

    private class Box<T>(val value: T)

    private suspend fun send(request: Request): Pair<Int, Raw> {
        val got: Any = suspendCancellableCoroutine { cont ->
            val call = http.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resume(network(e)) }
                override fun onResponse(call: Call, response: Response) {
                    val r: Any = try { response.use { it.code to read(it) } } catch (e: PlanException) { e } catch (e: IOException) { network(e) }
                        catch (_: RuntimeException) { PlanException(PlanTrouble.OUTAGE, "bad_stream") }
                    if (cont.isActive) cont.resume(r)
                }
            })
        }
        if (got is PlanException) throw got
        @Suppress("UNCHECKED_CAST")
        return got as Pair<Int, Raw>
    }

    private fun network(e: IOException) = if (e is SocketTimeoutException) PlanException(PlanTrouble.TIMEOUT) else PlanException(PlanTrouble.OUTAGE, "network")

    private fun read(r: Response): Raw {
        val src = r.body?.source() ?: return Raw("", null, Failed(r.code, "", null))
        // Decided by what was asked for: the plan's route does not always name the type of its stream.
        if (r.code == 200 && r.request.header("Accept") == EVENTS) return stream(src)
        if (src.request(MAX_BYTES)) throw PlanException(PlanTrouble.OUTAGE, "too_long")
        val text = src.readUtf8()
        if (r.code == 200) return Raw(text, null, null)
        val (code, param) = error(parse(text))
        return Raw("", null, Failed(r.code, code, param))
    }

    /** Reads events until the one that ends the answer. A stream that just stops is a failure, whatever came before. */
    private fun stream(src: BufferedSource): Raw {
        val text = StringBuilder()
        val items = ArrayList<JsonObject>()
        val data = StringBuilder()
        var size = 0L
        while (true) {
            val line = src.lineOrNull() ?: throw PlanException(PlanTrouble.OUTAGE, "stream_cut")
            size += line.length
            if (size > MAX_BYTES) throw PlanException(PlanTrouble.OUTAGE, "too_long")
            if (line.startsWith("data:")) { if (data.isNotEmpty()) data.append('\n'); data.append(line.removePrefix("data:").removePrefix(" ")); continue }
            if (line.isNotEmpty() || data.isEmpty()) continue
            val o = parse(data.toString())
            data.clear()
            when (o?.str("type")) {
                "response.output_text.delta" -> text.append(o.str("delta").orEmpty())
                "response.output_item.done" -> (o["item"] as? JsonObject)?.let(items::add)
                "response.completed" -> return Raw("", reply(o["response"] as? JsonObject, items, text.toString()), null)
                "response.failed" -> { val (c, p) = error(o["response"] as? JsonObject); return Raw("", null, Failed(0, c, p)) }
                "error" -> { val (c, p) = error(o).let { if (it.first.isEmpty()) PlanException.safeCode(o.str("code")) to o.str("param") else it }; return Raw("", null, Failed(0, c, p)) }
                "response.incomplete" -> throw PlanException(PlanTrouble.OUTAGE, "incomplete")
            }
        }
    }

    /** Null at the end of the stream, also in the middle of a line. */
    private fun BufferedSource.lineOrNull(): String? = try { readUtf8LineStrict(MAX_BYTES) } catch (_: EOFException) { null }

    private fun reply(response: JsonObject?, streamed: List<JsonObject>, deltas: String): PlanReply {
        val out = (response?.get("output") as? JsonArray)?.mapNotNull { it as? JsonObject }?.takeIf { it.isNotEmpty() } ?: streamed
        val text = out.filter { it.str("type") == "message" }.joinToString("") { m ->
            (m["content"] as? JsonArray)?.joinToString("") { (it as? JsonObject)?.takeIf { p -> p.str("type") == "output_text" }?.str("text").orEmpty() }.orEmpty()
        }.ifEmpty { deltas }
        val args = out.filter { it.str("type") == "function_call" }.mapNotNull { it.str("arguments") }.singleOrNull()
        val usage = response?.get("usage") as? JsonObject
        return PlanReply(text, args, usage.int("input_tokens"), (usage?.get("input_tokens_details") as? JsonObject).int("cached_tokens"), usage.int("output_tokens"))
    }

    private fun error(o: JsonObject?): Pair<String, String?> {
        val e = o?.get("error") as? JsonObject
        return PlanException.safeCode(e?.str("code")) to e?.str("param")
    }

    private fun failure(status: Int, code: String, param: String?): PlanException = when {
        code == "subscription_sharing_usage_limit_exceeded" -> PlanException(PlanTrouble.LIMIT, code)
        code in UNAVAILABLE -> PlanException(PlanTrouble.OUTAGE, code)
        code in BLOCKED -> PlanException(PlanTrouble.BLOCKED, code)
        code == "subscription_sharing_unsupported_capability" -> PlanException(PlanTrouble.REJECTED, if (param == "model") "model" else code)
        status == 403 -> PlanException(PlanTrouble.BLOCKED, code.ifEmpty { "http_403" })
        // A new token did not help either. The sign-in is ended only by the refresh itself.
        status == 401 -> PlanException(PlanTrouble.OUTAGE, code.ifEmpty { "http_401" })
        status == 400 || status == 404 || status == 422 -> PlanException(PlanTrouble.REJECTED, if (param == "model") "model" else code.ifEmpty { "http_$status" })
        else -> PlanException(PlanTrouble.OUTAGE, code.ifEmpty { if (status > 0) "http_$status" else "failed" })
    }

    private fun parse(s: String): JsonObject? = runCatching { json.parseToJsonElement(s) as? JsonObject }.getOrNull()
    private fun JsonObject?.int(key: String): Int? = (this?.get(key) as? JsonPrimitive)?.intOrNull

    private companion object {
        val JSON = "application/json".toMediaType()
        const val EVENTS = "text/event-stream"
        const val MAX_BYTES = 4_000_000L
        val OPTIONAL = setOf("reasoning", "tools")
        val UNAVAILABLE = setOf("subscription_sharing_usage_unavailable", "subscription_sharing_user_unavailable", "subscription_sharing_invalid_user")
        val BLOCKED = setOf("subscription_sharing_user_not_eligible", "subscription_sharing_route_not_supported",
            "chatpass_v2_scope_not_authorized", "chatpass_v2_invalid_authorization_context")
    }
}
