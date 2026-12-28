package dev.contralto.core.chatgpt

import dev.contralto.core.Action
import dev.contralto.core.Brain
import dev.contralto.core.BrainRequest
import dev.contralto.core.BrainResult
import dev.contralto.core.PlanRequest
import dev.contralto.core.Planner
import dev.contralto.core.TaskPlan
import dev.contralto.core.ask.AskMessage
import dev.contralto.core.ask.AskModel
import dev.contralto.core.ask.AskModelException
import dev.contralto.core.ask.ChoiceModel
import dev.contralto.core.brain.ActionParser
import dev.contralto.core.brain.BrainConfig
import dev.contralto.core.brain.LoopPrompt
import dev.contralto.core.brain.PageChoice
import dev.contralto.core.brain.PageChooser
import dev.contralto.core.brain.PagePrompt
import dev.contralto.core.brain.PlanPrompt
import dev.contralto.core.mode.SettingsPages
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.util.Base64

/**
 * The brain on the owner's ChatGPT plan. It works by its own prompt with a richer view of the screen ([LoopPrompt]); the
 * parser is everyone's. It only proposes: what happens with a proposal, and whether a claim of it is true, is decided
 * elsewhere, by code.
 */
class ChatGptBrain(
    private val plan: ChatGptPlan, maxNodes: Int = LoopPrompt.MAX_NODES,
    /** Date and time for the prompt; null = none. */
    private val now: () -> String? = LoopPrompt::now,
) : Brain, Planner, PageChooser {
    private val config = BrainConfig(baseUrl = "", model = "", maxNodes = maxNodes)

    internal fun input(r: BrainRequest): JsonArray = buildJsonArray {
        addJsonObject {
            put("role", "user")
            putJsonArray("content") {
                addJsonObject { put("type", "input_text"); put("text", LoopPrompt.screenText(r, config)) }
                r.screenshotPng?.let { png ->
                    addJsonObject { put("type", "input_image"); put("image_url", "data:image/png;base64," + Base64.getEncoder().encodeToString(png)) }
                }
                addJsonObject { put("type", "input_text"); put("text", LoopPrompt.taskText(r, now())) }
            }
        }
    }

    override val worksWhole: Boolean get() = true

    override suspend fun decide(request: BrainRequest): BrainResult {
        val start = System.nanoTime()
        val r = plan.ask(PlanRequestBody(LoopPrompt.SYSTEM, input(request)),
            subject(request), purpose = "step")
        val loop = LoopPrompt.parse(r.text)
        val actions = if (loop.ask != null) listOf(Action.Refuse("asks the user")) else if (loop.wait) listOf(Action.Refuse("waits")) else if (r.text.isBlank()) listOf(Action.Refuse("Empty model output", invalid = true))
            // After a long press the point is meant for the menu that floats over the screen, not for what lies under it.
            else ActionParser.parseAll(r.text, request.screen, config.normalizedCoords, config.snapTapToNode && request.history.lastOrNull() !is Action.LongPress)
        return BrainResult(actions.first(), r.text, r.inputTokens, r.cachedTokens, (System.nanoTime() - start) / 1_000_000,
            followUps = actions.drop(1), remember = ActionParser.parseRemember(r.text), imageBytes = request.screenshotPng?.size ?: 0, loop = loop, outputTokens = r.outputTokens)
    }

    /**
     * Only the owner's words go out when the request says so and really holds nothing of a screen. Everything else is checked
     * as a screen, and an empty one belongs to no app: refused.
     */
    private fun subject(r: BrainRequest): CloudPolicy.Subject {
        val bare = r.withoutScreen && r.screen.nodes.isEmpty() && r.screen.packageName.isEmpty() && r.screen.activityName == null && !r.screen.secure &&
            r.screenshotPng == null && r.lateScreenshot == null && r.memory.isEmpty() && r.historyResults.all { it.isBlank() } && r.seenPackages.isEmpty()
        // The talk before may quote the screens of its own time.
        val before = r.earlier.flatMapTo(HashSet()) { it.seen }
        return if (bare) CloudPolicy.Subject.quoting(before) else CloudPolicy.Subject.screen(r.screen, r.seenPackages + before, r.visiblePackages)
    }

    override suspend fun plan(request: PlanRequest): TaskPlan {
        val start = System.nanoTime()
        val r = plan.ask(PlanRequestBody(PlanPrompt.SYSTEM, says(PlanPrompt.user(request))), CloudPolicy.Subject.quoting(request.seenPackages), purpose = "plan")
        return TaskPlan(PlanPrompt.parse(r.text), r.text, (System.nanoTime() - start) / 1_000_000)
    }

    override suspend fun choosePage(command: String): SettingsPages.Page? = choosePageFor(command)?.page

    override suspend fun choosePageFor(command: String): PageChoice? {
        val r = plan.ask(PlanRequestBody(PagePrompt.SYSTEM_THEN, says(command),
            PlanChoice("choose_page", "page", PagePrompt.KEYS, mapOf(PagePrompt.THEN to PagePrompt.THENS))),
            CloudPolicy.Subject.quoting(emptySet()), BRIEF_MS, brief = true, purpose = "page")
        return PagePrompt.parseFor(r.choice ?: r.text)
    }

    companion object {
        const val BRIEF_MS = 8_000L
        internal fun says(text: String): JsonArray = buildJsonArray { addMessage("user", text) }
        internal fun JsonArrayBuilder.addMessage(role: String, text: String) { addJsonObject { put("role", role); put("content", text) } }
    }
}

/**
 * Questions about mail and calendar: the plan first, then the owner's AI server ([server], null = none) with the same
 * messages. [apps]: the mail and calendar apps whose text is in the messages. [served] is told who answered and why not
 * the plan.
 */
class ChatGptAskModel(
    private val plan: ChatGptPlan,
    private val apps: () -> Set<String>,
    private val server: AskModel?,
    private val served: (plan: Boolean, trouble: PlanTrouble?) -> Unit = { _, _ -> },
) : AskModel, ChoiceModel {
    override suspend fun reply(messages: List<AskMessage>): String = first({
        plan.ask(request(messages, null), CloudPolicy.Subject.quoting(apps()), purpose = "mail").text.ifBlank { throw PlanException(PlanTrouble.OUTAGE, "empty") }
    }) { it.reply(messages) }

    /** Only the spoken question is in here, no mail. */
    override suspend fun choose(messages: List<AskMessage>, options: List<String>): String? = first({
        val r = plan.ask(request(messages, PlanChoice("sort", "answer", options)), CloudPolicy.Subject.quoting(emptySet()), ChatGptBrain.BRIEF_MS, brief = true, purpose = "sort")
        (ActionParser.extractObject(r.choice ?: r.text)?.get("answer") as? JsonPrimitive)?.contentOrNull?.takeIf { it in options }
    }) { (it as? ChoiceModel)?.choose(messages, options) }

    internal fun request(messages: List<AskMessage>, choice: PlanChoice?) = PlanRequestBody(
        messages.filter { it.role == "system" }.joinToString("\n\n") { it.content },
        buildJsonArray { messages.filter { it.role != "system" }.forEach { m -> with(ChatGptBrain) { addMessage(m.role, m.content) } } },
        choice,
    )

    private suspend fun <T> first(ask: suspend () -> T, fallback: suspend (AskModel) -> T): T = try {
        ask().also { served(true, null) }
    } catch (e: PlanException) {
        val s = server ?: throw AskModelException("chatgpt ${e.trouble.name.lowercase()}")
        fallback(s).also { served(false, e.trouble) }
    }
}

/** Tells when the brain that answers is another one than before, so that the owner always knows where the screen went. */
class ServedNote {
    /** [trouble]: why the plan did not answer (null: it did, or the server was meant to). */
    data class Change(val plan: Boolean, val trouble: PlanTrouble?)

    private var plan = true

    /** Null = no change. Starts with the plan: while it is on, it is the one the owner expects. */
    @Synchronized
    fun served(byPlan: Boolean, trouble: PlanTrouble?): Change? {
        if (byPlan == plan) return null
        plan = byPlan
        return Change(byPlan, trouble)
    }

    /** The plan was switched on or off: the owner knows. */
    @Synchronized fun reset() { plan = true }
}
