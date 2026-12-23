package dev.contralto.app.bg

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BinderRecoveryTest {
    private var now = 1_000_000L
    private val r = BinderRecovery({ now }, minIntervalMs = 2_000)

    @Test fun requestsAreRateLimitedWhileThereIsNoBinder() {
        assertTrue(r.shouldRequest())
        now += 500; assertFalse(r.shouldRequest())
        now += 1_500; assertTrue(r.shouldRequest())
    }

    @Test fun aDeadBinderIsRequestedAtTheNextUseAndAReceivedOneClearsIt() {
        assertTrue(r.shouldRequest())
        now += 100
        r.onDead()
        assertTrue(r.dead)
        assertTrue(r.shouldRequest()) // right away, not after the interval
        now += 100; assertFalse(r.shouldRequest())
        r.onReceived()
        assertFalse(r.dead)
        assertEquals(1, r.received)
    }

    @Test fun theShizukuAppIsAskedAtMostEveryFifteenSecondsAndADeathDoesNotResetThat() {
        assertTrue(r.shouldAskManager())
        now += 3_000; assertFalse(r.shouldAskManager())
        r.onDead(); assertFalse(r.shouldAskManager())
        now += 12_000; assertTrue(r.shouldAskManager())
    }

    @Test fun backgroundRecoveryTriesEveryThreeSecondsForAMinuteThenEveryFifteen() {
        r.onDead()
        assertEquals(3_000, r.loopDelayMs())
        now += 59_000; assertEquals(3_000, r.loopDelayMs())
        now += 2_000; assertEquals(15_000, r.loopDelayMs())
        r.onDead(); assertEquals(3_000, r.loopDelayMs()) // a new death starts over
    }
}
