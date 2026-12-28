package dev.contralto.core.wake

/**
 * When the always-on wake word may listen (docs/wakeword.md §2). The app collects the signals; this decides.
 * Order matters: the first matching rule names the reason shown in the notification.
 */
object WakePolicy {
    enum class Reason {
        /** Phone or VoIP call (AudioManager mode IN_CALL / IN_COMMUNICATION / CALL_SCREENING / CALL_REDIRECT). */
        CALL,
        /** Contralto itself is speaking, and may not be talked over ([mayTalkOver]). */
        SELF_SPEAKING,
        /** Contralto is listening, asking something, or running a command that takes no words (the wake recorder is released meanwhile). */
        SELF_BUSY,
        /** The owner is recording their own wake phrase: that screen needs the microphone, and must not wake Contralto. */
        ENROLLING,
        /** The system gives Contralto silence because another app records in front (recorder, camera, Maps voice search). */
        MIC_IN_USE,
        /** An app the owner listed is in front (e.g. a video-call or recording app). */
        PROTECTED_APP,
        /** Screen off and the owner chose not to listen with the screen off. */
        SCREEN_OFF,
    }

    enum class Off {
        /** Battery Saver is on (or the battery is low) and driving mode is not active. */
        POWER_SAVE,
    }

    sealed class State {
        data object Listening : State()
        data class Paused(val reason: Reason) : State()
        /** Stop the service; the owner turns it on again (a background restart would not be allowed anyway). */
        data class Stopped(val why: Off) : State()
    }

    data class Signals(
        val audioMode: AudioMode = AudioMode.NORMAL,
        val selfSpeaking: Boolean = false,
        val selfBusy: Boolean = false,
        val enrolling: Boolean = false,
        val silenced: Boolean = false,
        val protectedAppInFront: Boolean = false,
        val screenOn: Boolean = true,
        val listenWithScreenOff: Boolean = true,
        val powerSave: Boolean = false,
        val batteryPercent: Int = 100,
        val driving: Boolean = false,
    )

    enum class AudioMode { NORMAL, RINGTONE, IN_CALL, IN_COMMUNICATION, CALL_SCREENING, CALL_REDIRECT, OTHER }

    const val LOW_BATTERY_PERCENT = 15

    private val OWN_NAME = Regex("コントラルト|contralto|女低音", RegexOption.IGNORE_CASE)

    /**
     * May the wake word interrupt while [spoken] is read out? Not a question ([prompt]): it listens for its own answer. Nor
     * words with the name in them: that would be Contralto waking itself.
     */
    fun mayTalkOver(spoken: String, prompt: Boolean): Boolean = !prompt && !OWN_NAME.containsMatchIn(spoken)

    fun decide(s: Signals): State {
        if (!s.driving && (s.powerSave || s.batteryPercent <= LOW_BATTERY_PERCENT)) return State.Stopped(Off.POWER_SAVE)
        val reason = when {
            s.audioMode in CALL_MODES -> Reason.CALL
            // Before SPEAKING: a question is being read out, and the recognizer needs the microphone right after it.
            s.selfBusy -> Reason.SELF_BUSY
            s.selfSpeaking -> Reason.SELF_SPEAKING
            s.enrolling -> Reason.ENROLLING
            s.silenced -> Reason.MIC_IN_USE
            s.protectedAppInFront -> Reason.PROTECTED_APP
            !s.screenOn && !s.listenWithScreenOff -> Reason.SCREEN_OFF
            else -> return State.Listening
        }
        return State.Paused(reason)
    }

    /** Reasons for which the recorder must be released (not just ignored): the call / Contralto's own recognizer need it. */
    fun releasesMic(r: Reason): Boolean = r == Reason.CALL || r == Reason.SELF_BUSY || r == Reason.SCREEN_OFF ||
        r == Reason.PROTECTED_APP || r == Reason.ENROLLING

    /** Delay before listening again once [r] is over, so the tail of a call / of Contralto's own speech is not heard. */
    fun resumeDelayMs(r: Reason): Long = when (r) {
        Reason.CALL -> 2_000
        Reason.SELF_SPEAKING, Reason.SELF_BUSY, Reason.ENROLLING -> 300
        else -> 0
    }

    private val CALL_MODES = setOf(AudioMode.IN_CALL, AudioMode.IN_COMMUNICATION, AudioMode.CALL_SCREENING,
        AudioMode.CALL_REDIRECT)
}
