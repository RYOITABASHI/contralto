package dev.contralto.app

import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.Bounds
import dev.contralto.core.Brain
import dev.contralto.core.BrainRequest
import dev.contralto.core.BrainResult
import dev.contralto.core.Direction
import dev.contralto.core.ExecResult
import dev.contralto.core.Goal
import dev.contralto.core.PlanRequest
import dev.contralto.core.Planner
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.TaskPlan
import dev.contralto.core.UiNode
import dev.contralto.core.brain.BrainException
import dev.contralto.core.cache.FileRecipeCache
import dev.contralto.core.rules.RuleResolver
import dev.contralto.core.safety.DefaultSafetyPolicy
import dev.contralto.core.rules.AppChoice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Orchestrator retry / failure paths against a scripted fake screen. */
class OrchestratorTest {

    /** Screen builder: a scrollable list with the given row labels. */
    private fun screen(vararg rows: String, scrollable: Boolean = true, pkg: String = "com.example.app", extra: Int = 20): ScreenSnapshot {
        val nodes = ArrayList<UiNode>()
        nodes += UiNode(0, -1, className = "android.widget.FrameLayout", bounds = Bounds(0, 0, 1000, 2000))
        nodes += UiNode(1, 0, className = "androidx.recyclerview.widget.RecyclerView", bounds = Bounds(0, 0, 1000, 2000), scrollable = scrollable)
        rows.forEachIndexed { i, t ->
            nodes += UiNode(nodes.size, 1, text = t, className = "android.widget.TextView", clickable = true,
                bounds = Bounds(0, 100 * i, 1000, 100 * i + 90))
        }
        repeat(extra) { nodes += UiNode(nodes.size, 0, className = "android.view.View", bounds = Bounds(0, 1900, 10, 1910)) }
        return ScreenSnapshot(pkg, "$pkg.Main", 1000, 2000, nodes)
    }

    private class FakeExec(val screens: MutableList<ScreenSnapshot>) : ScreenExecutor {
        val executed = mutableListOf<Action>()
        private var current = screens.removeAt(0)
        override suspend fun snapshot(): ScreenSnapshot = current
        override suspend fun execute(action: Action): ExecResult {
            executed += action
            if ((action is Action.Scroll || action is Action.Swipe || action is Action.ClickNode) && screens.isNotEmpty()) current = screens.removeAt(0)
            return ExecResult(true)
        }
        override suspend fun screenshotPng(maxLongEdge: Int): ByteArray? = null
        override suspend fun capture(maxLongEdge: Int) = Shot(null, false, null)
        override val lastSettleMs: Long = 0
    }

    private class Run(
        val orch: Orchestrator, val said: MutableList<String>, val done: CompletableDeferred<CommandResult>,
        val spoken: MutableList<String> = mutableListOf(),
        val cache: dev.contralto.core.RecipeCache = FileRecipeCache(null),
    )

    private fun orchestrator(
        exec: ScreenExecutor, brain: Brain? = null,
        apps: List<AppEntry> = listOf(AppEntry("設定", "com.android.settings")),
        chooser: Chooser? = null,
        rememberChoice: (String, String) -> Unit = { _, _ -> },
        readBack: Boolean = true,
        cache: dev.contralto.core.RecipeCache = FileRecipeCache(null),
        vision: Boolean = false,
        policy: dev.contralto.core.SafetyPolicy = DefaultSafetyPolicy(),
    ): Run {
        val said = mutableListOf<String>()
        val spoken = mutableListOf<String>()
        val done = CompletableDeferred<CommandResult>()
        val dir = Files.createTempDirectory("contralto-orch").toFile()
        val o = Orchestrator(
            executor = exec,
            apps = { apps },
            resolver = RuleResolver(),
            policy = policy,
            cache = cache,
            brainProvider = { brain },
            confirmer = null,
            announcer = { said += it },
            metrics = Metrics(File(dir, "m.jsonl")),
            visionEnabled = { vision },
            multiStep = object : MultiStepCommands {
                override fun contains(command: String) = false
                override fun add(command: String, endSignature: String?) {}
            },
            onFinish = { done.complete(it) },
            chooser = chooser,
            rememberChoice = rememberChoice,
            readBackEnabled = { readBack },
            speakOnly = { spoken += it },
        )
        return Run(o, said, done, spoken, cache)
    }

    private fun await(r: Run): CommandResult = runBlocking { withTimeout(10_000) { r.done.await() } }

    private val deadBrain = object : Brain {
        var calls = 0
        override suspend fun decide(request: BrainRequest): BrainResult { calls++; throw BrainException("refused") }
    }

    private val tubes = listOf(
        AppEntry("YouTube", "com.google.android.youtube"),
        AppEntry("YouTube", "com.google.android.youtube.tv"),
        AppEntry("YouTube", "com.google.android.apps.youtube.kids"),
    )

    @Test fun ambiguousAppNameIsAskedAndTheAnswerRemembered() {
        val asked = mutableListOf<AppChoice.Question>()
        val saved = mutableListOf<Pair<String, String>>()
        val exec = FakeExec(mutableListOf(screen("A")))
        val run = orchestrator(exec, deadBrain, apps = tubes,
            chooser = { q -> asked += q; AppChoice.parseAnswer("2番", q) }, rememberChoice = { a, b -> saved += a to b })
        run.orch.submit("ユーチューブを開いて")
        val res = await(run)
        assertEquals("ok", res.outcome, res.toString())
        assertEquals(1, asked.size)
        assertEquals(3, asked[0].candidates.size)
        assertEquals(listOf<Action>(Action.LaunchApp("com.google.android.youtube.tv")), exec.executed)
        assertEquals(listOf("ユーチューブ" to "com.google.android.youtube.tv"), saved)
    }

    @Test fun choosingCanBeCancelledOrUnclear() {
        for ((answer, outcome) in listOf("やめて" to "stopped", "うーん" to "refused")) {
            val exec = FakeExec(mutableListOf(screen("A")))
            val saved = mutableListOf<String>()
            val run = orchestrator(exec, deadBrain, apps = tubes,
                chooser = { q -> AppChoice.parseAnswer(answer, q) }, rememberChoice = { a, _ -> saved += a })
            run.orch.submit("ユーチューブを開いて")
            assertEquals(outcome, await(run).outcome, answer)
            assertTrue(exec.executed.isEmpty(), answer)
            assertTrue(saved.isEmpty(), answer)
        }
    }

    @Test fun aRememberedChoiceIsNotAskedAgain() {
        var asked = 0
        val exec = FakeExec(mutableListOf(screen("A")))
        val chosen = tubes.map { if (it.packageName.endsWith(".kids")) it.copy(aliases = listOf("ユーチューブ")) else it }
        val run = orchestrator(exec, deadBrain, apps = chosen, chooser = { asked++; AppChoice.Answer.Cancel })
        run.orch.submit("ユーチューブを開いて")
        assertEquals("ok", await(run).outcome)
        assertEquals(0, asked)
        assertEquals(listOf<Action>(Action.LaunchApp("com.google.android.apps.youtube.kids")), exec.executed)
        // Not cached as a recipe: with the choice cleared, the same command asks again.
        val exec2 = FakeExec(mutableListOf(screen("A")))
        val run2 = orchestrator(exec2, deadBrain, apps = tubes, chooser = { asked++; AppChoice.Answer.Cancel }, cache = run.cache)
        run2.orch.submit("ユーチューブを開いて")
        assertEquals("stopped", await(run2).outcome)
        assertEquals(1, asked)
    }

    @Test fun anAppReopenedOnASubPageIsBackedUpToFindTheItem() {
        val home = screen("電話", scrollable = false, pkg = "com.launcher")
        val sub = screen("モデル名", "シリアル番号", scrollable = false, pkg = "com.android.settings")
        val top = screen("接続", "ディスプレイ", "端末情報", scrollable = false, pkg = "com.android.settings")
        val page = screen("画面モード", scrollable = false, pkg = "com.android.settings")
        val exec = object : ScreenExecutor {
            val executed = mutableListOf<Action>()
            var cur = home
            override suspend fun snapshot(): ScreenSnapshot = cur
            override suspend fun execute(action: Action): ExecResult {
                executed += action
                cur = when (action) { is Action.LaunchApp -> sub; Action.Back -> top; is Action.ClickNode -> page; else -> cur }
                return ExecResult(true)
            }
            override suspend fun screenshotPng(maxLongEdge: Int): ByteArray? = null
            override suspend fun capture(maxLongEdge: Int) = Shot(null, false, null)
            override val lastSettleMs: Long = 0
        }
        val run = orchestrator(exec, deadBrain)
        run.orch.submit("設定でディスプレイを開いて")
        assertEquals("ok", await(run).outcome)
        assertEquals(listOf(Action.LaunchApp("com.android.settings"), Action.Back, Action.ClickNode(3)), exec.executed)
    }

    @Test fun anAppReopenedOnAnotherAppsPageGoesBackToItFirst() {
        val home = screen("電話", scrollable = false, pkg = "com.launcher")
        val care = screen("バッテリー", "ディスプレイ", scrollable = false, pkg = "com.samsung.android.lool")
        val top = screen("接続", "ディスプレイ", scrollable = false, pkg = "com.android.settings")
        val page = screen("画面モード", scrollable = false, pkg = "com.android.settings")
        val exec = object : ScreenExecutor {
            val executed = mutableListOf<Action>()
            var cur = home
            override suspend fun snapshot(): ScreenSnapshot = cur
            override suspend fun execute(action: Action): ExecResult {
                executed += action
                cur = when (action) { is Action.LaunchApp -> care; Action.Back -> top; is Action.ClickNode -> page; else -> cur }
                return ExecResult(true)
            }
            override suspend fun screenshotPng(maxLongEdge: Int): ByteArray? = null
            override suspend fun capture(maxLongEdge: Int) = Shot(null, false, null)
            override val lastSettleMs: Long = 0
        }
        val run = orchestrator(exec, deadBrain)
        run.orch.submit("設定でディスプレイを開いて")
        assertEquals("ok", await(run).outcome)
        // Never taps ディスプレイ on the other app's page.
        assertEquals(listOf(Action.LaunchApp("com.android.settings"), Action.Back, Action.ClickNode(3)), exec.executed)
    }

    @Test fun aKeyMomentarilyZeroSizedIsWaitedFor() {
        fun keypad(size: Int) = ScreenSnapshot("com.calc", "com.calc.Main", 1000, 2000, listOf(
            UiNode(0, -1, className = "android.widget.FrameLayout", bounds = Bounds(0, 0, 1000, 2000)),
            UiNode(1, 0, text = "7", className = "android.widget.Button", clickable = true, bounds = Bounds(100, 1000, 100 + size, 1000 + size)),
        ) + (2..20).map { UiNode(it, 0, className = "android.view.View", bounds = Bounds(0, 1900, 10, 1910)) })
        val shots = mutableListOf(keypad(0), keypad(0), keypad(180))
        val exec = object : ScreenExecutor {
            val executed = mutableListOf<Action>()
            override suspend fun snapshot(): ScreenSnapshot = if (shots.size > 1) shots.removeAt(0) else shots[0]
            override suspend fun execute(action: Action): ExecResult { executed += action; return ExecResult(true) }
            override suspend fun screenshotPng(maxLongEdge: Int): ByteArray? = null
            override suspend fun capture(maxLongEdge: Int) = Shot(null, false, null)
            override val lastSettleMs: Long = 0
        }
        val run = orchestrator(exec, deadBrain)
        run.orch.submit("7を押して")
        assertEquals("ok", await(run).outcome)
        assertEquals(listOf<Action>(Action.ClickNode(1)), exec.executed)
    }

    @Test fun scrollsUntilTargetAppearsThenClicks() {
        val exec = FakeExec(mutableListOf(screen("A", "B"), screen("C", "D"), screen("バッテリー", "E")))
        val run = orchestrator(exec)
        run.orch.submit("バッテリーを押して")
        val res = await(run)
        assertEquals("ok", res.outcome, res.toString())
        // A finger swipe up inside the list (reveals content below), twice.
        val swipes = exec.executed.dropLast(1)
        assertEquals(2, swipes.size)
        assertTrue(swipes.all { it is Action.Swipe && it.y1 > it.y2 })
        assertTrue(exec.executed.last() is Action.ClickNode)
    }

    @Test fun onDeviceBrainSkippedForMemoryIsSaidAsSuch() {
        val skipped = object : Brain {
            override suspend fun decide(request: BrainRequest): BrainResult = throw dev.contralto.core.brain.BrainSkippedException("low_avail")
        }
        val exec = FakeExec(("ABCDEFGHIJKL").map { screen(it.toString()) }.toMutableList())
        val run = orchestrator(exec, skipped)
        run.orch.submit("バッテリーを押して")
        val res = await(run)
        assertEquals("brain_skipped", res.outcome)
        assertTrue(run.said.contains(Orchestrator.BRAIN_SKIPPED_MEMORY))
    }

    @Test fun serverUnreachableAndOnDeviceShortOfMemoryIsSaidTogether() {
        val skipped = object : Brain {
            override suspend fun decide(request: BrainRequest): BrainResult =
                throw dev.contralto.core.brain.BrainSkippedException("low_avail", afterRemoteFailure = true)
        }
        val exec = FakeExec(("ABCDEFGHIJKL").map { screen(it.toString()) }.toMutableList())
        val run = orchestrator(exec, skipped)
        run.orch.submit("バッテリーを押して")
        val res = await(run)
        assertEquals("brain_error", res.outcome)
        assertEquals("AIサーバーにつながらず、メモリも足りないので端末内のAIも使えません。簡単な操作だけできます", res.message)
        assertTrue(run.said.contains(res.message))
    }

    @Test fun onDeviceBrainSkippedForHeatIsSaidAsSuch() {
        val skipped = object : Brain {
            override suspend fun decide(request: BrainRequest): BrainResult = throw dev.contralto.core.brain.BrainSkippedException("thermal")
        }
        val exec = FakeExec(("ABCDEFGHIJKL").map { screen(it.toString()) }.toMutableList())
        val run = orchestrator(exec, skipped)
        run.orch.submit("バッテリーを押して")
        val res = await(run)
        assertEquals("brain_skipped", res.outcome)
        assertTrue(run.said.contains(dev.contralto.core.i18n.Messages.Ja.brainSkippedHot))
    }

    @Test fun scrollRetryIsBoundedThenBrainErrorIsReported() {
        val exec = FakeExec(("ABCDEFGHIJKL").map { screen(it.toString()) }.toMutableList())
        val run = orchestrator(exec, deadBrain)
        run.orch.submit("バッテリーを押して")
        val res = await(run)
        assertEquals(Orchestrator.MAX_SCROLLS_PER_AREA, exec.executed.count { it is Action.Swipe })
        assertEquals(Orchestrator.MAX_SCROLLS_PER_AREA, exec.executed.size) // nothing but the scrolls ran
        assertEquals("brain_error", res.outcome)
        assertEquals("AIサーバーに接続できません", res.message)
        assertTrue(run.said.contains("AIサーバーに接続できません"))
        assertEquals(1, deadBrain.calls)
    }

    @Test fun endOfListStopsScrolling() {
        val same = screen("A", "B")
        val exec = FakeExec(mutableListOf(same, same, same, same))
        val run = orchestrator(exec, deadBrain)
        run.orch.submit("バッテリーを押して")
        await(run)
        assertEquals(1, exec.executed.count { it is Action.Swipe })
    }

    @Test fun twoPanesAreSearchedRoundRobin() {
        // Left pane (0..500) and right pane (500..1000), both scrollable; the target is in the left one.
        fun panes(left: String, right: String): ScreenSnapshot {
            val n = ArrayList<UiNode>()
            n += UiNode(0, -1, bounds = Bounds(0, 0, 500, 2000))
            n += UiNode(1, 0, scrollable = true, bounds = Bounds(0, 0, 500, 2000))
            n += UiNode(2, 1, text = left, clickable = true, bounds = Bounds(0, 100, 500, 200))
            n += UiNode(3, -1, bounds = Bounds(500, 0, 1000, 2000))
            n += UiNode(4, 3, scrollable = true, bounds = Bounds(500, 0, 1000, 2000))
            n += UiNode(5, 4, text = right, clickable = true, bounds = Bounds(500, 100, 1000, 200))
            repeat(20) { n += UiNode(n.size, 0, bounds = Bounds(0, 1900, 10, 1910)) }
            return ScreenSnapshot("p", "a", 1000, 2000, n)
        }
        val exec = FakeExec(mutableListOf(panes("A", "R1"), panes("A", "R2"), panes("バッテリー", "R2")))
        val run = orchestrator(exec)
        run.orch.submit("バッテリーを押して")
        assertEquals("ok", await(run).outcome)
        val xs = exec.executed.filterIsInstance<Action.Swipe>().map { it.x1 }
        assertEquals(listOf(250, 750), xs) // one swipe per pane in turn (equal size: tree order)
        assertTrue(exec.executed.last() is Action.ClickNode)
    }

    @Test fun aLongPaneKeepsTheSwipesOnceTheShortOneEnded() {
        // Two-pane Settings: the detail pane (right, larger) ends at once; the target is the last row of the menu,
        // five swipes down the left pane.
        fun panes(left: String): ScreenSnapshot {
            val n = ArrayList<UiNode>()
            n += UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000))
            n += UiNode(1, 0, scrollable = true, bounds = Bounds(0, 0, 400, 2000))
            n += UiNode(2, 1, text = left, clickable = true, bounds = Bounds(0, 100, 400, 200))
            n += UiNode(3, 0, scrollable = true, bounds = Bounds(400, 0, 1000, 2000))
            n += UiNode(4, 3, text = "接続の詳細", clickable = true, bounds = Bounds(400, 100, 1000, 200))
            repeat(20) { n += UiNode(n.size, 0, bounds = Bounds(0, 1900, 10, 1910)) }
            return ScreenSnapshot("com.android.settings", "a", 1000, 2000, n)
        }
        // screens after each swipe: right (unchanged), then left x5
        val exec = FakeExec(mutableListOf(panes("接続"), panes("接続"), panes("通知"), panes("ディスプレイ"), panes("バッテリー"),
            panes("一般管理"), panes("端末情報")))
        val run = orchestrator(exec)
        run.orch.submit("端末情報を押して")
        assertEquals("ok", await(run).outcome)
        val xs = exec.executed.filterIsInstance<Action.Swipe>().map { it.x1 }
        assertEquals(listOf(700, 200, 200, 200, 200, 200), xs)
        assertTrue(exec.executed.last() is Action.ClickNode)
    }

    @Test fun noScrollWithoutScrollable() {
        val exec = FakeExec(mutableListOf(screen("A", scrollable = false)))
        val run = orchestrator(exec, deadBrain)
        run.orch.submit("バッテリーを押して")
        assertEquals("brain_error", await(run).outcome)
        assertTrue(exec.executed.isEmpty())
    }

    @Test fun transientScreenIsReadAgainOnce() {
        // First read: a lone 4-node popup; the real screen appears on the re-snapshot.
        val popup = screen("x", scrollable = false, extra = 0)
        val real = screen("OK", "キャンセル", scrollable = false)
        val exec = object : ScreenExecutor by FakeExec(mutableListOf(real)) {
            var reads = 0
            val executed = mutableListOf<Action>()
            override suspend fun snapshot(): ScreenSnapshot = if (reads++ == 0) popup else real
            override suspend fun execute(action: Action): ExecResult { executed += action; return ExecResult(true) }
        }
        val run = orchestrator(exec)
        run.orch.submit("キャンセルを押して")
        val res = await(run)
        assertEquals("ok", res.outcome, res.toString())
        assertEquals(2, exec.reads)
        assertEquals(1, exec.executed.size)
    }

    @Test fun repeatedBrainActionOnUnchangedScreenStops() {
        val s = screen("A", "B", scrollable = false)
        val exec = object : ScreenExecutor by FakeExec(mutableListOf(s)) {
            val executed = mutableListOf<Action>()
            override suspend fun snapshot(): ScreenSnapshot = s
            override suspend fun execute(action: Action): ExecResult { executed += action; return ExecResult(true) }
        }
        val brain = object : Brain {
            override suspend fun decide(request: BrainRequest) = BrainResult(Action.ClickNode(2), "", latencyMs = 1)
        }
        val run = orchestrator(exec, brain)
        run.orch.submit("何か面白いことをして")
        val res = await(run)
        assertEquals("stuck", res.outcome)
        assertEquals(1, exec.executed.size) // the first click ran, the repeat did not
    }

    @Test fun aQuestionThatOnlyReturnsDoneIsNotSuccessful() {
        val s = screen("入力欄", scrollable = false)
        var calls = 0
        val brain = object : Brain {
            override suspend fun decide(request: BrainRequest): BrainResult {
                calls++
                return BrainResult(Action.Done("入力しました"), "", latencyMs = 1)
            }
        }
        val run = orchestrator(FakeExec(mutableListOf(s)), brain)

        run.orch.submit("うるう年は何日？")

        assertEquals("unanswered", await(run).outcome)
        assertEquals(3, calls)
    }

    /** "How far was my run?" is not about the way unless Maps is in front or guidance is on. */
    @Test fun aDistanceQuestionGoesToTheBrainUnlessNavigating() {
        fun ask(pkg: String): Pair<String, Int> {
            var calls = 0
            val brain = object : Brain { override suspend fun decide(request: BrainRequest): BrainResult { calls++; return BrainResult(Action.Answer("走りました"), "", latencyMs = 1) } }
            val run = orchestrator(FakeExec(mutableListOf(screen("A", scrollable = false, pkg = pkg))), brain)
            run.orch.submit("今日は何キロ走った？")
            return await(run).outcome to calls
        }
        assertEquals("ok" to 1, ask("com.example.run"))
        assertEquals("refused" to 0, ask(dev.contralto.core.mode.Driving.MAPS))
    }

    @Test fun leadingAppIsLaunchedBeforeTheBrain() {
        val home = screen("A", scrollable = false, pkg = "com.example.launcher")
        val settings = screen("接続", "ディスプレイ", scrollable = false, pkg = "com.android.settings")
        val exec = FakeExec(mutableListOf(home, settings))
        val seen = mutableListOf<String>()
        val brain = object : Brain {
            override suspend fun decide(request: BrainRequest): BrainResult {
                seen += request.screen.packageName
                assertEquals(listOf<Action>(Action.LaunchApp("com.android.settings")), request.history)
                return BrainResult(Action.Done("ok"), "", latencyMs = 1)
            }
        }
        // FakeExec only advances on Scroll/Swipe/ClickNode; advance on LaunchApp too for this test.
        val e2 = object : ScreenExecutor by exec {
            var cur = home
            override suspend fun snapshot() = cur
            override suspend fun execute(action: Action): ExecResult { if (action is Action.LaunchApp) cur = settings; return exec.execute(action) }
        }
        val run = orchestrator(e2, brain)
        run.orch.submit("設定でディスプレイの項目を探して")
        assertEquals("ok", await(run).outcome)
        assertEquals(listOf("com.android.settings"), seen)
    }

    /** Runs 「設定で…」 from [start]; [after] are the screens read once the app was launched (the last one stays). */
    private fun seenAfterLaunch(start: ScreenSnapshot, vararg after: ScreenSnapshot, outcome: String = "ok"): List<Pair<String, Set<String>>> {
        val exec = FakeExec(mutableListOf(start)); var launched = false; var i = 0
        val e2 = object : ScreenExecutor by exec {
            override suspend fun snapshot() = if (launched) after[minOf(i++, after.size - 1)] else start
            override suspend fun execute(action: Action): ExecResult { if (action is Action.LaunchApp) launched = true; return ExecResult(true) }
        }
        val got = mutableListOf<Pair<String, Set<String>>>()
        val run = orchestrator(e2, object : Brain {
            override suspend fun decide(request: BrainRequest): BrainResult {
                got += request.screen.packageName to request.seenPackages
                return BrainResult(Action.Done("ok"), "", latencyMs = 1)
            }
        })
        run.orch.submit("設定でディスプレイの項目を探して")
        assertEquals(outcome, await(run).outcome)
        return got
    }

    private val store = screen("購入", scrollable = false, pkg = "com.android.vending")
    private val settingsTop = screen("接続", "ディスプレイ", scrollable = false, pkg = "com.android.settings")

    @Test fun aScreenLeftByAnEarlierCommandDoesNotMakeTheLaunchedAppPrivate() {
        assertEquals(listOf("com.android.settings" to setOf("com.android.settings")), seenAfterLaunch(store, settingsTop))
    }

    @Test fun aPrivateAppStillInFrontAfterTheLaunchStaysPrivate() {
        assertEquals(listOf("com.android.vending" to setOf("com.android.vending")), seenAfterLaunch(store, store, outcome = "unverified").distinct())
    }

    @Test fun aBlankScreenBetweenTwoPagesIsReadAgainBeforeTheBrainIsAsked() {
        val blank = ScreenSnapshot("", null, 1000, 2000, emptyList())
        assertEquals(listOf("com.android.settings" to setOf("com.android.settings")), seenAfterLaunch(store, blank, blank, settingsTop))
        // It never gets readable: the brain is asked anyway, as before (a cloud brain refuses an unknown app).
        assertEquals("", seenAfterLaunch(store, blank).single().first)
    }

    @Test fun confirmWithoutChannelIsDeclinedAndNotExecuted() {
        val s = screen("送信", "B", scrollable = false)
        val exec = FakeExec(mutableListOf(s))
        val run = orchestrator(exec)
        val sendRow = s.nodes.first { it.text == "送信" }.id
        run.orch.submitActions(listOf(Action.ClickNode(sendRow)))
        val res = await(run)
        assertEquals("declined", res.outcome)
        assertTrue(exec.executed.isEmpty())
    }

    @Test fun blockIsReportedAndNotExecuted() {
        val exec = FakeExec(mutableListOf(screen("A", scrollable = false)))
        val run = orchestrator(exec)
        run.orch.submitActions(listOf(Action.LaunchApp("com.chase.sig.android")))
        val res = await(run)
        assertEquals("blocked", res.outcome)
        assertTrue(exec.executed.isEmpty())
        assertTrue(run.said.any { it.startsWith("安全のため実行しません") })
    }

    /** Fake whose next screen is a function of the action and the current screen. */
    private class ScriptedExec(var cur: ScreenSnapshot, val next: (Action, ScreenSnapshot) -> ScreenSnapshot) : ScreenExecutor {
        val executed = mutableListOf<Action>()
        override suspend fun snapshot() = cur
        override suspend fun execute(action: Action): ExecResult { executed += action; cur = next(action, cur); return ExecResult(true) }
        override suspend fun screenshotPng(maxLongEdge: Int): ByteArray? = null
        override suspend fun capture(maxLongEdge: Int) = Shot(null, false, null)
        override val lastSettleMs: Long = 0
    }

    private fun label(s: ScreenSnapshot, a: Action) = (a as? Action.ClickNode)?.let { c -> s.nodes.first { it.id == c.nodeId }.text }

    private val noBrain = object : Brain {
        var calls = 0
        override suspend fun decide(request: BrainRequest): BrainResult { calls++; error("the brain must not be asked") }
    }

    @Test fun planResolvesEachStepOnTheScreenCurrentThen() {
        val home = screen("A", scrollable = false, pkg = "com.example.launcher")
        val top = screen("接続", "ディスプレイ", scrollable = false, pkg = "com.android.settings")
        val display = screen("明るさ", "画面モード", scrollable = false, pkg = "com.android.settings")
        val mode = screen("ナチュラル", "鮮やか", scrollable = false, pkg = "com.android.settings")
        val clicked = mutableListOf<String?>()
        val exec = ScriptedExec(home) { a, cur ->
            when {
                a is Action.LaunchApp -> top
                label(cur, a) == "ディスプレイ" -> { clicked += "ディスプレイ"; display }
                label(cur, a) == "画面モード" -> { clicked += "画面モード"; mode }
                else -> cur
            }
        }
        val run = orchestrator(exec, noBrain)
        run.orch.submit("設定でディスプレイを開いて、画面モードの項目を開いて")
        val res = await(run)
        assertEquals("ok", res.outcome, res.toString())
        assertEquals("RULES", res.tier)
        assertEquals(listOf<String?>("ディスプレイ", "画面モード"), clicked)
        assertEquals(Action.LaunchApp("com.android.settings"), exec.executed.first())
        assertEquals(0, noBrain.calls)
    }

    @Test fun planStepTier0CannotDoHandsTheCommandToTheBrainWithHistory() {
        val home = screen("A", scrollable = false, pkg = "com.example.launcher")
        val top = screen("接続", "その他", scrollable = false, pkg = "com.android.settings")
        val exec = ScriptedExec(home) { a, cur -> if (a is Action.LaunchApp) top else cur }
        val asked = mutableListOf<BrainRequest>()
        val brain = object : Brain {
            override suspend fun decide(request: BrainRequest): BrainResult { asked += request; return BrainResult(Action.Done(), "", latencyMs = 1) }
        }
        val run = orchestrator(exec, brain)
        run.orch.submit("設定でディスプレイを開いて")
        assertEquals("ok", await(run).outcome)
        assertEquals(1, asked.size)
        assertEquals("設定でディスプレイを開いて", asked[0].command)
        assertEquals(listOf<Action>(Action.LaunchApp("com.android.settings")), asked[0].history)
    }

    @Test fun urlThenQuestionAsksTheBrainOnlyTheQuestion() {
        val home = screen("A", scrollable = false, pkg = "com.example.launcher")
        val page = screen("Example Domain", scrollable = false, pkg = "com.android.chrome")
        val exec = ScriptedExec(home) { a, cur -> if (a is Action.OpenUrl) page else cur }
        val asked = mutableListOf<BrainRequest>()
        val brain = object : Brain {
            override suspend fun decide(request: BrainRequest): BrainResult { asked += request; return BrainResult(Action.Answer("Example Domain"), "", latencyMs = 1) }
        }
        val run = orchestrator(exec, brain, apps = listOf(AppEntry("Chrome", "com.android.chrome")))
        run.orch.submit("Chromeでexample.comを開いて、このページのタイトルを教えて")
        val res = await(run)
        assertEquals("ok", res.outcome)
        assertEquals(listOf<Action>(Action.OpenUrl("https://example.com", "com.android.chrome")), exec.executed)
        assertEquals("このページのタイトルを教えて", asked.single().command)
        assertEquals("com.android.chrome", asked.single().screen.packageName)
        assertTrue(run.said.contains("Example Domain"))
    }

    @Test fun arithmeticTapsTheKeysAndSaysTheResult() {
        val keys = listOf("C", "1", "2", "3", "×", "=")
        fun calc(display: String): ScreenSnapshot {
            val n = ArrayList<UiNode>()
            n += UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000))
            n += UiNode(1, 0, text = "電卓入力欄 $display", resourceId = "calc:id/calc_edt_formula", editable = true, clickable = true,
                bounds = Bounds(0, 0, 1000, 300))
            keys.forEachIndexed { i, k -> n += UiNode(n.size, 0, text = k, className = "android.widget.Button", clickable = true,
                bounds = Bounds(100 * i, 1000, 100 * i + 90, 1100)) }
            repeat(20) { n += UiNode(n.size, 0, bounds = Bounds(0, 1900, 10, 1910)) }
            return ScreenSnapshot("com.sec.android.app.popupcalculator", "Calculator", 1000, 2000, n)
        }
        var typed = ""
        val home = screen("A", scrollable = false, pkg = "com.example.launcher")
        val exec = ScriptedExec(home) { a, cur ->
            when (a) {
                is Action.LaunchApp -> calc("99")
                is Action.ClickNode -> when (val k = label(cur, a)) {
                    "C" -> { typed = ""; calc("0") }
                    "=" -> calc("36")
                    else -> { typed += k; calc(typed) }
                }
                else -> cur
            }
        }
        val run = orchestrator(exec, noBrain, apps = listOf(AppEntry("電卓", "com.sec.android.app.popupcalculator")))
        run.orch.submit("電卓で12かける3を計算して")
        val res = await(run)
        assertEquals("ok", res.outcome, res.toString())
        assertEquals("12×3", typed)
        assertTrue(run.said.contains("答えは36です"), run.said.toString())
        assertEquals(0, noBrain.calls)
    }

    @Test fun brainPlanRunsOnTheSameScreenAndStopsWhenItChanges() {
        // Keys whose ids shift by one after the first press (a node appears), so a stale id would hit the wrong key.
        fun calc(extra: Boolean, page: String = "calc"): ScreenSnapshot {
            val n = ArrayList<UiNode>()
            n += UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000))
            if (extra) n += UiNode(n.size, 0, text = "12", resourceId = "c:id/preview", bounds = Bounds(0, 300, 1000, 400))
            for (k in listOf("1", "2", "×", "3", "=")) n += UiNode(n.size, 0, text = k, resourceId = "c:id/key_$k",
                className = "android.widget.Button", clickable = true, bounds = Bounds(0, 1000 + n.size * 100, 500, 1090 + n.size * 100))
            repeat(20) { n += UiNode(n.size, 0, bounds = Bounds(0, 1900, 10, 1910)) }
            return ScreenSnapshot("c", page, 1000, 2000, n)
        }
        val first = calc(false)
        val pressed = mutableListOf<String?>()
        val exec = ScriptedExec(first) { a, cur ->
            val k = label(cur, a); pressed += k
            if (k == "3") calc(true, page = "other") else calc(true)
        }
        var calls = 0
        val brain = object : Brain {
            override suspend fun decide(request: BrainRequest): BrainResult {
                calls++
                if (calls > 1) return BrainResult(Action.Done(), "", latencyMs = 1)
                val id = { k: String -> request.screen.nodes.first { it.text == k }.id }
                return BrainResult(Action.ClickNode(id("1")), "", latencyMs = 1,
                    followUps = listOf(Action.ClickNode(id("2")), Action.ClickNode(id("×")), Action.ClickNode(id("3")), Action.ClickNode(id("="))))
            }
        }
        val run = orchestrator(exec, brain)
        run.orch.submit("何か計算して")
        assertEquals("ok", await(run).outcome)
        // re-resolved by label on each new snapshot; "=" not pressed because "3" opened another screen
        assertEquals(listOf<String?>("1", "2", "×", "3"), pressed)
        assertEquals(2, calls)
    }

    @Test fun brainCannotFlipASwitchTheCommandDidNotAskFor() {
        val n = ArrayList<UiNode>()
        n += UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000))
        n += UiNode(1, 0, bounds = Bounds(0, 100, 1000, 200), clickable = true)
        n += UiNode(2, 1, text = "Wi-Fi", bounds = Bounds(50, 110, 600, 190))
        n += UiNode(3, 1, className = "android.widget.Switch", contentDescription = "Wi-Fi", checked = true, clickable = true,
            bounds = Bounds(850, 110, 950, 190))
        repeat(20) { n += UiNode(n.size, 0, bounds = Bounds(0, 1900, 10, 1910)) }
        val s = ScreenSnapshot("com.android.settings", "S", 1000, 2000, n)
        val exec = ScriptedExec(s) { _, cur -> cur }
        val seen = mutableListOf<BrainRequest>()
        val brain = object : Brain {
            override suspend fun decide(request: BrainRequest): BrainResult {
                seen += request
                // The first press comes before the screen was shown: it only brings the screen. The second one meets the guard.
                return BrainResult(if (seen.size <= 2) Action.ClickNode(3) else Action.Answer("オンです"), "", latencyMs = 1)
            }
        }
        val run = orchestrator(exec, brain)
        run.orch.submit("Wi-Fiはオンになってる？")
        assertEquals("ok", await(run).outcome)
        assertTrue(exec.executed.isEmpty(), exec.executed.toString()) // the switch was never clicked
        assertTrue(seen[0].withoutScreen && !seen[1].withoutScreen && seen[1].historyNotes.isEmpty())
        assertEquals("NOT DONE: would change a setting", seen[2].historyNotes.single())

        // Asked twice: refused, still nothing executed.
        val stubborn = object : Brain {
            override suspend fun decide(request: BrainRequest) = BrainResult(Action.ClickNode(1), "", latencyMs = 1)
        }
        val exec2 = ScriptedExec(s) { _, cur -> cur }
        val run2 = orchestrator(exec2, stubborn)
        run2.orch.submit("Wi-Fiの状態を確認して")
        assertEquals("refused", await(run2).outcome)
        assertTrue(exec2.executed.isEmpty())
    }

    @Test fun planWaitsForTheLaunchedAppBeforeItsFirstTap() {
        val home = screen("クリア", "A", scrollable = false, pkg = "com.example.launcher") // a launcher label that must not be tapped
        val calc = screen("クリア", "1", "0", "+", "=", scrollable = false, pkg = "com.sec.android.app.popupcalculator")
        var reads = 0
        val clicked = mutableListOf<String?>()
        val exec = object : ScreenExecutor {
            var cur = home
            var launched = false
            val executed = mutableListOf<Action>()
            override suspend fun snapshot(): ScreenSnapshot {
                // The launcher stays "in front" for two reads after the launch.
                if (launched && ++reads > 2) cur = calc
                return cur
            }
            override suspend fun execute(action: Action): ExecResult {
                executed += action
                if (action is Action.LaunchApp) launched = true else clicked += label(cur, action) + "@" + cur.packageName
                return ExecResult(true)
            }
            override suspend fun screenshotPng(maxLongEdge: Int): ByteArray? = null
            override suspend fun capture(maxLongEdge: Int) = Shot(null, false, null)
            override val lastSettleMs: Long = 0
        }
        val run = orchestrator(exec, noBrain, apps = listOf(AppEntry("電卓", "com.sec.android.app.popupcalculator")))
        run.orch.submit("電卓で10たす1を計算して")
        val res = await(run)
        assertEquals("RULES", res.tier, res.toString())
        assertEquals("クリア@com.sec.android.app.popupcalculator", clicked.first())
        assertEquals(0, noBrain.calls)
    }

    // ---- plan level: goals + working memory ----

    private val crossApps = listOf(AppEntry("設定", "com.android.settings"), AppEntry("Chrome", "com.android.chrome"))
    private val crossCommand = "設定の端末情報でモデル名を見て、Chromeのアドレス欄に入力して"

    private fun chromeScreen(): ScreenSnapshot {
        val n = ArrayList<UiNode>()
        n += UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000))
        n += UiNode(1, 0, resourceId = "com.android.chrome:id/url_bar", editable = true, clickable = true, bounds = Bounds(0, 0, 1000, 100))
        repeat(20) { n += UiNode(n.size, 0, bounds = Bounds(0, 1900, 10, 1910)) }
        return ScreenSnapshot("com.android.chrome", "Main", 1000, 2000, n)
    }

    private fun crossExec(): ScriptedExec {
        val home = screen("A", scrollable = false, pkg = "com.example.launcher")
        val about = screen("端末情報", "モデル名", "SM-F956Q", scrollable = false, pkg = "com.android.settings")
        return ScriptedExec(home) { a, cur ->
            when {
                a is Action.LaunchApp && a.packageName == "com.android.settings" -> about
                a is Action.LaunchApp && a.packageName == "com.android.chrome" -> chromeScreen()
                else -> cur
            }
        }
    }

    private class GoalBrain(val plans: List<TaskPlan>, val step: (BrainRequest) -> BrainResult) : Brain, Planner {
        val planRequests = mutableListOf<PlanRequest>()
        val requests = mutableListOf<BrainRequest>()
        override suspend fun plan(request: PlanRequest): TaskPlan { planRequests += request; return plans[planRequests.size - 1] }
        override suspend fun decide(request: BrainRequest): BrainResult { requests += request; return step(request) }
    }

    private val twoGoals = TaskPlan(listOf(
        Goal("設定", "端末情報でモデル名を読む", listOf("model")),
        Goal("Chrome", "アドレス欄に{model}を入力する（確定しない）"),
    ), "", 5)

    @Test fun goalsCarryAValueFromOneAppToTheNext() {
        val exec = crossExec()
        val brain = GoalBrain(listOf(twoGoals)) { req ->
            when (req.screen.packageName) {
                "com.android.settings" -> BrainResult(Action.Answer("モデル名はSM-F956Qです"), "", latencyMs = 1, remember = mapOf("model" to "SM-F956Q"))
                else -> if (req.history.isEmpty()) BrainResult(Action.TypeText(1, req.memory.getValue("model")), "", latencyMs = 1)
                else BrainResult(Action.Done("入力しました"), "", latencyMs = 1)
            }
        }
        val run = orchestrator(exec, brain, apps = crossApps)
        run.orch.submit(crossCommand)
        val res = await(run)
        assertEquals("ok", res.outcome, res.toString())
        // 「端末情報で…」: tier 0 taps the place (node 2) before the brain reads.
        assertEquals(listOf(Action.LaunchApp("com.android.settings"), Action.ClickNode(2), Action.LaunchApp("com.android.chrome"),
            Action.TypeText(1, "SM-F956Q")), exec.executed)
        val chromeReq = brain.requests.first { it.screen.packageName == "com.android.chrome" }
        assertEquals("アドレス欄にSM-F956Qを入力する（確定しない）", chromeReq.command) // {model} filled in
        assertEquals(crossCommand, chromeReq.overall)
        assertEquals(mapOf("model" to "SM-F956Q"), chromeReq.memory)
        assertEquals(listOf("model"), brain.requests.first().toRemember)
        assertFalse(run.said.any { it.contains("SM-F956Q") }, run.said.toString()) // a middle goal does not speak
        // Read-back: the value is spoken (TTS only) once, before the Chrome goal uses it.
        assertEquals(listOf("モデル名は SM-F956Q。これを使います"), run.spoken)
    }

    private fun slipBrain(read: String) = GoalBrain(listOf(twoGoals)) { req ->
        when (req.screen.packageName) {
            "com.android.settings" -> BrainResult(Action.Done("読みました"), "", latencyMs = 1, remember = mapOf("model" to read))
            else -> if (req.history.isEmpty()) BrainResult(Action.TypeText(1, req.memory.getValue("model")), "", latencyMs = 1)
            else BrainResult(Action.Done("入力しました"), "", latencyMs = 1)
        }
    }

    @Test fun aValueCopiedOneCharacterOffIsSnappedToTheScreen() {
        val exec = crossExec()
        val run = orchestrator(exec, slipBrain("SM-F956O"), apps = crossApps)
        run.orch.submit(crossCommand)
        assertEquals("ok", await(run).outcome)
        assertEquals(Action.TypeText(1, "SM-F956Q"), exec.executed.last()) // the on-screen string, not the slip
        assertEquals(listOf("モデル名は SM-F956Q。これを使います"), run.spoken)
    }

    @Test fun aValueNotOnTheScreenIsKeptAndSaidToBeUnverified() {
        val exec = crossExec()
        val run = orchestrator(exec, slipBrain("QQ-0000"), apps = crossApps)
        run.orch.submit(crossCommand)
        assertEquals("ok", await(run).outcome)
        assertEquals(Action.TypeText(1, "QQ-0000"), exec.executed.last()) // never invented
        assertEquals(listOf("モデル名は QQ-0000。画面と一致を確認できていませんが、これを使います"), run.spoken)
    }

    @Test fun readBackCanBeTurnedOff() {
        val exec = crossExec()
        val brain = GoalBrain(listOf(twoGoals)) { req ->
            when (req.screen.packageName) {
                "com.android.settings" -> BrainResult(Action.Answer("SM-F956Q"), "", latencyMs = 1, remember = mapOf("model" to "SM-F956Q"))
                else -> if (req.history.isEmpty()) BrainResult(Action.TypeText(1, req.memory.getValue("model")), "", latencyMs = 1)
                else BrainResult(Action.Done("入力しました"), "", latencyMs = 1)
            }
        }
        val run = orchestrator(exec, brain, apps = crossApps, readBack = false)
        run.orch.submit(crossCommand)
        assertEquals("ok", await(run).outcome)
        assertTrue(run.spoken.isEmpty(), run.spoken.toString())
    }

    @Test fun readBackSaysTheValuesAGoalUses() {
        val mem = linkedMapOf("model" to "SM-F956Q", "date" to "12月17日")
        assertEquals(listOf("date"), Orchestrator.usedKeys("{date}に予定", mem))
        assertEquals(listOf("model", "date"), Orchestrator.usedKeys("メモを書く", mem))
        assertEquals(emptyList(), Orchestrator.usedKeys("{other}を書く", mem))
        assertEquals(emptyList(), Orchestrator.usedKeys("{date}に予定", emptyMap()))
        assertEquals("日付は 12月17日。これを使います", Orchestrator.readBackText("date", " 12月17日 "))
        assertEquals("serialは ABC。これを使います", Orchestrator.readBackText("serial", "ABC"))
        assertTrue(Orchestrator.readBackText("title", "x".repeat(100)).contains("x".repeat(60) + "…。"))
    }

    @Test fun aGoalThatDidNotReadItsValueIsRePlannedOnce() {
        val exec = crossExec()
        var settingsCalls = 0
        val replan = TaskPlan(listOf(Goal(null, "モデル名を読む", listOf("model")), Goal("Chrome", "アドレス欄に{model}を入力する")), "", 5)
        val brain = GoalBrain(listOf(twoGoals, replan)) { req ->
            when (req.screen.packageName) {
                // Ignores the reminder too: only a re-plan gets it to read.
                "com.android.settings" -> if (settingsCalls++ < 2) BrainResult(Action.Done("見ました"), "", latencyMs = 1)
                else BrainResult(Action.Done(""), "", latencyMs = 1, remember = mapOf("model" to "SM-F956Q"))
                else -> if (req.history.isEmpty()) BrainResult(Action.TypeText(1, req.memory.getValue("model")), "", latencyMs = 1)
                else BrainResult(Action.Done(""), "", latencyMs = 1)
            }
        }
        val run = orchestrator(exec, brain, apps = crossApps)
        run.orch.submit(crossCommand)
        assertEquals("ok", await(run).outcome)
        assertEquals(2, brain.planRequests.size)
        assertTrue(brain.planRequests[1].problem!!.contains("model"))
        assertEquals("NOT DONE: put model in \"remember\"", brain.requests[1].historyNotes.last())
        assertEquals(Action.TypeText(1, "SM-F956Q"), exec.executed.last())
    }

    @Test fun enterInAnAppFieldIsNotRunWithoutConfirmation() {
        val exec = crossExec()
        val brain = GoalBrain(listOf(TaskPlan(listOf(Goal("設定", "モデル名を読む", listOf("model")), Goal("Chrome", "{model}を送る")), "", 5))) { req ->
            when (req.screen.packageName) {
                "com.android.settings" -> BrainResult(Action.Done(""), "", latencyMs = 1, remember = mapOf("model" to "X"))
                // Enter in a field that is not a URL / search box: Confirm, and no confirmer in this test → declined.
                else -> BrainResult(Action.TypeText(null, "X", submit = true), "", latencyMs = 1)
            }
        }
        val chrome = chromeScreen()
        val noUrlBar = chrome.copy(nodes = chrome.nodes.map { if (it.id == 1) it.copy(resourceId = "x:id/message") else it })
        val exec2 = ScriptedExec(screen("A", scrollable = false, pkg = "com.example.launcher")) { a, cur ->
            when {
                a is Action.LaunchApp && a.packageName == "com.android.settings" -> screen("モデル名", scrollable = false, pkg = "com.android.settings")
                a is Action.LaunchApp && a.packageName == "com.android.chrome" -> noUrlBar
                else -> cur
            }
        }
        val run = orchestrator(exec2, brain, apps = crossApps)
        run.orch.submit(crossCommand)
        assertEquals("declined", await(run).outcome)
        assertTrue(exec2.executed.none { it is Action.TypeText })
        exec.executed.clear()
    }

    @Test fun aSingleAppCommandNeverAsksThePlanner() {
        val brain = GoalBrain(emptyList()) { BrainResult(Action.Answer("はい"), "", latencyMs = 1) }
        val run = orchestrator(ScriptedExec(screen("A", scrollable = false, pkg = "com.android.settings")) { _, c -> c }, brain, apps = crossApps)
        run.orch.submit("Wi-Fiはオンになってる？")
        assertEquals("ok", await(run).outcome)
        assertTrue(brain.planRequests.isEmpty())
    }

    @Test fun goalTextsGetRememberedValues() {
        assertEquals("アドレス欄にSM-F956Qを入力", Orchestrator.fill("アドレス欄に{model}を入力", mapOf("model" to "SM-F956Q")))
        assertEquals("{date}に追加", Orchestrator.fill("{date}に追加", emptyMap()))
        assertEquals("17", Orchestrator.firstNumber("Android バージョン 17"))
        assertEquals(null, Orchestrator.firstNumber("なし"))
    }

    @Test fun aGoalThatWandersIntoAnotherAppBacksOutAndIsRePlanned() {
        val about = screen("端末情報", "モデル名", "SM-F956Q", "アカウント", scrollable = false, pkg = "com.android.settings")
        val account = screen("デバイス", scrollable = false, pkg = "com.osp.app.signin")
        var inAccount = false
        val exec = ScriptedExec(screen("A", scrollable = false, pkg = "com.example.launcher")) { a, cur ->
            when {
                a is Action.LaunchApp && a.packageName == "com.android.settings" -> if (inAccount) account else about
                a is Action.LaunchApp && a.packageName == "com.android.chrome" -> chromeScreen()
                a is Action.ClickNode && label(cur, a) == "アカウント" -> { inAccount = true; account }
                a is Action.Back && cur.packageName == "com.osp.app.signin" -> { inAccount = false; about }
                else -> cur
            }
        }
        var settingsCalls = 0
        val brain = GoalBrain(listOf(twoGoals, TaskPlan(listOf(Goal(null, "モデル名を読む", listOf("model")), Goal("Chrome", "アドレス欄に{model}を入力する")), "", 5))) { req ->
            when (req.screen.packageName) {
                "com.android.settings" -> if (settingsCalls++ == 0) BrainResult(Action.ClickNode(5), "", latencyMs = 1) // the account row
                else BrainResult(Action.Done(""), "", latencyMs = 1, remember = mapOf("model" to "SM-F956Q"))
                "com.osp.app.signin" -> error("the brain must not be asked on a foreign app")
                else -> if (req.history.isEmpty()) BrainResult(Action.TypeText(1, req.memory.getValue("model")), "", latencyMs = 1)
                else BrainResult(Action.Done(""), "", latencyMs = 1)
            }
        }
        val run = orchestrator(exec, brain, apps = crossApps)
        run.orch.submit(crossCommand)
        assertEquals("ok", await(run).outcome)
        assertTrue(exec.executed.contains(Action.Back))
        assertTrue(brain.requests.none { it.screen.packageName == "com.osp.app.signin" })
        assertEquals(Action.TypeText(1, "SM-F956Q"), exec.executed.last())
    }

    @Test fun typingTheSameTextAgainIntoAFieldThatShowsItIsDone() {
        var shown = ""
        val exec = ScriptedExec(chromeScreen()) { a, cur ->
            if (a is Action.TypeText) shown = a.text
            cur.copy(nodes = cur.nodes.map { if (it.id == 1) it.copy(text = shown) else it })
        }
        var calls = 0
        val brain = object : Brain {
            override suspend fun decide(request: BrainRequest): BrainResult { calls++; return BrainResult(Action.TypeText(1, "SM-F956Q"), "", latencyMs = 1) }
        }
        val run = orchestrator(exec, brain, apps = crossApps)
        run.orch.submit("さっきの型番をいい感じに書いといて")
        assertEquals("ok", await(run).outcome)
        assertEquals(1, exec.executed.count { it is Action.TypeText })
        assertEquals(2, calls)
    }

    @Test fun typingAimedAtAButtonGoesToTheOnlyField() {
        val base = chromeScreen()
        val withButton = base.copy(nodes = base.nodes + UiNode(base.nodes.size, 0, contentDescription = "戻る", clickable = true,
            resourceId = "com.android.chrome:id/back_button", bounds = Bounds(0, 100, 100, 200)))
        val exec = ScriptedExec(withButton) { a, cur -> if (a is Action.TypeText) cur.copy(nodes = cur.nodes.map { if (it.id == a.nodeId) it.copy(text = a.text) else it }) else cur }
        var calls = 0
        val brain = object : Brain {
            override suspend fun decide(request: BrainRequest): BrainResult = if (calls++ == 0)
                BrainResult(Action.TypeText(withButton.nodes.size - 1, "x"), "", latencyMs = 1) else BrainResult(Action.Done(""), "", latencyMs = 1)
        }
        val run = orchestrator(exec, brain, apps = crossApps)
        run.orch.submit("いい感じに書いといて")
        assertEquals("ok", await(run).outcome)
        assertEquals(listOf<Action>(Action.TypeText(1, "x")), exec.executed)
    }

    /** Counts pictures and secure checks; [secure] = the screen is FLAG_SECURE. */
    private class CamExec(val s: ScreenSnapshot, val secure: Boolean = false) : ScreenExecutor {
        val executed = mutableListOf<Action>()
        var shots = 0
        var probes = 0
        override suspend fun snapshot() = s
        override suspend fun execute(action: Action): ExecResult { executed += action; return ExecResult(true) }
        override suspend fun screenshotPng(maxLongEdge: Int): ByteArray? = capture(maxLongEdge).png
        override suspend fun capture(maxLongEdge: Int): Shot { shots++; return if (secure) Shot(null, true, 6) else Shot(ByteArray(11), false, null) }
        override suspend fun probeSecure(): Boolean { probes++; return secure }
        override val lastSettleMs: Long = 0
    }

    private class EyeBrain(override val readsImages: Boolean, val up: Boolean = true) : Brain {
        val got = mutableListOf<Int>()
        override suspend fun decide(request: BrainRequest): BrainResult {
            got += request.screenshotPng?.size ?: -1
            if (!up) throw BrainException("down")
            return BrainResult(Action.Answer("ok"), "", latencyMs = 1)
        }
    }

    private fun failover(vararg b: Brain) = dev.contralto.core.brain.FailoverBrain(
        b.mapIndexed { i, x -> dev.contralto.core.brain.FailoverBrain.Endpoint("e$i", x) })

    @Test fun aGeneralQuestionDoesNotCaptureOrAttachTheForegroundScreen() {
        val exec = CamExec(screen("private foreground", scrollable = false, pkg = "com.unknown.app"), secure = true)
        val requests = mutableListOf<BrainRequest>()
        val brain = object : Brain {
            override val readsImages = true
            override suspend fun decide(request: BrainRequest): BrainResult {
                requests += request
                return BrainResult(Action.Answer("366日です"), "", latencyMs = 1)
            }
        }
        val run = orchestrator(exec, brain, vision = true)

        run.orch.submit("うるう年は何日？")

        assertEquals("ok", await(run).outcome)
        assertEquals(0, exec.shots)
        assertEquals(0, exec.probes)
        with(requests.single()) {
            assertEquals(null, screenshotPng)
            assertEquals("", screen.packageName)
            assertTrue(screen.nodes.isEmpty())
            assertTrue(seenPackages.isEmpty())
            assertEquals(null, visiblePackages)
        }
    }

    @Test fun noPictureIsTakenForATextOnlyBrain() {
        val exec = CamExec(screen("A", scrollable = false)); val local = EyeBrain(false)
        val run = orchestrator(exec, failover(local, EyeBrain(true)), vision = true)
        run.orch.submit("何か面白いことをして")
        assertEquals("ok", await(run).outcome)
        assertEquals(listOf(-1), local.got)
        assertEquals(0, exec.shots); assertEquals(1, exec.probes)
    }

    @Test fun theRemoteVisionModelGetsThePictureWhenTheTextOnlyOneFails() {
        val exec = CamExec(screen("A", scrollable = false)); val remote = EyeBrain(true)
        val run = orchestrator(exec, failover(EyeBrain(false, up = false), remote), vision = true)
        run.orch.submit("何か面白いことをして")
        assertEquals("ok", await(run).outcome)
        assertEquals(listOf(11), remote.got)
        assertEquals(1, exec.shots)
    }

    @Test fun aSecureScreenIsNotSentToATextOnlyBrainEither() {
        val exec = CamExec(screen("A", scrollable = false), secure = true); val local = EyeBrain(false)
        val run = orchestrator(exec, failover(local), vision = true)
        run.orch.submit("何か面白いことをして")
        assertEquals("secure_screen", await(run).outcome)
        assertTrue(local.got.isEmpty())
    }

    /** What a cloud brain needs to know: every app read for this command, and what is on the display right now. */
    @Test fun theBrainIsToldWhichAppsWereReadAndAreVisible() {
        val bank = screen("残高", pkg = "com.example.bank", scrollable = false); val notes = screen("メモ", pkg = "com.example.notes", scrollable = false)
        val exec = object : ScreenExecutor {
            var now = bank
            override suspend fun snapshot() = now
            override suspend fun execute(action: Action): ExecResult { now = notes; return ExecResult(true) }
            override suspend fun screenshotPng(maxLongEdge: Int): ByteArray? = null
            override suspend fun capture(maxLongEdge: Int) = Shot(null, false, null)
            override suspend fun visiblePackages() = setOf(now.packageName, "com.example.beside")
            override val lastSettleMs: Long = 0
        }
        val got = mutableListOf<Pair<Set<String>, Set<String>?>>()
        val brain = object : Brain {
            override suspend fun decide(request: BrainRequest): BrainResult {
                got += request.seenPackages to request.visiblePackages!!.invoke()
                return BrainResult(if (got.size == 1) Action.Home else Action.Done("ok"), "", latencyMs = 1)
            }
        }
        val run = orchestrator(exec, brain)
        run.orch.submit("何か面白いことをして")
        assertEquals("ok", await(run).outcome)
        assertEquals(setOf("com.example.bank"), got[0].first)
        assertEquals(setOf("com.example.bank", "com.example.notes"), got[1].first)
        assertEquals(setOf("com.example.notes", "com.example.beside"), got[1].second)
    }

    @Test fun withoutAServerTheOwnerHearsWhyChatGptDidNotAnswer() {
        val exec = CamExec(screen("A", scrollable = false))
        val brain = object : Brain {
            override suspend fun decide(request: BrainRequest): BrainResult =
                throw dev.contralto.core.chatgpt.PlanException(dev.contralto.core.chatgpt.PlanTrouble.LIMIT, "subscription_sharing_usage_limit_exceeded")
        }
        val run = orchestrator(exec, failover(brain))
        run.orch.submit("何か面白いことをして")
        assertEquals("brain_error", await(run).outcome)
        assertEquals("ChatGPTの利用上限に達しました。簡単な操作だけできます", run.said.last())
        assertTrue(exec.executed.isEmpty())
    }

    /** An empty background display until an app is opened. */
    private class EmptyExec(val opened: ScreenSnapshot) : ScreenExecutor {
        val executed = mutableListOf<Action>()
        private var current = ScreenSnapshot("", null, 1000, 2000, emptyList())
        override suspend fun snapshot() = current
        override suspend fun execute(action: Action): ExecResult { executed += action; if (action is Action.LaunchApp) current = opened; return ExecResult(true) }
        override suspend fun screenshotPng(maxLongEdge: Int): ByteArray? = null
        override suspend fun capture(maxLongEdge: Int) = Shot(null, false, null)
        override val lastSettleMs: Long = 0
    }

    private class SeeingBrain : Brain {
        val packages = mutableListOf<String>()
        override suspend fun decide(request: BrainRequest): BrainResult {
            packages += request.screen.packageName
            return BrainResult(Action.Done("ok"), "", latencyMs = 1)
        }
    }

    @Test fun theNamedAppIsOpenedWhenNothingIsOpen() {
        val exec = EmptyExec(screen("端末情報", scrollable = false, pkg = "com.android.settings")); val brain = SeeingBrain()
        val run = orchestrator(exec, brain)
        run.orch.submit("設定で、このスマホの型番が分かる画面を出して")
        assertEquals("ok", await(run).outcome)
        assertEquals(listOf<Action>(Action.LaunchApp("com.android.settings")), exec.executed.filterIsInstance<Action.LaunchApp>())
        assertEquals(listOf("com.android.settings"), brain.packages)
    }

    private class InvalidBrain(val bad: Int, val then: Action) : Brain {
        val notes = mutableListOf<List<String>>()
        override suspend fun decide(request: BrainRequest): BrainResult {
            notes += request.historyNotes
            return BrainResult(if (notes.size <= bad) Action.Refuse("Unknown node id 66", invalid = true) else then, "", latencyMs = 1)
        }
    }

    @Test fun anAnswerThatCannotBeUsedIsSentBackToTheModel() {
        val exec = CamExec(screen("A", scrollable = false)); val brain = InvalidBrain(2, Action.Answer("ok"))
        val run = orchestrator(exec, brain)
        run.orch.submit("何か面白いことをして")
        assertEquals("ok", await(run).outcome)
        assertEquals(listOf("id 66 is not on this screen"), brain.notes[1])
        assertTrue(exec.executed.isEmpty())
    }

    @Test fun tooManyUnusableAnswersEndTheCommandWithoutReadingThemOut() {
        val brain = InvalidBrain(9, Action.Done("ok")); val run = orchestrator(CamExec(screen("A", scrollable = false)), brain)
        run.orch.submit("何か面白いことをして")
        val r = await(run)
        assertEquals("stuck", r.outcome); assertEquals(3, brain.notes.size)
        assertTrue("66" !in r.message && run.said.none { "66" in it })
    }

    @Test fun aRealRefusalStillEndsTheCommandAtOnce() {
        val brain = InvalidBrain(0, Action.Refuse("no")); val run = orchestrator(CamExec(screen("A", scrollable = false)), brain)
        run.orch.submit("何か面白いことをして")
        assertEquals("refused", await(run).outcome); assertEquals(1, brain.notes.size)
    }

    @Test fun aSecureScreenIsNotSentWithImagesOff() {
        val exec = CamExec(screen("A", scrollable = false), secure = true); val remote = EyeBrain(true)
        val run = orchestrator(exec, failover(remote), vision = false)
        run.orch.submit("何か面白いことをして")
        assertEquals("secure_screen", await(run).outcome)
        assertTrue(remote.got.isEmpty())
        assertEquals(0, exec.shots)
    }

    @Test fun withImagesOffNoModelGetsAPicture() {
        val exec = CamExec(screen("A", scrollable = false)); val remote = EyeBrain(true)
        val run = orchestrator(exec, failover(EyeBrain(false, up = false), remote), vision = false)
        run.orch.submit("何か面白いことをして")
        assertEquals("ok", await(run).outcome)
        assertEquals(listOf(-1), remote.got)
        assertEquals(0, exec.shots); assertEquals(1, exec.probes)
    }

    private val launchApps = listOf(AppEntry("設定", "com.android.settings"), AppEntry("YouTube", "com.google.android.youtube"),
        AppEntry("カレンダー", "com.example.cal.a"), AppEntry("カレンダー", "com.example.cal.b"), AppEntry("ゆめ銀行", "com.example.yume"))

    /** A brain that launches [named] first (with [followUps]), then does [then]; keeps the requests it saw. */
    private class LaunchBrain(val named: String, val then: Action = Action.Answer("ok"), val followUps: List<Action> = emptyList()) : Brain {
        val seen = mutableListOf<BrainRequest>()
        override suspend fun decide(request: BrainRequest): BrainResult {
            seen += request
            return if (seen.size == 1) BrainResult(Action.LaunchApp(named), "", latencyMs = 1, followUps = followUps) else BrainResult(then, "", latencyMs = 1)
        }
    }

    private fun launchRun(brain: Brain, command: String = "何か面白いことをして"): Pair<CamExec, Run> {
        val exec = CamExec(screen("A", scrollable = false))
        val run = orchestrator(exec, brain, apps = launchApps, policy = DefaultSafetyPolicy(launchApps))
        run.orch.submit(command)
        return exec to run
    }

    @Test fun aLabelInsteadOfAPackageOpensThatApp() {
        val (exec, run) = launchRun(LaunchBrain("設定"))
        assertEquals("ok", await(run).outcome)
        assertEquals(listOf<Action>(Action.LaunchApp("com.android.settings")), exec.executed)
    }

    @Test fun aLaunchThatFitsNoAppOrSeveralIsToldToTheModel() {
        for ((named, note) in listOf("com.guess.app" to "NOT OPENED: not installed", "カレンダー" to "NOT OPENED: 2 apps match")) {
            val brain = LaunchBrain(named, then = Action.Answer("ok"))
            val (exec, run) = launchRun(brain)
            assertEquals("ok", await(run).outcome)
            assertTrue(exec.executed.isEmpty())
            assertEquals(listOf<Action>(Action.LaunchApp(named)), brain.seen[1].history)
            assertEquals(listOf(note), brain.seen[1].historyNotes)
        }
    }

    @Test fun theSameUnknownPackageAgainStops() {
        val brain = LaunchBrain("com.guess.app", then = Action.LaunchApp("com.guess.app"))
        val (exec, run) = launchRun(brain)
        assertEquals("stuck", await(run).outcome)
        assertTrue(exec.executed.isEmpty())
        assertEquals(3, brain.seen.size); assertTrue(brain.seen[2].stuck) // once more, another way
    }

    @Test fun aBlockedAppIsBlockedHoweverTheModelNamesIt() {
        for (named in listOf("ゆめ銀行", "com.example.yume", "com.chase.sig.android")) {
            val (exec, run) = launchRun(LaunchBrain(named))
            assertEquals("blocked", await(run).outcome, named)
            assertTrue(exec.executed.isEmpty())
        }
    }

    @Test fun aLaunchLaterInThePlanIsResolvedToo() {
        val brain = LaunchBrain("com.android.settings", followUps = listOf(Action.LaunchApp("YouTube"), Action.LaunchApp("com.guess.app")))
        val (exec, run) = launchRun(brain)
        assertEquals("ok", await(run).outcome)
        assertEquals(listOf<Action>(Action.LaunchApp("com.android.settings"), Action.LaunchApp("com.google.android.youtube")), exec.executed)
        assertEquals("NOT OPENED: not installed", brain.seen[1].historyNotes.last())
    }
}
