package dev.contralto.core.brain

import dev.contralto.core.Action
import dev.contralto.core.Brain
import dev.contralto.core.BrainRequest
import dev.contralto.core.BrainResult
import dev.contralto.core.BrainTimings
import dev.contralto.core.PlanRequest
import dev.contralto.core.Planner
import dev.contralto.core.TaskPlan
import dev.contralto.core.mode.SettingsPages
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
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
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The llama-server `response_format` for [JsonMode]: llama.cpp turns it into a grammar, so the model can only write one
 * JSON object (OBJECT), or one object whose `action` is one of BrainPrompt's actions with only their fields (SCHEMA).
 * In SCHEMA the grammar also fixes the field order to the declared one (the order the prompt shows).
 */
object ActionSchema {
    val ACTIONS = listOf(
        "click_node", "tap", "long_press", "type_text", "open_url", "swipe", "scroll", "launch_app",
        "back", "home", "answer", "done", "refuse",
    )

    val schema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("action") { put("type", "string"); putJsonArray("enum") { ACTIONS.forEach { add(JsonPrimitive(it)) } } }
            putJsonObject("id") { putJsonArray("type") { add(JsonPrimitive("integer")); add(JsonPrimitive("null")) } }
            for (k in listOf("x", "y", "x1", "y1", "x2", "y2")) putJsonObject(k) { put("type", "number") }
            putJsonObject("text") { put("type", "string") }
            putJsonObject("submit") { put("type", "boolean") }
            putJsonObject("url") { put("type", "string") }
            putJsonObject("direction") { put("type", "string"); putJsonArray("enum") { listOf("up", "down", "left", "right").forEach { add(JsonPrimitive(it)) } } }
            putJsonObject("package") { put("type", "string") }
            putJsonObject("summary") { put("type", "string") }
            putJsonObject("reason") { put("type", "string") }
            putJsonObject("remember") { put("type", "object"); putJsonObject("additionalProperties") { put("type", "string") } }
        }
        putJsonArray("required") { add(JsonPrimitive("action")) }
        put("additionalProperties", false)
    }

    fun responseFormat(mode: JsonMode): JsonObject? = when (mode) {
        JsonMode.OFF -> null
        JsonMode.OBJECT -> buildJsonObject { put("type", "json_object") }
        JsonMode.SCHEMA -> buildJsonObject {
            put("type", "json_schema")
            putJsonObject("json_schema") { put("name", "action"); put("schema", schema) }
        }
    }
}

/**
 * Tier-1 brain over an OpenAI-compatible /chat/completions endpoint (tuned for llama.cpp llama-server).
 *
 * Message layout (prefix-cache friendly, stable first): fixed system prompt, then one user message whose content is
 * [text(screen header + nodes), image_url(screenshot), text(command + history)]. Different commands on the same
 * screen therefore share the whole prefix up to the command.
 *
 * Throws [BrainException] on transport/HTTP failure; model output that cannot be parsed becomes [Action.Refuse].
 */
class OpenAiBrain(
    private val config: BrainConfig,
    client: OkHttpClient = OkHttpClient(),
) : Brain, Planner, PageChooser {
    private val http: OkHttpClient = client.newBuilder()
        .callTimeout(config.timeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(config.timeoutMs, TimeUnit.MILLISECONDS)
        .writeTimeout(config.timeoutMs, TimeUnit.MILLISECONDS)
        .connectTimeout(minOf(config.timeoutMs, config.connectTimeoutMs), TimeUnit.MILLISECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }
    override val readsImages: Boolean get() = config.useVision
    private val url = config.baseUrl.trimEnd('/') + "/chat/completions"

    /** Builds the request body; exposed for tests and the eval harness. */
    internal fun buildBody(req: BrainRequest, maxTokens: Int = config.maxTokens): JsonObject {
        if (config.profile == BrainProfile.SICO) return buildSicoBody(req)
        val useImage = config.useVision && req.screenshotPng != null
        return buildJsonObject {
            put("model", config.model)
            putJsonArray("messages") {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", BrainPrompt.systemFor(config.normalizedCoords))
                })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", BrainPrompt.screenText(req, config))
                        })
                        if (useImage) add(buildJsonObject {
                            put("type", "image_url")
                            putJsonObject("image_url") {
                                put("url", "data:image/png;base64," + Base64.getEncoder().encodeToString(req.screenshotPng))
                            }
                        })
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", BrainPrompt.taskText(req, config.actionResults))
                        })
                    })
                })
            }
            put("temperature", 0)
            put("max_tokens", maxTokens)
            put("stream", false)
            put("cache_prompt", true)
            config.slotId?.let { put("id_slot", it) }
            thinkingKwargs()
            ActionSchema.responseFormat(config.jsonMode)?.let { put("response_format", it) }
        }
    }

    /** Sico-GUI layout ([SicoProfile]): fixed system prompt, then one user message [text(task + history), image]. */
    private fun buildSicoBody(req: BrainRequest): JsonObject = buildJsonObject {
        put("model", config.model)
        putJsonArray("messages") {
            add(buildJsonObject { put("role", "system"); put("content", SicoProfile.SYSTEM) })
            add(buildJsonObject {
                put("role", "user")
                put("content", buildJsonArray {
                    add(buildJsonObject { put("type", "text"); put("text", SicoProfile.userText(req, config)) })
                    if (config.useVision && req.screenshotPng != null) add(buildJsonObject {
                        put("type", "image_url")
                        putJsonObject("image_url") {
                            put("url", "data:image/png;base64," + Base64.getEncoder().encodeToString(req.screenshotPng))
                        }
                    })
                })
            })
        }
        put("temperature", 0)
        put("max_tokens", if (config.thinking == false) config.maxTokens else maxOf(config.maxTokens, SICO_THINK_MAX_TOKENS))
        put("stream", false)
        put("cache_prompt", true)
        config.slotId?.let { put("id_slot", it) }
        thinkingKwargs()
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.thinkingKwargs() {
        config.thinking?.let { t -> putJsonObject("chat_template_kwargs") { put("enable_thinking", t) } }
    }

    override suspend fun decide(request: BrainRequest): BrainResult {
        val start = System.nanoTime()
        var root = requestCompletion(request, config.maxTokens)
        if (config.profile == BrainProfile.CONTRALTO && truncated(root)) {
            root = requestCompletion(request, maxOf(config.maxTokens, THINK_RETRY_MAX_TOKENS))
        }
        val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
            ?: throw BrainException("No choices in response")
        val message = choice["message"] as? JsonObject
            ?: throw BrainException("No message in response")
        val raw = contentText(message["content"]).let { if (config.repairIds) ActionParser.repairNodeIds(it) else it }
        var remember: Map<String, String> = emptyMap()
        val actions: List<Action> = if (raw.isBlank()) listOf(Action.Refuse("Empty model output", invalid = true))
        else if (config.profile == BrainProfile.SICO) {
            val a = SicoProfile.parse(raw, request, config.snapTapToNode)
            remember = SicoProfile.remember(a, request)
            listOf(if (remember.isNotEmpty()) Action.Done(SicoProfile.summary(raw)) else a)
        } else {
            remember = ActionParser.parseRemember(raw)
            ActionParser.parseAll(raw, request.screen, config.normalizedCoords, config.snapTapToNode)
        }

        val usage = root["usage"] as? JsonObject
        val timings = root["timings"] as? JsonObject
        val prompt = usage.int("prompt_tokens")
            ?: timings.int("prompt_n")?.let { it + (timings.int("cache_n") ?: 0) }
        val cached = timings.int("cache_n")
            ?: ((usage?.get("prompt_tokens_details") as? JsonObject).int("cached_tokens"))
        return BrainResult(
            action = actions.first(),
            followUps = actions.drop(1),
            rawText = raw,
            promptTokens = prompt,
            cachedTokens = cached,
            latencyMs = (System.nanoTime() - start) / 1_000_000,
            timings = parseTimings(timings),
            remember = remember,
            imageBytes = if (config.useVision) request.screenshotPng?.size ?: 0 else 0,
        )
    }

    private suspend fun requestCompletion(request: BrainRequest, maxTokens: Int): JsonObject {
        val body = json.encodeToString(JsonObject.serializer(), buildBody(request, maxTokens))
            .toRequestBody("application/json".toMediaType())
        val rb = Request.Builder().url(url).post(body)
        config.apiKey?.let { rb.header("Authorization", "Bearer $it") }
        val (code, text) = call(http.newCall(rb.build()))
        if (code !in 200..299) throw BrainException("HTTP $code: ${text.take(200)}")
        return try { json.parseToJsonElement(text).jsonObject } catch (e: Exception) {
            throw BrainException("Malformed response: ${text.take(200)}", e)
        }
    }

    private fun truncated(root: JsonObject): Boolean {
        val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return false
        val message = choice["message"] as? JsonObject
        val raw = contentText(message?.get("content"))
        val finish = (choice["finish_reason"] as? JsonPrimitive)?.contentOrNull.orEmpty().lowercase()
        return raw.isBlank() || finish == "length" || "max_token" in finish
    }

    internal fun buildPlanBody(req: PlanRequest): JsonObject = buildJsonObject {
        put("model", config.model)
        putJsonArray("messages") {
            add(buildJsonObject { put("role", "system"); put("content", PlanPrompt.SYSTEM) })
            add(buildJsonObject { put("role", "user"); put("content", PlanPrompt.user(req)) })
        }
        put("temperature", 0)
        put("max_tokens", PLAN_MAX_TOKENS)
        put("stream", false)
        put("cache_prompt", true)
        config.slotId?.let { put("id_slot", it) }
        thinkingKwargs()
    }

    /** The plan level: text only (no screen), so it costs one short prefill plus the plan's tokens. */
    override suspend fun plan(request: PlanRequest): TaskPlan {
        val start = System.nanoTime()
        val body = json.encodeToString(JsonObject.serializer(), buildPlanBody(request)).toRequestBody("application/json".toMediaType())
        val rb = Request.Builder().url(url).post(body)
        config.apiKey?.let { rb.header("Authorization", "Bearer $it") }
        val (code, text) = call(http.newCall(rb.build()))
        if (code !in 200..299) throw BrainException("HTTP $code: ${text.take(200)}")
        val root = try { json.parseToJsonElement(text).jsonObject } catch (e: Exception) {
            throw BrainException("Malformed response: ${text.take(200)}", e)
        }
        val message = (root["choices"] as? JsonArray)?.firstOrNull()?.let { it as? JsonObject }?.get("message") as? JsonObject
            ?: throw BrainException("No choices in response: ${text.take(200)}")
        val raw = contentText(message["content"])
        return TaskPlan(PlanPrompt.parse(raw), raw, (System.nanoTime() - start) / 1_000_000, parseTimings(root["timings"] as? JsonObject))
    }

    /** Text only, one closed-list answer ([PagePrompt]); a short timeout, because the normal loop can do without it. */
    override suspend fun choosePage(command: String): SettingsPages.Page? {
        val body = json.encodeToString(JsonObject.serializer(), PagePrompt.body(config.model, command)).toRequestBody("application/json".toMediaType())
        val rb = Request.Builder().url(url).post(body)
        config.apiKey?.let { rb.header("Authorization", "Bearer $it") }
        val quick = http.newBuilder().callTimeout(minOf(config.timeoutMs, PAGE_TIMEOUT_MS), TimeUnit.MILLISECONDS).build()
        val (code, text) = call(quick.newCall(rb.build()))
        if (code !in 200..299) throw BrainException("HTTP $code")
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
        val message = ((root?.get("choices") as? JsonArray)?.firstOrNull() as? JsonObject)?.get("message") as? JsonObject
        return PagePrompt.parse(contentText(message?.get("content")))
    }

    /** llama-server `timings` → [BrainTimings]; null when the endpoint does not report them. */
    internal fun parseTimings(t: JsonObject?): BrainTimings? {
        t ?: return null
        val promptN = t.int("prompt_n") ?: return null
        return BrainTimings(
            promptN = promptN,
            promptMs = t.dbl("prompt_ms") ?: 0.0,
            predictedN = t.int("predicted_n") ?: 0,
            predictedMs = t.dbl("predicted_ms") ?: 0.0,
            cacheN = t.int("cache_n") ?: 0,
        )
    }

    private fun JsonObject?.dbl(key: String): Double? = (this?.get(key) as? JsonPrimitive)?.doubleOrNull

    private fun JsonObject?.int(key: String): Int? = (this?.get(key) as? JsonPrimitive)?.intOrNull

    private fun contentText(c: JsonElement?): String = when (c) {
        null, JsonNull -> ""
        is JsonPrimitive -> c.contentOrNull ?: ""
        is JsonArray -> c.joinToString("") { (it as? JsonObject)?.get("text")?.let { t -> (t as? JsonPrimitive)?.contentOrNull } ?: "" }
        else -> ""
    }

    private suspend fun call(call: Call): Pair<Int, String> = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                cont.resumeWithException(BrainException("Request failed: ${e.javaClass.simpleName}: ${e.message}", e))
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    try {
                        cont.resume(it.code to (it.body?.string() ?: ""))
                    } catch (e: IOException) {
                        cont.resumeWithException(BrainException("Read failed: ${e.message}", e))
                    }
                }
            }
        })
    }

    companion object {
        const val PLAN_MAX_TOKENS = 400
        /** One larger retry lets hybrid/reasoning models finish the visible answer after spending the default budget. */
        const val THINK_RETRY_MAX_TOKENS = 1000
        /** The page choice took about 0.9 s on the test AI server; a server busy for longer is not waited for. */
        const val PAGE_TIMEOUT_MS = 8_000L
        /** Sico-GUI with thinking on writes a reasoning block before the action (the harness allows 16384). */
        const val SICO_THINK_MAX_TOKENS = 1024
    }
}
