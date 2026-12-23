package dev.contralto.app

import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.Bounds
import dev.contralto.core.Brain
import dev.contralto.core.BrainRequest
import dev.contralto.core.BrainResult
import dev.contralto.core.ExecResult
import dev.contralto.core.SafetyPolicy
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.Verdict
import dev.contralto.core.brain.PageChooser
import dev.contralto.core.cache.FileRecipeCache
import dev.contralto.core.mode.SettingsPages
import dev.contralto.core.mode.SettingsPages.Page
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

/** The settings-page question, notes instead of ending, and where actions led, in the Orchestrator. */
class NavAidsTest {
    private val ask = "設定で、このスマホの型番が分かる画面を出して"
    private val apps = listOf(AppEntry("設定", "com.android.settings"), AppEntry("YouTube", "com.google.android.youtube"))

    private fun page(title: String, vararg rows: String, pkg: String = "com.android.settings") = ScreenSnapshot(pkg, "S", 1000, 2000, buildList {
        add(UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000)))
        add(UiNode(1, 0, resourceId = "x:id/action_bar", bounds = Bounds(0, 0, 1000, 90)))
        add(UiNode(2, 1, text = title, bounds = Bounds(0, 0, 500, 90)))
        rows.forEachIndexed { i, r -> add(UiNode(3 + i, 0, text = r, clickable = true, bounds = Bounds(0, 100 + 100 * i, 1000, 190 + 100 * i))) }
        repeat(20) { add(UiNode(100 + it, 0, bounds = Bounds(0, 1900, 10, 1910))) }
    })
    private val top = page("設定", "接続", "ディスプレイ", "音")

    private class Exec(var cur: ScreenSnapshot, val go: (Action, ScreenSnapshot) -> ScreenSnapshot = { _, c -> c }) : ScreenExecutor {
        val executed = mutableListOf<Action>()
        override suspend fun snapshot() = cur
        override suspend fun execute(action: Action): ExecResult { executed += action; cur = go(action, cur); return ExecResult(true) }
        override suspend fun screenshotPng(maxLongEdge: Int): ByteArray? = null
        override suspend fun capture(maxLongEdge: Int) = Shot(null, false, null)
        override val lastSettleMs: Long = 0
    }

    private class Model(val page: Page?, vararg val actions: Action, val tell: Boolean = false) : Brain, PageChooser {
        override suspend fun choosePageFor(command: String) = choosePage(command)?.let { dev.contralto.core.brain.PageChoice(it, tell) }
        val asked = mutableListOf<String>()
        val seen = mutableListOf<BrainRequest>()
        override suspend fun choosePage(command: String): Page? { asked += command; return page }
        override suspend fun decide(request: BrainRequest): BrainResult {
            seen += request
            return BrainResult(actions[minOf(seen.size, actions.size) - 1], "", latencyMs = 1)
        }
    }

    private class Result(val r: CommandResult, val said: List<String>, val metrics: String)

    private fun run(
        command: String, exec: Exec, brain: Brain, policy: SafetyPolicy = DefaultSafetyPolicy(),
        stayed: (suspend () -> Boolean)? = null,
        open: (suspend (Page, String) -> SettingsPages.Opened?)? = null,
    ): Result {
        val said = mutableListOf<String>()
        val done = CompletableDeferred<CommandResult>()
        val f = File(Files.createTempDirectory("contralto-nav").toFile(), "m.jsonl")
        Orchestrator(
            executor = exec, apps = { apps }, resolver = RuleResolver(), policy = policy, cache = FileRecipeCache(null),
            brainProvider = { brain }, confirmer = null, announcer = { said += it }, metrics = Metrics(f), visionEnabled = { false },
            multiStep = object : MultiStepCommands {
                override fun contains(command: String) = false
                override fun add(command: String, endSignature: String?) {}
            },
            onFinish = { done.complete(it) }, openSettingsPage = open, settingsPageStayed = stayed,
        ).submit(command)
        return Result(runBlocking { withTimeout(10_000) { done.await() } }, said, if (f.exists()) f.readText() else "")
    }

    @Test fun theChosenPageIsOpenedAndNothingIsTouched() {
        val exec = Exec(page("ホーム", pkg = "com.launcher")); val brain = Model(Page.ABOUT_PHONE, Action.ClickNode(3)); val opened = mutableListOf<Page>()
        val r = run(ask, exec, brain) { p, _ -> opened += p; SettingsPages.Opened(SettingsPages.opened(p)) }
        assertEquals("ok", r.r.outcome)
        assertEquals(listOf(Page.ABOUT_PHONE), opened)
        assertEquals(listOf("端末情報の設定を開きました"), r.said)
        assertTrue(exec.executed.isEmpty() && brain.seen.isEmpty()) // no tap before or after, no brain loop
        assertEquals(listOf(ask), brain.asked)
    }

    @Test fun aFactAskedForIsReadFromTheOpenedPage() {
        val exec = Exec(page("ホーム", pkg = "com.launcher")) { a, c -> if (a == Action.ClickNode(3)) page("ソフトウェア情報", "Androidバージョン 16") else c }
        val brain = Model(Page.ABOUT_PHONE, Action.ClickNode(3), Action.Answer("16です"), tell = true)
        val r = run("設定で、このスマホのAndroidのバージョンを調べて教えて", exec, brain) { p, _ ->
            exec.cur = page("端末情報", "ソフトウェア情報"); SettingsPages.Opened(SettingsPages.opened(p))
        }
        assertEquals("ok", r.r.outcome, r.r.toString())
        assertEquals(listOf("16です"), r.said) // the page is only the way there
        assertEquals(listOf<Action>(Action.ClickNode(3)), exec.executed)
        assertEquals(1, brain.asked.size); assertEquals(2, brain.seen.size)
    }

    @Test fun aPageThatClosedByItselfIsNotSaidToBeOpen() {
        val brain = Model(Page.MOBILE_DATA, Action.Done("ok"))
        val r = run(ask, Exec(page("ホーム", pkg = "com.launcher")), brain, stayed = { false }) { p, _ -> SettingsPages.Opened(SettingsPages.opened(p)) }
        assertEquals(SettingsPages.CLOSED, r.r.outcome)
        assertEquals(listOf("設定画面を開きましたが、すぐに閉じてしまいました"), r.said)
        assertTrue(brain.seen.isEmpty())
        assertEquals("ok", run(ask, Exec(top), Model(Page.MOBILE_DATA), stayed = { true }) { p, _ -> SettingsPages.Opened(SettingsPages.opened(p)) }.r.outcome)
    }

    @Test fun noPageOrAnUnavailableOneLeavesTheNormalLoop() {
        for ((page, opened) in listOf(null to null, Page.PRINTING to SettingsPages.Opened("開けません", SettingsPages.UNAVAILABLE), Page.WIFI to null)) {
            val brain = Model(page, Action.Done("ok"))
            val r = run(ask, Exec(top), brain) { _, _ -> opened }
            assertEquals("ok", r.r.outcome); assertEquals(1, brain.seen.size); assertEquals(1, brain.asked.size)
            assertTrue(r.said.none { "開けません" in it })
        }
    }

    @Test fun aPlanThatFindsNoRowAsksForThePage() {
        // 「設定でXを開いて」 is a tier-0 plan; X is not a row here, and the plan has only opened Settings.
        val exec = Exec(top); val brain = Model(Page.ABOUT_PHONE, Action.Done("ok"))
        val r = run("設定で端末の型番を見せて", exec, brain) { p, _ -> SettingsPages.Opened(SettingsPages.opened(p)) }
        assertEquals("ok", r.r.outcome); assertEquals(1, brain.asked.size); assertTrue(brain.seen.isEmpty())
    }

    @Test fun theModelIsNotAskedForChangesOrOtherAppsOrWhatTierZeroFinds() {
        for (c in listOf("設定で文字を大きくして", "Wi-Fiを切って設定を開いて", "YouTubeの設定の画面を出して", "何か面白いことをして", "ディスプレイを開いて")) {
            val brain = Model(Page.TEXT_SIZE, Action.Done("ok"))
            run(c, Exec(top), brain) { _, _ -> error("opened for $c") }
            assertTrue(brain.asked.isEmpty(), c)
        }
    }

    @Test fun aBlockOfTheSafetyPolicyHoldsForThePageToo() {
        val noSettings = object : SafetyPolicy {
            override fun check(action: Action, screen: ScreenSnapshot): Verdict = if (action is Action.LaunchApp) Verdict.Block("blocked app") else Verdict.Allow
        }
        val r = run(ask, Exec(top), Model(Page.ABOUT_PHONE, Action.Done()), noSettings) { _, _ -> error("opened") }
        assertEquals("blocked", r.r.outcome)
    }

    @Test fun aRepeatIsNotRunAndTheModelMayGoOn() {
        val exec = Exec(top) { a, c -> if (a == Action.ClickNode(4)) page("ディスプレイ", "明るさ") else c }
        val brain = Model(null, Action.ClickNode(3), Action.ClickNode(3), Action.ClickNode(4), Action.Done("通知音を変更しました"))
        val r = run(ask, exec, brain)
        assertEquals("ok", r.r.outcome)
        assertEquals(listOf<Action>(Action.ClickNode(3), Action.ClickNode(4)), exec.executed)
        assertEquals("NOT RUN: same, changed nothing", brain.seen[2].historyNotes[1])
        assertEquals(listOf("nothing changed", "", "page \"ディスプレイ\""), brain.seen[3].historyResults)
        assertEquals("画面を表示しています", r.r.message) // not the model's claim of a change
        assertTrue("ディスプレイ" !in r.metrics, "a page title in the log")
    }

    @Test fun twoNotesThenItStops() {
        val exec = Exec(top); val brain = Model(null, Action.ClickNode(3))
        val r = run(ask, exec, brain)
        assertEquals("stuck", r.r.outcome)
        assertEquals(1, exec.executed.size); assertEquals(7, brain.seen.size) // run, note, note, another way, note, note, stop
    }

    @Test fun aRoundTripIsToldAndAnotherRowMayBeTried() {
        val exec = Exec(top) { a, _ -> when (a) { Action.ClickNode(3) -> page("接続", "Wi-Fi"); Action.ClickNode(5) -> page("音", "音量"); else -> top } }
        val brain = Model(null, Action.ClickNode(3), Action.Back, Action.ClickNode(3), Action.Back, Action.Scroll(dev.contralto.core.Direction.DOWN), Action.ClickNode(5), Action.Done("ok"))
        val r = run(ask, exec, brain)
        assertEquals("ok", r.r.outcome, r.r.toString())
        assertEquals("NOT RUN: loop, try another row", brain.seen[4].historyNotes.last())
        assertEquals(1, exec.executed.count { it == Action.Back })
        assertEquals("page \"接続\", seen at step 1", brain.seen[3].historyResults[2])
    }

    @Test fun aFirstRefusalOfAShowCommandIsQuestionedOnce() {
        val brain = Model(null, Action.Refuse("The command is unclear"), Action.Done("ok"))
        assertEquals("ok", run(ask, Exec(top), brain).r.outcome)
        assertEquals(listOf("NOT DONE: just show it, go on"), brain.seen[1].historyNotes)
        val twice = Model(null, Action.Refuse("The command is unclear"))
        assertEquals("refused", run(ask, Exec(top), twice).r.outcome); assertEquals(2, twice.seen.size)
    }

    @Test fun refusalsForSafetyAreFinal() {
        for ((c, reason) in listOf(ask to "I must not send messages", ask to "パスワードが必要です", ask to "permission needed", ask to "cannot buy this",
            "設定で、データを削除できる画面を出して" to "no", "何か面白いことをして" to "The command is unclear", "設定でWi-Fiをオンにして" to "unclear")) {
            val brain = Model(null, Action.Refuse(reason)); val exec = Exec(top)
            assertEquals("refused", run(c, exec, brain).r.outcome, c); assertEquals(1, brain.seen.size, "$c / $reason")
            assertTrue(exec.executed.isEmpty())
        }
    }

    @Test fun aBlockedActionAndADeclinedOneAreNeverRetried() {
        for ((label, outcome) in listOf("今すぐ購入" to "blocked", "削除" to "declined")) {
            val brain = Model(null, Action.ClickNode(3)); val exec = Exec(page("設定", label))
            assertEquals(outcome, run(ask, exec, brain).r.outcome, label)
            assertEquals(1, brain.seen.size); assertTrue(exec.executed.isEmpty())
        }
    }
}
