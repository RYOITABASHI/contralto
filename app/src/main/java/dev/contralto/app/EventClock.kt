package dev.contralto.app

import kotlinx.coroutines.delay

/**
 * Event-driven "UI settled" detection. The accessibility service stamps every window
 * state/content event; [awaitSettle] returns once events have arrived and then stopped for
 * [quietMs], or after [graceMs] if nothing changed at all, never later than [capMs].
 */
class EventClock {
    @Volatile var lastEventNs = 0L
        private set
    @Volatile var count = 0L
        private set

    fun mark() {
        lastEventNs = System.nanoTime()
        count++
    }

    /** @return milliseconds waited */
    suspend fun awaitSettle(
        sinceCount: Long,
        quietMs: Long = 120,
        graceMs: Long = 250,
        capMs: Long = 1500,
        extraCondition: (() -> Boolean)? = null,
    ): Long {
        val start = System.nanoTime()
        while (true) {
            val now = System.nanoTime()
            val waited = (now - start) / 1_000_000
            if (waited >= capMs) return waited
            val sawEvent = count != sinceCount
            val condOk = extraCondition?.invoke() ?: true
            if (condOk) {
                if (sawEvent && (now - lastEventNs) / 1_000_000 >= quietMs) return waited
                if (!sawEvent && waited >= graceMs) return waited
            }
            delay(10)
        }
    }
}
