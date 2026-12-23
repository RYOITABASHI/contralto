package dev.contralto.core.brain

import dev.contralto.core.Goal
import dev.contralto.core.PlanRequest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The plan level for commands that span several apps: one text-only call that splits the command into goals.
 * The goals then run one by one through the normal step loop (each action re-checked on its own screen).
 */
object PlanPrompt {
    const val MAX_GOALS = 5

    val SYSTEM = """You split a phone command into goals, one per app, in the order they must happen.
Reply with JSON only:
{"plan":[{"app":"<app name as the user said it, or null to stay on the current screen>","goal":"<what to do in that app, in the user's language>","remember":["<name>"]}]}
Rules:
- "remember" lists values a later goal needs (a date, a time, a title, a place, a name, a number). Short ASCII names, e.g. "date", "title", "model".
- A later goal uses a remembered value as {name}, e.g. "アドレス欄に{model}を入力する".
- Keep every limit the user gave (e.g. "do not send", "do not save") in the goal text.
- Reading or looking something up is its own goal in the app that shows it.
- At most $MAX_GOALS goals. One app → one goal."""

    fun user(req: PlanRequest): String {
        val sb = StringBuilder("Command: ").append(req.command)
        if (req.done.isNotEmpty()) {
            sb.append("\nAlready done:")
            req.done.forEachIndexed { i, g -> sb.append("\n").append(i + 1).append(". ").append(g) }
        }
        if (req.memoryKeys.isNotEmpty()) sb.append("\nAlready remembered: ").append(req.memoryKeys.joinToString(", "))
        req.problem?.let { sb.append("\nThe last goal failed: ").append(it).append(". Plan only what is still to do.") }
        BrainPrompt.replyLanguage(req.language)?.let { sb.append("\nWrite every goal in ").append(it).append('.') }
        return sb.toString()
    }

    /** Goals from the model's reply; empty when there is no usable plan. */
    fun parse(raw: String): List<Goal> {
        // The model sometimes stops before the last closing brace(s): {"plan":[{…},{…}]
        // (an inner goal object alone parses then, so a plan is only an object that holds the list).
        fun list(o: JsonObject?) = (o?.get("plan") ?: o?.get("goals") ?: o?.get("steps")) as? JsonArray
        val body = raw.trimEnd().removeSuffix("```").trimEnd()
        val arr = list(ActionParser.extractObject(raw))
            ?: listOf("}", "]}", "}]}").firstNotNullOfOrNull { list(ActionParser.extractObject(body + it)) }
            ?: return emptyList()
        val out = ArrayList<Goal>()
        for (e in arr) {
            if (out.size >= MAX_GOALS) break
            val g = e as? JsonObject ?: continue
            val goal = (g["goal"] as? JsonPrimitive)?.contentOrNull?.trim()?.take(200)?.takeIf { it.isNotEmpty() } ?: continue
            val app = (g["app"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }?.take(40)
            val remember = (g["remember"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.take(ActionParser.MAX_NAME) }
                ?.filter { it.isNotEmpty() }?.take(ActionParser.MAX_REMEMBER).orEmpty()
            out += Goal(app, goal, remember)
        }
        return out
    }
}
