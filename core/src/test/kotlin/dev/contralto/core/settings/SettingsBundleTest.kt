package dev.contralto.core.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsBundleTest {
    private val prefs = mapOf(
        "brain" to mapOf("baseUrl" to "http://192.168.1.10:8080/v1", "apiKey" to "secret-key", "vision" to true,
            "screenshotLongEdge" to 768, "psiMax" to 12.5f, "harness" to "com.example.calc"),
        "execution" to mapOf("protectedApps" to "com.example.protected", "cleanupTasks" to false, "since" to 42L),
        "lang" to mapOf("setting" to "AUTO"),
        "app_choices" to mapOf("テレビ" to "com.example.tv"),
        "contralto_tts" to mapOf("normalize" to true),
        "keyboard" to mapOf("hidden" to true), // state, not a setting: never travels
        "lang2" to mapOf("x" to setOf("b", "a")),
    )

    @Test fun roundTripKeepsTypesAndDropsSecretsAndState() {
        val text = SettingsBundle.encode(prefs, mapOf("recipes.json" to "{\"v\":1}", "metrics.jsonl" to "x"))
        assertFalse(text.contains("secret-key"))
        assertFalse(text.contains("metrics"))
        assertFalse(text.contains("keyboard"))
        val b = SettingsBundle.decode(text)
        assertEquals(prefs.getValue("brain") - "apiKey", b.prefs.getValue("brain"))
        assertEquals(prefs.getValue("execution"), b.prefs.getValue("execution"))
        assertEquals(42L, b.prefs.getValue("execution")["since"])
        assertEquals(12.5f, b.prefs.getValue("brain")["psiMax"])
        assertEquals("com.example.tv", b.prefs.getValue("app_choices")["テレビ"])
        assertEquals(setOf("brain", "execution", "lang", "app_choices", "contralto_tts"), b.prefs.keys)
        assertEquals(mapOf("recipes.json" to "{\"v\":1}"), b.files)
    }

    @Test fun stringSets() {
        val text = SettingsBundle.encode(mapOf("badge" to mapOf("s" to setOf("b", "a"))), emptyMap())
        assertEquals(setOf("a", "b"), SettingsBundle.decode(text).prefs.getValue("badge")["s"])
    }

    @Test fun importIgnoresUnknownFilesSecretsAndPaths() {
        val text = """{"format":"contralto-settings","version":1,
            "prefs":{"brain":{"apiKey":{"t":"s","v":"k"},"model":{"t":"s","v":"m"},"bad":{"t":"q","v":1}},"other":{"a":{"t":"b","v":true}}},
            "files":{"../shared_prefs/brain.xml":"x","recipes.json":"r"}}"""
        val b = SettingsBundle.decode(text)
        assertEquals(mapOf("brain" to mapOf<String, Any>("model" to "m")), b.prefs)
        assertEquals(mapOf("recipes.json" to "r"), b.files)
    }

    @Test fun bundlesFromTheOldKoeInstallUseTheCurrentFileNames() {
        val text = """{"format":"contralto-settings","version":1,"prefs":{"koe_tts":{"normalize":{"t":"b","v":true}}}}"""
        assertEquals(mapOf("contralto_tts" to mapOf<String, Any>("normalize" to true)), SettingsBundle.decode(text).prefs)
    }

    @Test fun foreignFilesAreRefused() {
        assertFailsWith<IllegalArgumentException> { SettingsBundle.decode("""{"format":"x","version":1}""") }
        assertFailsWith<IllegalArgumentException> { SettingsBundle.decode("""{"format":"contralto-settings","version":9}""") }
        assertTrue(SettingsBundle.decode("""{"format":"contralto-settings","version":1}""").prefs.isEmpty())
    }

    /** The sign-in lives in its own encrypted file; its settings and those of the mail questions stay on the phone too. */
    @Test fun theChatGptSignInIsNeverExported() {
        val text = SettingsBundle.encode(mapOf("chatgpt" to mapOf("enabled" to true, "model" to "m-secret"), "lang" to mapOf("setting" to "AUTO")), emptyMap())
        assertFalse(text.contains("chatgpt")); assertFalse(text.contains("m-secret"))
        assertTrue(SettingsBundle.PREF_FILES.none { it == "chatgpt" || it == "ask" })
    }
}
