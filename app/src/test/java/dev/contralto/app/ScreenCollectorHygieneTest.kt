package dev.contralto.app

import dev.contralto.core.settings.SettingsBundle
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The screen collector stays local, off by default and adb-only (server/eval/collect/README.md). */
class ScreenCollectorHygieneTest {
    private val sources = listOf(File("src/main/java/dev/contralto/app/ScreenCollector.kt")) +
        File("../core/src/main/kotlin/dev/contralto/core/collect").listFiles().orEmpty().filter { it.extension == "kt" }

    @Test fun noNetworkCode() {
        val net = Regex("""okhttp|HttpURLConnection|java\.net\.|Socket|Uri\.parse|sendBroadcast|startActivity""", RegexOption.IGNORE_CASE)
        assertTrue(sources.size >= 5, sources.toString())
        for (f in sources) assertFalse(net.containsMatchIn(f.readText()), f.path)
    }

    @Test fun offByDefaultAndDebugOnly() {
        val text = File("src/main/java/dev/contralto/app/ScreenCollector.kt").readText()
        assertTrue(text.contains("getBoolean(KEY_ENABLED, false)"))
        assertTrue(text.contains("debuggable(context) &&"))
        // Only the debug receiver turns it on; no UI, no settings transfer.
        val callers = listOf(File("src/main"), File("src/debug")).flatMap { it.walkTopDown().toList() }.asSequence().filter { it.isFile && it.extension == "kt" && it.readText().contains("ScreenCollector.setOn") }
            .map { it.name }.toList()
        assertTrue(callers == listOf("DebugCommandReceiver.kt"), callers.toString())
        assertFalse("collect" in SettingsBundle.PREF_FILES)
    }
}
