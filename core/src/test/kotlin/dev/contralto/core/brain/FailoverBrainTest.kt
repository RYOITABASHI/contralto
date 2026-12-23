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

class FailoverBrainTest {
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

    private var now = 1_000_000L
    private fun fb(vararg b: Fake) = FailoverBrain(b.map { FailoverBrain.Endpoint(it.tag, it) }, deadForMs = 60_000, clock = { now })

    @Test fun usesFirstWhenUp() = runTest {
        val a = Fake("a"); val b = Fake("b")
        val f = fb(a, b)
        assertEquals("a", f.decide(req).rawText)
        assertEquals(0, b.calls)
        assertEquals(0, f.lastServedIndex)
    }

    @Test fun failsOverAndRemembersDeadEndpointFor60s() = runTest {
        val a = Fake("a", up = false); val b = Fake("b")
        val f = fb(a, b)
        assertEquals("b", f.decide(req).rawText)
        assertEquals(1, a.calls)
        assertTrue(f.isDead("a"))
        assertEquals(1, f.lastServedIndex)
        // Within 60 s the dead one is skipped even if it came back.
        a.up = true
        now += 59_000
        assertEquals("b", f.decide(req).rawText)
        assertEquals(1, a.calls)
        // After 60 s it is first again.
        now += 2_000
        assertFalse(f.isDead("a"))
        assertEquals("a", f.decide(req).rawText)
        assertEquals(2, a.calls)
    }

    @Test fun allDeadStillTriesThenThrows() = runTest {
        val a = Fake("a", up = false); val b = Fake("b", up = false)
        val f = fb(a, b)
        assertFailsWith<BrainException> { f.decide(req) }
        assertEquals(1, a.calls); assertEquals(1, b.calls)
        // Both dead: still tried (the server may be back), oldest failure first.
        b.up = true
        now += 1_000
        assertEquals("b", f.decide(req).rawText)
    }

    @Test fun singleEndpointRethrowsItsOwnException() = runTest {
        val a = Fake("a", up = false)
        val e = assertFailsWith<BrainException> { fb(a).decide(req) }
        assertEquals("a down", e.message)
    }

    // --- fast fail, skip wording, re-probe on network change ---

    private class Local(var ok: Boolean) : Brain {
        var calls = 0
        override suspend fun decide(request: BrainRequest): BrainResult { calls++; return BrainResult(Action.Done("local"), "local", latencyMs = 1) }
    }

    @Test fun tailscaleAddressWithoutVpnFailsWithoutConnecting() = runTest {
        val remote = Fake("remote"); val b = Fake("b")
        var vpn = false
        val f = FailoverBrain(listOf(FailoverBrain.Endpoint("http://100.64.0.10:8091/v1", remote, reachable = { vpn }), FailoverBrain.Endpoint("b", b)), clock = { now })
        assertEquals("b", f.decide(req).rawText)
        assertEquals(0, remote.calls) // no connection attempt at all
        assertTrue(f.isDead("http://100.64.0.10:8091/v1"))
        vpn = true
        now += FailoverBrain.DEFAULT_DEAD_MS + 1
        assertEquals("remote", f.decide(req).rawText)
    }

    @Test fun remoteUnreachableAndOnDeviceShortOfMemoryIsOneSkipWithBoth() = runTest {
        val remote = Fake("remote"); val local = Local(true)
        val served = mutableListOf<String>()
        val f = FailoverBrain(
            listOf(
                FailoverBrain.Endpoint("remote", remote, reachable = { false }),
                FailoverBrain.Endpoint("local", local, onDevice = true, gate = { MemoryGuard.Verdict(false, "low_avail") }),
            ),
            clock = { now }, onSkipServed = { served += it },
        )
        val e = assertFailsWith<BrainSkippedException> { f.decide(req) }
        assertEquals("low_avail", e.reason)
        assertTrue(e.afterRemoteFailure)
        assertTrue(served.isEmpty()) // nothing answered: no separate note
        assertEquals(0, remote.calls); assertEquals(0, local.calls)
        // Only the on-device endpoint, skipped: not after a remote failure.
        val only = FailoverBrain(listOf(FailoverBrain.Endpoint("local", local, onDevice = true, gate = { MemoryGuard.Verdict(false, "psi") })))
        assertFalse(assertFailsWith<BrainSkippedException> { only.decide(req) }.afterRemoteFailure)
    }

    @Test fun skipThenAnotherEndpointServesTellsOnSkipServed() = runTest {
        val served = mutableListOf<String>()
        val f = FailoverBrain(
            listOf(
                FailoverBrain.Endpoint("local", Local(true), onDevice = true, gate = { MemoryGuard.Verdict(false, "thermal") }),
                FailoverBrain.Endpoint("remote", Fake("remote")),
            ),
            clock = { now }, onSkipServed = { served += it },
        )
        assertEquals("remote", f.decide(req).rawText)
        assertEquals(listOf("thermal"), served)
    }

    @Test fun networkChangeReprobesDeadEndpoints() = runTest {
        val remote = Fake("remote", up = false); val b = Fake("b")
        var answers = false; var vpn = true; var probes = 0
        val f = FailoverBrain(
            listOf(FailoverBrain.Endpoint("r", remote, reachable = { vpn }, probe = { probes++; answers }), FailoverBrain.Endpoint("b", b)),
            clock = { now },
        )
        assertEquals("b", f.decide(req).rawText)
        assertTrue(f.isDead("r"))
        assertEquals(0, f.reprobe()) // still down: stays dead
        assertTrue(f.isDead("r"))
        vpn = false
        assertEquals(0, f.reprobe()) // no VPN: not even probed
        assertEquals(1, probes)
        vpn = true; answers = true; remote.up = true
        assertEquals(1, f.reprobe()) // back well before the 60 s
        assertFalse(f.isDead("r"))
        assertEquals("remote", f.decide(req).rawText)
    }

    /** Records the size of the image each call got (-1 = none). */
    private class Eye(val tag: String, override val readsImages: Boolean, var up: Boolean = true) : Brain {
        val got = mutableListOf<Int>()
        override suspend fun decide(request: BrainRequest): BrainResult {
            got += request.screenshotPng?.size ?: -1
            assertEquals(null, request.lateScreenshot)
            if (!up) throw BrainException("$tag down")
            return BrainResult(Action.Done(tag), tag, latencyMs = 1)
        }
    }
    private fun eyes(vararg b: Eye) = FailoverBrain(b.map { FailoverBrain.Endpoint(it.tag, it) }, clock = { now })

    @Test fun eachEndpointGetsTheImageItCanRead() = runTest {
        val remote = Eye("remote", true, up = false); val local = Eye("local", false)
        val f = eyes(remote, local)
        assertTrue(f.readsImages)
        assertEquals("local", f.decide(req.copy(screenshotPng = ByteArray(7))).rawText)
        assertEquals(listOf(7), remote.got)
        assertEquals(listOf(-1), local.got)
        // The remote one is dead now: the text-only one is next in line, so no picture is wanted.
        assertFalse(f.readsImages)
        now += 61_000
        assertTrue(f.readsImages)
    }

    @Test fun lateScreenshotIsTakenOnlyForAnEndpointThatSees() = runTest {
        var shots = 0
        val r = req.copy(lateScreenshot = { shots++; ByteArray(9) })
        val local = Eye("local", false); val r1 = Eye("r1", true, up = false); val r2 = Eye("r2", true)
        val f = eyes(local, r1, r2)
        assertFalse(f.readsImages)
        assertEquals("local", f.decide(r).rawText)
        assertEquals(0, shots)
        local.up = false
        assertEquals("r2", f.decide(r).rawText)
        assertEquals(1, shots) // one picture for both
        assertEquals(listOf(-1, -1), local.got)
        assertEquals(listOf(9), r1.got); assertEquals(listOf(9), r2.got)
    }

    @Test fun aSecureScreenFoundLateStopsTheCall() = runTest {
        val remote = Eye("remote", true)
        val f = eyes(Eye("local", false, up = false), remote)
        assertFailsWith<dev.contralto.core.SecureScreenException> { f.decide(req.copy(lateScreenshot = { throw dev.contralto.core.SecureScreenException() })) }
        assertTrue(remote.got.isEmpty())
        assertFalse(f.isDead("remote"))
    }

    @Test fun anUnreachableVisionEndpointDoesNotAskForAPicture() {
        val f = FailoverBrain(listOf(FailoverBrain.Endpoint("remote", Eye("remote", true), reachable = { false }),
            FailoverBrain.Endpoint("local", Eye("local", false))))
        assertFalse(f.readsImages)
    }

    @Test fun tailnetAddresses() {
        assertTrue(Tailnet.needsTailnet("http://100.64.0.1:8091/v1"))
        assertTrue(Tailnet.needsTailnet("http://100.127.255.254:8091/v1#sico-gui-4b"))
        assertTrue(Tailnet.needsTailnet("http://box.tail1234.ts.net:8091/v1"))
        assertTrue(Tailnet.needsTailnet("http://[fd7a:115c:a1e0::1]:8091/v1"))
        assertFalse(Tailnet.needsTailnet("http://100.63.0.1:8091/v1"))
        assertFalse(Tailnet.needsTailnet("http://100.128.0.1:8091/v1"))
        assertFalse(Tailnet.needsTailnet("http://192.168.1.10:8091/v1"))
        assertFalse(Tailnet.needsTailnet("http://127.0.0.1:18095/v1"))
        assertFalse(Tailnet.needsTailnet("http://ts.net/v1"))
        assertFalse(Tailnet.needsTailnet("not a url"))
    }

    @Test fun connectTimeoutIsConfigurable() {
        assertEquals(10_000L, BrainConfig("http://x/v1", "m").connectTimeoutMs)
        assertEquals(3_000L, BrainConfig("http://x/v1", "m", connectTimeoutMs = 3_000).connectTimeoutMs)
    }
}
