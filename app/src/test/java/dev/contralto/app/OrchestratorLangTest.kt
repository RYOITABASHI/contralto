package dev.contralto.app

import dev.contralto.app.bg.SurfacePlan
import dev.contralto.app.bg.SurfaceSwitch
import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.Bounds
import dev.contralto.core.Brain
import dev.contralto.core.BrainRequest
import dev.contralto.core.BrainResult
import dev.contralto.core.ExecResult
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.brain.BrainException
import dev.contralto.core.cache.FileRecipeCache
import dev.contralto.core.i18n.Lang
import dev.contralto.core.i18n.LangDetect
import dev.contralto.core.mode.DeviceStatus
import dev.contralto.core.mode.ExecutionMode
import dev.contralto.core.rules.RuleResolver
import dev.contralto.core.safety.DefaultSafetyPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The orchestrator answers in the language of each command, and tells the brain that language. */
class OrchestratorLangTest {
    private val screen = ScreenSnapshot("com.example.app", null, 1000, 2000,
        listOf(UiNode(0, -1, className = "android.widget.FrameLayout", bounds = Bounds(0, 0, 1000, 2000))) +
            (1..20).map { UiNode(it, 0, className = "android.view.View", bounds = Bounds(0, 1900, 10, 1910)) })

    private class Exec(val s: ScreenSnapshot) : ScreenExecutor {
        val executed = mutableListOf<Action>()
        override suspend fun snapshot() = s
        override suspend fun execute(action: Action): ExecResult { executed += action; return ExecResult(true) }
        override suspend fun screenshotPng(maxLongEdge: Int): ByteArray? = null
        override suspend fun capture(maxLongEdge: Int) = Shot(null, false, null)
        override val lastSettleMs: Long = 0
    }

    private class RecordingBrain(val answer: String?) : Brain {
        val requests = mutableListOf<BrainRequest>()
        override suspend fun decide(request: BrainRequest): BrainResult {
            requests += request
            if (answer == null) throw BrainException("refused")
            return BrainResult(Action.Answer(answer), rawText = "", latencyMs = 1)
        }
    }

    private val installed = listOf(AppEntry("Settings", "com.android.settings"), AppEntry("PayPal", "com.paypal.android.p2pmobile"),
        AppEntry("Chrome", "com.android.chrome"))

    private fun run(
        command: String, brain: Brain, preferred: Lang = Lang.JA,
        layouts: (suspend (String) -> String?)? = null,
        openSettingsPage: (suspend (dev.contralto.core.mode.SettingsPages.Page, String) -> dev.contralto.core.mode.SettingsPages.Opened?)? = null,
        surfaces: SurfaceSwitch? = null,
        deviceStatus: ((DeviceStatus.Query) -> String?)? = null,
    ): Pair<CommandResult, List<String>> {
        val said = mutableListOf<String>()
        val done = CompletableDeferred<CommandResult>()
        val langOf: (String) -> Lang = { LangDetect.decide(it, preferred) }
        val o = Orchestrator(
            executor = Exec(screen), apps = { installed }, layouts = layouts,
            resolver = RuleResolver(langOf), policy = DefaultSafetyPolicy(), cache = FileRecipeCache(null),
            brainProvider = { brain }, confirmer = null, announcer = { said += it },
            metrics = Metrics(File(Files.createTempDirectory("contralto-lang").toFile(), "m.jsonl")), visionEnabled = { false },
            multiStep = object : MultiStepCommands {
                override fun contains(command: String) = false
                override fun add(command: String, endSignature: String?) {}
            },
            onFinish = { done.complete(it) }, langOf = langOf, openSettingsPage = openSettingsPage,
            surfaces = surfaces, deviceStatus = deviceStatus,
        )
        o.submit(command)
        val r = runBlocking { withTimeout(10_000) { done.await() } }
        return r to said
    }

    @Test fun unavailableBackgroundRefusesScreenCommandsButAllowsDeviceAnswers() {
        var entries = 0
        val unavailable = object : SurfaceSwitch {
            override fun plan(command: String, forced: ExecutionMode?) = SurfacePlan(ExecutionMode.BACKGROUND, command)
            override suspend fun enter(plan: SurfacePlan): String {
                entries++
                return "バックグラウンドでは実行できません"
            }
            override fun exit() = Unit
        }
        val brain = RecordingBrain("結果です")
        val (screenCommand, _) = run("Chromeを開いて", brain, surfaces = unavailable)
        assertEquals("refused", screenCommand.outcome)
        val (math, _) = run("12かける3は？", brain, surfaces = unavailable)
        assertEquals("answer", math.outcome)
        val (status, said) = run("Wi-Fiの状態は？", brain, surfaces = unavailable, deviceStatus = { "接続中です" })
        assertEquals("answer", status.outcome)
        assertEquals(listOf("接続中です"), said)
        assertEquals(1, entries)
        assertTrue(brain.requests.isEmpty())
    }

    /** On the invisible display nothing shows that a command began and worked: it is said. On the visible screen the owner sees it. */
    @Test fun aBackgroundCommandSaysThatItBeganAndWhatCameOut() {
        fun on(mode: ExecutionMode) = object : SurfaceSwitch {
            override fun plan(command: String, forced: ExecutionMode?) = SurfacePlan(mode, command)
            override val inBackground = mode == ExecutionMode.BACKGROUND
            override suspend fun enter(plan: SurfacePlan): String? = null
            override fun exit() = Unit
        }
        val brain = object : Brain {
            override suspend fun decide(request: BrainRequest) = BrainResult(Action.Done("カフェを検索しました"), "", latencyMs = 1)
        }
        val back = on(ExecutionMode.BACKGROUND); val front = on(ExecutionMode.FOREGROUND)
        val (opened, saidOpened) = run("Chromeを開いて", brain, surfaces = back)
        assertEquals("ok", opened.outcome)
        assertEquals(listOf("バックグラウンドで実行しました"), saidOpened) // one quick step: only the result
        val (searched, saidSearched) = run("何か面白いことをして", brain, surfaces = back)
        assertEquals("ok", searched.outcome)
        assertEquals(listOf("バックグラウンドで進めます", "カフェを検索しました"), saidSearched)
        assertTrue(run("Chromeを開いて", brain, surfaces = front).second.isEmpty())
        assertTrue(run("何か面白いことをして", brain, surfaces = front).second.isEmpty())
        // An answer is said once, not twice.
        assertEquals(listOf("バックグラウンドで進めます", "結果です"), run("何か面白いことをして", RecordingBrain("結果です"), surfaces = back).second)
    }

    /** The service's layout entry, minus execution: an Unknown request is said and recorded as not_found. */
    private fun layoutEntry(preferred: Lang = Lang.JA): suspend (String) -> String? = { cmd ->
        val lang = LangDetect.decide(cmd, preferred)
        when (val req = dev.contralto.core.mode.Layouts.parse(cmd, installed, lang)) {
            null -> null
            is dev.contralto.core.mode.Layouts.Request.Unknown -> LayoutOutcome.notFound(req.name, lang)
            else -> "built"
        }
    }

    @Test fun anUnknownAppInALayoutIsSaidAndNotOk() {
        val brain = RecordingBrain("x")
        val (j, saidJ) = run("Chromeと電卓を2画面で開いて", brain, layouts = layoutEntry())
        assertEquals("not_found", j.outcome)
        assertEquals("「電卓」というアプリが見つかりませんでした", j.message)
        assertTrue(saidJ.contains(j.message), saidJ.toString())
        val (e, _) = run("Open Chrome and Foo in split screen", brain, layouts = layoutEntry())
        assertEquals("not_found", e.outcome)
        assertEquals("I couldn't find an app called \"Foo\"", e.message)
        val (z, _) = run("把Chrome和某某分屏", brain, preferred = Lang.ZH, layouts = layoutEntry(Lang.ZH))
        assertEquals("not_found", z.outcome)
        assertEquals("找不到名为“某某”的应用", z.message)
        assertTrue(brain.requests.isEmpty(), "never handed to the brain")
        // Settings is found even without a launcher entry of that name; the next command starts clean (ok).
        val (s, _) = run("Chromeと設定を2画面で開いて", brain, layouts = layoutEntry())
        assertEquals("ok", s.outcome)
        assertEquals("built", s.message)
    }

    @Test fun aSettingsPageInAPaneSaysOpenedOrThatTheSplitWasLost() {
        val sp = dev.contralto.core.mode.SettingsPages
        val mm = dev.contralto.core.i18n.ModeMessages.of(Lang.JA)
        val brain = RecordingBrain("x")
        // Kept in the pane (the device's new-task case once stayedInPane accepts it): the normal answer, ok.
        val (ok, saidOk) = run("設定でWi-Fiを開いて", brain, openSettingsPage = { page, _ -> dev.contralto.core.mode.SettingsPages.Opened(sp.opened(page, Lang.JA)) })
        assertEquals("ok", ok.outcome)
        assertEquals("Wi-Fiの設定を開きました", ok.message)
        assertTrue(saidOk.contains("Wi-Fiの設定を開きました"), saidOk.toString())
        // The split got hidden: said as such, never ok.
        val (lost, saidLost) = run("設定でWi-Fiを開いて", brain, openSettingsPage = { _, _ -> dev.contralto.core.mode.SettingsPages.Opened(mm.settingsPaneLost, sp.PANE_LOST) })
        assertEquals(sp.PANE_LOST, lost.outcome)
        assertEquals("設定画面は開きましたが、分割画面が隠れてしまいました", lost.message)
        assertTrue(saidLost.contains(lost.message), saidLost.toString())
        assertTrue(brain.requests.isEmpty(), "never handed to the brain")
    }

    @Test fun englishCommandEnglishReply() {
        val (r, said) = run("what is on the screen?", RecordingBrain(null))
        assertEquals("brain_error", r.outcome)
        assertEquals("Can't reach the AI server", r.message)
        assertTrue(said.contains("Can't reach the AI server"), said.toString())
        assertEquals(Lang.EN, CommandLang.current)
    }

    @Test fun chineseCommandChineseReply() {
        val (r, said) = run("屏幕上有什么？", RecordingBrain(null), preferred = Lang.ZH)
        assertEquals("无法连接 AI 服务器", r.message)
        assertTrue(said.contains("无法连接 AI 服务器"), said.toString())
    }

    @Test fun nameInFrontIsNotPartOfTheCommand() {
        // The katakana name does not make an English command Japanese, and the rules see "open PayPal".
        val (r, said) = run("コントラルト、open PayPal", RecordingBrain(null))
        assertEquals("blocked", r.outcome)
        assertEquals("Not doing that, for safety. Contralto does not operate banking, payment or authentication apps", r.message)
        assertTrue(said.isNotEmpty())
        val (j, _) = run("Hey Contralto, PayPalを開いて", RecordingBrain(null), preferred = Lang.EN)
        assertEquals("安全のため実行しません。銀行・決済・認証のアプリは操作しません", j.message)
        val brain = RecordingBrain("x")
        val (n, _) = run("コントラルト", brain)
        assertEquals("refused", n.outcome)
        assertTrue(brain.requests.isEmpty(), "the name alone never reaches the brain")
    }

    @Test fun safetyReasonIsSaidInTheCommandLanguage() {
        val (r, said) = run("open PayPal", RecordingBrain(null))
        assertEquals("blocked", r.outcome)
        val expected = "Not doing that, for safety. Contralto does not operate banking, payment or authentication apps"
        assertEquals(expected, r.message)
        assertTrue(said.contains(expected), said.toString())
        val (j, _) = run("PayPalを開いて", RecordingBrain(null))
        assertEquals("安全のため実行しません。銀行・決済・認証のアプリは操作しません", j.message)
        val (z, _) = run("打开PayPal", RecordingBrain(null))
        assertEquals("为了安全，不执行。Contralto 不操作银行、支付和身份验证类应用", z.message)
    }

    @Test fun japaneseCommandIsUnchangedAndTheBrainGetsNoLanguage() {
        val brain = RecordingBrain("はい")
        val (r, _) = run("この画面には何がある？", brain, preferred = Lang.EN)
        assertEquals("ok", r.outcome)
        assertEquals("回答しました", r.message)
        assertEquals(null, brain.requests.single().language)
        val en = RecordingBrain("Settings")
        run("what app is this?", en)
        assertEquals("en", en.requests.single().language)
    }
}
