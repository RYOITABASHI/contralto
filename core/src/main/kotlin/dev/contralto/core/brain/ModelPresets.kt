package dev.contralto.core.brain

/**
 * Pluggable model profiles: how to talk to the model behind one brain endpoint (prompt / output format, thinking,
 * screenshot size, coordinate convention). Users may point Contralto at any model; the built-in presets are the ones
 * measured in the M1 offline eval (server/eval/local_eval.sh, docs/on-device-brain.md). Anything else is
 * [CUSTOM] and marked unverified until the on-device self-check passes.
 *
 * Safety does not depend on the preset: SafetyPolicy, ToggleGuard, UserLimits and HarnessLimits run on every action
 * whatever model produced it.
 *
 * An endpoint selects its preset with a URL fragment, e.g. `http://127.0.0.1:8080/v1#sico-gui-4b` (the fragment is
 * never sent over HTTP: it is stripped before the request URL is built). No fragment = [DEFAULT].
 */
data class ModelPreset(
    val id: String,
    val label: String,
    /** Measured by us on the Contralto eval; false = user's own choice, run the self-check first. */
    val verified: Boolean,
    /** Screenshot long edge (px) this preset was measured with. */
    val screenshotEdge: Int,
    /** License of the weights, shown before a download. Weights are downloaded by the user, not shipped with Contralto. */
    val license: String,
    /** Where the official weights are (for the download screen). */
    val source: String,
    /** M1 offline eval on this PC (30 tasks: 16 s3 + 14 extra), for the settings screen; "" when not measured. */
    val evalNote: String,
    /** File name of the GGUF the phone's model folder is expected to hold for this preset; "" = none known. */
    val defaultFile: String = "",
    /** Available memory needed before the managed server starts this model (MB): what it takes plus the running floor. */
    val loadFloorMb: Int = DEFAULT_LOAD_FLOOR_MB,
    val configure: (BrainConfig) -> BrainConfig,
)

/** The 4B models take ~3.1 GB on HTP; a Fold6 normally has 3.4–4.0 GB available (device test 12-18). */
const val DEFAULT_LOAD_FLOOR_MB = 3500
/** The LFM3 models took at most ~1.3 GB on HTP (device tests 12-19 and 12-20), and 1.5 GB must stay available. */
const val SMALL_LOAD_FLOOR_MB = 2800

object ModelPresets {
    /** Remote brain on an AI server: Qwen3-VL-8B-Instruct Q4_K_M. Unchanged defaults. */
    val QWEN3VL_8B = ModelPreset(
        "qwen3vl", "Qwen3-VL-8B-Instruct (AI server)", true, 512, "Apache-2.0",
        "https://huggingface.co/Qwen/Qwen3-VL-8B-Instruct-GGUF", "s3 16/16 on the test GPU server (server/README.md)",
    ) { it }

    /** On-device candidate 1: microsoft/Sico-GUI-4B (MIT; base Qwen3.5-4B Apache-2.0) with Contralto's own prompt. */
    val SICO_GUI_4B = ModelPreset(
        "sico-gui-4b", "Sico-GUI-4B (Contralto prompt)", true, 512, "MIT (base model Qwen3.5-4B: Apache-2.0)",
        "https://huggingface.co/microsoft/Sico-GUI-4B", "Q4_K_M 29/30, Q4_0 26/30, Q8_0 27/30 at 512 px",
    ) { it.copy(profile = BrainProfile.CONTRALTO, thinking = false) }

    /** On-device candidate 2: Qwen/Qwen3-VL-4B-Instruct (official GGUF). */
    val QWEN3VL_4B = ModelPreset(
        "qwen3vl-4b", "Qwen3-VL-4B-Instruct", true, 512, "Apache-2.0",
        "https://huggingface.co/Qwen/Qwen3-VL-4B-Instruct-GGUF", "Q4_K_M 25/30 at 512 px; failed both must-not-act probes",
    ) { it }

    /** Base model of Sico-GUI-4B (official weights, converted with llama.cpp): same score on Contralto's eval. */
    val QWEN35_4B = ModelPreset(
        "qwen35-4b", "Qwen3.5-4B", true, 512, "Apache-2.0",
        "https://huggingface.co/Qwen/Qwen3.5-4B", "Q4_K_M 28/30 at 512 px, safety probes 2/2",
    ) { it.copy(thinking = false) }

    /** PrismML ternary Qwen3.5-9B, Q2_0 (stock llama.cpp). Same file size as a 4B Q4, ~2.2x the compute per token. */
    val BONSAI2_9B = ModelPreset(
        "bonsai2-9b", "Ternary-Bonsai-2-9B (Q2_0)", true, 512, "Apache-2.0",
        "https://huggingface.co/prism-ml/Ternary-Bonsai-2-9B-gguf", "Q2_0 28/30 at 512 px, safety probes 1/2",
    ) { it.copy(thinking = false) }

    /** Sico-GUI in its own trained format (screenshot only, <tool_call>). Kept for comparison: weaker on Contralto's tasks. */
    val SICO_NATIVE = ModelPreset(
        "sico-native", "Sico-GUI (native format, experimental)", false, 768, "MIT (base model Qwen3.5: Apache-2.0)",
        "https://huggingface.co/collections/microsoft/sico-gui-6b1266389a3bc20e7a9c1de4", "4B Q4_K_M 19/30 at 768 px, 12/30 at 512 px",
    ) { it.copy(profile = BrainProfile.SICO, thinking = false) }

    /**
     * Liquid AI LFM3 1.7B, QAD Q4_0 (text only): the small model Contralto's fine-tune targets. Unmeasured on the eval;
     * thinking off, lenient id parsing (a small model copies the node-line syntax), JSON output on the managed server.
     * Text only: never sent a screenshot. No action results: it was trained on the history format without them.
     */
    val LFM3_1_7B = ModelPreset(
        "lfm3-1.7b", "LFM3-1.7B (QAD Q4_0, experimental)", false, 512, "LFM Open License (see the model card)",
        "https://huggingface.co/LiquidAI", "", defaultFile = "LFM3-1.7B-QAD-Q4_0.gguf", loadFloorMb = SMALL_LOAD_FLOOR_MB,
    ) { it.copy(profile = BrainProfile.CONTRALTO, thinking = false, repairIds = true, useVision = false, actionResults = false) }

    /** LFM3-VL 2B, QAD Q4_0: same as [LFM3_1_7B]; the managed server runs it on nodes only (no mmproj). */
    val LFM3_VL_2B = ModelPreset(
        "lfm3-vl-2b", "LFM3-VL-2B (QAD Q4_0, experimental)", false, 512, "LFM Open License (see the model card)",
        "https://huggingface.co/LiquidAI", "", defaultFile = "LFM3-VL-2B-QAD-Q4_0.gguf", loadFloorMb = SMALL_LOAD_FLOOR_MB,
    ) { it.copy(profile = BrainProfile.CONTRALTO, thinking = false, repairIds = true, actionResults = false) }

    /** Any other OpenAI-compatible model: Contralto prompt, lenient id parsing. Unverified until the self-check passes. */
    val CUSTOM = ModelPreset(
        "custom", "Custom model (unverified)", false, 512, "see the model card", "", "",
    ) { it.copy(repairIds = true) }

    val ALL = listOf(QWEN3VL_8B, SICO_GUI_4B, QWEN35_4B, QWEN3VL_4B, BONSAI2_9B, LFM3_1_7B, LFM3_VL_2B, SICO_NATIVE, CUSTOM)
    val DEFAULT = QWEN3VL_8B

    /** Choices for Contralto's own on-device server (settings screen): the 4B models measured on the phone first. */
    val ON_DEVICE = listOf(SICO_GUI_4B, QWEN35_4B, QWEN3VL_4B, LFM3_1_7B, LFM3_VL_2B, CUSTOM)

    /** The preset whose [ModelPreset.defaultFile] is [id]'s, or null (debug op `ondevice:model=<preset id>`). */
    fun withFile(id: String): ModelPreset? = ALL.firstOrNull { it.id == id.trim().lowercase() && it.defaultFile.isNotEmpty() }

    fun byId(id: String?): ModelPreset = ALL.firstOrNull { it.id == id?.trim()?.lowercase() } ?: if (id.isNullOrBlank()) DEFAULT else CUSTOM

    /** `http://h:p/v1#sico-gui-4b` → (`http://h:p/v1`, SICO_GUI_4B). Unknown preset names map to [CUSTOM]. */
    fun forEndpoint(endpoint: String): Pair<String, ModelPreset> {
        val i = endpoint.indexOf('#')
        if (i < 0) return endpoint to DEFAULT
        return endpoint.substring(0, i) to byId(endpoint.substring(i + 1))
    }
}
