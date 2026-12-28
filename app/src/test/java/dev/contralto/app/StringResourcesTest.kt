package dev.contralto.app

import dev.contralto.core.i18n.Lang
import dev.contralto.core.mode.ScreenLock
import dev.contralto.core.rules.CommandText
import dev.contralto.core.rules.Intent
import dev.contralto.core.rules.IntentParser
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * values/ is English (the fallback for any device language Contralto does not speak), values-ja/ Japanese, values-zh/
 * Simplified Chinese. Every translatable string must exist in all three, with the same format arguments.
 */
class StringResourcesTest {
    private val entry = Regex("""<string name="([^"]+)"( translatable="false")?>(.*?)</string>""")
    private val arg = Regex("""%\d\$[sd]""")

    private fun strings(dir: String): Map<String, String> =
        entry.findAll(File("src/main/res/$dir/strings.xml").readText()).filter { it.groupValues[2].isEmpty() }
            .associate { it.groupValues[1] to it.groupValues[3] }

    @Test fun englishJapaneseAndChineseHaveTheSameStrings() {
        val en = strings("values")
        val ja = strings("values-ja")
        val zh = strings("values-zh")
        assertTrue(en.size > 40)
        assertEquals(en.keys.sorted(), ja.keys.sorted())
        assertEquals(en.keys.sorted(), zh.keys.sorted())
        for (k in en.keys) {
            val a = arg.findAll(en.getValue(k)).map { it.value }.sorted().toList()
            assertEquals(a, arg.findAll(ja.getValue(k)).map { it.value }.sorted().toList(), k)
            assertEquals(a, arg.findAll(zh.getValue(k)).map { it.value }.sorted().toList(), k)
        }
        assertTrue(en.values.none { Regex("[\\u3040-\\u30ff]").containsMatchIn(it) }, "Japanese in values/")
        assertTrue(!File("src/main/res/values-en").exists(), "English is values/ now")
    }

    /** The first-run setup takes the app's name from app_name (%1$s): it is being renamed, so never written out. */
    @Test fun setupStringsDoNotHardCodeTheAppName() {
        for (dir in listOf("values", "values-ja", "values-zh")) {
            val onb = strings(dir).filterKeys { it.startsWith("onb_") }
            assertTrue(onb.size > 70, dir)
            for ((k, v) in onb) assertTrue(!Regex("(?i)\\bkoe\\b|contralto").containsMatchIn(v), "$dir/$k")
        }
    }

    /** The home screen's examples run without an AI: the first opens an app by rule, the others are only answered. */
    @Test fun theExamplesNeedNoAi() {
        for ((dir, lang) in listOf("values" to Lang.EN, "values-ja" to Lang.JA, "values-zh" to Lang.ZH)) {
            val s = strings(dir)
            assertTrue(IntentParser.parse(CommandText.clean(s.getValue("home_example_1"), lang), lang) is Intent.Open, dir)
            for (k in listOf("home_example_2", "home_example_3")) assertTrue(ScreenLock.answerOnly(s.getValue(k), lang), "$dir/$k")
        }
    }
}
