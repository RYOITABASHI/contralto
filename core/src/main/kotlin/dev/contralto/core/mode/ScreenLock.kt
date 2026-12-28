package dev.contralto.core.mode

import dev.contralto.core.i18n.Lang

/**
 * The phone is locked (keyguard up) or its screen is off. Commands that need the screen (opening or operating apps,
 * layouts, settings pages, the brain, multi-step plans) do nothing then: Contralto asks the owner to unlock and runs
 * the command once they have ([PendingCommand]). Contralto never dismisses the keyguard and never enters a PIN.
 *
 * Answer-only commands (tier 0, nothing on screen is touched) still run while locked.
 */
object ScreenLock {
    /**
     * [command] is answered without touching the screen: a device status question (time, date, battery, Wi-Fi…),
     * spoken arithmetic, or a read-only navigation question (read from Maps' nodes, which Maps shows over the
     * keyguard while it navigates; nothing is tapped).
     */
    fun answerOnly(command: String, lang: Lang): Boolean =
        DeviceStatus.parse(command, lang) != null ||
            dev.contralto.core.ask.NoticeAsk.parse(command, lang) != null || // only how many there are, while locked
            Arithmetic.answer(command, lang) != null ||
            Driving.parse(command, lang)?.readOnly == true
}

/**
 * One command held while the phone is locked, run when the owner unlocks within [windowMs]; otherwise dropped
 * silently. Only one at a time: a newer one replaces it. [clock] is in milliseconds and must keep counting while the
 * phone sleeps (SystemClock.elapsedRealtime on the device).
 */
class PendingCommand<T : Any>(private val clock: () -> Long, val windowMs: Long = WINDOW_MS) {
    private var item: T? = null
    private var atMs = 0L

    /** Holds [value], replacing any older one. */
    @Synchronized fun hold(value: T) { item = value; atMs = clock() }

    /** The held command if it is still within the window (it is cleared either way), else null. */
    @Synchronized fun take(): T? {
        val v = item ?: return null
        val fresh = clock() - atMs <= windowMs
        item = null
        return if (fresh) v else null
    }

    @Synchronized fun clear() { item = null }

    /** A command is held and still within the window. */
    @Synchronized fun isPending(): Boolean = item != null && clock() - atMs <= windowMs

    companion object { const val WINDOW_MS = 60_000L }
}
