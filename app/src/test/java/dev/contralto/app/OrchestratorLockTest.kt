package dev.contralto.app

import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.Bounds
import dev.contralto.core.Brain
import dev.contralto.core.BrainRequest
import dev.contralto.core.BrainResult
import dev.contralto.core.ExecResult
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.cache.FileRecipeCache
import dev.contralto.core.i18n.Lang
import dev.contralto.core.i18n.LangDetect
import dev.contralto.core.i18n.Messages
import dev.contralto.core.mode.DeviceStatus
import dev.contralto.core.rules.RuleResolver
import dev.contralto.core.safety.DefaultSafetyPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Locked phone / screen off: only answers run; screen commands are held for the unlock (never run behind the keyguard). */
class OrchestratorLockTest {
    private val screen = ScreenSnapshot("com.android.systemui", null, 1000, 2000,
        listOf(UiNode(0, -1, className = "android.widget.FrameLayout", bounds = Bounds(0, 0, 1000, 2000))))

    private class Exec(val s: ScreenSnapshot, val block: CountDownLatch? = null) : ScreenExecutor {
        val executed = CopyOnWriteArrayList<Action>()
        val snapshots = AtomicInteger()
        override suspend fun snapshot(): ScreenSnapshot { snapshots.incrementAndGet(); return s }
        override suspend fun execute(action: Action): ExecResult {
            executed += action
            // A blocking call that ignores cancellation (as a stuck binder / shell call would).
            block?.await(30, TimeUnit.SECONDS)
            return ExecResult(true)
        }
        override suspend fun screenshotPng(maxLongEdge: Int): ByteArray? = null
        override suspend fun capture(maxLongEdge: Int) = Shot(null, false, null)
        override val lastSettleMs: Long = 0
    }

    private class NoBrain : Brain {
        val calls = AtomicInteger()
        override suspend fun decide(request: BrainRequest): BrainResult { calls.incrementAndGet(); throw dev.contralto.core.brain.BrainException("refused") }
    }

    private val installed = listOf(AppEntry("YouTube", "com.google.android.youtube"), AppEntry("Chrome", "com.android.chrome"),
        AppEntry("Settings", "com.android.settings"))

    private class Rig(val o: Orchestrator, val exec: Exec, val said: MutableList<String>, val results: MutableList<CommandResult>,
                      val brain: NoBrain, val awake: AtomicInteger, val metricsFile: File) {
        var locked = true
        var now = 0L
        /** Waits for the [n]-th finished command. */
        fun result(n: Int): CommandResult = runBlocking {
            withTimeout(10_000) { while (results.size < n) kotlinx.coroutines.delay(10) }
            results[n - 1]
        }
    }

    private val asked = CopyOnWriteArrayList<dev.contralto.core.ask.NoticeAsk>()

    private fun rig(preferred: Lang = Lang.JA, block: CountDownLatch? = null, stallMs: Long = Orchestrator.STALL_MS): Rig {
        val said = CopyOnWriteArrayList<String>()
        val results = CopyOnWriteArrayList<CommandResult>()
        val exec = Exec(screen, block)
        val brain = NoBrain()
        val awake = AtomicInteger()
        val langOf: (String) -> Lang = { LangDetect.decide(it, preferred) }
        val file = File(Files.createTempDirectory("contralto-lock").toFile(), "m.jsonl")
        lateinit var r: Rig
        val o = Orchestrator(
            executor = exec, apps = { installed },
            resolver = RuleResolver(langOf), policy = DefaultSafetyPolicy(), cache = FileRecipeCache(null),
            brainProvider = { brain }, confirmer = null, announcer = { said += it },
            metrics = Metrics(file), visionEnabled = { false },
            multiStep = object : MultiStepCommands {
                override fun contains(command: String) = false
                override fun add(command: String, endSignature: String?) {}
            },
            onFinish = { results += it }, langOf = langOf,
            deviceStatus = { q -> if (q == DeviceStatus.Query.TIME) DeviceStatus.timeAnswer(9, 5, CommandLang.current) else null },
            notices = { q, _ -> asked += q; true },
            screenLocked = { r.locked }, clockMs = { r.now },
            keepAwake = { on -> if (on) awake.incrementAndGet() else awake.decrementAndGet() },
            stallMs = stallMs,
        )
        r = Rig(o, exec, said, results, brain, awake, file)
        return r
    }

    @Test fun aScreenCommandIsRefusedWhileLockedAndNothingIsDone() {
        val r = rig()
        r.o.submit("YouTubeを開いて")
        val res = r.result(1)
        assertEquals("locked", res.outcome)
        assertEquals("ロックを解除してください。解除したら続けます", res.message)
        assertEquals(listOf("ロックを解除してください。解除したら続けます"), r.said.toList())
        assertTrue(r.exec.executed.isEmpty(), "nothing on screen")
        assertEquals(0, r.exec.snapshots.get(), "the screen is not even read")
        assertEquals(0, r.brain.calls.get())
        assertTrue(r.o.hasPending())
    }

    @Test fun theLockedMessageFollowsTheCommandLanguage() {
        val e = rig(Lang.EN)
        e.o.submit("open YouTube")
        assertEquals("Please unlock your phone. I'll continue after you unlock it.", e.result(1).message)
        assertEquals("locked", e.result(1).outcome)
        val z = rig(Lang.ZH)
        z.o.submit("打开YouTube")
        assertEquals("请解锁手机，解锁后我会继续。", z.result(1).message)
        assertTrue(z.exec.executed.isEmpty())
    }

    @Test fun brainAndMultiStepCommandsAreRefusedToo() {
        val r = rig()
        r.o.submit("画面に何が映ってる？")
        assertEquals("locked", r.result(1).outcome)
        r.o.submit("設定でWi-Fiを開いて")
        assertEquals("locked", r.result(2).outcome)
        assertEquals(0, r.brain.calls.get())
        assertTrue(r.exec.executed.isEmpty())
    }

    @Test fun answersStillWorkWhileLocked() {
        val r = rig()
        r.o.submit("今何時？")
        val t = r.result(1)
        assertEquals("answer", t.outcome)
        assertEquals(DeviceStatus.timeAnswer(9, 5, Lang.JA), t.message)
        r.o.submit("12かける3は？")
        val a = r.result(2)
        assertEquals("answer", a.outcome)
        assertTrue(r.said.contains(a.message), r.said.toString())
        assertTrue(r.exec.executed.isEmpty())
        assertTrue(!r.o.hasPending())
    }

    @Test fun notificationsAreReadApartFromEverythingElse() {
        val r = rig()
        for ((i, locked) in listOf(true, false).withIndex()) {
            r.locked = locked
            r.o.submit("通知読んで")
            val a = r.result(i + 1)
            assertEquals("answer", a.outcome)
            assertEquals(Messages.of(Lang.JA).done, a.message)
        }
        assertEquals(2, asked.size)
        assertTrue(r.said.isEmpty(), "what is read never passes through the command's own messages: ${r.said}")
        assertEquals(0, r.brain.calls.get())
        assertEquals(0, r.exec.snapshots.get())
        assertTrue(r.exec.executed.isEmpty())
    }

    @Test fun theHeldCommandRunsAfterTheUnlock() {
        val r = rig()
        r.o.submit("YouTubeを開いて")
        assertEquals("locked", r.result(1).outcome)
        // An answer in between keeps it waiting.
        r.o.submit("今何時？")
        assertEquals("answer", r.result(2).outcome)
        r.now += 30_000
        r.locked = false
        assertNotNull(r.o.resumeAfterUnlock())
        val res = r.result(3)
        assertEquals("ok", res.outcome)
        assertEquals(listOf<Action>(Action.LaunchApp("com.google.android.youtube")), r.exec.executed.toList())
        assertNull(r.o.resumeAfterUnlock(), "run once")
    }

    @Test fun anUnlockSignalWhileStillLockedKeepsTheCommandWaiting() {
        val r = rig()
        r.o.submit("YouTubeを開いて")
        r.result(1)
        assertNull(r.o.resumeAfterUnlock(), "the keyguard still reads as locked")
        Thread.sleep(100)
        assertEquals(1, r.results.size, "not refused a second time")
        assertTrue(r.o.hasPending())
        r.locked = false
        assertNotNull(r.o.resumeAfterUnlock())
        assertEquals("ok", r.result(2).outcome)
    }

    @Test fun aHeldCommandOlderThanAMinuteIsDroppedSilently() {
        val r = rig()
        r.o.submit("YouTubeを開いて")
        r.result(1)
        val saidBefore = r.said.size
        r.now += 61_000
        r.locked = false
        assertNull(r.o.resumeAfterUnlock())
        Thread.sleep(100)
        assertEquals(1, r.results.size)
        assertEquals(saidBefore, r.said.size, "nothing said")
        assertTrue(r.exec.executed.isEmpty())
    }

    @Test fun onlyTheNewestHeldCommandRuns() {
        val r = rig()
        r.o.submit("YouTubeを開いて")
        r.result(1)
        r.o.submit("Chromeを開いて")
        r.result(2)
        r.locked = false
        r.o.resumeAfterUnlock()
        assertEquals("ok", r.result(3).outcome)
        assertEquals(listOf<Action>(Action.LaunchApp("com.android.chrome")), r.exec.executed.toList())
    }

    @Test fun stopDropsTheHeldCommand() {
        val r = rig()
        r.o.submit("YouTubeを開いて")
        r.result(1)
        r.o.stop()
        r.locked = false
        assertNull(r.o.resumeAfterUnlock())
    }

    @Test fun unlockedCommandsRunAsBefore() {
        val r = rig()
        r.locked = false
        r.o.submit("YouTubeを開いて")
        assertEquals("ok", r.result(1).outcome)
        assertEquals(listOf<Action>(Action.LaunchApp("com.google.android.youtube")), r.exec.executed.toList())
    }

    @Test fun aStuckCommandStillEndsWithAMetricAndASpokenResult() {
        val latch = CountDownLatch(1)
        try {
            val r = rig(block = latch, stallMs = 300)
            r.locked = false
            val t0 = System.nanoTime()
            r.o.submit("YouTubeを開いて")
            val res = r.result(1)
            assertEquals("timeout", res.outcome)
            assertEquals(Messages.Ja.timedOut, res.message)
            assertTrue(r.said.contains(Messages.Ja.timedOut), r.said.toString())
            assertTrue((System.nanoTime() - t0) / 1_000_000 < 8_000, "ended by the watchdog, not by the blocking call")
            // The command metric was written (counts only).
            val lines = runBlocking { withTimeout(5_000) { var l = emptyList<String>(); while (l.none { it.contains("\"kind\":\"command\"") }) { kotlinx.coroutines.delay(20); l = if (r.metricsFile.exists()) r.metricsFile.readLines() else emptyList() }; l } }
            assertTrue(lines.any { it.contains("\"kind\":\"command\"") && it.contains("\"outcome\":\"timeout\"") }, lines.toString())
            // The next command is not held up by the abandoned one.
            latch.countDown()
            r.o.submit("今何時？")
            assertEquals("answer", r.result(2).outcome)
        } finally { latch.countDown() }
    }

    @Test fun theWakeLockIsHeldOnlyWhileACommandRuns() {
        val r = rig()
        r.locked = false
        r.o.submit("YouTubeを開いて")
        r.result(1)
        r.o.submit("今何時？")
        r.result(2)
        runBlocking { withTimeout(5_000) { while (r.awake.get() != 0) kotlinx.coroutines.delay(10) } }
        assertEquals(0, r.awake.get())
    }

    @Test fun aFailureNothingWasSaidAboutIsSpoken() {
        // The brain refuses → "brain_error" is said already; an unheard (blank) command is said at its end.
        val r = rig()
        r.locked = false
        r.o.submit("コントラルト")
        val res = r.result(1)
        assertEquals("refused", res.outcome)
        assertTrue(r.said.contains(res.message), r.said.toString())
    }
}
