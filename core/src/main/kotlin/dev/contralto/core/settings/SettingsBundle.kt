package dev.contralto.core.settings

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * The user's settings as one JSON file, to carry them from one install to another (debug ops prefs:export /
 * prefs:import, docs/migration-contralto-to-contralto.md). Only the preference files and app files listed here travel;
 * secrets never do (the AI server's API key stays behind and is entered again).
 *
 * Shape: {"format":"contralto-settings","version":1,"prefs":{file:{key:{"t":type,"v":value}}},"files":{name:text}}
 * with type s (String), b (Boolean), i (Int), l (Long), f (Float), ss (Set<String>).
 */
object SettingsBundle {
    const val FORMAT = "contralto-settings"
    const val VERSION = 1

    /** Preference files that hold settings (not state): AI server, execution / protected apps, language, aliases, recipes, TTS, badge. */
    val PREF_FILES = listOf("brain", "execution", "lang", "app_choices", "recipes_multistep2", "contralto_tts", "badge")

    /** Files under filesDir that travel (the recipe cache). */
    val FILES = listOf("recipes.json")

    /** Secret keys, never exported or imported: file → keys. */
    val SECRETS = mapOf("brain" to setOf("apiKey"))

    /** Old preference file names → the current name, for bundles written by an older install. */
    val RENAMED = mapOf("koe" + "_tts" to "contralto_tts") // the old install's file (split so renames keep it)

    private val json = Json { prettyPrint = true }

    class Bundle(val prefs: Map<String, Map<String, Any>>, val files: Map<String, String>)

    fun encode(prefs: Map<String, Map<String, Any?>>, files: Map<String, String>): String {
        val o = buildJsonObject {
            put("format", FORMAT)
            put("version", VERSION)
            put("prefs", buildJsonObject {
                for ((file, values) in prefs) {
                    if (file !in PREF_FILES) continue
                    val secret = SECRETS[file].orEmpty()
                    put(file, buildJsonObject {
                        for ((k, v) in values.toSortedMap()) {
                            if (k in secret) continue
                            typed(v)?.let { put(k, it) }
                        }
                    })
                }
            })
            put("files", buildJsonObject { for ((n, t) in files) if (n in FILES) put(n, t) })
        }
        return json.encodeToString(JsonObject.serializer(), o)
    }

    /** Parses a bundle; unknown files, secret keys and malformed entries are dropped. Throws on a foreign format. */
    fun decode(text: String): Bundle {
        val o = Json.parseToJsonElement(text).jsonObject
        require(o["format"]?.jsonPrimitive?.content == FORMAT) { "not a $FORMAT file" }
        val version = o["version"]?.jsonPrimitive?.int ?: 0
        require(version in 1..VERSION) { "unsupported version $version" }
        val prefs = LinkedHashMap<String, Map<String, Any>>()
        o["prefs"]?.jsonObject?.forEach { (rawFile, values) ->
            val file = RENAMED[rawFile] ?: rawFile
            if (file !in PREF_FILES) return@forEach
            val secret = SECRETS[file].orEmpty()
            val m = LinkedHashMap<String, Any>()
            (values as? JsonObject)?.forEach { (k, e) -> if (k !in secret) untyped(e)?.let { m[k] = it } }
            prefs[file] = m
        }
        val files = LinkedHashMap<String, String>()
        o["files"]?.jsonObject?.forEach { (n, e) ->
            if (n in FILES) (e as? JsonPrimitive)?.takeIf { it.isString }?.let { files[n] = it.content }
        }
        return Bundle(prefs, files)
    }

    private fun typed(v: Any?): JsonObject? {
        val (t, e) = when (v) {
            is String -> "s" to JsonPrimitive(v)
            is Boolean -> "b" to JsonPrimitive(v)
            is Int -> "i" to JsonPrimitive(v)
            is Long -> "l" to JsonPrimitive(v)
            is Float -> "f" to JsonPrimitive(v)
            is Set<*> -> "ss" to JsonArray(v.filterIsInstance<String>().sorted().map { JsonPrimitive(it) })
            else -> return null
        }
        return buildJsonObject { put("t", t); put("v", e) }
    }

    private fun untyped(e: JsonElement): Any? = runCatching {
        val o = e.jsonObject
        val v = o.getValue("v")
        when (o.getValue("t").jsonPrimitive.content) {
            "s" -> v.jsonPrimitive.content
            "b" -> v.jsonPrimitive.boolean
            "i" -> v.jsonPrimitive.int
            "l" -> v.jsonPrimitive.long
            "f" -> v.jsonPrimitive.float
            "ss" -> v.jsonArray.map { it.jsonPrimitive.content }.toSet()
            else -> null
        }
    }.getOrNull()
}
