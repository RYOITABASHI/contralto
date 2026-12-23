package dev.contralto.core.i18n

import dev.contralto.core.AppEntry
import dev.contralto.core.mode.Driving
import dev.contralto.core.mode.Layouts
import dev.contralto.core.mode.Panes
import dev.contralto.core.rules.ChoiceForget
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * The split-screen / layout / driving / choice-forget commands (feat/bg-custom-tabs) must not change in Japanese when
 * their phrase tables move into the per-language structure. Every string of `i18n/ja_mode_corpus.txt` (the Japanese
 * strings of those tests, the e2e scripts and design.md, plus extra commands) and of `ja_corpus.txt` goes through
 * every Japanese entry point; the result must equal `i18n/ja_mode_golden.txt`, produced by the code as merged from
 * feat/bg-custom-tabs, before the move. Actual output: build/ja_mode_golden_actual.txt.
 */
class JaModeGoldenTest {
    private val apps = listOf(
        AppEntry("マップ", "com.google.android.apps.maps"),
        AppEntry("Spotify", "com.spotify.music"),
        AppEntry("YouTube", "com.google.android.youtube"),
        AppEntry("Chrome", "com.android.chrome"),
        AppEntry("カレンダー", "com.samsung.android.calendar"),
        AppEntry("時計", "com.sec.android.app.clockpackage"),
        AppEntry("設定", "com.android.settings"),
        AppEntry("Gmail", "com.google.android.gm"),
        AppEntry("Claude", "com.anthropic.claude"),
    )

    private fun res(name: String): String? = JaModeGoldenTest::class.java.getResource("/i18n/$name")?.readText(Charsets.UTF_8)

    private fun line(s: String): String {
        val nav = Driving.parse(s)
        return listOf(
            s,
            ChoiceForget.parse(s) ?: "null",
            Layouts.parse(s, apps)?.toString() ?: "null",
            Layouts.fallbackAnswer(s).name,
            nav?.toString() ?: "null",
            nav?.let { Driving.confirmQuestion(it) } ?: "null",
            (nav as? Driving.Nav.SetDestination)?.let { Driving.destinationQuestion(it.place, false) + "/" + Driving.destinationQuestion(it.place, true) } ?: "null",
            Driving.avoidCodes(s) + ":" + Driving.avoidQuestion(Driving.avoidCodes(s)),
            Panes.cuePackages(s).sorted().toString(),
            "home=${Panes.isHomeCommand(s)}",
            "status=${dev.contralto.core.mode.DeviceStatus.parse(s)}",
            "arith=${dev.contralto.core.mode.Arithmetic.answer(s)}",
            "settings=${dev.contralto.core.mode.SettingsPages.parse(s)?.let { it.name + "/" + dev.contralto.core.mode.SettingsPages.opened(it) }}",
        ).joinToString(" | ")
    }

    @Test fun japaneseModeCommandsAreUnchanged() {
        val corpus = (res("ja_mode_corpus.txt")!!.lines() + res("ja_corpus.txt")!!.lines()).filter { it.isNotBlank() }
        val actual = corpus.joinToString("\n") { line(it) } + "\n"
        File("build").mkdirs()
        File("build/ja_mode_golden_actual.txt").writeText(actual, Charsets.UTF_8)
        val golden = res("ja_mode_golden.txt") ?: fail("no golden yet; see build/ja_mode_golden_actual.txt")
        val g = golden.lines()
        val a = actual.lines()
        val diffs = a.indices.filter { it >= g.size || g[it] != a[it] }
        assertEquals(emptyList(), diffs.take(10).map { "expected: ${g.getOrNull(it)}\nactual:   ${a[it]}" })
        assertEquals(g.size, a.size)
    }
}
