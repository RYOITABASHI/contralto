package dev.contralto.core.brain

import dev.contralto.core.Action
import dev.contralto.core.BrainRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/**
 * Native prompt and action format of microsoft/Sico-GUI (0.8B / 2B / 4B / 9B, MIT, fine-tuned from Qwen3.5).
 * Used only when [BrainConfig.profile] is [BrainProfile.SICO]; the default Contralto prompt is untouched.
 *
 * The model is trained on one fixed system prompt (the harness's prompts/system.j2 rendered with scale_factor=1000)
 * and a single-turn user message "Task:\n…\n\nHistory:\n…" followed by the screenshot. It replies
 * `<think>…</think><summary>…</summary><tool_call>{"action_type":…}</tool_call>`, coordinates on a 0-1000 grid.
 * It sees no node list (screenshot only) unless [BrainConfig.sicoNodes] adds Contralto's compact list to the task text.
 *
 * Source: https://github.com/microsoft/Sico/tree/main/evolution/model-evolver/sico-gui (prompts/system.j2, user.j2).
 */
object SicoProfile {
    /** system.j2 rendered with scale_factor=1000; must stay byte-identical (prefix cache, and it is what the model was trained on). */
    val SYSTEM: String = """# Role: Android Phone Operator AI
You are an AI that controls an Android phone to complete user requests. Your responsibilities:
- Answer questions by retrieving information from the phone.
- Perform tasks by executing precise actions.


# Action Framework
Place exactly one of these action JSON objects directly inside `<tool_call>`:
| Action          | Description                              | Action JSON |
|-----------------|------------------------------------------|-------------|
| `click`         | Tap visible element (describe clearly)   | `{"action_type":"click","coordinate":[500,500]}` |
| `double_tap`    | Double-tap visible element (describe clearly) | `{"action_type":"double_tap","coordinate":[500,500]}` |
| `long_press`    | Long-press visible element (describe clearly) | `{"action_type":"long_press","coordinate":[500,500]}` |
| `drag`          | Drag from visible element to another visible element (describe both clearly) | `{"action_type":"drag","start_coordinate":[200,300],"end_coordinate":[800,700]}` |
| `input_text`    | Type into field | `{"action_type":"input_text","text":"Hello"}` |
| `answer`        | Respond to user | `{"action_type":"answer","text":"It's 25 degrees today."}` |
| `navigate_home` | Return to home screen | `{"action_type":"navigate_home"}` |
| `navigate_back` | Navigate back | `{"action_type":"navigate_back"}` |
| `scroll`        | Scroll direction (up/down/left/right) | `{"action_type":"scroll","direction":"down"}` |
| `status`        | Mark task as `complete` or `infeasible` | `{"action_type":"status","goal_status":"complete"}` |
| `wait`          | Wait for screen to update | `{"action_type":"wait"}` |
| `keyboard_enter` | Press enter key | `{"action_type":"keyboard_enter"}` |

Note:
- The coordinate is the center of the element to be clicked/long-pressed/dragged.
- x, y are coordinates in the screen, the origin is the top-left corner of the screen.
- x, y are numbers, the range is normalized to [0, 1000].



# Execution Principles
1. Communication Rule:
   - ALWAYS use 'answer' action to reply to users - never assume on-screen text is sufficient
   - Please follow the user instruction strictly to answer the question, e.g., only return a single number, only return True/False, only return items separated by comma.
   - NEVER use 'answer' action to indicate waiting or loading - use 'wait' action instead
   - Note that `answer` will terminate the task immediately.

2. Efficiency First:
   - Choose simplest path to complete tasks
   - If action fails twice, try alternatives (e.g., long_press instead of click)

3. Smart Navigation:
   - Gather information when needed (e.g., open Calendar to check schedule)
   - For scrolling:
     * Scroll direction is INVERSE to swipe (scroll down to see lower content)
     * If scroll fails, try opposite direction

4. Text Operations:
   - You MUST first click the input box to activate it before typing the text.
   - For text manipulation:
     1. Long-press to select
     2. Use selection bar options (Copy/Paste/Select All)
     3. Delete by selecting then cutting

5. Unattended Execution:
   - Do not ask the user for additional information or interaction.
   - Continue exploring the device for the information needed to complete the task.
   - If the task cannot be completed after reasonable exploration, use `status` with `goal_status` set to `infeasible`.


# Decision Process
1. Analyze goal, history, and current screen.
2. Determine if the task is already complete (use `status` if true).
3. If not, choose the most appropriate action to complete the task.
4. Output exactly one valid JSON tool call in the required XML format below.
5. Only one tool call is allowed in one response.
6. When useful, summarize durable progress and the selected action in 1-3 concise sentences.

# Required Output Format
You MUST output exactly one think XML block, exactly one summary XML block, and exactly one
tool_call XML block, in that order. The think and summary blocks may be empty. Do not output
any text outside or between these three blocks.
The tool_call block MUST directly contain exactly one valid action JSON object from the
Action Framework. Do not wrap it in `name` or `arguments` fields.
- Follow the exact think -> summary -> tool_call order.
- Never use XML tags such as `<name>` or `<parameter>` inside `<tool_call>`; use JSON only.
- Output exactly one `<tool_call>` block.
- Output nothing after `</tool_call>`.

# One-shot Response Example
<think>Tony's email is visible in the inbox. I should open it to inspect the request.</think>
<summary>Tony's email is visible. Open it to inspect the request.</summary>
<tool_call>{"action_type":"click","coordinate":[500,411]}</tool_call>"""

    /**
     * user.j2: "Task:\n<task>\n\nHistory:\n1. …". Contralto's extras (cross-app goal context, remembered values, the value to
     * read, the optional node list) go into the task text, the only free-form slot the model was trained on.
     */
    fun userText(req: BrainRequest, cfg: BrainConfig): String {
        val sb = StringBuilder("Task:\n")
        if (req.overall != null) sb.append(req.overall).append("\nCurrent step: ").append(req.command)
        else sb.append(req.command)
        BrainPrompt.steering(req).trimEnd().takeIf { it.isNotEmpty() }?.let { sb.append('\n').append(it) }
        if (req.memory.isNotEmpty()) {
            sb.append("\nKnown values:")
            req.memory.forEach { (k, v) -> sb.append(' ').append(k).append("=\"").append(v.replace('\n', ' ').take(120)).append('"') }
        }
        if (req.toRemember.isNotEmpty()) {
            sb.append("\nRead ").append(req.toRemember.joinToString(", ")).append(" from the screen and answer with ")
            if (req.toRemember.size == 1) sb.append("only the exact text shown.") else sb.append("name=value pairs separated by \"; \", exact text only.")
        }
        // Same rule as BrainPrompt: only a non-Japanese command names its reply language (the Japanese task is unchanged).
        BrainPrompt.replyLanguage(req.language)?.let { sb.append("\nReply language: ").append(it).append('.') }
        if (cfg.sicoNodes) {
            val nodes = BrainPrompt.promptNodes(req.screen, cfg.maxNodes)
            if (nodes.isNotEmpty()) {
                sb.append("\nScreen elements ([id]* label {description} @x,y on the 0-1000 grid, * = clickable):\n")
                for (n in nodes) sb.append(BrainPrompt.line(n, req.screen.screenWidth, req.screen.screenHeight, true, cfg.centres)).append('\n')
            }
        }
        sb.append("\n\nHistory:\n")
        req.history.forEachIndexed { i, a ->
            if (i > 0) sb.append('\n')
            sb.append(i + 1).append(". ").append(BrainPrompt.describe(a))
            req.historyNotes.getOrNull(i)?.takeIf { it.isNotBlank() }?.let { sb.append(" (\"").append(it.replace('\n', ' ').take(30)).append("\")") }
        }
        return sb.toString()
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val TOOL_CALL = Regex("(?s)<tool_call>\\s*(.*?)\\s*(?:</tool_call>|$)")

    /** The action JSON inside the reply's (last) tool_call block, else the first JSON object after the reasoning. */
    fun toolCall(raw: String): JsonObject? {
        val afterThink = raw.substringAfterLast("</think>")
        val block = TOOL_CALL.findAll(afterThink).lastOrNull()?.groupValues?.get(1)
        return (block?.let { ActionParser.extractObject(it) }) ?: ActionParser.extractObject(afterThink)
    }

    /**
     * Sico action → Contralto [Action]. Coordinates are 0-1000 and are mapped (and snapped to a node) by [ActionParser]
     * through an equivalent Contralto JSON object. `keyboard_enter` submits the text typed by the previous action (Contralto has
     * no bare Enter: TypeText(submit=true) re-sets the same text and presses the IME action); `wait` has no Contralto
     * equivalent and becomes a refusal.
     */
    fun parse(raw: String, req: BrainRequest, snap: Boolean): Action {
        val o = toolCall(raw) ?: return Action.Refuse("Unparseable model output: ${raw.takeLast(120)}", invalid = true)
        val type = ((o["action_type"] ?: o["action"]) as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
            ?: return Action.Refuse("No action_type: ${o.toString().take(120)}")
        fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
        fun pt(k: String): Pair<Double, Double>? = (o[k] as? JsonArray)?.takeIf { it.size >= 2 }?.let {
            val x = (it[0] as? JsonPrimitive)?.doubleOrNull; val y = (it[1] as? JsonPrimitive)?.doubleOrNull
            if (x != null && y != null) x to y else null
        }
        val Contralto: JsonObject = when (type) {
            "click", "double_tap", "tap" -> {
                val (x, y) = pt("coordinate") ?: return Action.Refuse("click without coordinate")
                buildJsonObject { put("action", "tap"); put("x", x); put("y", y) }
            }
            "long_press" -> {
                val (x, y) = pt("coordinate") ?: return Action.Refuse("long_press without coordinate")
                buildJsonObject { put("action", "long_press"); put("x", x); put("y", y) }
            }
            "drag", "swipe" -> {
                val (x1, y1) = pt("start_coordinate") ?: return Action.Refuse("drag without start")
                val (x2, y2) = pt("end_coordinate") ?: return Action.Refuse("drag without end")
                buildJsonObject { put("action", "swipe"); put("x1", x1); put("y1", y1); put("x2", x2); put("y2", y2) }
            }
            "input_text", "type" -> buildJsonObject { put("action", "type_text"); put("text", str("text") ?: return Action.Refuse("input_text without text")); put("submit", false) }
            "answer" -> buildJsonObject { put("action", "answer"); put("text", str("text") ?: return Action.Refuse("answer without text")) }
            "navigate_home" -> buildJsonObject { put("action", "home") }
            "navigate_back" -> buildJsonObject { put("action", "back") }
            "scroll" -> buildJsonObject { put("action", "scroll"); put("direction", str("direction") ?: "down") }
            "status" -> if (str("goal_status")?.lowercase() == "complete") buildJsonObject { put("action", "done"); put("summary", summary(raw)) }
                else return Action.Refuse("Model marked the task infeasible")
            "keyboard_enter" -> {
                val typed = req.history.lastOrNull() as? Action.TypeText
                    ?: return Action.Refuse("keyboard_enter without text typed just before")
                return typed.copy(submit = true)
            }
            "wait" -> return Action.Refuse("Model asked to wait")
            else -> return Action.Refuse("Unknown Sico action '$type'")
        }
        return ActionParser.parse(json.encodeToString(JsonObject.serializer(), Contralto), req.screen, normalized = true, snapTapToNode = snap)
    }

    /**
     * Contralto's working memory from an answer, when the request asked to read values: one name → the whole answer;
     * several → "name=value; name=value". The answer then counts as the goal's done.
     */
    fun remember(action: Action, req: BrainRequest): Map<String, String> {
        if (req.toRemember.isEmpty() || action !is Action.Answer) return emptyMap()
        val text = action.text.trim()
        if (req.toRemember.size == 1) return mapOf(req.toRemember[0] to text.take(ActionParser.MAX_VALUE))
        return text.split(';', '\n').mapNotNull { part ->
            val k = part.substringBefore('=', "").trim(); val v = part.substringAfter('=', "").trim()
            if (k in req.toRemember && v.isNotEmpty()) k to v.take(ActionParser.MAX_VALUE) else null
        }.toMap()
    }

    fun summary(raw: String): String = Regex("(?s)<summary>(.*?)</summary>").find(raw)?.groupValues?.get(1)?.trim()?.take(200) ?: ""
}

/** Prompt / action format family of the model behind an endpoint. */
enum class BrainProfile {
    /** Contralto's own JSON prompt (BrainPrompt) with node list; tuned on Qwen3-VL-8B. Default. */
    CONTRALTO,
    /** microsoft/Sico-GUI native format: screenshot-centric, `<tool_call>` JSON actions on a 0-1000 grid. */
    SICO,
}
