package dev.contralto.app

import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.Bounds
import dev.contralto.core.ExecResult
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.ask.AskMessage
import dev.contralto.core.ask.AskModel
import dev.contralto.core.cache.FileRecipeCache
import dev.contralto.core.rules.RuleResolver
import dev.contralto.core.safety.DefaultSafetyPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Mail and calendar questions in the orchestrator: routing, off by default, and where mail text may and may not go. */
class AskWiringTest {
    private val mailPkg = "com.google.android.gm"
    private val question = "試食会のメール、誰から？"

    /** A phone whose mail app shows one row. */
    private class Exec(private val pkg: String) : ScreenExecutor {
        val executed = mutableListOf<Action>()
        @Volatile var front = "com.launcher"
        var rows = 1
        /** Leaving the mail app does not work. */
        @Volatile var stuck = false
        override suspend fun snapshot(): ScreenSnapshot {
            val b = Bounds(0, 200, 1000, 400)
            val nodes = if (front != pkg) listOf(UiNode(0, -1, text = "Home", bounds = Bounds(0, 0, 1000, 2000))) else listOf(
                UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000)),
                UiNode(1, 0, className = "android.widget.ListView", bounds = Bounds(0, 200, 1000, 1900), scrollable = true),
                UiNode(2, 1, className = "android.view.ViewGroup", bounds = b, clickable = true),
                UiNode(3, 2, text = "早川 理沙", resourceId = "$pkg:id/senders", bounds = b),
                UiNode(4, 2, text = "試食会のご案内", resourceId = "$pkg:id/subject", bounds = b),
                UiNode(5, 2, text = "ひみつの本文です", resourceId = "$pkg:id/snippet", bounds = b),
                UiNode(6, 2, text = "12月14日", resourceId = "$pkg:id/date", bounds = b),
            ) + if (rows < 2) emptyList() else Bounds(0, 400, 1000, 600).let { c ->
                listOf(
                    UiNode(7, 1, className = "android.view.ViewGroup", bounds = c, clickable = true),
                    UiNode(8, 7, text = "前田 純", resourceId = "$pkg:id/senders", bounds = c),
                    UiNode(9, 7, text = "試食会の写真の共有", resourceId = "$pkg:id/subject", bounds = c),
                    UiNode(10, 7, text = "12月13日", resourceId = "$pkg:id/date", bounds = c),
                )
            }
            return ScreenSnapshot(front, null, 1000, 2000, nodes)
        }
        override suspend fun execute(action: Action): ExecResult { executed += action; if (action is Action.LaunchApp && !stuck) front = action.packageName; if (action == Action.Home && !stuck) front = "com.launcher"; return ExecResult(true) }
        override suspend fun screenshotPng(maxLongEdge: Int): ByteArray? = null
        override suspend fun capture(maxLongEdge: Int) = Shot(null, false, null)
        override val lastSettleMs: Long = 0
    }

    private class Run(val orch: Orchestrator, val said: List<String>, val spoken: List<String>, val done: CompletableDeferred<CommandResult>, val metrics: File, val cache: File) {
        fun await() = runBlocking { withTimeout(30_000) { done.await() } }
    }

    private val apps = listOf(AppEntry("Gmail", mailPkg), AppEntry("LINE", "jp.naver.line.android"), AppEntry("設定", "com.android.settings"))

    private fun hook(on: Boolean = true, model: AskModel?) = MailCalendarAsk(
        { on }, { null }, { null }, { apps }, DefaultSafetyPolicy(), { model }, { null }, { LocalDateTime.parse("2026-12-16T09:30") },
    )

    private fun run(exec: ScreenExecutor, hook: AskHook?, brain: dev.contralto.core.Brain? = null): Run {
        val said = java.util.Collections.synchronizedList(mutableListOf<String>())
        val spoken = java.util.Collections.synchronizedList(mutableListOf<String>())
        val done = CompletableDeferred<CommandResult>()
        val dir = Files.createTempDirectory("contralto-ask").toFile()
        val o = Orchestrator(
            executor = exec, apps = { apps }, resolver = RuleResolver(), policy = DefaultSafetyPolicy(), cache = FileRecipeCache(File(dir, "r.json")),
            brainProvider = { brain }, confirmer = null, announcer = { said += it }, metrics = Metrics(File(dir, "m.jsonl")), visionEnabled = { false },
            multiStep = object : MultiStepCommands { override fun contains(command: String) = false; override fun add(command: String, endSignature: String?) {} },
            onFinish = { done.complete(it) }, speakOnly = { spoken += it }, ask = hook,
        )
        return Run(o, said, spoken, done, File(dir, "m.jsonl"), File(dir, "r.json"))
    }

    private class Script(vararg val replies: String) : AskModel {
        var calls = 0
        override suspend fun reply(messages: List<AskMessage>) = replies[calls++]
    }
    private fun answer(quote: String, say: String) = """{"tool":"answer","quote":"$quote","from":"早川 理沙","person":"","say":"$say"}"""
    private fun answering() = Script(answer("早川 理沙", "早川 理沙さんからです"))

    @Test fun mailTextIsSpokenAndGoesNowhereElse() {
        val e = Exec(mailPkg)
        val r = run(e, hook(model = answering()))
        r.orch.submit(question)
        val res = r.await()
        assertEquals("ok", res.outcome)
        assertEquals("ASK", res.tier)
        assertTrue("早川 理沙" in r.spoken.single())
        val elsewhere = (r.said + res.message).joinToString() + r.metrics.readText() + (if (r.cache.exists()) r.cache.readText() else "")
        for (x in listOf("早川", "試食会", "ひみつ")) assertFalse(x in elsewhere, "$x in $elsewhere")
        assertTrue(e.executed.none { it is Action.ClickNode }, "answered from the list")
    }

    @Test fun offOrMissingChangesNothing() {
        for (command in listOf(question, "戻って", "設定を開いて", "明日の予定は？")) {
            val results = listOf<AskHook?>(null, hook(on = false, model = answering())).map { h ->
                val e = Exec(mailPkg)
                val r = run(e, h)
                r.orch.submit(command)
                val res = r.await()
                listOf(res.outcome, res.tier, res.message, e.executed.toList(), r.said.toList(), r.spoken.toList())
            }
            assertEquals(results[0], results[1], command)
        }
    }

    /** Sorts every question as [kind]; the loop gets [replies]. */
    private class Sorting(private val kind: String?, vararg val replies: String) : AskModel, dev.contralto.core.ask.ChoiceModel {
        var sorted = 0; var calls = 0
        override suspend fun reply(messages: List<AskMessage>) = replies[calls++]
        override suspend fun choose(messages: List<AskMessage>, options: List<String>): String? { sorted++; return kind }
    }
    private class Brain(val exec: Exec) : dev.contralto.core.Brain {
        val seen = mutableListOf<String>()
        override suspend fun decide(request: dev.contralto.core.BrainRequest): dev.contralto.core.BrainResult { seen += exec.front; return dev.contralto.core.BrainResult(Action.Answer("通常の答え"), rawText = "", latencyMs = 1) }
    }
    private fun sorting(model: AskModel, on: Boolean = true) = MailCalendarAsk(
        { true }, { null }, { null }, { apps }, DefaultSafetyPolicy(), { model }, { null }, { LocalDateTime.parse("2026-12-16T09:30") }, sorts = { on },
    )
    private val unnamed = "試食会って何日だっけ"
    private val none = """{"tool":"not_found"}"""

    @Test fun aQuestionWithoutASourceIsSortedAndAnsweredFromTheList() {
        val m = Sorting("OWN_MAIL_OR_CALENDAR", *Array(2) { answer("12月14日", "試食会は12月14日です") })
        val e = Exec(mailPkg); val b = Brain(e)
        val r = run(e, sorting(m), b)
        r.orch.submit(unnamed)
        assertEquals("ok", r.await().outcome)
        assertEquals(1, m.sorted)
        assertTrue("試食会" in r.spoken.single())
        assertEquals(emptyList(), b.seen)
    }

    @Test fun sortedElsewhereOrSwitchedOffNothingOfTheMailIsTouched() {
        for ((m, on) in listOf(Sorting("PUBLIC") to true, Sorting(null) to true, Sorting("OWN_MAIL_OR_CALENDAR") to false)) {
            val e = Exec(mailPkg); val b = Brain(e)
            val r = run(e, sorting(m, on), b)
            r.orch.submit(unnamed)
            r.await()
            assertEquals(if (on) 1 else 0, m.sorted)
            assertFalse(e.executed.any { it == Action.LaunchApp(mailPkg) })
            assertTrue(b.seen.isNotEmpty())
        }
    }

    @Test fun nothingInTheMailHandsTheQuestionToTheUsualPathOnTheScreenItCameFrom() {
        for (start in listOf("com.launcher", "com.android.settings")) {
            val e = Exec(mailPkg).apply { front = start }; val b = Brain(e)
            val r = run(e, sorting(Sorting("OWN_MAIL_OR_CALENDAR", none, none)), b)
            r.orch.submit(unnamed)
            r.await()
            assertTrue(b.seen.isNotEmpty() && b.seen.all { it == start }, "$start ${b.seen}")
            assertTrue(e.executed.none { it is Action.ClickNode })
            assertFalse(r.spoken.any { "見つかりませんでした" in it })
        }
    }

    @Test fun withoutAWayBackTheBrainNeverSeesTheMailApp() {
        val e = Exec(mailPkg); val b = Brain(e)
        val m = Sorting("OWN_MAIL_OR_CALENDAR", none, none)
        val model = object : AskModel, dev.contralto.core.ask.ChoiceModel by m { override suspend fun reply(messages: List<AskMessage>): String { e.stuck = true; return m.reply(messages) } }
        val r = run(e, sorting(model), b)
        r.orch.submit(unnamed)
        r.await()
        assertEquals(emptyList(), b.seen)
        assertTrue("見つかりませんでした" in r.spoken.single(), r.spoken.toString())
    }

    @Test fun onlyQuestionsAboutContentAreTaken() {
        val h = hook(model = null)
        val ja = dev.contralto.core.i18n.Lang.JA
        assertTrue(h.takes(question, ja))
        assertTrue(h.takes("Gmailに来た試食会のメール、いつ？", ja))
        for (c in listOf("LINEで田中さんからメール来てる？", "設定を開いて", "打ち合わせいつ？カレンダーに入れて", "メールに返信して", "Gmailを開いて")) assertFalse(h.takes(c, ja), c)
        assertFalse(hook(on = false, model = null).takes(question, ja))
    }

    @Test fun withoutARemoteServerItSaysSoAndOpensNothing() {
        val e = Exec(mailPkg)
        val r = run(e, hook(model = null))
        r.orch.submit(question)
        assertEquals("ask_failed", r.await().outcome)
        assertTrue("AIサーバー" in r.spoken.single())
        assertEquals(emptyList(), e.executed)
    }

    /** Nothing but the mail screen is in the app while the owner is asked; then another app is in front. */
    @Test fun anotherAppWhileTheOwnerIsAskedEndsIt() {
        val e = Exec(mailPkg)
        var asks = 0
        val access = object : AskAccess {
            override suspend fun snapshot() = e.snapshot()
            override suspend fun execute(action: Action) = e.execute(action).ok
            override suspend fun exact(action: Action, target: dev.contralto.core.ask.Target) = e.exact(action, target)
            override suspend fun exactScroll(area: dev.contralto.core.ask.Target, down: Boolean) = e.exactScroll(area, down)
            override suspend fun probeSecure() = false
            override suspend fun confirm(question: String): Boolean { asks++; assertTrue("写真の共有" in question); e.front = "com.other"; return true }
            override fun checkStop() {}
            override fun progress(text: String) {}
        }
        val model = Script("""{"tool":"tap","id":7}""", none)
        e.rows = 2
        val h = MailCalendarAsk({ true }, { null }, { null }, { apps }, DefaultSafetyPolicy(), { model }, { null }, { LocalDateTime.parse("2026-12-16T09:30") })
        val r = runBlocking { h.answer(question, dev.contralto.core.i18n.Lang.JA, access) }
        assertEquals(1, asks)
        assertEquals(1, model.calls, "the server is not asked again")
        assertTrue("画面が変わった" in r.speech, r.speech)
    }

    @Test fun executorsWithoutExactActionsDoNothing() = runBlocking {
        val e = Exec(mailPkg)
        val t = dev.contralto.core.ask.Target(2, "android.view.ViewGroup", null, emptyList())
        assertFalse(e.exact(Action.ClickNode(2), t))
        assertEquals(dev.contralto.core.ask.Scrolled.FAILED, e.exactScroll(t, true))
        assertEquals(emptyList(), e.executed)
        // Another row in the recycled view, another view id, another class: not the one that was read.
        val row = dev.contralto.core.ask.Target(2, "c", "id", listOf("早川", "試食会"))
        assertTrue(row.matches("c", "id", listOf("早川", "試食会")))
        for (x in listOf(Triple("c", "id", listOf("前田", "試食会")), Triple("c", "other", listOf("早川", "試食会")), Triple("d", "id", listOf("早川", "試食会")))) assertFalse(row.matches(x.first, x.second, x.third))
    }

    @Test fun stopAndAnotherAppEndTheWaitForTheServer() {
        for (byStop in listOf(true, false)) {
            val waiting = CompletableDeferred<Unit>()
            val dropped = CompletableDeferred<Unit>()
            val e = Exec(mailPkg)
            val r = run(e, hook(model = { waiting.complete(Unit); try { awaitCancellation() } catch (x: CancellationException) { dropped.complete(Unit); throw x } }))
            r.orch.submit(question)
            runBlocking { withTimeout(5_000) { waiting.await() } }
            if (byStop) r.orch.stop() else e.front = "com.other"
            val res = r.await()
            runBlocking { withTimeout(2_000) { dropped.await() } }
            assertEquals(if (byStop) "stopped" else "ask_failed", res.outcome)
            assertEquals(listOf<Action>(Action.LaunchApp(mailPkg)), e.executed.take(1))
            assertTrue(e.executed.none { it is Action.ClickNode || it is Action.TypeText })
            if (byStop) assertEquals(emptyList(), r.spoken) else assertTrue("画面が変わった" in r.spoken.single())
        }
    }
}
