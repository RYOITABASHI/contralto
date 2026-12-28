package dev.contralto.core.brain

import dev.contralto.core.Action
import dev.contralto.core.Direction
import dev.contralto.core.ScreenSnapshot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.math.roundToInt

/** Turns the model's raw text into one [Action]. Never throws; unparseable output becomes [Action.Refuse]. */
object ActionParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(raw: String, screen: ScreenSnapshot, normalized: Boolean, snapTapToNode: Boolean): Action {
        val obj = extractObject(raw) ?: return bad("Unparseable model output: ${raw.take(120)}")
        return try {
            toAction(obj, screen, normalized, snapTapToNode)
        } catch (e: Exception) {
            bad("Bad action JSON (${e.message}): ${raw.take(120)}")
        }
    }

    /**
     * Like [parse], but also accepts a plan for the same screen: {"actions":[{…},{…}]} (or a bare JSON array).
     * Returns at least one action; a plan is cut before its first unparseable entry and after [max] entries.
     */
    fun parseAll(raw: String, screen: ScreenSnapshot, normalized: Boolean, snapTapToNode: Boolean, max: Int = MAX_PLAN): List<Action> {
        val arr: JsonArray? = extractObject(raw)?.get("actions") as? JsonArray ?: bareArray(raw)
        if (arr == null) return listOf(parse(raw, screen, normalized, snapTapToNode))
        val out = ArrayList<Action>()
        for (e in arr) {
            if (out.size >= max) break
            val o = e as? JsonObject ?: break
            val a = try { toAction(o, screen, normalized, snapTapToNode) } catch (ex: Exception) { bad("Bad action JSON (${ex.message})") }
            if (a is Action.Refuse && out.isNotEmpty()) break
            out += a
            if (a is Action.Refuse) break
        }
        return out.ifEmpty { listOf(bad("Empty action plan: ${raw.take(120)}")) }
    }

    const val MAX_PLAN = 6
    private const val MIN_AGAIN = 5

    private fun bad(why: String) = Action.Refuse(why, invalid = true)

    /** `"x1":468,2375,"y1":468,1342` (two points written as pairs, seen from the 8B) → x1, y1, x2, y2. Never valid JSON as it is. */
    private val SWIPE_PAIRS = Regex(""""x1"\s*:\s*(\d+)\s*,\s*(\d+)\s*,\s*"y1"\s*:\s*(\d+)\s*,\s*(\d+)""")
    private fun repairSwipe(raw: String): String = SWIPE_PAIRS.replace(raw) { m ->
        val (a, b, c, d) = m.destructured
        "\"x1\":$a,\"y1\":$b,\"x2\":$c,\"y2\":$d"
    }

    private val NODE_LINE_ID = Regex("""("(?:id|node_id)"\s*:\s*)\[(\d+)\]\*?(?:[^,\{\}\n"]|\{[^\}\n]*\}|,(?=\d))*""")

    /** `"id":[25]` or `"id":[25]* label {desc} @x,y` → `"id":25` (BrainConfig.repairIds; not applied by default). */
    fun repairNodeIds(raw: String): String = NODE_LINE_ID.replace(raw) { m -> m.groupValues[1] + m.groupValues[2] }

    /**
     * Values the model read for later goals: {"remember":{"model":"SM-F956Q"}} on the reply (or on its first
     * action). Names are cut to [MAX_NAME], values to [MAX_VALUE] chars, at most [MAX_REMEMBER] entries.
     */
    fun parseRemember(raw: String): Map<String, String> {
        val o = extractObject(raw) ?: return emptyMap()
        val r = (o["remember"] ?: ((o["actions"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("remember")) as? JsonObject
            ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for ((k, v) in r) {
            if (out.size >= MAX_REMEMBER) break
            val value = (v as? JsonPrimitive)?.contentOrNull?.trim()?.take(MAX_VALUE) ?: continue
            val name = k.trim().take(MAX_NAME)
            if (name.isNotEmpty() && value.isNotEmpty()) out[name] = value
        }
        return out
    }

    const val MAX_REMEMBER = 5
    const val MAX_NAME = 24
    const val MAX_VALUE = 120

    private fun bareArray(raw: String): JsonArray? {
        val s = raw.replace(Regex("(?s)<think>.*?</think>"), "").replace(Regex("```(?:json)?"), "").trim()
        if (!s.startsWith("[")) return null
        return runCatching { json.parseToJsonElement(s) as? JsonArray }.getOrNull()
    }

    /** Strips <think> blocks and code fences, then returns the first balanced JSON object. */
    fun extractObject(raw: String): JsonObject? {
        var s = repairSwipe(raw).replace(Regex("(?s)<think>.*?</think>"), "")
        s = s.replace(Regex("(?s)^.*</think>"), "")
        var from = 0
        while (true) {
            val start = s.indexOf('{', from)
            if (start < 0) return null
            val end = matchingBrace(s, start)
            if (end > 0) {
                val parsed = runCatching { json.parseToJsonElement(s.substring(start, end + 1)) }.getOrNull()
                if (parsed is JsonObject) return parsed
            }
            from = start + 1
        }
    }

    private fun matchingBrace(s: String, start: Int): Int {
        var depth = 0
        var inStr = false
        var i = start
        while (i < s.length) {
            val c = s[i]
            if (inStr) {
                if (c == '\\') i++ else if (c == '"') inStr = false
            } else when (c) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return i }
            }
            i++
        }
        return -1
    }

    private fun JsonObject.str(vararg keys: String): String? =
        keys.firstNotNullOfOrNull { k -> (this[k] as? JsonPrimitive)?.contentOrNull }

    private fun JsonObject.flag(vararg keys: String): Boolean = keys.any { k ->
        (this[k] as? JsonPrimitive)?.let { it.booleanOrNull ?: (it.contentOrNull?.lowercase() == "true") } == true
    }

    private fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() }

    private fun JsonObject.number(vararg keys: String): Double? = keys.firstNotNullOfOrNull { this[it].num() }

    /** Reads a point from x/y, "coordinate": [x,y], "point": [x,y], or "position". */
    private fun JsonObject.point(xk: String = "x", yk: String = "y", arrKeys: List<String> = listOf("coordinate", "point", "position", "xy")): Pair<Double, Double>? {
        val x = this[xk].num(); val y = this[yk].num()
        if (x != null && y != null) return x to y
        for (k in arrKeys) {
            val a = this[k] as? JsonArray ?: continue
            if (a.size >= 2) { val ax = a[0].num(); val ay = a[1].num(); if (ax != null && ay != null) return ax to ay }
        }
        return null
    }

    private fun conv(v: Double, size: Int, normalized: Boolean): Int {
        val px = if (normalized) v / 1000.0 * size else v
        return px.roundToInt().coerceIn(0, (size - 1).coerceAtLeast(0))
    }

    private fun toAction(o: JsonObject, screen: ScreenSnapshot, normalized: Boolean, snap: Boolean): Action {
        val name = (o.str("action", "type", "name", "tool") ?: return bad("No action field"))
            .trim().lowercase().replace('-', '_').replace(' ', '_')
        fun pt(xk: String = "x", yk: String = "y"): Pair<Int, Int>? =
            o.point(xk, yk)?.let { (x, y) -> conv(x, screen.screenWidth, normalized) to conv(y, screen.screenHeight, normalized) }
        return when (name) {
            "launch_app", "open_app", "launch" ->
                Action.LaunchApp(o.str("package", "package_name", "packageName", "app") ?: return bad("launch_app without package"))
            "click_node", "click", "press", "select" -> {
                val id = o.number("id", "node_id", "nodeId", "node")?.toInt()
                if (id != null) {
                    if (screen.nodes.none { it.id == id }) return bad("Unknown node id $id")
                    if (id in dev.contralto.core.rules.Covered.of(screen)) return bad("Node $id is behind another button")
                    Action.ClickNode(id)
                } else pt()?.let { (x, y) -> tapOrNode(x, y, screen, snap) } ?: bad("click_node without id")
            }
            "tap", "click_xy" -> {
                val id = o.number("id", "node_id", "nodeId")?.toInt()
                if (id != null && screen.nodes.any { it.id == id } && id !in dev.contralto.core.rules.Covered.of(screen)) Action.ClickNode(id)
                else pt()?.let { (x, y) -> tapOrNode(x, y, screen, snap) } ?: bad("tap without coordinates")
            }
            "long_press", "longpress", "long_click" -> {
                val node = o.number("id", "node_id", "nodeId")?.toInt()?.let { id -> screen.nodes.firstOrNull { it.id == id } }
                val (x, y) = node?.bounds?.let { (it.left + it.right) / 2 to (it.top + it.bottom) / 2 } ?: pt() ?: return bad("long_press without coordinates")
                Action.LongPress(x, y)
            }
            "type_text", "type", "input_text", "input" -> {
                val id = o.number("id", "node_id", "nodeId")?.toInt()?.takeIf { id -> screen.nodes.any { it.id == id } }
                val text = o.str("text", "value") ?: return bad("type_text without text")
                val add = o.str("add")?.trim()?.lowercase()?.takeIf { it !in listOf("", "false", "null", "none") }
                val old = if (add == null) "" else fieldText(screen, id) ?: return bad("type_text add: no such field")
                // Proposed again after it was done: the field stays as it is.
                val again = text.trim().length >= MIN_AGAIN
                Action.TypeText(id, when (add) {
                    null -> text
                    "start" -> if (again && old.startsWith(text)) old else text + old
                    "end" -> if (again && old.endsWith(text)) old else old + text
                    else -> return bad("type_text add must be start or end")
                }, submit = o.flag("submit", "enter", "press_enter"))
            }
            "open_url", "open_link", "navigate", "go_to_url" ->
                Action.OpenUrl(o.str("url", "link", "text") ?: return bad("open_url without url"),
                    o.str("package", "package_name", "packageName"))
            "swipe", "drag" -> {
                val (x1, y1) = pt("x1", "y1", ) ?: o.point("x1", "y1", listOf("start", "from"))?.let { conv(it.first, screen.screenWidth, normalized) to conv(it.second, screen.screenHeight, normalized) }
                    ?: return bad("swipe without start")
                val (x2, y2) = pt("x2", "y2") ?: o.point("x2", "y2", listOf("end", "to"))?.let { conv(it.first, screen.screenWidth, normalized) to conv(it.second, screen.screenHeight, normalized) }
                    ?: return bad("swipe without end")
                Action.Swipe(x1, y1, x2, y2, (o["duration_ms"] as? JsonPrimitive)?.longOrNull ?: 300)
            }
            "scroll" -> {
                val d = when ((o.str("direction", "dir") ?: "down").lowercase()) {
                    "up" -> Direction.UP; "down" -> Direction.DOWN; "left" -> Direction.LEFT; "right" -> Direction.RIGHT
                    else -> return bad("Bad scroll direction")
                }
                Action.Scroll(d)
            }
            "back", "go_back" -> Action.Back
            "home", "go_home" -> Action.Home
            "answer", "reply", "say", "read", "speak", "tell", "respond" -> Action.Answer(o.str("text", "answer", "message") ?: return bad("answer without text"))
            "done", "finish", "finished", "complete" -> Action.Done(o.str("summary", "text", "message") ?: "")
            "refuse", "cannot", "fail" -> Action.Refuse(o.str("reason", "text", "message") ?: "refused")
            else -> bad("Unknown action '$name'")
        }
    }

    /**
     * What stands in the field now, in full: typing replaces everything, and the model may have been shown only the
     * beginning. "" when only the hint is shown; null when it is not clear which field is meant.
     */
    private fun fieldText(screen: ScreenSnapshot, id: Int?): String? {
        val f = (if (id != null) screen.nodes.firstOrNull { it.id == id } else screen.nodes.singleOrNull { it.editable && it.visibleToUser })
            ?.takeIf { it.editable } ?: return null
        return f.text.orEmpty().takeIf { it != f.hintText }.orEmpty()
    }

    /** Prefer click_node over raw coordinates: the smallest visible clickable node containing the point. */
    private fun tapOrNode(x: Int, y: Int, screen: ScreenSnapshot, snap: Boolean): Action {
        if (!snap) return Action.Tap(x, y)
        val hit = dev.contralto.core.rules.Covered.hit(screen, x, y) { it.enabled && it.clickable }
        // A bar with buttons of its own and no words: the point is meant for something drawn over it (a floating "Paste").
        val bar = hit != null && hit.text.isNullOrBlank() && hit.contentDescription.isNullOrBlank() &&
            screen.nodes.any { it.parentId == hit.id && it.clickable && it.visibleToUser }
        // The page of an editor: the place in it matters, and its menu (Paste, Copy) floats over it without a node.
        val page = hit != null && hit.editable && hit.bounds.height > screen.screenHeight / 8
        return if (hit != null && !bar && !page) Action.ClickNode(hit.id) else Action.Tap(x, y)
    }
}
