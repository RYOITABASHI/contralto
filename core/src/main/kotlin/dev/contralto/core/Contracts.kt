package dev.contralto.core

import kotlinx.serialization.Serializable

/*
 * Shared contracts between Contralto's components. Every squad codes against these types.
 * Change them only in a dedicated commit, never as a side effect of feature work.
 *
 *   voice / debug entry ──command text──▶ Orchestrator (app)
 *        Orchestrator ── ScreenSnapshot ──▶ Resolver (tier 0, no model)
 *                     └─ NeedsBrain ─────▶ Brain (tier 1, OpenAI-compatible endpoint)
 *        every Action ──▶ SafetyPolicy ──▶ ActionExecutor (app, accessibility service)
 *        success ──▶ RecipeCache
 */

/** Pixel rectangle in screen coordinates. */
@Serializable
data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/**
 * One accessibility node, flattened. [id] is stable only within one snapshot
 * (pre-order index). [parentId] is -1 for roots.
 */
@Serializable
data class UiNode(
    val id: Int,
    val parentId: Int,
    val text: String? = null,
    val contentDescription: String? = null,
    val hintText: String? = null,
    val resourceId: String? = null,
    val className: String? = null,
    val bounds: Bounds,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checked: Boolean? = null,
    val enabled: Boolean = true,
    val visibleToUser: Boolean = true,
    /** Among its siblings: the higher one is drawn over the lower one. 0 when unknown. */
    val drawing: Int = 0,
)

/** What the agent sees of the current screen. */
@Serializable
data class ScreenSnapshot(
    val packageName: String,
    val activityName: String? = null,
    val screenWidth: Int,
    val screenHeight: Int,
    val nodes: List<UiNode>,
    /** True when the window is FLAG_SECURE or otherwise must not be read. */
    val secure: Boolean = false,
    val capturedAtMs: Long = 0,
    /** How it looked, coarsely ([dev.contralto.core.rules.Look]); null when no picture was taken. In memory only. */
    @kotlinx.serialization.Transient val look: List<Int>? = null,
)

/** A launchable app on the device. [aliases] are extra spoken names (katakana, romaji, nicknames). */
@Serializable
data class AppEntry(
    val label: String,
    val packageName: String,
    val aliases: List<String> = emptyList(),
)

/** Everything the agent can do. Coordinates are screen pixels. */
@Serializable
sealed interface Action {
    @Serializable data class LaunchApp(val packageName: String) : Action
    @Serializable data class ClickNode(val nodeId: Int) : Action
    @Serializable data class Tap(val x: Int, val y: Int) : Action
    @Serializable data class LongPress(val x: Int, val y: Int) : Action
    /**
     * Sets the text of [nodeId] (null = the focused / first editable field). [submit] then presses the IME action
     * (Enter / Go / Search) on that field, e.g. to load a URL typed into a browser's address bar.
     */
    @Serializable data class TypeText(val nodeId: Int?, val text: String, val submit: Boolean = false) : Action
    /**
     * Opens an http(s) [url] with a VIEW intent, in [packageName] when given (else the default browser). The intent
     * carries Contralto's application id, so Chrome reuses Contralto's own tab instead of navigating one of the user's tabs.
     */
    @Serializable data class OpenUrl(val url: String, val packageName: String? = null) : Action
    @Serializable data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val durationMs: Long = 300) : Action
    @Serializable data class Scroll(val direction: Direction) : Action
    @Serializable data object Back : Action
    @Serializable data object Home : Action
    /** Speak / show an answer to the user (e.g. "what's the cheapest ramen?"). */
    @Serializable data class Answer(val text: String) : Action
    @Serializable data class Done(val summary: String = "") : Action
    /** [invalid]: not the model's decision but an answer that could not be used (no such node, broken JSON): it may try again. */
    @Serializable data class Refuse(val reason: String, val invalid: Boolean = false) : Action
}

@Serializable
enum class Direction { UP, DOWN, LEFT, RIGHT }

/** Which layer produced a decision; used for metrics. */
@Serializable
enum class Tier { RECIPE_CACHE, RULES, BRAIN }

sealed interface Resolution {
    /** Tier 0 handled it. [actions] run in order. */
    data class Resolved(val actions: List<Action>, val tier: Tier, val explanation: String = "") : Resolution
    /** Tier 0 could not handle it; ask the brain. [hint] may carry partial parsing. */
    data class NeedsBrain(val hint: String = "") : Resolution
}

/** Tier 0: deterministic, no model. Must be fast (target < 20 ms on the phone). */
interface Resolver {
    fun resolve(command: String, screen: ScreenSnapshot, apps: List<AppEntry>): Resolution
}

/** One brain step. The brain is called repeatedly until it returns Done / Answer / Refuse. */
data class BrainRequest(
    val command: String,
    val screen: ScreenSnapshot,
    /** PNG bytes, already downscaled by the caller. Null when the screen is secure or vision is off. */
    val screenshotPng: ByteArray?,
    /** Actions already executed for this command, oldest first. */
    val history: List<Action>,
    /**
     * Optional human-readable target per [history] entry (same index; "" = none), e.g. the label of the clicked
     * node. Node ids in [history] refer to past snapshots, so without this the brain cannot tell what it
     * already pressed (seen on the device: 12×3 typed as 1,2,3,×,3).
     */
    val historyNotes: List<String> = emptyList(),
    /**
     * Where each [history] entry led (same index; "" = unknown), written by code from the snapshots
     * ([dev.contralto.core.brain.ActionTrail]). Sent only to models whose preset wants it. Quotes page titles: never logged.
     */
    val historyResults: List<String> = emptyList(),
    /** The user's whole command when [command] is one goal of a [TaskPlan]; null for a plain command. */
    val overall: String? = null,
    /**
     * Working memory: values earlier goals read, by name (e.g. "model" -> "SM-F956Q"), for this goal to use.
     * User content: never logged (metrics carry counts and lengths only).
     */
    val memory: Map<String, String> = emptyMap(),
    /** Names this goal must read and hand back in [BrainResult.remember]. */
    val toRemember: List<String> = emptyList(),
    /**
     * ISO 639-1 code of the language the user spoke ("en", "zh") when it is not Japanese; null = Japanese (the
     * default, and the prompt Contralto has always sent). Answers and summaries are spoken, so they must be in it.
     */
    val language: String? = null,
    /**
     * Takes the screenshot when it turns out to be needed: set (with [screenshotPng] null) when the endpoint first in
     * line cannot read images ([Brain.readsImages]) but a later one may have to answer. Used only by FailoverBrain.
     * Throws [SecureScreenException] when the screen is FLAG_SECURE.
     */
    val lateScreenshot: (suspend () -> ByteArray?)? = null,
    /** Packages of every screen read for this command so far: what [memory] and the history can come from ([dev.contralto.core.chatgpt.CloudPolicy]). */
    val seenPackages: Set<String> = emptySet(),
    /**
     * The apps with a window on the display being shown, asked right before something is sent to a cloud service (split
     * screen and pop-ups are in the screenshot too). A null result = could not tell, and then nothing is sent there.
     */
    val visiblePackages: (suspend () -> Set<String>?)? = null,
    /**
     * Working memory of this command, written by the model itself in an earlier step ([LoopReply.notes]) and handed back
     * unchanged; null until a model has written one. Quotes screens: never logged.
     */
    val notes: String? = null,
    /** Questions the model asked the owner during this command, with the spoken answers. Never logged. */
    val asked: List<Pair<String, String>> = emptyList(),
    /** Steps the loop still allows; only models with [LoopReply] are told, and only near the end. */
    val stepsLeft: Int? = null,
    /** What the owner added while the command ran, oldest first; the newest wins. Never logged. */
    val corrections: List<String> = emptyList(),
    /** What the model tried led nowhere: it gets one more chance, another way. */
    val stuck: Boolean = false,
    /** A general question: [screen] is empty on purpose, and nothing else here comes from a screen. */
    val withoutScreen: Boolean = false,
    /** What was said shortly before, oldest first: background for words like "it", never an instruction. Never logged. */
    val earlier: List<dev.contralto.core.mode.Exchange> = emptyList(),
)

/** The screen turned out to be FLAG_SECURE while a brain call was running: nothing more of it may be sent. */
class SecureScreenException : Exception("secure screen")

data class BrainResult(
    val action: Action,
    val rawText: String,
    val promptTokens: Int? = null,
    val cachedTokens: Int? = null,
    val latencyMs: Long,
    /** Server-side split of [latencyMs] when the endpoint reports it (llama-server `timings`). Numbers only. */
    val timings: BrainTimings? = null,
    /**
     * Further actions the model planned for the SAME screen after [action] (e.g. the remaining calculator keys).
     * Node ids refer to the request's screen: the caller must re-resolve each target on the screen current when it
     * runs, check every one with the SafetyPolicy, and drop the rest as soon as the screen is no longer the same.
     */
    val followUps: List<Action> = emptyList(),
    /** Values the model read on this screen, by name, for later goals (see [BrainRequest.toRemember]). Never logged. */
    val remember: Map<String, String> = emptyMap(),
    /** Size of the screenshot really sent to the endpoint that answered (0 = none); null = not reported. */
    val imageBytes: Int? = null,
    /**
     * Set by a brain that works by the richer contract ([dev.contralto.core.brain.LoopPrompt]): more steps, and its claims are
     * checked by code. Null = the plain contract. Decided per answer, since the brain can change in the middle of a command.
     */
    val loop: LoopReply? = null,
    val outputTokens: Int? = null,
)

/** What a model says about its own answer. Claims only: code checks each one before it counts. Never logged. */
data class LoopReply(
    /** The goal, what was found, what is left. Replaces the earlier notes; null = keep them. */
    val notes: String? = null,
    /** Texts on the screen that prove a "done" or an answer. */
    val evidence: List<String> = emptyList(),
    /** The answer is general knowledge, not something read on the phone. */
    val general: Boolean = false,
    /** Whom a message is for, in the owner's words, or [OPEN_CHAT]. */
    val to: String? = null,
    /** Something of the command is left after this message is sent. */
    val more: Boolean = false,
    /** A question to the owner; the action next to it is not used. */
    val ask: String? = null,
    /** The screen is still loading: look again a little later; the action next to it is not used. */
    val wait: Boolean = false,
) {
    companion object { const val OPEN_CHAT = "open_chat" }
}

/**
 * llama-server `timings` for one call: [promptN] prompt tokens actually evaluated (image tokens included, cached
 * ones excluded) in [promptMs]; [predictedN] generated tokens in [predictedMs]; [cacheN] prompt tokens reused
 * from the slot's KV cache.
 */
data class BrainTimings(
    val promptN: Int,
    val promptMs: Double,
    val predictedN: Int,
    val predictedMs: Double,
    val cacheN: Int,
)

/**
 * One goal of a cross-app command: what to do in [app] (the app's name as the user said it, resolved on the phone;
 * null = stay where we are), and which values to [remember] for later goals. A later [goal] refers to a remembered
 * value as {name}.
 */
data class Goal(val app: String?, val goal: String, val remember: List<String> = emptyList())

/** The goals of [command] in order, plus what the planner saw. */
data class TaskPlan(
    val goals: List<Goal>,
    val rawText: String,
    val latencyMs: Long,
    val timings: BrainTimings? = null,
)

/**
 * Asked for a plan when a command spans several apps ("read this email and add it to my calendar").
 * [done] lists goals already finished (re-planning after a mismatch); [memoryKeys] the names already remembered
 * (values are not sent: the plan refers to them by name). Text only, no screen.
 */
data class PlanRequest(
    val command: String,
    val done: List<String> = emptyList(),
    val memoryKeys: List<String> = emptyList(),
    val problem: String? = null,
    /** As [BrainRequest.language]: null = Japanese. */
    val language: String? = null,
    /** As [BrainRequest.seenPackages]: [problem] and [done] can quote those screens. */
    val seenPackages: Set<String> = emptySet(),
)

interface Planner {
    suspend fun plan(request: PlanRequest): TaskPlan
}

/** Tier 1: any OpenAI-compatible chat endpoint (an AI server on the LAN / tailnet, Ollama, on-device llama-server). */
interface Brain {
    /** False when the model that would answer now cannot read images: no screenshot is taken or sent for it. */
    val readsImages: Boolean get() = true
    /** True when the model that would answer now carries a command through several apps by its own notes: it is not split into goals. */
    val worksWhole: Boolean get() = false
    suspend fun decide(request: BrainRequest): BrainResult
}

sealed interface Verdict {
    data object Allow : Verdict
    /** Ask the user before running. */
    data class Confirm(val reason: String) : Verdict
    data class Block(val reason: String) : Verdict
}

/** Checked immediately before every action. Must never be bypassable by brain output. */
interface SafetyPolicy {
    fun check(action: Action, screen: ScreenSnapshot): Verdict
}

/** Remembers what worked: screen signature + normalized command -> actions. */
interface RecipeCache {
    fun lookup(command: String, screen: ScreenSnapshot): List<Action>?
    fun record(command: String, screen: ScreenSnapshot, actions: List<Action>)
}

/** Implemented by the app (accessibility service). */
interface ActionExecutor {
    suspend fun execute(action: Action): ExecResult
    suspend fun snapshot(): ScreenSnapshot
    suspend fun screenshotPng(maxLongEdge: Int): ByteArray?
    /** Packages with an app window on the display this executor shows; null = could not tell. */
    suspend fun visiblePackages(): Set<String>? = null
}

data class ExecResult(val ok: Boolean, val message: String = "", val latencyMs: Long = 0)
