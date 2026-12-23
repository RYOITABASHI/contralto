package dev.contralto.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Release audit (docs/release-audit.md): what a public build must not carry. Scans the app's main sources and
 * resources (the module directory is the working directory of unit tests).
 */
class ReleaseHygieneTest {
    private fun mainFiles(): Sequence<File> =
        File("src/main").walkTopDown().filter { it.isFile && it.extension in setOf("kt", "xml", "java") }

    @Test fun noBrainOnAFreshInstall() {
        assertEquals("", BrainSettings.DEFAULT_BASE_URL)
        assertEquals(emptyList(), BrainSettings.parseEndpoints(BrainSettings.DEFAULT_BASE_URL))
    }

    @Test fun noBuiltInServerAddress() {
        // Any fixed CGNAT (Tailscale) host address: the owner's servers were there. Ranges in comments / code use
        // "100.64.0.0/10"; example hosts use 192.168.x.x or 100.64.0.10.
        val fixed = Regex("""\b100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.\d{1,3}\.\d{1,3}\b""")
        val hits = mainFiles().flatMap { f -> f.readLines().mapIndexedNotNull { i, l ->
            fixed.findAll(l).map { it.value }.filter { it != "100.64.0.0" && it != "100.64.0.10" }.toList()
                .takeIf { it.isNotEmpty() }?.let { "${f.path}:${i + 1} $it" } } }.toList()
        assertTrue(hits.isEmpty(), hits.joinToString("\n"))
    }

    @Test fun debugReceiverIsDebugOnly() {
        // The adb entry (commands, operations, setting changes) lives in src/debug only: a release APK has none of it.
        assertTrue(!File("src/main/AndroidManifest.xml").readText().contains("DebugCommandReceiver"))
        assertTrue(mainFiles().none { it.name == "DebugCommandReceiver.kt" })
        assertTrue(File("src/debug/java/dev/contralto/app/DebugCommandReceiver.kt").isFile)
        assertTrue(File("src/debug/AndroidManifest.xml").readText().contains("android.permission.DUMP"))
    }

    @Test fun noPrivateServerNamesInWhatUsersSee() {
        // The owner's server name / 「自宅サーバー」 are not the product's: the settings, the accessibility description
        // (read by store review) and the model labels say "AI server" / 「AIサーバー」 / 「AI服务器」.
        val banned = Regex("""llm-box|自宅サーバー|家用服务器""", RegexOption.IGNORE_CASE)
        for (d in listOf("values", "values-ja", "values-zh")) {
            val text = File("src/main/res/$d/strings.xml").readText()
            assertTrue(!banned.containsMatchIn(text), d)
        }
        assertTrue(File("src/main/res/values/strings.xml").readText().contains("AI server"))
        assertTrue(File("src/main/res/values-ja/strings.xml").readText().contains("AIサーバー"))
        assertTrue(File("src/main/res/values-zh/strings.xml").readText().contains("AI服务器"))
        val presets = File("../core/src/main/kotlin/dev/contralto/core/brain/ModelPresets.kt").readText()
        assertTrue(!banned.containsMatchIn(presets), "ModelPresets labels")
    }

    @Test fun theWakeWordLibraryReportsNothing() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(Regex("TelemetryInitializer\"[^>]*tools:node=\"remove\"").containsMatchIn(manifest))
        val users = File("src").walk().filter { it.extension == "kt" && it.path.contains("test").not() && it.readText().contains("ai.onnxruntime") }.toList()
        assertEquals(listOf("WakeRuntime.kt"), users.map { it.name })
        val code = users.single().readText()
        assertTrue(code.indexOf("ORT_DISABLE_TELEMETRY") in 0 until code.indexOf("OrtEnvironment.getEnvironment()"))
    }

    @Test fun licenseTextsShipInTheApk() {
        val dir = File("src/main/assets/licenses")
        assertEquals(SettingsActivity.LICENSE_FILES.toSet(), dir.list()!!.toSet())
        fun text(f: File) = f.readText().replace("\r\n", "\n")
        assertEquals(text(File("../LICENSE")), text(File(dir, "Apache-2.0.txt")))
        assertEquals(text(File("../NOTICE")), text(File(dir, "NOTICE.txt")))
        assertTrue(File(dir, "MIT-Shizuku-API.txt").readText().contains("Copyright (c) 2021 RikkaW"))
    }

    @Test fun licenseNamesContralto() {
        // The public name; ClosePaw's copyright is credited in NOTICE, not LICENSE.
        val license = File("../LICENSE").readText()
        assertTrue(license.contains("Copyright 2026 Contralto contributors"))
        assertTrue(!license.contains("ClosePaw"))
        val notice = File("../NOTICE").readText()
        assertTrue(notice.startsWith("Contralto\n"))
        assertTrue(notice.contains("ClosePaw"))
    }
}
