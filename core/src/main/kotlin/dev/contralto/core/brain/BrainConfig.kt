package dev.contralto.core.brain

/**
 * Settings for [OpenAiBrain] (any OpenAI-compatible /chat/completions endpoint, e.g. llama-server).
 *
 * @param baseUrl e.g. "http://192.168.1.10:8091/v1" (no trailing slash needed)
 * @param slotId llama.cpp `id_slot`; null (default) lets the server pick the slot by prompt similarity, which is what
 *   you want when several clients share one server. Pin a slot only for a dedicated client (server -np >= 2).
 * @param maxNodes cap on screen nodes sent in the prompt
 * @param useVision the endpoint reads images: send the screenshot when the request has one. False = text only
 *   ([OpenAiBrain.readsImages]: none is taken for it, and the prompt says there is none)
 * @param normalizedCoords true: the model sees / emits coordinates on a 0..1000 grid relative to the screen
 *   (Qwen-VL convention; node bounds in the prompt use the same grid). false: raw screen pixels.
 * @param snapTapToNode convert a tap that lands inside a clickable node into ClickNode(id)
 * @param maxTokens completion budget (one small JSON object)
 *
 * Defaults follow the AI server eval (server/README.md): qwen3vl, maxNodes 80, slotId null, 60 s timeout
 * (a cold image request on the shared GPU took up to ~20 s).
 */
data class BrainConfig(
    val baseUrl: String,
    val model: String,
    val apiKey: String? = null,
    val timeoutMs: Long = 60_000,
    /** TCP connect timeout (capped by [timeoutMs]); the app sets 3 s so a dead server costs little. */
    val connectTimeoutMs: Long = 10_000,
    val slotId: Int? = null,
    val maxNodes: Int = 80,
    val useVision: Boolean = true,
    val normalizedCoords: Boolean = true,
    val snapTapToNode: Boolean = true,
    val maxTokens: Int = 160,
    /**
     * Which prompt nodes carry their centre (@x,y). CLICKABLE (default): 14/14 in the s3 eval at +12% prompt tokens;
     * UNLABELED missed one row (picked the next one); ALL: 14/14 at +19%.
     */
    val centres: Centres = Centres.CLICKABLE,
    /** Prompt / action format of the model (CONTRALTO = BrainPrompt; SICO = Sico-GUI's native format, see [SicoProfile]). */
    val profile: BrainProfile = BrainProfile.CONTRALTO,
    /**
     * llama-server `chat_template_kwargs.enable_thinking`. null (default) sends nothing, so the model's template decides
     * (Qwen3-VL-Instruct has no thinking). false turns off the reasoning block of hybrid models (Qwen3.5 / Sico-GUI),
     * which is most of their decode time.
     */
    val thinking: Boolean? = null,
    /** SICO only: also put Contralto's compact node list into the task text (the model was trained on screenshots only). */
    val sicoNodes: Boolean = false,
    /**
     * Repair `"id":[25]` / `"id":[25]* label @x,y` (a small model copying the prompt's node-line syntax into the
     * JSON) to `"id":25` before parsing. Off by default; seen with Qwen3-VL-2B (M1 eval).
     */
    val repairIds: Boolean = false,
    /**
     * llama-server `response_format` (grammar-constrained output, for small on-device models that write prose or
     * several objects): OFF sends none (the remote brain), OBJECT one JSON object, SCHEMA one object of
     * [ActionSchema]. CONTRALTO profile only (SICO replies in its own <tool_call> format).
     */
    val jsonMode: JsonMode = JsonMode.OFF,
    /** Tell the model where each past action led ([dev.contralto.core.BrainRequest.historyResults]). Off for models trained without it. */
    val actionResults: Boolean = true,
) {
    /**
     * The on-device (loopback) variant of this config: [json] output for the Contralto prompt, at most
     * [ON_DEVICE_MAX_TOKENS], thinking off unless the preset says otherwise. Temperature is always 0.
     */
    fun onDevice(json: JsonMode): BrainConfig = copy(
        jsonMode = if (profile == BrainProfile.CONTRALTO) json else JsonMode.OFF,
        maxTokens = minOf(maxTokens, ON_DEVICE_MAX_TOKENS),
        thinking = thinking ?: false,
    )

    companion object {
        /** One action object is ~20-60 tokens; a small model that rambles is cut here. */
        const val ON_DEVICE_MAX_TOKENS = 160
    }
}

enum class Centres { UNLABELED, CLICKABLE, ALL }

/** See [BrainConfig.jsonMode]. Debug op values: off, on (= OBJECT), schema. */
enum class JsonMode {
    OFF, OBJECT, SCHEMA;

    companion object {
        fun parse(s: String?): JsonMode? = when (s?.trim()?.lowercase()) {
            "off", "false" -> OFF
            "on", "true", "object", "json_object" -> OBJECT
            "schema", "json_schema" -> SCHEMA
            else -> null
        }
    }
}

/** Transport / HTTP failure talking to the brain endpoint (timeout, refused, non-2xx, malformed envelope). */
open class BrainException(message: String, cause: Throwable? = null) : java.io.IOException(message, cause)

/**
 * An endpoint that did not answer for a reason that says nothing about its connection (it may not see this screen, its
 * limit is used up, nobody is signed in): [FailoverBrain] goes on to the next one and does not mark it dead.
 */
open class BrainPassException(message: String) : BrainException(message)

/** Every usable endpoint was skipped by the [MemoryGuard] (on-device, memory low); [reason] is its short code. */
/**
 * [afterRemoteFailure]: the remote endpoints failed (unreachable) before the on-device one was skipped, so the user
 * hears both (AI server unreachable and memory short / phone hot).
 */
class BrainSkippedException(val reason: String, val afterRemoteFailure: Boolean = false) :
    BrainException("on-device brain skipped: $reason" + if (afterRemoteFailure) " (remote endpoints failed)" else "")
