package dev.contralto.core.cache

import dev.contralto.core.Action
import dev.contralto.core.RecipeCache
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.rules.CommandText
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Recipe cache: (normalized command, screen signature) → actions that worked last time.
 *
 * Node ids are only valid inside one snapshot, so node-referencing actions are stored as a
 * stable [Selector] and re-resolved against the current screen on [lookup]; if a selector no
 * longer resolves to exactly one node the lookup misses (returns null).
 *
 * Only steps that can be verified against the recorded screen are kept: a node / coordinate
 * step is accepted only before the first screen-changing action. Sequences containing
 * [Action.Answer] or [Action.Refuse] are never cached; trailing [Action.Done] is dropped.
 *
 * Bounded (LRU, [maxEntries]), thread-safe, persisted as JSON. If [file] is null or cannot be
 * written the cache keeps working in memory ([isPersistent] becomes false).
 */
class FileRecipeCache(
    private val file: File?,
    private val maxEntries: Int = 500,
    private val clock: () -> Long = System::currentTimeMillis,
) : RecipeCache {

    private val lock = Any()
    private val entries = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = size > maxEntries
    }

    @Volatile
    var isPersistent: Boolean = file != null
        private set

    init {
        require(maxEntries > 0) { "maxEntries must be > 0" }
        load()
    }

    val size: Int get() = synchronized(lock) { entries.size }

    fun clear() = synchronized(lock) {
        entries.clear()
        save()
    }

    override fun lookup(command: String, screen: ScreenSnapshot): List<Action>? {
        val key = key(command, screen) ?: return null
        val entry = synchronized(lock) { entries[key] } ?: return null
        val index = NodeIndex(screen)
        val out = ArrayList<Action>(entry.steps.size)
        for (s in entry.steps) {
            out += when (s) {
                is Step.Literal -> s.action
                is Step.Click -> Action.ClickNode(index.resolve(s.selector)?.id ?: return null)
                is Step.Type -> Action.TypeText(index.resolve(s.selector)?.id ?: return null, s.text, s.submit)
                is Step.Point -> {
                    val x = (s.fx * screen.screenWidth).toInt()
                    val y = (s.fy * screen.screenHeight).toInt()
                    if (s.long) Action.LongPress(x, y) else Action.Tap(x, y)
                }
                is Step.Swipe -> Action.Swipe(
                    (s.fx1 * screen.screenWidth).toInt(), (s.fy1 * screen.screenHeight).toInt(),
                    (s.fx2 * screen.screenWidth).toInt(), (s.fy2 * screen.screenHeight).toInt(), s.durationMs,
                )
            }
        }
        synchronized(lock) { entries[key]?.let { it.lastUsedMs = clock() } }
        return out
    }

    override fun record(command: String, screen: ScreenSnapshot, actions: List<Action>) {
        val key = key(command, screen) ?: return
        val steps = toSteps(screen, actions) ?: return
        synchronized(lock) {
            entries.remove(key)
            entries[key] = Entry(key, steps, clock())
            save()
        }
    }

    /** Removes the recipe for this command on this screen (e.g. after it failed). */
    fun forget(command: String, screen: ScreenSnapshot) {
        val key = key(command, screen) ?: return
        synchronized(lock) { if (entries.remove(key) != null) save() }
    }

    /** Removes every recipe of this command, whatever the screen. Returns how many. */
    fun forgetCommand(command: String): Int {
        val prefix = CommandText.commandKey(command).ifEmpty { return 0 } + "\u0001"
        return synchronized(lock) {
            val keys = entries.keys.filter { it.startsWith(prefix) }
            keys.forEach { entries.remove(it) }
            if (keys.isNotEmpty()) save()
            keys.size
        }
    }

    private fun key(command: String, screen: ScreenSnapshot): String? {
        if (screen.secure) return null
        val c = CommandText.commandKey(command)
        if (c.isEmpty()) return null
        return c + "\u0001" + ScreenSignature.of(screen)
    }

    private fun toSteps(screen: ScreenSnapshot, actions: List<Action>): List<Step>? {
        if (actions.isEmpty()) return null
        if (actions.any { it is Action.Answer || it is Action.Refuse }) return null
        val trimmed = actions.dropLastWhile { it is Action.Done }
        if (trimmed.isEmpty() || trimmed.any { it is Action.Done }) return null

        val index = NodeIndex(screen)
        var screenChanged = false
        val out = ArrayList<Step>(trimmed.size)
        for (a in trimmed) {
            val step: Step = when (a) {
                is Action.ClickNode -> {
                    if (screenChanged) return null
                    Step.Click(index.selectorFor(a.nodeId) ?: return null)
                }
                is Action.TypeText -> if (a.nodeId == null) {
                    Step.Literal(a)
                } else {
                    if (screenChanged) return null
                    Step.Type(index.selectorFor(a.nodeId) ?: return null, a.text, a.submit)
                }
                is Action.Tap, is Action.LongPress, is Action.Swipe -> {
                    if (screenChanged) return null
                    pointStep(screen, a)
                }
                is Action.LaunchApp, is Action.OpenUrl, is Action.Back, is Action.Home, is Action.Scroll -> Step.Literal(a)
                is Action.Answer, is Action.Refuse, is Action.Done -> return null
            }
            out += step
            // Typing leaves the screen as it was; submitting it (Enter / Go) navigates.
            if (a !is Action.TypeText || a.submit) screenChanged = true
        }
        return out
    }

    private fun pointStep(screen: ScreenSnapshot, a: Action): Step {
        val w = screen.screenWidth.coerceAtLeast(1).toFloat()
        val h = screen.screenHeight.coerceAtLeast(1).toFloat()
        return when (a) {
            is Action.Tap -> Step.Point(a.x / w, a.y / h, long = false)
            is Action.LongPress -> Step.Point(a.x / w, a.y / h, long = true)
            is Action.Swipe -> Step.Swipe(a.x1 / w, a.y1 / h, a.x2 / w, a.y2 / h, a.durationMs)
            else -> error("not a point action: $a")
        }
    }

    // ---------------------------------------------------------------- persistence

    private fun load() {
        val f = file ?: return
        try {
            if (!f.exists()) return
            val data = JSON.decodeFromString(CacheFile.serializer(), f.readText(Charsets.UTF_8))
            synchronized(lock) {
                data.entries.sortedBy { it.lastUsedMs }.forEach { entries[it.key] = it }
            }
        } catch (_: Exception) {
            // Corrupt or unreadable: start empty; the next save overwrites it.
        }
    }

    /** Caller holds [lock]. */
    private fun save() {
        val f = file ?: return
        if (!isPersistent) return
        try {
            val text = JSON.encodeToString(CacheFile.serializer(), CacheFile(VERSION, entries.values.toList()))
            f.absoluteFile.parentFile?.mkdirs()
            val tmp = File(f.absoluteFile.parentFile, f.name + ".tmp")
            tmp.writeText(text, Charsets.UTF_8)
            try {
                Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (_: Exception) {
            isPersistent = false
        }
    }

    // ---------------------------------------------------------------- model

    @Serializable
    internal data class CacheFile(val version: Int, val entries: List<Entry>)

    @Serializable
    internal data class Entry(val key: String, val steps: List<Step>, var lastUsedMs: Long)

    /**
     * Stable description of a node. Null fields are ignored when matching. [label] is the text
     * of the first non-clickable descendant (rows whose title lives in a child TextView).
     * [ordinal] / [count] pin one node among several identical matches (relative position).
     */
    @Serializable
    internal data class Selector(
        val className: String? = null,
        val resourceId: String? = null,
        val text: String? = null,
        val contentDescription: String? = null,
        val label: String? = null,
        val ordinal: Int = 0,
        val count: Int = 1,
    )

    @Serializable
    internal sealed interface Step {
        @Serializable @SerialName("literal") data class Literal(val action: Action) : Step
        @Serializable @SerialName("click") data class Click(val selector: Selector) : Step
        @Serializable @SerialName("type") data class Type(val selector: Selector, val text: String, val submit: Boolean = false) : Step
        @Serializable @SerialName("point") data class Point(val fx: Float, val fy: Float, val long: Boolean) : Step
        @Serializable @SerialName("swipe")
        data class Swipe(val fx1: Float, val fy1: Float, val fx2: Float, val fy2: Float, val durationMs: Long) : Step
    }

    /** Per-snapshot lookup structures for building / resolving selectors. */
    private class NodeIndex(screen: ScreenSnapshot) {
        private val nodes = screen.nodes
        private val byId = nodes.associateBy { it.id }
        private val children: Map<Int, List<UiNode>> by lazy { nodes.groupBy { it.parentId } }
        private val labels = HashMap<Int, String>()

        /** First text / description of a non-clickable descendant (the row title); summaries are ignored. */
        fun label(n: UiNode): String = labels.getOrPut(n.id) {
            val stack = ArrayDeque<UiNode>()
            children[n.id]?.let { stack.addAll(it.asReversed()) }
            var visited = 0
            while (stack.isNotEmpty() && visited++ < 100) {
                val c = stack.removeLast()
                if (c.clickable) continue
                val t = norm(c.text ?: c.contentDescription)
                if (t.isNotEmpty()) return@getOrPut t
                children[c.id]?.let { stack.addAll(it.asReversed()) }
            }
            ""
        }

        private fun usable(n: UiNode) = n.visibleToUser && n.enabled

        private fun matches(n: UiNode, s: Selector): Boolean {
            if (!usable(n)) return false
            if (s.className != null && n.className != s.className) return false
            if (s.resourceId != null && n.resourceId != s.resourceId) return false
            if (s.text != null && norm(n.text) != s.text) return false
            if (s.contentDescription != null && norm(n.contentDescription) != s.contentDescription) return false
            if (s.label != null && label(n) != s.label) return false
            return true
        }

        private fun candidates(s: Selector): List<UiNode> = nodes.filter { matches(it, s) }

        fun selectorFor(nodeId: Int): Selector? {
            val n = byId[nodeId] ?: return null
            if (!usable(n)) return null
            val rid = n.resourceId?.takeIf { it.isNotBlank() }
            val text = norm(n.text).takeIf { it.isNotEmpty() }
            val desc = norm(n.contentDescription).takeIf { it.isNotEmpty() }
            val lbl = label(n).takeIf { it.isNotEmpty() }
            if (rid == null && text == null && desc == null && lbl == null) return null
            val cls = n.className

            // From most stable (no volatile text) to most specific.
            val tries = listOfNotNull(
                rid?.let { Selector(cls, resourceId = it) },
                if (rid != null && desc != null) Selector(cls, resourceId = rid, contentDescription = desc) else null,
                desc?.let { Selector(cls, contentDescription = it) },
                if (rid != null && lbl != null) Selector(cls, resourceId = rid, label = lbl) else null,
                lbl?.let { Selector(cls, label = it) },
                if (rid != null && text != null) Selector(cls, resourceId = rid, text = text) else null,
                text?.let { Selector(cls, text = it) },
            )
            for (s in tries) if (candidates(s).size == 1) return s

            // Not unique: pin by relative position among identical matches.
            val full = Selector(cls, rid, text, desc, lbl)
            val cands = candidates(full)
            val ord = cands.indexOfFirst { it.id == nodeId }
            if (ord < 0) return null
            return full.copy(ordinal = ord, count = cands.size)
        }

        fun resolve(s: Selector): UiNode? {
            val c = candidates(s)
            return when {
                s.count == 1 -> c.singleOrNull()
                c.size == s.count -> c.getOrNull(s.ordinal)
                else -> null
            }
        }
    }

    private companion object {
        const val VERSION = 1
        val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        fun norm(s: String?): String = if (s == null) "" else CommandText.nfkc(s)
    }
}
