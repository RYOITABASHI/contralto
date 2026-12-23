package dev.contralto.core.i18n

import dev.contralto.core.AppEntry
import dev.contralto.core.Resolution
import dev.contralto.core.rules.AppChoice
import dev.contralto.core.rules.AppMatcher
import dev.contralto.core.rules.CommandPlanner
import dev.contralto.core.rules.CommandText
import dev.contralto.core.rules.CrossApp
import dev.contralto.core.rules.IntentParser
import dev.contralto.core.rules.NodeMatcher
import dev.contralto.core.rules.RuleResolver
import dev.contralto.core.rules.S1Fixtures
import dev.contralto.core.rules.ScreenAliases
import dev.contralto.core.safety.ToggleGuard
import dev.contralto.core.safety.UserLimits
import dev.contralto.core.voice.StopWords
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * Japanese must not change while other languages are added. Every string in `i18n/ja_corpus.txt` (all strings of
 * the tests, the e2e scripts and the docs, plus extra commands) is run through every Japanese tier-0 entry point;
 * the result must equal `i18n/ja_golden.txt`, which was produced by the code before the i18n work began.
 * The actual output is written to build/ja_golden_actual.txt for diffing.
 */
class JaGoldenTest {
    private val apps = S1Fixtures.apps + listOf(
        AppEntry("YouTube", "com.google.android.youtube.tv"),
        AppEntry("YouTube Kids", "com.google.android.apps.youtube.kids"),
        AppEntry("Gmail", "com.google.android.gm"),
    )

    private fun res(name: String): String? = JaGoldenTest::class.java.getResource("/i18n/$name")?.readText(Charsets.UTF_8)

    private fun r(x: Resolution): String = when (x) {
        is Resolution.Resolved -> "R${x.actions}"
        is Resolution.NeedsBrain -> "B(${x.hint})"
    }

    private fun line(s: String): String {
        val settings = S1Fixtures.settings
        val calc = S1Fixtures.calculator
        val m = when (val a = AppMatcher.match(s, apps)) {
            is AppMatcher.Result.Match -> "M:${a.app.packageName}"
            is AppMatcher.Result.Ambiguous -> "A:${a.candidates.map { it.packageName }}"
            AppMatcher.Result.NoMatch -> "-"
        }
        fun node(n: NodeMatcher.Result) = when (n) {
            is NodeMatcher.Result.Match -> "M${n.node.id}"
            is NodeMatcher.Result.Ambiguous -> "A${n.candidates.map { it.id }}"
            is NodeMatcher.Result.Unusable -> "U${n.count}"
            NodeMatcher.Result.NoMatch -> "-"
        }
        return listOf(
            s,
            CommandText.clean(s),
            CommandText.commandKey(s),
            IntentParser.parse(s).toString(),
            CommandPlanner.plan(s, apps)?.steps?.toString() ?: "null",
            CommandPlanner.goalPlace(s) ?: "null",
            CrossApp.mentions(s, apps).toString(),
            m,
            r(RuleResolver().resolve(s, settings, apps)),
            r(RuleResolver().resolve(s, calc, apps)),
            RuleResolver.leadingApp(s, apps)?.packageName ?: "null",
            AppChoice.ambiguousLaunch(s, apps)?.let { q -> q.candidates.map { it.packageName }.toString() + AppChoice.question(q) } ?: "null",
            "stop=${StopWords.isStop(s)} yes=${StopWords.isYes(s)} no=${StopWords.isNo(s)}",
            "change=${ToggleGuard.asksForChange(s)} nosubmit=${UserLimits.forbidsSubmit(s)}",
            ScreenAliases.candidates(s).toString(),
            node(NodeMatcher(settings).find(s)) + "/" + node(NodeMatcher(calc).find(s)),
        ).joinToString(" | ")
    }

    @Test fun japaneseIsUnchanged() {
        val corpus = res("ja_corpus.txt")!!.lines().filter { it.isNotBlank() }
        val actual = corpus.joinToString("\n") { line(it) } + "\n"
        File("build").mkdirs()
        File("build/ja_golden_actual.txt").writeText(actual, Charsets.UTF_8)
        val golden = res("ja_golden.txt") ?: fail("no golden yet; see build/ja_golden_actual.txt")
        val g = golden.lines()
        val a = actual.lines()
        val diffs = a.indices.filter { it >= g.size || g[it] != a[it] }
        assertEquals(emptyList(), diffs.take(10).map { "expected: ${g.getOrNull(it)}\nactual:   ${a[it]}" })
        assertEquals(g.size, a.size)
    }
}
