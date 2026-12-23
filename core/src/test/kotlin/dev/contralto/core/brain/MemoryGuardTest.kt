package dev.contralto.core.brain

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.Brain
import dev.contralto.core.BrainRequest
import dev.contralto.core.BrainResult
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MemoryGuardTest {
    private val gb = 1024L * 1024 * 1024
    private var now = 0L
    private var sample: MemorySample? = MemorySample(4 * gb, 12 * gb, lowMemory = false, thresholdBytes = gb / 2, psiSomeAvg10 = 0.5)
    private var probes = 0
    private fun guard(floor: Long = 2 * gb, psi: Double = 10.0) =
        MemoryGuard({ probes++; sample }, { floor }, { psi }, clock = { now }, cacheMs = 1_000)

    @Test fun verdicts() {
        assertEquals(MemoryGuard.Verdict(true, null), guard().check())
        sample = sample!!.copy(availBytes = (1.5 * gb).toLong()); now += 2_000
        assertEquals("low_avail", guard().check().reason)
        sample = sample!!.copy(availBytes = 4 * gb, lowMemory = true)
        assertEquals("low_memory", guard().check().reason)
        sample = sample!!.copy(lowMemory = false, psiSomeAvg10 = 25.0)
        assertEquals("psi", guard().check().reason)
        sample = sample!!.copy(psiSomeAvg10 = null) // /proc/pressure not readable: decided by free memory alone
        assertTrue(guard().check().ok)
        sample = null // no reading at all: not blocked
        assertTrue(guard().check().ok)
    }

    @Test fun sampleIsCachedBriefly() {
        val g = guard()
        g.check(); g.check()
        assertEquals(1, probes)
        now += 1_500; g.check()
        assertEquals(2, probes)
    }

    @Test fun psiParsing() {
        val text = "some avg10=3.21 avg60=1.00 avg300=0.50 total=123\nfull avg10=0.10 avg60=0.00 avg300=0.00 total=4\n"
        assertEquals(3.21, Psi.someAvg10(text))
        assertEquals(null, Psi.someAvg10("garbage"))
        assertEquals(null, Psi.someAvg10(null))
    }

    // --- FailoverBrain with an on-device endpoint ---

    private val req = BrainRequest("x", ScreenSnapshot("p", null, 100, 100, listOf(UiNode(0, -1, bounds = Bounds(0, 0, 100, 100)))), null, emptyList())

    private class Fake(val tag: String) : Brain {
        var calls = 0
        override suspend fun decide(request: BrainRequest): BrainResult { calls++; return BrainResult(Action.Done(tag), tag, latencyMs = 1) }
    }

    @Test fun lowMemorySkipsTheOnDeviceEndpointAndFallsBack() = runTest {
        val local = Fake("local"); val remote = Fake("remote")
        var ok = true
        val skips = mutableListOf<String>()
        val f = FailoverBrain(
            listOf(FailoverBrain.Endpoint("http://127.0.0.1:8080/v1", local, onDevice = true), FailoverBrain.Endpoint("http://box/v1", remote)),
            memoryGate = { MemoryGuard.Verdict(ok, if (ok) null else "low_avail") }, onSkip = { _, r -> skips += r },
        )
        assertEquals("local", f.decide(req).rawText)
        ok = false
        assertEquals("remote", f.decide(req).rawText)
        assertEquals(1, local.calls)
        assertEquals(listOf("low_avail"), skips)
    }

    @Test fun onlyOnDeviceAndLowMemoryIsASkipNotAFailure() = runTest {
        val local = Fake("local")
        val f = FailoverBrain(listOf(FailoverBrain.Endpoint("local", local, onDevice = true)), memoryGate = { MemoryGuard.Verdict(false, "psi") })
        val e = assertFailsWith<BrainSkippedException> { f.decide(req) }
        assertEquals("psi", e.reason)
        assertEquals(0, local.calls)
        assertFalse(f.isDead("local")) // not marked dead: it is fine once memory is back
    }

    // --- runtime lifetime ---

    private class FakeRuntime(var canLoad: Boolean = true) : OnDeviceRuntime {
        override var isLoaded = false
        var loads = 0; var unloads = 0
        override suspend fun load(): Boolean { loads++; isLoaded = canLoad; return canLoad }
        override suspend fun unload() { unloads++; isLoaded = false }
    }

    @Test fun lazyLoadIdleUnloadAndReload() = runTest {
        val rt = FakeRuntime()
        val reasons = mutableListOf<String>()
        val u = IdleUnloader(rt, idleMs = { 180_000 }, clock = { now }, onUnload = { reasons += it })
        val b = OnDeviceBrain(Fake("local"), rt, u)
        assertFalse(rt.isLoaded)
        b.decide(req)
        assertEquals(1, rt.loads)
        now += 120_000; assertFalse(u.tick())
        b.decide(req) // use resets the idle clock
        now += 179_000; assertFalse(u.tick())
        now += 2_000; assertTrue(u.tick())
        assertEquals(listOf("idle"), reasons)
        b.decide(req)
        assertEquals(2, rt.loads)
    }

    @Test fun trimMemoryUnloadsAtOnceOnlyForPressure() = runTest {
        val rt = FakeRuntime().also { it.isLoaded = true }
        val u = IdleUnloader(rt, clock = { now })
        assertFalse(u.onTrimMemory(IdleUnloader.TRIM_MEMORY_UI_HIDDEN)) // just hidden, not pressure
        assertFalse(u.onTrimMemory(5)) // RUNNING_MODERATE
        assertTrue(u.onTrimMemory(IdleUnloader.TRIM_MEMORY_RUNNING_LOW))
        rt.isLoaded = true
        assertTrue(u.onTrimMemory(IdleUnloader.TRIM_MEMORY_BACKGROUND))
        assertEquals(2, rt.unloads)
    }

    @Test fun aRuntimeThatCannotLoadIsABrainFailure() = runTest {
        val rt = FakeRuntime(canLoad = false)
        val b = OnDeviceBrain(Fake("local"), rt, IdleUnloader(rt, clock = { now }))
        assertFailsWith<BrainException> { b.decide(req) }
    }
}
