package dev.contralto.core.brain

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.Brain
import dev.contralto.core.BrainRequest
import dev.contralto.core.BrainResult
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OnDeviceBrainManagerTest {
    private val gb = 1024L * 1024 * 1024
    private var now = 1_000_000L
    private var avail = 6 * gb
    private var lowMemory = false
    private var psi: Double? = null
    private var thermal = 0
    private var enabled = true
    private val events = mutableListOf<String>()
    private val states = mutableListOf<OnDeviceState>()
    private var loadStarts = 0

    /** A llama-server that becomes healthy [readyAfterPolls] polls after start. */
    private inner class Host : LlamaServerHost {
        var starts = 0; var stops = mutableListOf<Int>(); var warmUps = 0
        var nextPid = 100
        var running: Int? = null
        var readyAfterPolls = 2
        var polls = 0
        var externalUp = false
        var startFails = false
        var warmOk = true
        var exitsDuringLoad = false
        var shell = true
        /** What findRunning reports (a server of Contralto's found by its command line). */
        var found: Int? = null
        var finds = 0
        override suspend fun shellReady() = shell
        override suspend fun findRunning(marker: String): Int? { finds++; return found }
        override suspend fun start(command: String): Int? {
            starts++
            if (startFails) return null
            polls = 0
            return nextPid++.also { running = it }
        }
        override suspend fun isAlive(pid: Int) = running == pid
        override suspend fun isOurs(pid: Int, marker: String) = running == pid && marker == "/x/bin/llama-server"
        override suspend fun stop(pid: Int) { stops += pid; if (running == pid) running = null }
        override suspend fun healthy(): Boolean {
            if (externalUp) return true
            if (running == null) return false
            if (exitsDuringLoad) { running = null; return false }
            return ++polls > readyAfterPolls
        }
        override suspend fun warmUp(): Boolean { warmUps++; return warmOk }
    }

    private val host = Host()
    private val pids = MemoryPidStore()

    private fun manager(sleep: suspend (Long) -> Unit = { now += it }) = OnDeviceBrainManager(
        host = host,
        settings = { OnDeviceBrainManager.Settings(enabled, "cmd", marker = "/x/bin/llama-server") },
        memory = { MemorySample(avail, 12 * gb, lowMemory, 1 * gb, psi) },
        thermal = { thermal },
        pids = pids,
        clock = { now },
        sleep = sleep,
        onLoadStart = { loadStarts++ },
        onEvent = { e, r -> events += if (r == null) e else "$e:$r" },
        onState = { states += it.state },
    )

    @Test fun offDoesNothing() = runTest {
        enabled = false
        val m = manager()
        assertFalse(m.load())
        assertEquals(OnDeviceState.OFF, m.status.state)
        assertEquals(0, host.starts)
    }

    @Test fun coldStartWaitsForHealthWarmsUpAndSaysSoOnce() = runTest {
        val m = manager()
        assertTrue(m.load())
        assertEquals(OnDeviceState.READY, m.status.state)
        assertEquals(1, host.starts); assertEquals(1, host.warmUps); assertEquals(1, loadStarts)
        assertEquals(100, pids.load())
        assertEquals(listOf(OnDeviceState.LOADING, OnDeviceState.READY), states)
        assertTrue(m.load()) // already up: no second start, no second note
        assertEquals(1, host.starts); assertEquals(1, loadStarts)
        assertEquals(listOf("start", "ready"), events)
    }

    @Test fun oneInstanceForConcurrentRequests() = runTest {
        val m = manager(sleep = { now += it; yield() })
        val a = async { m.load() }
        val b = async { m.load() }
        assertTrue(a.await()); assertTrue(b.await())
        assertEquals(1, host.starts)
    }

    @Test fun memoryFloorBeforeLoadAndRunningFloorWhileLoaded() = runTest {
        val m = manager()
        avail = 3 * gb // below the 3500 MB load floor
        assertEquals(MemoryGuard.Verdict(false, "low_avail"), m.gate())
        assertFalse(m.load())
        assertEquals(OnDeviceState.SKIPPED_MEMORY, m.status.state)
        assertEquals(0, host.starts)
        avail = 6 * gb
        assertTrue(m.gate().ok)
        assertEquals(OnDeviceState.STOPPED, m.status.state)
        assertTrue(m.load())
        avail = 2 * gb // the model took its share: still fine while loaded (running floor 1.5 GB)
        assertTrue(m.gate().ok)
        m.tick(); assertTrue(m.isLoaded)
        avail = 1 * gb // LMK risk: unload at once
        assertFalse(m.gate().ok)
        m.tick()
        assertFalse(m.isLoaded)
        assertEquals(listOf(100), host.stops)
        assertEquals(OnDeviceState.SKIPPED_MEMORY, m.status.state)
        assertTrue("unload:memory" in events)
    }

    @Test fun lowMemoryFlagAndPsiAlsoGate() = runTest {
        val m = manager()
        lowMemory = true
        assertEquals("low_memory", m.gate().reason)
        lowMemory = false; psi = 25.0
        assertEquals("psi", m.gate().reason)
        psi = 1.0
        assertTrue(m.gate().ok)
    }

    @Test fun thermalSevereSkipsAndUnloads() = runTest {
        val m = manager()
        thermal = 3
        assertEquals(MemoryGuard.Verdict(false, "thermal"), m.gate())
        assertFalse(m.load())
        assertEquals(OnDeviceState.SKIPPED_THERMAL, m.status.state)
        thermal = 2
        assertTrue(m.load())
        thermal = 4
        m.tick()
        assertFalse(m.isLoaded)
        assertEquals(OnDeviceState.SKIPPED_THERMAL, m.status.state)
        assertTrue("unload:thermal" in events)
    }

    @Test fun idleUnloadAfterThreeMinutes() = runTest {
        val m = manager()
        assertTrue(m.load())
        now += 170_000; m.tick(); assertTrue(m.isLoaded)
        m.touch()
        now += 179_000; m.tick(); assertTrue(m.isLoaded)
        now += 2_000; m.tick()
        assertFalse(m.isLoaded)
        assertEquals(OnDeviceState.STOPPED, m.status.state)
        assertNull(pids.load())
        assertTrue("unload:idle" in events)
    }

    @Test fun trimMemoryUnloadsOnlyForPressure() = runTest {
        val m = manager()
        assertTrue(m.load())
        assertFalse(m.onTrimMemory(IdleUnloader.TRIM_MEMORY_UI_HIDDEN))
        assertTrue(m.isLoaded)
        assertTrue(m.onTrimMemory(IdleUnloader.TRIM_MEMORY_RUNNING_CRITICAL))
        assertFalse(m.isLoaded)
        assertEquals(listOf(100), host.stops)
    }

    @Test fun trimMemoryAbortsALoadInProgress() = runTest {
        lateinit var m: OnDeviceBrainManager
        host.readyAfterPolls = 100
        m = manager(sleep = { now += it; m.onTrimMemory(IdleUnloader.TRIM_MEMORY_RUNNING_LOW) })
        assertFalse(m.load())
        assertEquals(listOf(100), host.stops)
        assertFalse(m.isLoaded)
        assertEquals(OnDeviceStatus(OnDeviceState.STOPPED, "trim"), m.status)
    }

    @Test fun crashIsNoticedAndRestartWaitsForBackoff() = runTest {
        val m = manager()
        assertTrue(m.load())
        host.running = null // the server died
        m.tick()
        assertFalse(m.isLoaded)
        assertEquals(OnDeviceState.FAILED, m.status.state)
        assertEquals("crash", m.status.reason)
        assertTrue("crash" in events)
        // Within the backoff (10 s) the next request does not restart it.
        now += 5_000
        assertFalse(m.load())
        assertEquals("backoff", m.status.reason)
        assertEquals(1, host.starts)
        now += 6_000
        assertTrue(m.load())
        assertEquals(2, host.starts)
    }

    @Test fun aFailedRequestOnADeadServerCountsAsACrash() = runTest {
        val m = manager()
        assertTrue(m.load())
        m.onRequestResult(false) // server still alive: nothing
        assertTrue(m.isLoaded)
        host.running = null
        m.onRequestResult(false)
        assertFalse(m.isLoaded)
        assertEquals("crash", m.status.reason)
    }

    @Test fun backoffDoublesAndASuccessfulRequestResetsIt() = runTest {
        assertEquals(listOf(10_000L, 20_000L, 40_000L, 80_000L, 160_000L, 300_000L, 300_000L), (1..7).map { OnDeviceBrainManager.backoffMs(it) })
        val m = manager()
        host.startFails = true
        assertFalse(m.load()); assertEquals("start", m.status.reason)
        now += 10_000
        assertFalse(m.load()) // 2nd failure: 20 s
        now += 15_000
        assertFalse(m.load()); assertEquals("backoff", m.status.reason)
        assertEquals(2, host.starts)
        now += 6_000
        host.startFails = false
        assertTrue(m.load())
        m.onRequestResult(true)
        host.running = null; m.tick() // a crash after a success starts over at 10 s
        now += 10_000
        assertTrue(m.load())
    }

    @Test fun loadTimeoutAndEarlyExitAndWarmUpFailureStopTheServer() = runTest {
        host.readyAfterPolls = 1_000
        val m = manager()
        assertFalse(m.load())
        assertEquals("timeout", m.status.reason)
        assertEquals(listOf(100), host.stops)
        assertNull(pids.load())

        now += 60_000
        host.readyAfterPolls = 0; host.exitsDuringLoad = true
        assertFalse(m.load())
        assertEquals("exited", m.status.reason)

        now += 60_000
        host.exitsDuringLoad = false; host.warmOk = false
        assertFalse(m.load())
        assertEquals("warmup", m.status.reason)
        assertTrue(host.stops.contains(102))
    }

    @Test fun aServerSomeoneElseRunsIsUsedButNeverStopped() = runTest {
        host.externalUp = true
        val m = manager()
        assertTrue(m.load())
        assertEquals(OnDeviceStatus(OnDeviceState.READY, "external"), m.status)
        assertEquals(0, host.starts); assertEquals(0, loadStarts)
        now += 600_000; m.tick()
        m.unload()
        assertTrue(host.stops.isEmpty())
    }

    @Test fun contraltosServerFromBeforeARestartIsAdoptedAndStoppedLater() = runTest {
        host.running = 42; pids.save(42); host.readyAfterPolls = -1
        val m = manager()
        assertTrue(m.load())
        assertEquals(0, host.starts)
        assertTrue("adopt" in events)
        m.unload()
        assertEquals(listOf(42), host.stops)
    }

    @Test fun aSurvivingServerFoundByItsCommandLineIsAdoptedNotStartedAgain() = runTest {
        // The server outlived a Shizuku restart but its pid was lost: it answers on the port and is found as ours.
        host.running = 77; host.externalUp = true; host.found = 77
        val m = manager()
        assertTrue(m.load())
        assertEquals(0, host.starts); assertEquals(0, loadStarts)
        assertTrue(m.ownsServer)
        assertTrue("adopt:found" in events)
        assertEquals(77, pids.load())
        m.unload()
        assertEquals(listOf(77), host.stops)
    }

    @Test fun withTheShellDownASavedPidAndAHealthyPortAreAdoptedAndCheckedLater() = runTest {
        host.running = 42; pids.save(42); host.externalUp = true; host.shell = false
        val m = manager()
        assertTrue(m.load())
        assertEquals(0, host.starts)
        assertTrue("adopt:unverified" in events)
        assertEquals(0, host.finds)
        m.tick() // shell still down: nothing known, nothing changes
        assertTrue(m.ownsServer)
        host.shell = true
        m.tick() // back: alive and ours, kept
        assertTrue(m.ownsServer)
        m.unload()
        assertEquals(listOf(42), host.stops)
    }

    @Test fun anUnverifiedAdoptionThatIsNotOursIsNeverStopped() = runTest {
        host.running = 42; pids.save(42); host.externalUp = true; host.shell = false
        // pid 42 is alive but not a llama-server of Contralto's (the saved pid was reused).
        val notOurs = object : LlamaServerHost by host {
            override suspend fun isOurs(pid: Int, marker: String) = false
        }
        val m = OnDeviceBrainManager(
            host = notOurs, settings = { OnDeviceBrainManager.Settings(true, "cmd", marker = "/x/bin/llama-server") },
            memory = { MemorySample(avail, 12 * gb, false, 1 * gb, null) }, thermal = { 0 }, pids = pids, clock = { now },
            onEvent = { e, r -> events += if (r == null) e else "$e:$r" },
        )
        assertTrue(m.load())
        host.shell = true
        m.tick()
        assertFalse(m.ownsServer); assertTrue(m.isLoaded)
        assertTrue("adopt:not_ours" in events)
        assertNull(pids.load())
        m.unload()
        assertTrue(host.stops.isEmpty())
    }

    @Test fun aHealthyPortWithNoServerOfOursFoundIsExternal() = runTest {
        host.externalUp = true
        val m = manager()
        assertTrue(m.load())
        assertEquals(1, host.finds)
        assertEquals(OnDeviceStatus(OnDeviceState.READY, "external"), m.status)
        assertFalse(m.ownsServer)
    }

    @Test fun theLaunchIsDetachedAndTakesTheCommandAsAnArgument() {
        val cmd = "cd '/x' && exec '/x/bin/llama-server' --port 18095"
        val argv = LlamaServerCommand.launchArgv(cmd)
        assertEquals(listOf("sh", "-c"), argv.take(2))
        assertEquals(cmd, argv.last()) // never spliced into the script
        val script = argv[2]
        assertTrue("setsid" in script && "nohup" in script)
        assertTrue("</dev/null >/dev/null 2>&1 &" in script)
        assertTrue(script.endsWith("echo \$!"))
    }

    @Test fun serverCmdlineNeedsTheMarkerAndTheManagedPort() {
        val nul = '\u0000'
        val c = listOf("/x/bin/llama-server", "-m", "/m.gguf", "--host", "127.0.0.1", "--port", "18095", "").joinToString("$nul")
        assertTrue(LlamaServerCommand.isServerCmdline(c, "/x/bin/llama-server", 18095))
        assertFalse(LlamaServerCommand.isServerCmdline(c, "/x/bin/llama-server", 18096))
        assertFalse(LlamaServerCommand.isServerCmdline(c, "/y/llama-server", 18095))
        assertFalse(LlamaServerCommand.isServerCmdline(c, "", 18095))
        // pgrep's own command line ("pgrep -f port 18095") is not a server
        assertFalse(LlamaServerCommand.isServerCmdline("pgrep${nul}-f${nul}port 18095", "llama-server", 18095))
    }

    @Test fun disableStopsContraltosServer() = runTest {
        val m = manager()
        assertTrue(m.load())
        enabled = false
        m.disable()
        assertEquals(listOf(100), host.stops)
        assertEquals(OnDeviceState.OFF, m.status.state)
    }

    @Test fun defaultLoadFloorIs3500MbAndRunningFloorStays() {
        assertEquals(3500L * 1024 * 1024, OnDeviceBrainManager.DEFAULT_LOAD_FLOOR_BYTES)
        assertEquals(1536L * 1024 * 1024, OnDeviceBrainManager.DEFAULT_RUN_FLOOR_BYTES)
    }

    @Test fun shizukuDownIsNotACrashAndNotABackoff() = runTest {
        val m = manager()
        host.shell = false
        assertFalse(m.load())
        assertEquals(OnDeviceStatus(OnDeviceState.FAILED, "shizuku"), m.status)
        assertEquals(0, host.starts)
        host.shell = true
        assertTrue(m.load()) // binder back: starts at once, no backoff
        // The binder dies while the server runs: no crash assumed, nothing forgotten, unload waits for the shell.
        host.shell = false
        m.tick(); m.onRequestResult(false)
        assertTrue(m.isLoaded)
        assertEquals(100, pids.load())
        now += 600_000; m.unload()
        assertTrue(m.isLoaded); assertTrue(host.stops.isEmpty())
        assertTrue("unload_deferred:unload" in events)
        host.shell = true
        m.tick() // idle for long: stopped now
        assertFalse(m.isLoaded)
        assertEquals(listOf(100), host.stops)
    }

    // --- with FailoverBrain: remote first, on-device on demand, remote preferred again ---

    private val req = BrainRequest(
        "x", ScreenSnapshot("p", null, 100, 100, listOf(UiNode(0, -1, bounds = Bounds(0, 0, 100, 100)))), null, emptyList(),
    )

    private class Fake(val tag: String, var up: Boolean = true) : Brain {
        var calls = 0
        override suspend fun decide(request: BrainRequest): BrainResult {
            calls++
            if (!up) throw BrainException("$tag down")
            return BrainResult(Action.Done(tag), tag, latencyMs = 1)
        }
    }

    @Test fun remoteDeadStartsOnDeviceThenRecoveredRemoteIsPreferred() = runTest {
        val m = manager()
        val remote = Fake("remote"); val local = Fake("local")
        val skips = mutableListOf<String>()
        val urls = FallbackOrder.endpoints(listOf("http://100.64.0.10:8091/v1"), "http://127.0.0.1:18095/v1#sico-gui-4b")
        assertEquals(listOf("http://100.64.0.10:8091/v1", "http://127.0.0.1:18095/v1#sico-gui-4b"), urls)
        val f = FailoverBrain(
            listOf(
                FailoverBrain.Endpoint(urls[0], remote),
                FailoverBrain.Endpoint(urls[1], OnDeviceBrain(local, m, m::touch), onDevice = true, gate = m::gate),
            ),
            clock = { now }, onSkip = { _, r -> skips += r },
        )
        // Remote up: on-device never started, its gate never asked (no skip note even with little memory).
        avail = 3 * gb
        assertEquals("remote", f.decide(req).rawText)
        assertEquals(0, host.starts); assertTrue(skips.isEmpty())
        // Tailscale down: the on-device server is started on demand and answers.
        avail = 6 * gb
        remote.up = false
        assertEquals("local", f.decide(req).rawText)
        assertEquals(1, host.starts); assertEquals(1, loadStarts)
        assertEquals("local", f.decide(req).rawText) // remote is skipped while dead: no connect timeout each time
        assertEquals(2, remote.calls)
        // Remote back: after the dead time it is tried first again and serves; on-device idles out.
        remote.up = true
        now += FailoverBrain.DEFAULT_DEAD_MS + 1
        assertEquals("remote", f.decide(req).rawText)
        assertEquals(2, local.calls)
        now += 180_000; m.tick()
        assertFalse(m.isLoaded)
    }

    @Test fun onlyOnDeviceLeftAndHotIsASkip() = runTest {
        val m = manager()
        thermal = 3
        val f = FailoverBrain(
            listOf(
                FailoverBrain.Endpoint("remote", Fake("remote", up = false)),
                FailoverBrain.Endpoint("local", OnDeviceBrain(Fake("local"), m, m::touch), onDevice = true, gate = m::gate),
            ),
            clock = { now },
        )
        // A remote endpoint failed: that is reported (judged unreachable), the on-device one is not started.
        assertFailsWith<BrainException> { f.decide(req) }
        assertEquals(0, host.starts)
        val only = FailoverBrain(listOf(FailoverBrain.Endpoint("local", OnDeviceBrain(Fake("local"), m, m::touch), onDevice = true, gate = m::gate)))
        assertEquals("thermal", assertFailsWith<BrainSkippedException> { only.decide(req) }.reason)
    }

    // --- command hold: the brain a command uses is not taken away between two steps ---

    @Test fun midCommandLowAvailDoesNotUnloadButReleaseResumesTheRunningFloor() = runTest {
        val m = manager()
        m.hold(7)
        assertTrue(m.load())
        avail = 1 * gb // below the 1.5 GB running floor (the model just took its share)
        psi = 40.0
        assertTrue(m.gate().ok)
        m.tick()
        assertTrue(m.isLoaded)
        assertTrue(host.stops.isEmpty())
        assertFalse(m.onTrimMemory(IdleUnloader.TRIM_MEMORY_RUNNING_LOW)) // deferred while held
        assertTrue(m.isLoaded)
        m.release(7)
        assertEquals(MemoryGuard.Verdict(false, "low_avail"), m.gate())
        m.tick()
        assertFalse(m.isLoaded)
        assertTrue("unload:memory" in events)
    }

    @Test fun anEmergencyStopsItMidCommandAndTheNextStepIsAMemorySkip() = runTest {
        val m = manager()
        val only = FailoverBrain(listOf(FailoverBrain.Endpoint("local", OnDeviceBrain(Fake("local"), m, m::touch), onDevice = true, gate = m::gate)))
        m.hold(1)
        avail = 6 * gb
        assertEquals("local", only.decide(req).rawText)
        avail = 400L * 1024 * 1024 // below the 500 MB emergency floor
        assertEquals(MemoryGuard.Verdict(false, OnDeviceBrainManager.EMERGENCY), m.gate())
        m.tick()
        assertFalse(m.isLoaded)
        assertEquals(listOf(100), host.stops)
        assertTrue("unload:emergency" in events)
        assertEquals(OnDeviceState.SKIPPED_MEMORY, m.status.state)
        // Next step: not loaded, the load floor applies → a memory skip (the spoken low-memory message), no restart.
        assertEquals("low_avail", assertFailsWith<BrainSkippedException> { only.decide(req) }.reason)
        assertEquals(1, host.starts)
        m.release(1)
    }

    @Test fun theSystemLowMemoryFlagAndCriticalTrimStillStopItWhileHeld() = runTest {
        val m = manager()
        m.hold(1)
        assertTrue(m.load())
        lowMemory = true
        m.tick()
        assertFalse(m.isLoaded)
        lowMemory = false
        assertTrue(m.load())
        assertTrue(m.onTrimMemory(IdleUnloader.TRIM_MEMORY_RUNNING_CRITICAL))
        assertFalse(m.isLoaded)
        assertEquals("low_memory", m.failureReason())
        assertNull(m.failureReason()) // reported once
    }

    @Test fun thermalStillUnloadsWhileHeld() = runTest {
        val m = manager()
        m.hold(1)
        assertTrue(m.load())
        thermal = 3
        m.tick()
        assertFalse(m.isLoaded)
        assertTrue("unload:thermal" in events)
    }

    @Test fun idleTimerIsDeferredWhileHeldAndResumesAfterRelease() = runTest {
        val m = manager()
        m.hold(3)
        assertTrue(m.load())
        now += 190_000; m.tick() // past the 3-min idle time, command still running (e.g. a long confirmation)
        assertTrue(m.isLoaded)
        m.release(3)
        m.tick()
        assertFalse(m.isLoaded)
        assertTrue("unload:idle" in events)
    }

    @Test fun aLeakedHoldExpiresByItselfAndIsRenewedByUse() = runTest {
        val m = manager()
        m.hold(9)
        assertTrue(m.load())
        now += 150_000; m.touch() // used: renewed
        now += 150_000
        assertTrue(m.held)
        now += OnDeviceBrainManager.HOLD_MAX_MS // never released (a leak): expires
        assertFalse(m.held)
        m.tick()
        assertFalse(m.isLoaded)
    }

    @Test fun aServerStoppedForMemoryDuringARequestIsReportedAsASkip() = runTest {
        val m = manager()
        lateinit var mm: OnDeviceBrainManager
        val dying = object : Brain {
            override suspend fun decide(request: BrainRequest): BrainResult {
                avail = 300L * 1024 * 1024
                mm.tick() // the watch stops it while the request is in flight
                throw BrainException("connection reset")
            }
        }
        mm = m
        m.hold(2)
        assertTrue(m.load())
        val only = FailoverBrain(listOf(FailoverBrain.Endpoint("local", OnDeviceBrain(dying, m, m::touch), onDevice = true, gate = m::gate)))
        assertEquals(OnDeviceBrainManager.EMERGENCY, assertFailsWith<BrainSkippedException> { only.decide(req) }.reason)
        assertFalse(only.isDead("local"))
    }

    @Test fun aLoadIsAbortedBelowTheEmergencyFloor() = runTest {
        host.readyAfterPolls = 100
        val m = manager(sleep = { now += it; avail = 300L * 1024 * 1024 })
        assertFalse(m.load())
        assertEquals(listOf(100), host.stops)
        assertEquals(OnDeviceStatus(OnDeviceState.STOPPED, OnDeviceBrainManager.EMERGENCY), m.status)
        assertEquals(OnDeviceBrainManager.EMERGENCY, m.failureReason())
    }

    @Test fun fallbackOrderKeepsTheOwnersListAndAddsOnDeviceOnce() {
        assertEquals(listOf("a"), FallbackOrder.endpoints(listOf("a"), null))
        assertEquals(listOf("http://127.0.0.1:18095/v1#sico-gui-4b"), FallbackOrder.endpoints(emptyList(), "http://127.0.0.1:18095/v1#sico-gui-4b"))
        // Already listed by the owner (maybe first, to make it primary): kept where it is, not added twice.
        val owner = listOf("http://127.0.0.1:18095/v1/#qwen35-4b", "http://192.168.1.10:8091/v1")
        assertEquals(owner, FallbackOrder.endpoints(owner, "http://127.0.0.1:18095/v1#sico-gui-4b"))
    }

    // --- command line ---

    @Test fun commandLineForTheMeasuredSetup() {
        val c = LlamaServerCommand.build("/data/local/tmp/contralto-m1/bin/llama-server", "/data/local/tmp/contralto-m1/models/sico-gui-4b-Q4_0.gguf")!!
        assertEquals(
            "cd '/data/local/tmp/contralto-m1' && GGML_HEXAGON_MM_SELECT=2 GGML_HEXAGON_OPLOWER=0 " +
                "LD_LIBRARY_PATH='/data/local/tmp/contralto-m1/lib' ADSP_LIBRARY_PATH='/data/local/tmp/contralto-m1/lib' " +
                "exec '/data/local/tmp/contralto-m1/bin/llama-server' -m '/data/local/tmp/contralto-m1/models/sico-gui-4b-Q4_0.gguf' " +
                "-dev HTP0 -ngl 99 --no-host -c 8192 -np 1 -t 6 --jinja " +
                "--chat-template-kwargs '{\"enable_thinking\":false}' --host 127.0.0.1 --port 18095",
            c,
        )
        assertFalse(c.contains("mmproj")) // nodes only
        // Binary not in bin/: libraries next to it.
        assertTrue(LlamaServerCommand.build("/opt/llama/llama-server", "/m.gguf", 8080)!!.startsWith("cd '/opt/llama' && GGML_HEXAGON_MM_SELECT=2 GGML_HEXAGON_OPLOWER=0 LD_LIBRARY_PATH='/opt/llama' "))
    }

    @Test fun anImageFileMakesTheServerReadScreenshots() {
        val plain = LlamaServerCommand.build("/a/llama-server", "/m.gguf")!!
        val seeing = LlamaServerCommand.build("/a/llama-server", "/m.gguf", mmproj = "/it's mm.gguf")!!
        assertTrue(seeing.contains(" -m '/m.gguf' --mmproj '/it'\\''s mm.gguf' -dev HTP0 "))
        assertEquals(plain, seeing.replace("--mmproj '/it'\\''s mm.gguf' ", ""))
        assertTrue(LlamaServerCommand.readsImages(seeing))
        assertFalse(LlamaServerCommand.readsImages(plain)); assertFalse(LlamaServerCommand.readsImages(null))
        assertNull(LlamaServerCommand.build("/a/llama-server", "/m.gguf", mmproj = "mm.gguf")) // never started half configured
    }

    @Test fun commandRefusesBadPathsAndQuotesTheRest() {
        assertNull(LlamaServerCommand.build("llama-server", "/m.gguf"))
        assertNull(LlamaServerCommand.build("/a/llama-server", "m.gguf"))
        assertNull(LlamaServerCommand.build("/a/../b/llama-server", "/m.gguf"))
        assertNull(LlamaServerCommand.build("/a/llama-server", "/m.gguf\nreboot"))
        assertNull(LlamaServerCommand.build("/a/llama-server", "/models/"))
        assertNull(LlamaServerCommand.build("/a/llama-server", "/m.gguf", 80))
        val c = LlamaServerCommand.build("/a/llama-server", "/it's; rm -rf x.gguf")!!
        assertTrue(c.contains("-m '/it'\\''s; rm -rf x.gguf'"))
    }
}
