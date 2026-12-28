package dev.contralto.app

import android.util.Log
import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.Brain
import dev.contralto.core.BrainRequest
import dev.contralto.core.Direction
import dev.contralto.core.RecipeCache
import dev.contralto.core.Resolution
import dev.contralto.core.Resolver
import dev.contralto.core.SafetyPolicy
import dev.contralto.core.Goal
import dev.contralto.core.PlanRequest
import dev.contralto.core.Planner
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.TaskPlan
import dev.contralto.core.Tier
import dev.contralto.core.Verdict
import dev.contralto.core.brain.ActionTrail
import dev.contralto.core.brain.BrainException
import dev.contralto.core.brain.BrainSkippedException
import dev.contralto.core.brain.PageChooser
import dev.contralto.core.cache.RecipePath
import dev.contralto.core.cache.ScreenSignature
import dev.contralto.core.mode.Steer
import dev.contralto.core.mode.SettingsAsk
import dev.contralto.core.mode.SettingsPages
import dev.contralto.core.safety.RefusalPolicy
import dev.contralto.core.safety.SendGuard
import dev.contralto.core.safety.Unlisted
import dev.contralto.core.safety.ToggleGuard
import dev.contralto.core.safety.UserLimits
import dev.contralto.core.rules.CalculatorDisplay
import dev.contralto.core.rules.CommandPlan
import dev.contralto.core.rules.AppMatcher
import dev.contralto.core.rules.LaunchResolver
import dev.contralto.core.rules.CommandPlanner
import dev.contralto.core.rules.CrossApp
import dev.contralto.core.rules.ValueGrounding
import dev.contralto.core.brain.ImageSizing
import dev.contralto.core.rules.AppChoice
import dev.contralto.core.rules.PlanStep
import dev.contralto.core.rules.ResolverHints
import dev.contralto.core.rules.RuleResolver
import dev.contralto.app.bg.SurfacePlan
import dev.contralto.app.bg.SurfaceSwitch
import dev.contralto.core.mode.ExecutionMode
import dev.contralto.core.i18n.AppName
import dev.contralto.core.i18n.Lang
import dev.contralto.core.i18n.LangDetect
import dev.contralto.core.i18n.Messages
import dev.contralto.core.i18n.SafetyReasons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Asks the user to confirm a risky action. Returns true only on an explicit yes. */
fun interface Confirmer { suspend fun confirm(question: String): Boolean }

/**
 * Asks which of several apps with the same name the user meant ([AppChoice]): by voice (index or word) or by a tap on
 * a small chooser. Returns [AppChoice.Answer.Cancel] on a stop word.
 */
fun interface Chooser { suspend fun choose(question: AppChoice.Question): AppChoice.Answer }

/** (Normalized) commands recorded as multi-step brain recipes, with the screen signature each run ended on. */
interface MultiStepCommands {
    fun contains(command: String): Boolean
    fun add(command: String, endSignature: String? = null)
    /** Signature of the screen the recorded run ended on; null when unknown. */
    fun endSignature(command: String): String? = null
}

/** Speaks / shows short messages to the user. */
fun interface Announcer { fun say(text: String) }

data class CommandResult(
    val cmdId: Long,
    val outcome: String,
    val tier: String,
    val message: String,
    val totalMs: Double,
    val stagesMs: Map<String, Double>,
)

/**
 * Runs one command at a time:
 *   snapshot → RecipeCache → Resolver → (NeedsBrain) Brain loop (≤ [MAX_BRAIN_STEPS])
 *   → SafetyPolicy.check before EVERY action → execute → record recipe on success.
 *
 * A new command cancels the running one; [correct] adds the owner's words to it instead. [stop] sets the stop flag (checked before every action
 * and between brain steps) and cancels the coroutine, so STOP takes effect within one action.
 */
class Orchestrator(
    private val executor: ScreenExecutor,
    private val apps: () -> List<AppEntry>,
    private val resolver: Resolver,
    private val policy: SafetyPolicy,
    private val cache: RecipeCache,
    private val brainProvider: () -> Brain?,
    /** Null = no confirmation channel: Confirm verdicts are NOT executed. */
    confirmer: Confirmer?,
    announcer: Announcer,
    private val metrics: Metrics,
    private val visionEnabled: () -> Boolean,
    /**
     * Commands whose recipes were recorded step-by-step from a brain run. Only these chain
     * cache lookups across screens; rule recipes (e.g. 「戻って」, cached on many screens)
     * must run once, or they would repeat.
     */
    private val multiStep: MultiStepCommands,
    /** Long edge (px) of the screenshot sent to the brain (BrainSettings: 768 or 512). */
    private val screenshotLongEdge: () -> Int = { SCREENSHOT_LONG_EDGE },
    /** AREA: same pixel budget for every screen shape (default); EDGE: the long edge is the setting. Debug op "sizing:". */
    private val screenshotSizing: () -> ImageSizing.Mode = { ImageSizing.Mode.AREA },
    private val onStart: (Long) -> Unit = {},
    private val onFinish: (CommandResult) -> Unit = {},
    /** Execution surface per command (foreground / background virtual display). Null = always foreground. */
    private val surfaces: SurfaceSwitch? = null,
    /** Multi-window layout commands (「AとBを2画面で」…): the spoken result, or null when [command] is not one. */
    private val layouts: (suspend (String) -> String?)? = null,
    /** 「表で見せて」 ([dev.contralto.core.mode.ShowResult]): the last background result on the owner's screen; worked, and what to say. */
    private val showResult: (suspend () -> Pair<Boolean, String>)? = null,
    /**
     * Starts Google Maps navigation to a place by intent (google.navigation:q=…; no typing): null when started, else
     * what to say. Called only after the spoken confirmation. Null = not available.
     */
    private val navigateTo: (suspend (String, String?) -> String?)? = null,
    /** 「Wi-Fiの状態は？」: the answer from the system (tier 0), or null when unknown (then the usual tiers). */
    private val deviceStatus: ((dev.contralto.core.mode.DeviceStatus.Query) -> String?)? = null,
    /**
     * 「通知読んで」: says it itself, with a voice on the phone, and returns whether it could. What it says never comes back here:
     * no status line, log, recipe or model sees it. Null = not available.
     */
    private val notices: ((dev.contralto.core.ask.NoticeAsk, Lang) -> Boolean)? = null,
    /**
     * 「設定でWi-Fiを開いて」: opens the settings page by intent (tier 0) and returns what to say, or null when it is not
     * handled here (e.g. split screen without a Settings pane: the usual tiers decide).
     */
    private val openSettingsPage: (suspend (dev.contralto.core.mode.SettingsPages.Page, String) -> dev.contralto.core.mode.SettingsPages.Opened?)? = null,
    /** After [openSettingsPage] for a page a model chose: is it still there a moment later? */
    private val settingsPageStayed: (suspend () -> Boolean)? = null,
    /** Maps guidance is running (its navigation foreground service; the signal driving mode uses). */
    private val navigationActive: () -> Boolean = { DrivingContext.navigating },
    /** The destination Contralto last started navigation to (for 「有料道路を避けて」), or null. */
    private val currentDestination: () -> String? = { null },
    /** Debug builds only: log what was read for navigation questions. */
    private val debugLog: (String) -> Unit = {},
    /** Tier-0 command plans ([CommandPlanner]); off only to measure the brain alone (debug op "plans:off"). */
    private val plansEnabled: () -> Boolean = { true },
    /** The plan level for commands that name several apps (goals + working memory); debug op "goals:on|off". */
    private val goalsEnabled: () -> Boolean = { true },
    /** Null = never ask which app; an ambiguous name goes to the brain as before. */
    chooser: Chooser? = null,
    /** Persists the user's answer (spoken name → package) as their alias for that app. */
    private val rememberChoice: (spoken: String, packageName: String) -> Unit = { _, _ -> },
    /** Speak each remembered value before a later goal uses it (「モデル名は SM-F956Q。これを使います」). Setting, default on. */
    private val readBackEnabled: () -> Boolean = { true },
    /** Speech only (TTS): read-back values are user content and must not reach logs, metrics or the status line. */
    private val speakOnly: (String) -> Unit = { announcer.say(it) },
    /** The language of a command (setting + script, [LangDetect.decide]); Japanese unless wired otherwise. */
    private val langOf: (String) -> Lang = LangDetect.fixed(Lang.JA),
    /**
     * The keyguard is up or the screen is off. A command that needs the screen then does nothing on screen: Contralto
     * asks for the unlock and holds the command until [resumeAfterUnlock] (the keyguard is never dismissed by Contralto).
     */
    private val screenLocked: () -> Boolean = { false },
    /** Clock (ms) of the held command's window; must keep counting while the phone sleeps (elapsedRealtime). */
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Holds (true) / releases (false) a wake lock around each command: the CPU must not sleep mid-command. */
    private val keepAwake: (Boolean) -> Unit = {},
    /** Watchdog: a command with no stage ending for this long is abandoned (outcome "timeout", said). */
    private val stallMs: Long = STALL_MS,
    /** Questions about mail and calendar content (opt-in, read-only: [MailCalendarAsk]). Null or off = exactly as before. */
    private val ask: AskHook? = null,
    /** A model's question to the owner, answered by voice (null = no answer). Null = it cannot ask; the command then ends with the question. */
    askOwner: (suspend (String) -> String?)? = null,
    /** Total time of a command worked on by a brain with [dev.contralto.core.LoopReply], waiting for the owner not counted. */
    private val guidedMs: Long = GuidedRun.MAX_MS,
    /** Say what it is doing while a command takes long ([dev.contralto.core.mode.Progress]). */
    private val progressEnabled: () -> Boolean = { true },
) {
    /** When anything was last said or heard, or the command started: [dev.contralto.core.mode.Progress] speaks only into a silence. */
    @Volatile private var quietSince = 0L
    private val announcer = Announcer { text -> quietSince = clockMs(); announcer.say(text) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ids = AtomicLong(System.currentTimeMillis() % 1_000_000 * 1000)
    private val lock = Any()
    private var current: Running? = null

    private class Running(val id: Long, val stop: AtomicBoolean, val job: Job, val steer: Steer)

    /** The running command's; replaced when the next one starts. */
    @Volatile private var steer = Steer()
    /** What [steer] continues: the whole command, what was executed for it, what its goals read. */
    private class Course(val command: String) {
        val ran = ArrayList<Pair<ScreenSnapshot, Action>>()
        var memory: MutableMap<String, String>? = null
        /** The loop that is running takes the owner's words itself; anywhere else [Redirected] leads to one. */
        var inline = false
    }
    @Volatile private var course = Course("")
    private class Redirected : CancellationException("the owner added something")

    // Every question that listens for the owner's voice keeps [steer] off the microphone, and waits for it.
    private val confirmer: Confirmer? = confirmer?.let { c -> Confirmer { q -> steer.asking { c.confirm(q) }.also { quietSince = clockMs() } } }
    private val chooser: Chooser? = chooser?.let { c -> Chooser { q -> steer.asking { c.choose(q) }.also { quietSince = clockMs() } } }
    private val askOwner: (suspend (String) -> String?)? = askOwner?.let { f -> { q -> steer.asking { f(q) }.also { quietSince = clockMs() } } }
    private class Stopped : CancellationException("stopped by user")
    private class Outcome(val code: String, val message: String, val ok: Boolean = false)

    /** The language of the command being run, decided once when it starts (tier 0 and messages use it). */
    @Volatile private var lang: Lang = Lang.JA
    /** [lang] for the brain: null for Japanese, so the Japanese prompt stays exactly as it was. */
    private fun langCode(): String? = lang.takeIf { it != Lang.JA }?.code

    /** Something was said during the running command (else a failure's message is said at its end). */
    @Volatile private var saidInCommand = false

    private fun say(text: String) { saidInCommand = true; lastSaid = text; announcer.say(text) }

    // ---- the talk so far

    private val talk = dev.contralto.core.mode.Talk(clockMs)
    /** The last thing [say] said for the running command. */
    @Volatile private var lastSaid: String? = null
    /** What was said about this command must not be kept (mail, calendar, notifications). */
    @Volatile private var unkept = false
    /** The running command may mean something only together with the talk before: it uses no recipe and leaves none. */
    @Volatile private var refersBack = false
    @Volatile private var progress = dev.contralto.core.mode.Progress()

    /** Keeps [command] and its answer for the next one. After anything private nothing at all is kept, so that no "it" means the wrong thing. */
    private fun keepTalk(command: String, out: Outcome, trace: CommandTrace) {
        val seen = trace.seen.toSet()
        val labels = apps()
        val secret = unkept || seen.any { p -> dev.contralto.core.chatgpt.CloudPolicy.refuseApp(p, labels.firstOrNull { it.packageName == p }?.label) != null }
        if (secret) talk.clear()
        else talk.add(dev.contralto.core.mode.Exchange(command, if (out.code == "stopped") m.stopped else lastSaid ?: out.message, seen))
    }

    /** A word on what is being done, when it has been silent for a while and the owner is not speaking. */
    private fun sayProgress(a: Action) {
        if (steer.holding || !runCatching { progressEnabled() }.getOrDefault(false)) return
        val kind = progress.next(a, clockMs() - quietSince) ?: return
        val app = (a as? Action.LaunchApp)?.let { l -> apps().firstOrNull { it.packageName == l.packageName }?.label }
        announcer.say(dev.contralto.core.mode.Progress.words(kind, app, lang)) // not say(): the result is still spoken
    }

    /** The running command would take the owner's words now ([hold]). */
    fun hears(): Boolean = synchronized(lock) { current }?.steer?.hears == true

    /** The running command was sent to the background and nothing was said about it yet. */
    @Volatile private var startUnsaid = false

    /**
     * Said once when a background command turns out to take a while: the owner's screen shows nothing of it. One quick
     * step says only its result. Not [say]: the result is still spoken.
     */
    private fun sayStarted(command: String) {
        if (!startUnsaid) return
        startUnsaid = false
        if (!saidInCommand && !needsNoScreen(command)) announcer.say(mm.startedInBackground)
    }

    /** A general question that names no installed app: it is asked without anything of the screen. */
    private fun needsNoScreen(command: String): Boolean =
        dev.contralto.core.ask.AskRouter.screenIndependent(command, otherApps = CrossApp.mentions(command, apps(), lang).isNotEmpty())

    /** The command given while locked (as spoken, minus the app's name, with its forced mode). */
    private class Held(val command: String, val mode: ExecutionMode?)
    private val held = dev.contralto.core.mode.PendingCommand<Held>(clockMs)

    /** A command is waiting for the unlock (within its 60 s window). */
    fun hasPending(): Boolean = held.isPending()

    /**
     * The owner unlocked the phone (ACTION_USER_PRESENT): runs the command held while it was locked, if it is not older
     * than 60 s. Returns its id, or null when nothing was waiting (an older one is dropped silently).
     */
    fun resumeAfterUnlock(): Long? {
        // Still locked (a broadcast raced the keyguard): keep it waiting rather than refusing it a second time.
        if (runCatching { screenLocked() }.getOrDefault(false)) return null
        val h = held.take() ?: return null
        Log.i(TAG, "unlocked: running the command held while locked")
        return submit(h.command, h.mode)
    }

    /** What Contralto says, in [lang]. */
    private val m: Messages get() = Messages.of(lang)
    private val mm: dev.contralto.core.i18n.ModeMessages get() = dev.contralto.core.i18n.ModeMessages.of(lang)
    private val lm: dev.contralto.core.i18n.LoopMessages get() = dev.contralto.core.i18n.LoopMessages.of(lang)

    /** The running command's [GuidedRun]; dropped when it ends. */
    @Volatile private var guided: GuidedRun? = null

    /**
     * Runs a spoken/typed command. Cancels any running command first. A leading mode prefix
     * (「裏で」「画面で」…) is stripped by [surfaces]; [mode] (debug) overrides it. The app's name in front
     * (「コントラルト、裏で…」, "Contralto, open …") is stripped first ([AppName]); the name alone is "not heard".
     */
    fun submit(command: String, mode: ExecutionMode? = null): Long {
        val addressed = AppName.strip(command)
        // 「表で見せて」 is not a command with the prefix 「表で」: it works on no surface, it moves one.
        val show = showResult?.takeIf { dev.contralto.core.mode.ShowResult.asked(addressed, langOf(addressed)) }
        val plan = if (show != null) null else surfaces?.plan(addressed, mode)
        val cmd = plan?.command ?: addressed
        val cmdLang = langOf(cmd)
        // Locked / screen off: only answers (time, status, arithmetic) run. Anything that needs the screen is held for
        // the unlock, and nothing is done on screen (no surface is entered either). A newer command replaces it.
        val needsScreen = cmd.isNotBlank() && !dev.contralto.core.mode.ScreenLock.answerOnly(cmd, cmdLang)
        val locked = needsScreen && runCatching { screenLocked() }.getOrDefault(false)
        if (locked) held.hold(Held(addressed, mode)) else if (needsScreen) held.clear()
        // The language is known before the execution surface is entered: its notices (background, split) use it.
        return launch(cmd.length, if (locked) null else plan, cmdLang,
            answerWithoutScreen = { trace -> if (locked) null else deviceAnswer(cmd, trace) },
            kept = cmd.takeIf { !locked && show == null && it.isNotBlank() },
        ) { trace, stop ->
            when {
                locked -> { say(m.unlockToContinue); Outcome("locked", m.unlockToContinue) }
                cmd.isBlank() -> Outcome("refused", m.notHeard)
                show != null -> {
                    trace.tier = Tier.RULES.name
                    val (ok, said) = show()
                    say(said)
                    Outcome(if (ok) "ok" else "refused", said, ok = ok)
                }
                else -> runCommand(cmd, trace, stop)
            }
        }
    }

    /**
     * Runs fixed actions (debug entry). They still go through the SafetyPolicy, and there is no
     * confirmation channel: a Confirm verdict is reported as "declined" and NOT executed.
     */
    fun submitActions(actions: List<Action>, mode: ExecutionMode? = null): Long = launch(0, surfaces?.plan("", mode)) { trace, stop ->
        trace.tier = "DEBUG"
        val screen = snapshot(trace)
        runSequence(actions, screen, trace, stop, confirmWith = null)
    }

    fun stop(): Boolean = synchronized(lock) {
        held.clear() // a stop word also drops a command waiting for the unlock
        val c = current ?: return false
        c.stop.set(true)
        c.job.cancel(Stopped())
        Log.i(TAG, "STOP requested for cmd ${c.id}")
        true
    }

    /** The owner is about to say something to the running command: it holds still. False: it cannot take words now. */
    fun hold(): Boolean = synchronized(lock) { current }?.steer?.hold() == true

    /** Nothing was said: the command goes on as before. */
    fun release() { synchronized(lock) { current }?.steer?.release() }

    /**
     * What the owner said to the running command. It goes on from where it is with these words added; a stop word stops it.
     * False: there is no command that can take them.
     */
    fun correct(words: String): Boolean {
        val c = synchronized(lock) { current } ?: return false
        if (Steer.isStop(words)) return stop()
        return c.steer.add(AppName.strip(words))
    }

    fun shutdown() { stop(); scope.cancel() }

    private fun launch(
        chars: Int, plan: SurfacePlan?, cmdLang: Lang? = null,
        answerWithoutScreen: ((CommandTrace) -> Outcome?)? = null,
        /** The command's words, if the talk may go on from it. */
        kept: String? = null,
        body: suspend (CommandTrace, AtomicBoolean) -> Outcome,
    ): Long = synchronized(lock) {
        val prev = current
        prev?.stop?.set(true)
        prev?.job?.cancel(Stopped())
        val id = ids.incrementAndGet()
        val stop = AtomicBoolean(false)
        val steering = Steer()
        // Held from here (the caller's thread, CPU awake) until the command's metric is written: with the screen off
        // nothing else keeps the CPU running, and a sleeping CPU froze a command mid-way (no metric, nothing said).
        runCatching { keepAwake(true) }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            // A previous command abandoned by the watchdog never blocks this one; its body is cancelled separately.
            prev?.job?.join()
            val trace = CommandTrace(metrics, id, chars)
            if (cmdLang != null) { lang = cmdLang; CommandLang.current = cmdLang }
            saidInCommand = false
            lastSaid = null; unkept = false; refersBack = false
            quietSince = clockMs(); progress = dev.contralto.core.mode.Progress()
            steer = steering
            var out = Outcome("error", m.internalError)
            var work: Deferred<Outcome>? = null
            try {
                val answer = answerWithoutScreen?.invoke(trace)
                val refusal = if (answer == null && plan != null) surfaces?.enter(plan) else null
                // A split screen that sent the command there has said so itself.
                startUnsaid = plan?.mode == dev.contralto.core.mode.ExecutionMode.BACKGROUND && surfaces?.inBackground == true
                onStart(id)
                out = if (answer != null) { if (!saidInCommand) say(answer.message); answer }
                else if (refusal != null) { say(refusal); Outcome("refused", refusal) } else {
                    // The body runs apart from this job, so a body stuck in a blocking call cannot keep the command
                    // from ending: the watchdog ends it, and the metric and the spoken result follow below.
                    val w = scope.async { body(trace, stop) }
                    work = w
                    awaitWatched(w, trace, stop)
                }
            } catch (e: SplitEnded) {
                // Calm: the owner just closed the split; nothing went wrong.
                say(mm.splitEnded)
                out = Outcome("stopped", mm.splitEnded)
            } catch (e: CancellationException) {
                out = Outcome("stopped", m.stopped)
            } catch (e: Exception) {
                Log.e(TAG, "command $id failed", e)
                out = Outcome("error", m.error(e::class.simpleName))
            } finally {
                withContext(NonCancellable) {
                    steering.open = false
                    work?.let { w ->
                        if (w.isActive) {
                            stop.set(true)
                            w.cancel(Stopped())
                            // Let it wind down (as before, when it was a child); a body stuck in a blocking call is left.
                            withTimeoutOrNull(WIND_DOWN_MS) { w.join() }
                        }
                    }
                    // Every command ends with a spoken result: a failure nothing was said about says its message. Not a
                    // stop (the owner stopped it, or a newer command replaced it and is speaking now).
                    if (!out.ok && out.code != "stopped" && !saidInCommand && out.message.isNotBlank()) say(out.message)
                    // Done in the background: the owner's screen shows nothing of it, so it is said.
                    if (out.ok && !saidInCommand && surfaces?.inBackground == true)
                        say(out.message.takeUnless { it.isBlank() || it == m.done } ?: mm.doneInBackground)
                    guided = null
                    if (kept != null) runCatching { keepTalk(kept, out, trace) }.onFailure { talk.clear() }
                    trace.finish(out.code)
                    runCatching { surfaces?.exit() }.onFailure { Log.w(TAG, "surface exit failed", it) }
                    onFinish(CommandResult(id, out.code, trace.tier, out.message, trace.totalMs(),
                        trace.stageTotalsNs.mapValues { Metrics.ms(it.value) }))
                    synchronized(lock) { if (current?.id == id) current = null }
                }
            }
        }
        // On completion, also when cancelled before it ever ran (a newer command / STOP right away).
        job.invokeOnCompletion { runCatching { keepAwake(false) } }
        current = Running(id, stop, job, steering)
        job.start()
        id
    }

    /**
     * Waits for the command's body, but not forever: when no stage has ended for [stallMs] (a blocking call that does
     * not return), the body is stopped and abandoned, and the command ends as "timeout" with a spoken message.
     */
    private suspend fun awaitWatched(w: Deferred<Outcome>, trace: CommandTrace, stop: AtomicBoolean): Outcome {
        val tick = (stallMs / 4).coerceIn(10, WATCH_TICK_MS)
        while (true) {
            withTimeoutOrNull(tick) { w.await() }?.let { return it }
            if (trace.idleMs() >= stallMs) {
                Log.w(TAG, "command ${trace.cmdId}: no progress for ${trace.idleMs()} ms; abandoned")
                metrics.emit("watchdog") { put("cmd", trace.cmdId); put("idleMs", trace.idleMs()) }
                stop.set(true)
                w.cancel(Stopped())
                say(m.timedOut)
                return Outcome("timeout", m.timedOut)
            }
        }
    }

    private fun stopNow(stop: AtomicBoolean) { if (stop.get()) throw Stopped() }

    /** Between two steps: ends here when stopped, waits while the owner speaks, and turns to what they added. */
    private suspend fun checkStop(stop: AtomicBoolean) {
        stopNow(stop)
        steer.free()
        stopNow(stop)
        if (steer.has && !course.inline) throw Redirected()
    }

    /** Action signature for [dev.contralto.core.mode.LoopGuard]: kind + target node (no text). */
    private fun loopSig(a: Action): String = when (a) {
        Action.Back -> "Back"
        is Action.ClickNode -> "ClickNode:${a.nodeId}"
        is Action.Tap -> "Tap:${a.x / 50},${a.y / 50}"
        else -> a::class.simpleName ?: "?"
    }

    private suspend fun snapshot(trace: CommandTrace): ScreenSnapshot {
        val s = trace.stage("snapshot", { s: ScreenSnapshot -> mapOf("nodes" to s.nodes.size, "secure" to (if (s.secure) 1 else 0)) }) {
            executor.snapshot()
        }
        trace.nodes = s.nodes.size
        // A screen without nodes was not read: nothing of it can be quoted later.
        if (s.nodes.isNotEmpty()) trace.seen += s.packageName
        return s
    }

    /** Between two screens there may be no window to read (a blank page of no known app): waits a little for the next one. */
    private suspend fun drawn(first: ScreenSnapshot, trace: CommandTrace, stop: AtomicBoolean): ScreenSnapshot {
        var s = first
        var waits = 0
        while (s.packageName.isEmpty() && s.nodes.isEmpty() && !s.secure && waits < BLANK_WAITS) {
            waits++
            delay(BLANK_WAIT_MS)
            checkStop(stop)
            s = snapshot(trace)
        }
        return s
    }

    /** Reads an app that has just come up until it shows something and two looks in a row are alike, for at most [DRAW_MS]. */
    private suspend fun opened(first: ScreenSnapshot, trace: CommandTrace, stop: AtomicBoolean): ScreenSnapshot {
        var s = first
        val t0 = System.nanoTime()
        while (!s.secure && (System.nanoTime() - t0) / 1_000_000 < DRAW_MS) {
            delay(BLANK_WAIT_MS)
            checkStop(stop)
            val now = snapshot(trace)
            val still = ResolverHints.sameContent(s, now) && now.nodes.any { !it.text.isNullOrBlank() || !it.contentDescription.isNullOrBlank() }
            s = now
            if (still) break
        }
        return s
    }

    /** Device status and spoken arithmetic are available even without a virtual display. */
    private fun deviceAnswer(command: String, trace: CommandTrace): Outcome? {
        if (deviceStatus != null) dev.contralto.core.mode.DeviceStatus.parse(command, lang)
            // While navigating, any 何時 question is for the navigation (ETA), not the clock.
            ?.takeUnless { it == dev.contralto.core.mode.DeviceStatus.Query.TIME && navigationActive() }
            ?.let { q ->
            // Unreadable → say so; never hand a status question to the brain's screenshot guess.
            val said = deviceStatus.invoke(q)
            trace.tier = Tier.RULES.name
            return Outcome(if (said != null) "answer" else "refused", said ?: mm.statusUnknown, ok = said != null)
        }
        // Before any model: it would open the notification shade and send what it shows.
        if (notices != null) dev.contralto.core.ask.NoticeAsk.parse(command, lang)?.let { q ->
            trace.tier = Tier.RULES.name
            val ok = notices.invoke(q, lang)
            saidInCommand = true
            unkept = true
            return Outcome(if (ok) "answer" else "refused", if (ok) m.done else "", ok = ok)
        }
        // 0-. Spoken arithmetic (「12かける3は？」); 「電卓で…」 keeps the Calculator path.
        dev.contralto.core.mode.Arithmetic.answer(command, lang)?.let { said ->
            trace.tier = Tier.RULES.name
            return Outcome("answer", said, ok = true)
        }
        return null
    }

    private suspend fun runCommand(command: String, trace: CommandTrace, stop: AtomicBoolean): Outcome {
        course = Course(command)
        return try { runAsSaid(command, trace, stop) } catch (e: Redirected) {
            // Said while rules, a recipe or one goal of several were at work: the brain goes on from this screen.
            trace.tier = Tier.BRAIN.name
            brainLoop(command, snapshot(trace), trace, stop, course.ran.toList())
        }
    }

    private suspend fun runAsSaid(command: String, trace: CommandTrace, stop: AtomicBoolean): Outcome {
        DrivingContext.command = command
        refersBack = dev.contralto.core.mode.Talk.refers(command) && talk.recent().isNotEmpty()
        val screen0 = snapshot(trace)
        checkStop(stop)
        if (screen0.packageName == dev.contralto.core.mode.Driving.MAPS) DrivingContext.navigating = dev.contralto.core.mode.Driving.isNavigating(screen0)

        // 0-. Settings pages by name (「設定でWi-Fiを開いて」): the page's system intent, never a hunt through menus.
        //    Not opened as said (no such page here, or the split got hidden): spoken as such, never counted as ok.
        dev.contralto.core.mode.SettingsPages.parse(command, lang)?.let { page -> openSettingsPage?.invoke(page, command) }?.let { o ->
            trace.tier = Tier.RULES.name
            say(o.said)
            return if (o.ok) Outcome("ok", o.said, ok = true) else Outcome(o.outcome, o.said)
        }

        // 0. Driving (Google Maps navigation): ETA / next turn / distance / route are read from the Maps pane's nodes,
        //    never by touching anything; if they are not readable there Contralto says so (no searching while driving).
        // 0a. Layout commands: Contralto builds / ends the split or pop-up the owner asked for (tier 0, no model).
        LayoutOutcome.blocked = false
        LayoutOutcome.notFound = false
        layouts?.invoke(command)?.let { said ->
            trace.tier = Tier.RULES.name
            say(said)
            // A layout refused by the safety rules is spoken as such and counted as blocked; an app it named that is
            // not on the phone as not_found. Neither is ok.
            return when {
                LayoutOutcome.blocked -> Outcome("blocked", said)
                LayoutOutcome.notFound -> Outcome("not_found", said)
                else -> Outcome("ok", said, ok = true)
            }
        }

        val nav = dev.contralto.core.mode.Driving.parse(command, lang,
            navigating = { screen0.packageName == dev.contralto.core.mode.Driving.MAPS || navigationActive() })
        DrivingContext.confirmed = false
        if (nav != null && nav.readOnly) {
            trace.tier = Tier.RULES.name
            val text = if (screen0.packageName == dev.contralto.core.mode.Driving.MAPS) dev.contralto.core.mode.Driving.answer(nav, screen0.nodes, lang) else null
            val said = text ?: mm.navUnreadable
            debugLog(navLogLine(nav, text != null, said))
            say(said)
            return Outcome(if (text != null) "answer" else "refused", said, ok = text != null)
        }
        // 0b. 「新宿駅までナビして」「目的地を東京駅に変えて」: confirm, then hand the place to Maps by intent (tier 0; the
        //     destination is never typed). Declined / no answer → nothing changes.
        if (nav is dev.contralto.core.mode.Driving.Nav.SetDestination && navigateTo != null) {
            trace.tier = Tier.RULES.name
            val navigating = screen0.packageName == dev.contralto.core.mode.Driving.MAPS && dev.contralto.core.mode.Driving.isNavigating(screen0)
            val yes = confirmer?.confirm(dev.contralto.core.mode.Driving.destinationQuestion(nav.place, navigating, lang)) == true
            if (!yes) { say(m.cancelled); return Outcome("declined", m.cancelled) }
            val problem = navigateTo.invoke(nav.place, null)
            val said = problem ?: mm.navStarted(nav.place)
            say(said)
            return Outcome(if (problem == null) "ok" else "exec_failed", said, ok = problem == null)
        }
        // 0c. Other state-changing navigation commands: ask BEFORE touching anything (no yes → nothing happens).
        if (nav != null && !nav.readOnly) {
            val avoid = nav == dev.contralto.core.mode.Driving.Nav.AvoidTolls
            val q = if (avoid) dev.contralto.core.mode.Driving.avoidQuestion(dev.contralto.core.mode.Driving.avoidCodes(command, lang), lang)
                else dev.contralto.core.mode.Driving.confirmQuestion(nav, lang)
            if (q != null) {
                val yes = confirmer?.confirm(q) == true
                if (!yes) { trace.tier = Tier.RULES.name; say(m.cancelled); return Outcome("declined", m.cancelled) }
                DrivingContext.confirmed = true
            }
            // 「ナビを終了して」: close Maps' search if it is over the navigation, then press the exit control (≤ 3 taps).
            if (nav == dev.contralto.core.mode.Driving.Nav.StopNavigation) {
                trace.tier = Tier.RULES.name
                var s = screen0
                repeat(3) {
                    checkStop(stop)
                    if (s.packageName != dev.contralto.core.mode.Driving.MAPS) return@repeat
                    val step = dev.contralto.core.mode.Driving.endStep(s.nodes) ?: return@repeat
                    val r = executor.execute(Action.ClickNode(step.nodeId))
                    if (!r.ok) return@repeat
                    if (step is dev.contralto.core.mode.Driving.EndStep.Exit) {
                        say(mm.navEnded)
                        return Outcome("ok", mm.navEnded, ok = true)
                    }
                    kotlinx.coroutines.delay(600)
                    s = snapshot(trace)
                }
                say(mm.navEndNotFound)
                return Outcome("exec_failed", mm.navEndNotFound)
            }
            // 「有料道路を避けて」: re-issue the navigation to the destination Contralto set, with avoid= (no tapping in Maps).
            if (avoid && navigateTo != null) {
                trace.tier = Tier.RULES.name
                val dest = currentDestination() ?: run {
                    say(mm.destUnknown)
                    return Outcome("refused", mm.destUnknown)
                }
                val problem = navigateTo.invoke(dest, dev.contralto.core.mode.Driving.avoidCodes(command, lang))
                val said = problem ?: mm.routeChanged
                say(said)
                return Outcome(if (problem == null) "ok" else "exec_failed", said, ok = problem == null)
            }
        }

        // 0d. A question about mail or calendar content: its own read-only loop, never the cache or the brain loop.
        if (ask?.takes(command, lang) == true) return askMail(ask, command, trace, stop)!!

        // From here on the work can go on with other words.
        steer.open = true

        // 1. Recipe cache. Brain runs are cached one step per screen, so keep looking up on each
        //    new screen until there is no recipe (≤ MAX_BRAIN_STEPS steps).
        var screen = screen0
        val cached = trace.stage("cacheLookup", { r: List<Action>? -> mapOf("hit" to (if (r != null) 1 else 0)) }) {
            if (refersBack) null else cache.lookup(command, screen0)
        }
        if (cached != null && cached.isNotEmpty()) {
            trace.tier = Tier.RECIPE_CACHE.name
            var out = runSequence(cached, screen0, trace, stop)
            var steps = 1
            val chain = multiStep.contains(command)
            while (chain && out.ok && steps < MAX_BRAIN_STEPS) {
                checkStop(stop)
                val s = snapshot(trace)
                val next = trace.stage("cacheLookup") { cache.lookup(command, s) } ?: break
                if (next.isEmpty()) break
                out = runSequence(next, s, trace, stop)
                steps++
            }
            // A chain must end where the recorded run ended; otherwise let the brain finish from here.
            val end = if (chain && out.ok) multiStep.endSignature(command) else null
            if (end != null) {
                val s = snapshot(trace)
                if (ScreenSignature.of(s) != end) {
                    Log.i(TAG, "recipe chain ended on another screen; brain continues")
                    metrics.emit("retry") { put("cmd", trace.cmdId); put("type", "chainEnd"); put("n", steps); put("resolved", 0) }
                    trace.tier = Tier.BRAIN.name
                    return brainLoop(command, s, trace, stop, cached.map { screen0 to it })
                }
            }
            if (out.ok || out.code == "blocked" || out.code == "declined" || steps > 1) return out
            Log.i(TAG, "cached recipe failed (${out.code}); falling back to rules/brain")
            screen = snapshot(trace)
        }

        // 1b. 「設定で、このスマホの型番が分かる画面を出して」: a described page is no label tier 0 could tap (it would only scroll).
        if (SettingsAsk.describes(command) && resolver.resolve(command, screen, apps()) !is Resolution.Resolved) {
            settingsPage(command, screen, trace, stop)?.let { return it }
        }

        // 2. Multi-step commands that tier 0 can split (「電卓で12かける3を計算して」, 「設定でディスプレイを開いて、…」).
        //    A command naming two or more apps that tier 0 cannot do alone goes to the plan level (goals).
        if (plansEnabled()) {
            val plan = trace.stage("plan") { CommandPlanner.plan(command, apps(), lang) }
            val crossApp = goalsEnabled() && CrossApp.isCrossApp(command, apps(), lang)
            if (plan != null && !(crossApp && plan.steps.any { it is PlanStep.Brain })) return runPlan(command, plan, screen, trace, stop)
            if (crossApp && brainProvider()?.worksWhole != true) runGoals(command, screen, trace, stop)?.let { return it }
        }

        // 3. Rules (tier 0), with one re-snapshot for a transient screen and a bounded scroll-and-retry.
        val t0 = tier0(command, screen, trace, stop)
        screen = t0.screen
        val res = t0.resolution
        if (res is Resolution.Resolved) {
            trace.tier = res.tier.name
            val out = runSequence(res.actions, screen, trace, stop)
            // A launch of one of several same-named apps (decided by the user's choice) is not cached: clearing the
            // choices must really forget it.
            if (out.ok && res.tier != Tier.RECIPE_CACHE && !launchesSameNamedApp(res.actions)) {
                recordRecipe(command, screen, res.actions, trace)
            }
            return out
        }

        // 3b. 「ユーチューブを開いて」 with several apps of that name: ask which one (voice or tap), remember the answer.
        if (chooser != null) {
            AppChoice.ambiguousLaunch(command, apps(), lang)?.let { q -> return chooseApp(q, screen, trace, stop) }
        }

        settingsPage(command, screen, trace, stop)?.let { return it }

        // 3c. A question that nothing above answered and that names no source (「眼科って何日？」): one closed choice by the
        //     owner's server. Only when it says "own mail or calendar" the lists are searched; nothing there = go on below.
        if (surfaces?.inBackground != true && ask?.mayTake(command, lang) == true) {
            val own = trace.stage("askKind", { r: Boolean -> mapOf("own" to (if (r) 1 else 0)) }) { ask.isOwn(command) }
            checkStop(stop)
            if (own) {
                askMail(ask, command, trace, stop, from = screen)?.let { return it }
                screen = snapshot(trace)
            }
        }

        // 4. Brain (tier 1). "設定で…" / "Chromeで…": open the named app first (a rule, no model), so the
        //    brain starts there instead of hunting for the app on the home screen.
        sayStarted(command)
        trace.tier = Tier.BRAIN.name
        val pre = mutableListOf<Pair<ScreenSnapshot, Action>>()
        val lead = RuleResolver.leadingApp(command, apps(), lang)
        if (lead != null && screen.packageName != lead.packageName) {
            val launch = Action.LaunchApp(lead.packageName)
            // Still the screen an earlier command left behind, and nothing was done on it.
            val untouched = screen === screen0 && trace.actions == 0
            gate(launch, screen, trace, stop, confirmer)?.let { return it }
            val r = trace.stage("execute", { r: dev.contralto.core.ExecResult -> mapOf("ok" to (if (r.ok) 1 else 0), "settleMs" to executor.lastSettleMs) }) { executor.execute(launch) }
            trace.actions++
            if (r.ok) {
                pre += screen to launch
                // No brain was given that screen, so nothing can quote it: it does not make the new app private.
                // If its app is in fact still in front, the next snapshot adds it again.
                if (untouched) trace.seen.clear()
                screen = snapshot(trace)
            }
        }
        return brainLoop(command, screen, trace, stop, pre)
    }

    /**
     * The answer holds mail text: spoken only. The status line, the metrics and the result get fixed words and numbers.
     * [from]: the screen before, for a question only the model took for one about the mail. Null is returned (only then)
     * when nothing fitted and that app is in front again, so that the command can go on as if nothing had happened. The
     * brain must never start on the mail app's screen: if the way back fails, "nothing found" is said instead.
     */
    private suspend fun askMail(hook: AskHook, command: String, trace: CommandTrace, stop: AtomicBoolean, from: ScreenSnapshot? = null): Outcome? {
        trace.tier = "ASK"
        unkept = true
        // Read-only by construction: its question is never handed to a loop that can act.
        steer.open = false
        val access = object : AskAccess {
            override suspend fun snapshot() = executor.snapshot()
            override suspend fun execute(action: Action) = executor.execute(action).ok.also { trace.actions++ }
            override suspend fun exact(action: Action, target: dev.contralto.core.ask.Target) = executor.exact(action, target).also { trace.actions++ }
            override suspend fun exactScroll(area: dev.contralto.core.ask.Target, down: Boolean) = executor.exactScroll(area, down).also { trace.actions++ }
            override suspend fun probeSecure() = executor.probeSecure()
            override suspend fun confirm(question: String) = confirmer?.confirm(question) == true
            override fun checkStop() = stopNow(stop)
            override fun progress(text: String) = say(text)
        }
        val r = trace.stage("ask", { r: dev.contralto.core.ask.AskResult ->
            mapOf("steps" to r.steps, "modelMs" to r.modelMs, "opened" to r.opened, "held" to r.held.size, "end" to r.end.ordinal)
        }) { hook.answer(command, lang, access, sure = from == null) }
        checkStop(stop)
        if (from != null && r.passOn && backTo(from, trace, stop)) return null
        saidInCommand = true
        speakOnly(r.speech)
        val ok = r.end == dev.contralto.core.ask.AskEnd.ANSWERED || r.end == dev.contralto.core.ask.AskEnd.NOTHING
        return Outcome(if (ok) "ok" else "ask_failed", if (ok) m.done else "", ok = ok)
    }

    /** Brings the app of [from] to the front again (its task, where it was). False when it is not seen there. */
    private suspend fun backTo(from: ScreenSnapshot, trace: CommandTrace, stop: AtomicBoolean): Boolean {
        val pkg = from.packageName
        if (pkg.isEmpty()) return false
        if (executor.snapshot().packageName == pkg) return true
        // A home screen is no app that can be launched.
        val way = if (apps().any { it.packageName == pkg }) Action.LaunchApp(pkg) else Action.Home
        if (!executor.execute(way).ok) return false
        trace.actions++
        repeat(8) {
            checkStop(stop)
            if (executor.snapshot().packageName == pkg) return true
            delay(250)
        }
        return false
    }

    private class Tier0(val resolution: Resolution, val screen: ScreenSnapshot)

    /**
     * Tier-0 rules for [command] on [first], with one re-snapshot for a transient screen and a bounded
     * scroll-and-retry when the target is not on screen but a scrollable container is.
     */
    private suspend fun tier0(command: String, first: ScreenSnapshot, trace: CommandTrace, stop: AtomicBoolean): Tier0 {
        var screen = first
        val apps = trace.stage("apps") { apps() }
        var res = trace.stage("resolve") { resolver.resolve(command, screen, apps) }
        checkStop(stop)
        if (res is Resolution.NeedsBrain && ResolverHints.isScreenMiss(res.hint) && ResolverHints.looksTransient(screen)) {
            delay(TRANSIENT_RETRY_MS)
            checkStop(stop)
            screen = snapshot(trace)
            res = trace.stage("resolve") { resolver.resolve(command, screen, apps) }
            emitRetry(trace, "resnapshot", 1, res is Resolution.Resolved)
            checkStop(stop)
        }
        // The target is there but momentarily zero-size / off-screen (the calculator re-lays its keypad right after
        // クリア on the cover screen). On a screen without lists, wait for the layout instead of calling the brain.
        var waits = 0
        while (res is Resolution.NeedsBrain && res.hint.contains(UNUSABLE_HINT) && waits < UNUSABLE_RETRIES &&
            ResolverHints.scrollAreas(screen).isEmpty()) {
            waits++
            delay(UNUSABLE_WAIT_MS)
            checkStop(stop)
            screen = snapshot(trace)
            res = trace.stage("resolve") { resolver.resolve(command, screen, apps) }
        }
        if (waits > 0) emitRetry(trace, "unusable", waits, res is Resolution.Resolved)
        var scrolls = 0
        // One area per pane (two-pane Settings: the item may be in either list), visited round-robin;
        // an area whose swipe moved nothing is at its end and dropped. Without areas: plain Scroll(DOWN).
        // An area that used its own budget is dropped too, so a long list (the last row of the Settings menu)
        // gets most of the swipes once the short pane next to it has ended.
        val areas = ResolverHints.scrollAreas(screen).toMutableList()
        val used = MutableList(areas.size) { 0 }
        var next = 0
        while (res is Resolution.NeedsBrain && ResolverHints.scrollMayReveal(res.hint) && scrolls < MAX_SCROLL_RETRIES) {
            if (areas.isEmpty() && scrolls > 0) break
            if (areas.isNotEmpty()) {
                val full = next % areas.size
                if (used[full] >= MAX_SCROLLS_PER_AREA) { areas.removeAt(full); used.removeAt(full); next = full; continue }
            }
            val idx = if (areas.isEmpty()) -1 else next % areas.size
            val scroll: Action = if (idx < 0) Action.Scroll(Direction.DOWN) else ResolverHints.swipeUpIn(areas[idx])
            gate(scroll, screen, trace, stop, confirmer)?.let { return Tier0(Resolution.NeedsBrain("scroll gated"), screen) }
            val r = trace.stage("execute", { r: dev.contralto.core.ExecResult -> mapOf("ok" to (if (r.ok) 1 else 0), "settleMs" to executor.lastSettleMs) }) { executor.execute(scroll) }
            trace.actions++
            scrolls++
            if (idx >= 0) used[idx]++
            if (!r.ok) break
            val before = screen
            screen = snapshot(trace)
            checkStop(stop)
            if (ResolverHints.sameContent(before, screen)) {
                if (idx < 0) break // end of the list
                areas.removeAt(idx) // this pane is at its end; the following one moved into its index
                used.removeAt(idx)
                next = idx
                continue
            }
            next = idx + 1
            res = trace.stage("resolve") { resolver.resolve(command, screen, apps) }
        }
        if (scrolls > 0) emitRetry(trace, "scroll", scrolls, res is Resolution.Resolved)
        return Tier0(res, screen)
    }

    /**
     * Tier 0 found nothing for a command that asks to see something in the phone's settings ([SettingsAsk.enters]: code
     * decides that, never the model): one question to a remote model, "which of these pages?". Code maps the key to a
     * fixed intent and the command ends there: nothing is tapped. When the model says that the owner wants to be told a
     * fact, the normal loop goes on from that page. Null (not such a command, NONE, no answer, no such page on this
     * phone): the normal loop.
     */
    private suspend fun settingsPage(command: String, screen: ScreenSnapshot, trace: CommandTrace, stop: AtomicBoolean): Outcome? {
        val open = openSettingsPage ?: return null
        if (trace.pageAsked || surfaces?.inBackground == true || !SettingsAsk.enters(command, apps(), lang)) return null
        val model = brainProvider() as? PageChooser ?: return null
        trace.pageAsked = true
        val choice = trace.stage("pageChoice") { try { model.choosePageFor(command) } catch (e: java.io.IOException) { null } }
        checkStop(stop)
        metrics.emit("pageChoice") { put("cmd", trace.cmdId); put("page", choice?.page?.name ?: "none"); put("tell", if (choice?.tell == true) 1 else 0) }
        val page = choice?.page ?: return null
        gate(Action.LaunchApp(SettingsPages.SETTINGS), screen, trace, stop, confirmer)?.let { return it }
        val o = open(page, SettingsPages.byName(page, lang)) ?: return null
        if (o.outcome == SettingsPages.UNAVAILABLE) return null
        trace.tier = Tier.BRAIN.name
        if (o.ok && settingsPageStayed?.invoke() == false) {
            checkStop(stop)
            say(mm.settingsClosed)
            return Outcome(SettingsPages.CLOSED, mm.settingsClosed)
        }
        checkStop(stop)
        if (o.ok && choice.tell) return brainLoop(command, snapshot(trace), trace, stop)
        say(o.said)
        return if (o.ok) Outcome("ok", o.said, ok = true) else Outcome(o.outcome, o.said)
    }

    private fun onlyOpenedSettings(done: List<Pair<ScreenSnapshot, Action>>) =
        done.all { (it.second as? Action.LaunchApp)?.packageName == SettingsPages.SETTINGS }

    /**
     * [tier0] for the first step in an app just opened. An app resumes where it was left (Settings on the cover
     * screen reopens its last sub-page, the calculator its history panel), so when the target is not there, go
     * Back inside the app (at most [MAX_UP_BACKS], each through the SafetyPolicy) and look again. Leaving the app
     * that way relaunches it once.
     */
    private suspend fun tier0InApp(command: String, first: ScreenSnapshot, pkg: String, trace: CommandTrace, stop: AtomicBoolean): Tier0 {
        var start = first
        // Inside a split pane: no Back-based retries (Back on an app's last activity ends the owner's split screen).
        var backs = if (surfaces?.confinedToPane == true) MAX_UP_BACKS else 0
        // The app's task may resume on another app's page it opened (Settings → バッテリー leaves Device Care on top):
        // go Back to the app itself first, never acting on the other app's screen.
        while (start.packageName != pkg && start.packageName.isNotEmpty() && backs < MAX_UP_BACKS) {
            val out = runSequence(listOf(Action.Back), start, trace, stop)
            if (!out.ok) break
            backs++
            start = snapshot(trace)
        }
        if (start.packageName != pkg) {
            if (backs > 0) emitRetry(trace, "up", backs, false)
            return Tier0(Resolution.NeedsBrain("intent=tap target=… reason=not in the launched app"), start)
        }
        var t = tier0(command, start, trace, stop)
        while (t.resolution !is Resolution.Resolved && backs < MAX_UP_BACKS && t.screen.packageName == pkg) {
            if (t.resolution.let { it is Resolution.NeedsBrain && it.hint.contains("gated") }) break
            val out = runSequence(listOf(Action.Back), t.screen, trace, stop)
            if (!out.ok) break
            backs++
            var s = snapshot(trace)
            if (s.packageName != pkg) {
                val l = runSequence(listOf(Action.LaunchApp(pkg)), s, trace, stop)
                if (!l.ok) break
                s = awaitPackage(pkg, trace, stop)
                t = tier0(command, s, trace, stop)
                break
            }
            t = tier0(command, s, trace, stop)
        }
        if (backs > 0) emitRetry(trace, "up", backs, t.resolution is Resolution.Resolved)
        return t
    }

    /**
     * Runs a [CommandPlan]: fixed actions and tier-0 sub-commands, each against the screen current at that moment
     * and each through the SafetyPolicy. A required step tier 0 cannot do hands the whole command to the brain,
     * with what was done so far as its history; a [PlanStep.Brain] step hands it the rest of the command.
     */
    private suspend fun runPlan(command: String, plan: CommandPlan, first: ScreenSnapshot, trace: CommandTrace, stop: AtomicBoolean): Outcome {
        sayStarted(command)
        trace.tier = Tier.RULES.name
        trace.planSteps = plan.steps.size
        var screen = first
        val done = mutableListOf<Pair<ScreenSnapshot, Action>>()
        var fresh = false
        var launched: String? = null // the app just started, until a step in it resolves
        for ((i, step) in plan.steps.withIndex()) {
            checkStop(stop)
            if (i > 0 && !fresh) screen = snapshot(trace)
            fresh = false
            when (step) {
                is PlanStep.Act -> {
                    val out = runSequence(listOf(step.action), screen, trace, stop)
                    if (!out.ok) return out
                    done += screen to step.action
                    // The next step reads the launched app, not the launcher it was started from: the settle may
                    // end while the old window is still the one being reported.
                    val pkg = (step.action as? Action.LaunchApp)?.packageName
                    if (pkg != null) { screen = awaitPackage(pkg, trace, stop); fresh = true; launched = pkg }
                }
                is PlanStep.Rule -> {
                    var t0 = if (launched != null && !step.optional) tier0InApp(step.command, screen, launched, trace, stop)
                        else tier0(step.command, screen, trace, stop)
                    // The page the previous step opened may still be sliding in: look once more before the brain.
                    if (t0.resolution !is Resolution.Resolved && !step.optional && i > 0) {
                        delay(TRANSIENT_RETRY_MS)
                        checkStop(stop)
                        t0 = tier0(step.command, snapshot(trace), trace, stop)
                        emitRetry(trace, "settle", 1, t0.resolution is Resolution.Resolved)
                    }
                    if (t0.resolution is Resolution.Resolved) launched = null
                    screen = t0.screen
                    val res = t0.resolution
                    if (res !is Resolution.Resolved) {
                        if (step.optional) continue
                        Log.i(TAG, "plan step $i not resolved by tier 0 (${(res as? Resolution.NeedsBrain)?.hint?.replace(Regex("target=\\S*"), "target=…")}; nodes=${screen.nodes.size} pkg=${screen.packageName}); handing the command to the brain")
                        if (onlyOpenedSettings(done)) settingsPage(command, screen, trace, stop)?.let { return it }
                        trace.tier = Tier.BRAIN.name
                        return brainLoop(command, screen, trace, stop, done)
                    }
                    val out = runSequence(res.actions, screen, trace, stop)
                    if (!out.ok) return out
                    res.actions.forEach { done += screen to it }
                }
                is PlanStep.Brain -> {
                    if (onlyOpenedSettings(done)) settingsPage(command, screen, trace, stop)?.let { return it }
                    trace.tier = Tier.BRAIN.name
                    return brainLoop(step.command, screen, trace, stop, done)
                }
                is PlanStep.ReadCalculator -> {
                    val shown = CalculatorDisplay.read(screen)
                    val ok = shown != null && (step.expected == null || CalculatorDisplay.same(shown, step.expected))
                    metrics.emit("calc") { put("cmd", trace.cmdId); put("read", if (shown != null) 1 else 0); put("match", if (ok) 1 else 0) }
                    if (shown == null) { say(m.calculated); return Outcome("ok", m.calculated, ok = true) }
                    say(m.answerIs(shown))
                    return if (ok) Outcome("ok", m.answerIs(shown), ok = true)
                    else Outcome("mismatch", m.calcMismatch)
                }
            }
        }
        return Outcome("ok", m.done, ok = true)
    }

    /** Snapshots until [pkg] is in front (at most [LAUNCH_WAIT_MS]); returns the last snapshot either way. */
    private suspend fun awaitPackage(pkg: String, trace: CommandTrace, stop: AtomicBoolean): ScreenSnapshot {
        val t0 = System.nanoTime()
        var s = snapshot(trace)
        while (s.packageName != pkg && (System.nanoTime() - t0) / 1_000_000 < LAUNCH_WAIT_MS) {
            checkStop(stop)
            delay(150)
            s = snapshot(trace)
        }
        if (s.packageName != pkg) Log.i(TAG, "launched $pkg but ${s.packageName} is still in front")
        return s
    }

    private suspend fun runSequence(
        actions: List<Action>, first: ScreenSnapshot, trace: CommandTrace, stop: AtomicBoolean,
        confirmWith: Confirmer? = confirmer,
    ): Outcome {
        var screen = first
        for ((i, a) in actions.withIndex()) {
            checkStop(stop)
            when (a) {
                is Action.Done -> return Outcome("ok", a.summary.ifBlank { m.done }, ok = true)
                is Action.Answer -> { say(a.text); continue }
                is Action.Refuse -> return Outcome("refused", a.reason)
                else -> {}
            }
            if (i > 0) screen = snapshot(trace) // screen changed: re-read before the safety check
            val gate = gate(a, screen, trace, stop, confirmWith)
            if (gate != null) return gate
            val r = trace.stage("execute", { r: dev.contralto.core.ExecResult -> mapOf("ok" to (if (r.ok) 1 else 0), "settleMs" to executor.lastSettleMs) }) { executor.execute(a) }
            trace.actions++
            if (!r.ok) return Outcome("exec_failed", m.execFailed(a::class.simpleName))
            course.ran += screen to a
        }
        return Outcome("ok", m.done, ok = true)
    }

    /** SafetyPolicy gate. Returns null when the action may run. */
    private suspend fun gate(a: Action, screen: ScreenSnapshot, trace: CommandTrace, stop: AtomicBoolean, confirmWith: Confirmer?): Outcome? {
        val v = trace.stage("safety") { policy.check(a, screen) }
        val agreed = trace.deleteAgreed.also { trace.deleteAgreed = null }
        when (v) {
            is Verdict.Allow -> {}
            // v.reason is an English code for the log; what is said and shown follows the command's language.
            is Verdict.Block -> {
                Log.i(TAG, "safety block: ${v.reason}")
                val said = m.blockedForSafety(m.safetyReason(v.reason))
                say(said)
                return Outcome("blocked", said)
            }
            is Verdict.Confirm -> if (agreed != null && v.reason.startsWith("delete control") && dev.contralto.core.safety.DeleteOnce.sameDeletion(agreed, a, screen)) {
                Log.i(TAG, "safety: the app's own question about the agreed deletion")
            } else {
                Log.i(TAG, "safety confirm: ${v.reason}")
                val c = confirmWith ?: return Outcome("declined", m.noConfirmChannel(m.safetyReason(v.reason)))
                // A reason that is already a question (「目的地を東京駅に変更しますか？」) is asked as it is.
                val q = if (SafetyReasons.isQuestion(v.reason)) v.reason else m.confirmQuestion(m.safetyReason(v.reason))
                val yes = trace.stage("confirm") { c.confirm(q) }
                if (!yes) return Outcome("declined", m.declined)
                if (a is Action.ClickNode && v.reason.startsWith("delete control")) trace.deleteAgreed = screen to a.nodeId
            }
        }
        checkStop(stop)
        return null
    }

    /** One goal of a cross-app command: the whole command, the shared working memory, what this goal must read. */
    private class GoalCtx(
        val overall: String, val memory: MutableMap<String, String>, val toRemember: List<String>, val last: Boolean,
        /** The app the goal works in: the screen leaving it ends the goal (it once walked from Settings into the account app). */
        val appPkg: String?,
        /** Remembered keys whose value could not be matched to the screen it was read from (read-back says so). */
        val unverified: MutableSet<String> = HashSet(),
    )

    /**
     * The plan level. The brain splits [command] into goals (app + what to do + values to remember); each goal runs
     * as its own brain loop in its app, with the working memory of the goals before it. A goal that ends badly or
     * does not read what it had to is a mismatch: the brain re-plans the rest once. Every action still goes through
     * the SafetyPolicy and the ToggleGuard; a write (save, send, Enter outside a search field) needs confirmation.
     * Returns null when there is no planner or the plan has fewer than two goals (the normal path then runs).
     */
    private suspend fun runGoals(command: String, first: ScreenSnapshot, trace: CommandTrace, stop: AtomicBoolean): Outcome? {
        val planner = brainProvider() as? Planner ?: return null
        sayStarted(command)
        val memory = LinkedHashMap<String, String>()
        course.memory = memory
        val unverified = HashSet<String>()
        val done = mutableListOf<String>()
        var replans = 0
        var ran = 0
        val t0 = System.nanoTime()
        fun report(out: Outcome, planned: Int): Outcome {
            // Counts and lengths only: goal texts and remembered values are user content.
            metrics.emit("goals") {
                put("cmd", trace.cmdId); put("planned", planned); put("ran", ran); put("done", done.size); put("replans", replans)
                put("memoryKeys", memory.size); put("memoryChars", memory.values.sumOf { it.length }); put("ok", if (out.ok) 1 else 0)
                put("ms", (System.nanoTime() - t0) / 1_000_000)
            }
            return out
        }
        var plan = askPlan(planner, PlanRequest(command, language = langCode(), seenPackages = trace.seen.toSet()), trace) ?: return null
        if (plan.goals.size < 2) return null
        trace.tier = Tier.BRAIN.name
        val planned = plan.goals.size
        var goals = plan.goals
        var screen = first
        var i = 0
        var last: Outcome? = null
        val readBack = HashSet<String>()
        while (i < goals.size) {
            checkStop(stop)
            if (ran >= MAX_GOALS_RUN) return report(Outcome("max_steps", m.goalFailed).also { say(it.message) }, planned)
            ran++
            val g = goals[i]
            val text = fill(g.goal, memory)
            if (readBackEnabled()) {
                // One utterance (TTS flushes its queue, so separate calls would cut each other off). Metrics: counts only.
                val texts = usedKeys(g.goal, memory).filter { readBack.add(it) }.map { readBackText(it, memory.getValue(it), it in unverified, lang) }
                if (texts.isNotEmpty()) {
                    speakOnly(texts.joinToString(if (lang == Lang.EN) ". " else "。"))
                    metrics.emit("readback") { put("cmd", trace.cmdId); put("goal", i); put("n", texts.size); put("chars", texts.sumOf { it.length }) }
                }
                checkStop(stop)
            }
            var problem: String? = null
            var goalPkg: String? = null
            if (g.app != null) {
                when (val m = AppMatcher.match(g.app!!, apps())) {
                    is AppMatcher.Result.Match -> if (screen.packageName != m.app.packageName.also { goalPkg = it }) {
                        val out = runSequence(listOf(Action.LaunchApp(m.app.packageName)), screen, trace, stop)
                        if (!out.ok) return report(out, planned)
                        screen = awaitPackage(m.app.packageName, trace, stop)
                    }
                    else -> problem = "the app \"${g.app}\" was not found on the phone"
                }
            }
            // A goal tier 0 can do alone (「電卓で{n}に10をかける」 once {n} is filled in) runs without the brain.
            // A value read as a phrase (「Android 17」) is tried as its number too: arithmetic needs digits.
            val rulePlan = if (problem == null && plansEnabled()) {
                val prefix = g.app?.let { CommandPlanner.inAppPrefix(it, lang) } ?: ""
                listOf(text, fill(g.goal, memory.mapValues { (_, v) -> firstNumber(v) ?: v })).distinct().firstNotNullOfOrNull { t ->
                    CommandPlanner.plan(prefix + t, apps(), lang)?.takeIf { it.ruleOnly }
                }
            } else null
            if (rulePlan != null) {
                val out = runPlan(text, rulePlan, screen, trace, stop)
                trace.tier = Tier.BRAIN.name
                if (out.code in HARD_STOPS) return report(out, planned)
                problem = if (out.ok) null else "it ended with ${out.code}"
                if (problem == null) last = out
            } else if (problem == null) {
                // 「端末情報でモデル名を読む」: tier 0 taps the place first (with the scroll retry), the brain does the rest.
                CommandPlanner.goalPlace(text, lang)?.let { place ->
                    if (AppMatcher.match(place, apps()) is AppMatcher.Result.Match) return@let
                    val t = if (goalPkg != null) tier0InApp("「$place」を押して", screen, goalPkg!!, trace, stop)
                        else tier0("「$place」を押して", screen, trace, stop)
                    screen = t.screen
                    val res = t.resolution
                    if (res is Resolution.Resolved) {
                        val out = runSequence(res.actions, screen, trace, stop)
                        if (!out.ok) return report(out, planned)
                        screen = snapshot(trace)
                    }
                }
                val out = brainLoop(text, screen, trace, stop,
                    goal = GoalCtx(command, memory, g.remember, last = i == goals.size - 1, appPkg = screen.packageName, unverified = unverified))
                if (out.code in HARD_STOPS) return report(out, planned)
                val missing = g.remember.filter { it !in memory }
                problem = when {
                    !out.ok -> "it ended with ${out.code}"
                    missing.isNotEmpty() -> "it did not read ${missing.joinToString(", ")}"
                    else -> null
                }
                if (problem == null) last = out
            }
            if (problem == null) {
                done += text
                i++
                if (i < goals.size) screen = snapshot(trace)
                continue
            }
            if (replans >= MAX_REPLANS) return report(Outcome("goal_failed", m.goalFailed).also { say(it.message) }, planned)
            replans++
            plan = askPlan(planner, PlanRequest(command, done.toList(), memory.keys.toList(), problem, langCode(), trace.seen.toSet()), trace)
                ?: return report(Outcome("brain_error", m.brainUnreachable), planned)
            goals = plan.goals
            if (goals.isEmpty()) return report(Outcome("goal_failed", m.goalFailed).also { say(it.message) }, planned)
            i = 0
            screen = snapshot(trace)
        }
        return report(last ?: Outcome("ok", m.done, ok = true), planned)
    }

    /**
     * A goal's screen is now another app (a row opened the account app, a link another app): Back out (at most 3
     * times, Back only) and end the goal as a mismatch, so the rest is re-planned instead of acting in that app.
     */
    private suspend fun leaveForeignApp(home: String, first: ScreenSnapshot, trace: CommandTrace, stop: AtomicBoolean): Outcome {
        metrics.emit("leftApp") { put("cmd", trace.cmdId) }
        var screen = first
        repeat(3) {
            if (screen.packageName == home) return@repeat
            checkStop(stop)
            gate(Action.Back, screen, trace, stop, confirmer)?.let { return it }
            executor.execute(Action.Back)
            trace.actions++
            screen = snapshot(trace)
        }
        return Outcome("left_app", "the goal left its app")
    }

    /**
     * type_text aimed at a node that cannot take text (seen: Chrome's back button) goes to the screen's only
     * editable field instead; with none or several the action is left as it is.
     */
    private fun retargetType(a: Action, screen: ScreenSnapshot): Action {
        if (a !is Action.TypeText || a.nodeId == null) return a
        val node = screen.nodes.firstOrNull { it.id == a.nodeId } ?: return a
        if (node.editable) return a
        val only = screen.nodes.filter { it.editable && it.visibleToUser }.singleOrNull() ?: return a
        return a.copy(nodeId = only.id)
    }

    /** What to open for the brain's launch_app; [userWords] = the user's whole command (no remembered screen text). */
    private fun resolveLaunch(
        a: Action.LaunchApp, userWords: String, screen: ScreenSnapshot, history: List<Action>, trace: CommandTrace,
    ): LaunchResolver.Result {
        val opened = history.mapNotNullTo(HashSet()) { (it as? Action.LaunchApp)?.packageName } + screen.packageName
        return LaunchResolver.resolve(a.packageName, userWords, apps(), opened).also { r ->
            if (r is LaunchResolver.Result.Launch && r.packageName == a.packageName) return@also
            metrics.emit("launchResolve") {
                put("cmd", trace.cmdId)
                when (r) {
                    is LaunchResolver.Result.Launch -> put("how", r.how)
                    is LaunchResolver.Result.NotOpened -> { put("how", "none"); put("matches", r.matches) }
                }
            }
        }
    }

    private fun alreadyTyped(a: Action.TypeText, history: List<Action>, screen: ScreenSnapshot): Boolean =
        !a.submit && history.any { it is Action.TypeText && it.text == a.text } &&
            screen.nodes.any { it.editable && it.text?.contains(a.text) == true }

    /** One planner call; null (and the user told) when the brain cannot be reached. */
    /**
     * Asks which of the tied apps to launch. The answer becomes the user's alias for the spoken name (not a recipe,
     * so clearing the choices really forgets it). Stop / no cancels; an unclear answer launches nothing.
     */
    private fun launchesSameNamedApp(actions: List<Action>): Boolean {
        val pkg = (actions.singleOrNull() as? Action.LaunchApp)?.packageName ?: return false
        val all = apps()
        val label = all.firstOrNull { it.packageName == pkg }?.label ?: return false
        return all.count { it.label == label } > 1
    }

    private suspend fun chooseApp(q: AppChoice.Question, screen: ScreenSnapshot, trace: CommandTrace, stop: AtomicBoolean): Outcome {
        trace.tier = Tier.RULES.name
        val answer = trace.stage("choose") { chooser!!.choose(q) }
        checkStop(stop)
        metrics.emit("choice") {
            put("cmd", trace.cmdId); put("n", q.candidates.size)
            put("options", q.candidates.joinToString(",") { it.packageName }) // installed package ids, not user content
            if (answer is AppChoice.Answer.Pick) put("picked", answer.index)
            put("answer", when (answer) { is AppChoice.Answer.Pick -> "pick"; AppChoice.Answer.Cancel -> "cancel"; AppChoice.Answer.Unclear -> "unclear" })
        }
        return when (answer) {
            is AppChoice.Answer.Pick -> {
                val app = q.candidates[answer.index]
                rememberChoice(q.spoken, app.packageName)
                runSequence(listOf(Action.LaunchApp(app.packageName)), screen, trace, stop)
            }
            AppChoice.Answer.Cancel -> Outcome("stopped", m.cancelled)
            AppChoice.Answer.Unclear -> Outcome("refused", m.whichAppUnclear)
        }
    }

    private suspend fun askPlan(planner: Planner, req: PlanRequest, trace: CommandTrace): TaskPlan? = try {
        trace.stage("planner") { planner.plan(req) }.also { p ->
            metrics.emit("planner") {
                put("cmd", trace.cmdId); put("ms", p.latencyMs); put("goals", p.goals.size); put("replan", if (req.problem != null) 1 else 0)
                put("remember", p.goals.sumOf { it.remember.size })
                p.timings?.let { t -> put("promptN", t.promptN); put("promptMs", Math.round(t.promptMs)); put("predictedN", t.predictedN); put("predictedMs", Math.round(t.predictedMs)) }
            }
        }
    } catch (e: java.io.IOException) {
        Log.w(TAG, "planner call failed: ${e::class.simpleName}")
        metrics.emit("brainError") { put("cmd", trace.cmdId); put("step", -1); put("type", "planner") }
        null
    }

    private suspend fun brainLoop(
        command: String, first: ScreenSnapshot, trace: CommandTrace, stop: AtomicBoolean,
        pre: List<Pair<ScreenSnapshot, Action>> = emptyList(),
        goal: GoalCtx? = null,
    ): Outcome {
        val whole = goal == null && command == course.command
        course.inline = whole
        try { return brainSteps(command, first, trace, stop, pre, goal, whole) } finally { course.inline = false }
    }

    private suspend fun brainSteps(
        command: String, first: ScreenSnapshot, trace: CommandTrace, stop: AtomicBoolean,
        pre: List<Pair<ScreenSnapshot, Action>>, goal: GoalCtx?,
        /** The whole command is worked on here: the owner may add to it. */
        whole: Boolean,
    ): Outcome {
        val brain = brainProvider() ?: return Outcome("no_brain", m.noBrain).also { say(it.message) }
        /** What the owner added so far. */
        val added = ArrayList<String>()
        // General-knowledge questions have no dependency on the foreground app. Keep all screen material out of the
        // request; commands that mention a screen/app or are otherwise ambiguous remain screen-dependent. So does whatever
        // already has something from a screen to carry on.
        var screenIndependent = pre.isEmpty() && (goal?.memory ?: course.memory).isNullOrEmpty() && needsNoScreen(goal?.overall ?: command)
        val history = pre.map { it.second }.toMutableList()
        val notes = pre.map { "" }.toMutableList()
        // (screen, action) per executed step; recorded one step per screen when the run ends in Done.
        val steps = pre.toMutableList()
        var screen = first
        var last: Pair<ScreenSnapshot, Action>? = null
        var mayChange = ToggleGuard.asksForChange(command)
        var mayChoose = ToggleGuard.asksForWork(command)
        var toggleBlocks = 0
        var rememberReminders = 0
        val notOpened = HashSet<Action>()
        var invalid = 0
        // What was really executed, for the LoopGuard: an action that was not run is no round trip.
        val ran = history.map(::loopSig).toMutableList()
        val trail = ActionTrail()
        var feedback = 0
        var refusals = 0
        // One per command, also across its goals. It does nothing until a brain answers by the richer contract.
        val run = guided?.takeIf { it.cmdId == trace.cmdId }
            ?: GuidedRun(trace.cmdId, first, fresh = pre.isEmpty() && goal == null, guidedMs).also { guided = it }
        if (run.notes != null || run.asked.isNotEmpty()) screenIndependent = false
        val earlier = if (goal == null) talk.recent() else emptyList()
        // Its answers may quote those screens again, as if they had been read now (web addresses, the cloud, the next talk).
        earlier.forEach { trace.seen += it.seen }
        /** Numbers of the talk before were checked when they were said. Only for checking an answer: they are not the owner's words. */
        val talkNumbers = earlier.flatMap { dev.contralto.core.safety.ClaimCheck.numbers(it.said) }.joinToString(" ")
        /** Answers of brains with the plain contract: their own limit, whoever else worked on the command. */
        var plain = 0
        /** [a] is not executed and the model is told why, at most [MAX_FEEDBACK] times per loop ([GuidedRun.MAX_FEEDBACK]); false: stop now. */
        fun sendBack(a: Action, why: String, note: String): Boolean {
            if (feedback >= if (run.on) GuidedRun.MAX_FEEDBACK else MAX_FEEDBACK) return false
            feedback++
            metrics.emit("notRun") { put("cmd", trace.cmdId); put("n", feedback); put("why", why) }
            history += a
            notes += note
            return true
        }
        var lastFailed = false
        var doneRejected = false
        /** A picture was looked at: what an answer quotes may stand only there. */
        var pictured = false
        /** One request says that the model is stuck. */
        var stuckNow = false
        /** Tried before the model was told that it is stuck; not run again on the same screen. */
        val banned = ArrayList<Pair<ScreenSnapshot, Action>>()
        /** The owner's new words, if any: the work goes on from here with a fresh allowance. */
        fun takeAdded(): Boolean {
            val new = if (whole) steer.take() else emptyList()
            if (new.isEmpty()) return false
            added += new
            metrics.emit("steered") { put("cmd", trace.cmdId); put("n", added.size); put("chars", new.sumOf { it.length }) }
            screenIndependent = screenIndependent && new.all(::needsNoScreen)
            mayChange = mayChange || new.any(ToggleGuard::asksForChange)
            mayChoose = mayChoose || new.any(ToggleGuard::asksForWork)
            // A yes was given to the command as it was.
            DrivingContext.confirmed = false
            run.steered(trace)
            plain = 0; feedback = 0; refusals = 0; invalid = 0; toggleBlocks = 0; rememberReminders = 0
            last = null; doneRejected = false; stuckNow = false
            ran.clear(); banned.clear(); notOpened.clear()
            return true
        }
        /** [a] leads nowhere. Once per command the model looks again and tries another way; false: stop now. */
        fun anotherWay(a: Action, why: String): Boolean {
            if (run.recovered || run.sent) return false
            run.recovered = true
            metrics.emit("recover") { put("cmd", trace.cmdId); put("why", why) }
            // Only what went round: a step that led somewhere (opening a menu) may be needed for the other way too.
            val round = steps.takeLast(6).filter { (s, x) -> x !is Action.Scroll && x != Action.Back &&
                steps.takeLast(6).count { it.second == x && ResolverHints.sameContent(it.first, s) } > 1 }
            banned += round
            if (a != Action.Back || why == "TOO_MANY_BACKS") banned += screen to a
            history += a
            notes += "NOT RUN: stuck here"
            ran.clear(); last = null; feedback = 0; stuckNow = true
            plain = minOf(plain, MAX_BRAIN_STEPS - RECOVER_STEPS)
            announcer.say(lm.otherWay) // not say(): if this fails too, the end is still spoken
            return true
        }
        var step = -1
        var reread = 0
        while (plain < MAX_BRAIN_STEPS && !run.stepsUp() && !run.timeUp(trace)) {
            step++
            checkStop(stop)
            takeAdded()
            // Also the first look when the plan is next in line: a rule may just have opened the app.
            val whole = (run.on || brain.worksWhole) && !screenIndependent
            if (step > 0 || reread > 0) {
                // An app that starts cold does not say whose window it is for a second or two. While that is unknown nothing
                // goes to the plan (CloudPolicy), and the small model would act on a half-drawn screen in its place.
                if (whole) run.windowsKnown = executor.awaitWindows(if (run.windowsKnown) OPENING_MS else WINDOWS_MS)
                screen = snapshot(trace)
            }
            if (!screenIndependent) screen = drawn(screen, trace, stop)
            // Another app has just come up: its first picture is a start page or half a screen.
            if (whole && steps.lastOrNull()?.first?.packageName != screen.packageName) screen = opened(screen, trace, stop)
            var png: ByteArray? = null
            var late: (suspend () -> ByteArray?)? = null
            var look: List<Int>? = null
            if (!screen.secure && !screenIndependent) {
                val images = visionEnabled()
                val edge = ImageSizing.longEdge(screen.screenWidth, screen.screenHeight, screenshotLongEdge(), screenshotSizing())
                suspend fun shoot(): Shot =
                    trace.stage("screenshot", { s: Shot -> mapOf("bytes" to (s.png?.size ?: 0), "secure" to (if (s.secure) 1 else 0)) }) { executor.capture(edge) }
                val secure = if (images && brain.readsImages) shoot().also { png = it.png; look = it.look }.secure else {
                    // Images are off, or the model next in line cannot see: no picture is made. Whether the screen is
                    // FLAG_SECURE must still be known (its nodes are not sent either). If that model fails and the
                    // next one can see, the picture is taken then (never with images off).
                    if (images) late = { shoot().let { if (it.secure) throw dev.contralto.core.SecureScreenException() else it.png } }
                    trace.stage("secureCheck", { s: Boolean -> mapOf("secure" to (if (s) 1 else 0)) }) { executor.probeSecure() }
                }
                if (secure) screen = screen.copy(secure = true, nodes = emptyList())
            }
            // The windows changed while the screen was being read: it shows neither the old nor the new one. Read it again.
            if (whole && !screen.secure && run.windowsKnown && reread < MAX_REREADS && executor.visiblePackages() == null) {
                reread++
                metrics.emit("reread") { put("cmd", trace.cmdId); put("step", step); put("n", reread) }
                step--
                continue
            }
            if (goal?.appPkg != null && screen.packageName != goal.appPkg) return leaveForeignApp(goal.appPkg, screen, trace, stop)
            // FLAG_SECURE screens are never sent to the brain (neither nodes nor pixels).
            if (screen.secure && !screenIndependent) return Outcome("secure_screen", m.secureScreen)
            checkStop(stop)
            if (run.on) screen = screen.copy(look = look)
            trail.arrived(screen)
            run.shown(screen)
            val requestScreen = if (screenIndependent) screen.copy(packageName = "", activityName = null, nodes = emptyList(), secure = false) else screen
            val br = try {
                trace.stage("brain") {
                    brain.decide(BrainRequest(command, requestScreen, png, history.toList(), notes.toList(),
                        overall = goal?.overall, memory = (goal?.memory ?: course.memory)?.toMap().orEmpty(), toRemember = goal?.toRemember.orEmpty(),
                        language = langCode(), lateScreenshot = late, historyResults = if (screenIndependent) emptyList() else trail.results(),
                        seenPackages = if (screenIndependent) emptySet() else trace.seen.toSet(),
                        visiblePackages = if (screenIndependent) null else executor::visiblePackages,
                        notes = run.notes, asked = run.asked.toList(), stepsLeft = run.stepsLeft(trace),
                        corrections = added.toList(), stuck = stuckNow, withoutScreen = screenIndependent, earlier = earlier))
                }
            } catch (e: dev.contralto.core.SecureScreenException) {
                return Outcome("secure_screen", m.secureScreen)
            } catch (e: java.io.IOException) {
                // BrainException (every endpoint failed: refused, timeout, non-2xx) or any other I/O error:
                // tell the user and stop; nothing more is executed for this command.
                Log.w(TAG, "brain call failed: ${e::class.simpleName}: ${e.message} / cause=${e.cause}")
                metrics.emit("brainError") {
                    put("cmd", trace.cmdId); put("step", step)
                    put("type", when (e) { is BrainSkippedException -> if (e.reason == "thermal") "thermal" else "memory"; is BrainException -> "brain"; else -> e::class.simpleName ?: "io" })
                    if (e is BrainSkippedException && e.afterRemoteFailure) put("remote", "failed")
                }
                // Only the on-device brain was left and memory is low / the phone is hot: say so (tier 0 already had its turn).
                // The AI server was unreachable too: say both in one sentence.
                val skip = e as? BrainSkippedException
                val hot = skip?.reason == "thermal"
                val msg = when {
                    e is dev.contralto.core.chatgpt.PlanException -> m.chatGptAlone(e.trouble) // and there is no other brain
                    skip == null -> m.brainUnreachable
                    skip.afterRemoteFailure -> if (hot) m.brainUnreachableHot else m.brainUnreachableLowMemory
                    else -> if (hot) m.brainSkippedHot else m.brainSkippedMemory
                }
                say(msg)
                return Outcome(if (skip != null && !skip.afterRemoteFailure) "brain_skipped" else "brain_error", msg)
            }
            trace.brainSteps++
            reread = 0
            // The owner spoke meanwhile: this reply is to the command as it was, and nothing of it is used.
            checkStop(stop)
            if (takeAdded()) continue
            // It wants to work on the phone after all: from now on this is a command like any other, with its screens and
            // their checks. Only opening something is done without having seen the screen.
            if (screenIndependent && br.action !is Action.Answer && br.action !is Action.Done && (br.action !is Action.Refuse || br.loop?.wait == true)) {
                screenIndependent = false
                if (br.action !is Action.LaunchApp && br.action !is Action.OpenUrl) continue
            }
            stuckNow = false
            if ((br.imageBytes ?: png?.size ?: 0) > 0) pictured = true
            val claim = br.loop
            if (claim != null) run.took(claim) else plain++
            if (run.on) screen = screen.copy(look = look) // also the first step, now that the contract is known
            trace.promptTokens += br.promptTokens ?: 0
            trace.cachedTokens += br.cachedTokens ?: 0
            metrics.emit("brain") {
                put("cmd", trace.cmdId); put("step", step); put("ms", br.latencyMs)
                put("promptTokens", br.promptTokens ?: -1); put("cachedTokens", br.cachedTokens ?: -1)
                put("action", br.action::class.simpleName ?: "?")
                br.outputTokens?.let { put("outputTokens", it) }
                if (claim != null) { put("guided", run.steps); put("notesChars", run.notes?.length ?: 0) }
                // What the endpoint that answered was really sent (0 for a text-only model).
                put("imageBytes", br.imageBytes ?: png?.size ?: 0)
                // Server-side split (numbers only): prefill of the uncached tokens incl. image encode, then decode.
                br.timings?.let { t ->
                    put("promptN", t.promptN); put("promptMs", Math.round(t.promptMs)); put("cacheN", t.cacheN)
                    put("predictedN", t.predictedN); put("predictedMs", Math.round(t.predictedMs))
                }
            }
            if (goal != null && br.remember.isNotEmpty()) {
                // Snap each value to the on-screen text it nearly matches (a one-character copying slip); never invent.
                val grounded = br.remember.mapValues { (_, v) -> ValueGrounding.ground(v, screen) }
                for ((k, g) in grounded) {
                    goal.memory[k] = g.value
                    if (g.unverified) goal.unverified += k else goal.unverified -= k
                }
                metrics.emit("remember") {
                    put("cmd", trace.cmdId); put("step", step); put("keys", br.remember.size); put("chars", br.remember.values.sumOf { it.length })
                    // Counts only: how many values were exact / snapped / unverified (values are user content).
                    for (h in ValueGrounding.How.values()) grounded.values.count { it.how == h }.takeIf { it > 0 }?.let { put(h.name.lowercase(), it) }
                }
                // The goal was to read these values: it is done, whatever the model proposed to do next.
                if (goal.toRemember.isNotEmpty() && goal.toRemember.all { it in goal.memory }) return Outcome("ok", m.readDone, ok = true)
            }
            // Limits the user said out loud (「確定はしないで」) hold whatever the model or the plan forgot.
            val limitsOf = (listOf(goal?.overall ?: command) + added).joinToString("\n")
            val proposed = UserLimits.apply(br.action, limitsOf)
            // A package that is not installed (models guess them) → the installed app it clearly means, else nothing.
            val launch = (proposed as? Action.LaunchApp)?.let { resolveLaunch(it, limitsOf, screen, history, trace) }
            if (DEBUG_STEPS) {
                // Action type + the target's resource id only (no screen text): enough to debug a run.
                val targetId = (proposed as? Action.ClickNode)?.nodeId ?: (proposed as? Action.TypeText)?.nodeId
                val rid = targetId?.let { id -> screen.nodes.firstOrNull { it.id == id }?.resourceId }
                Log.d(TAG, "brain step $step: ${proposed::class.simpleName} rid=${rid ?: "-"}")
            }
            claim?.ask?.let { question ->
                val ask = askOwner
                if (ask == null || run.asked.size >= GuidedRun.MAX_ASKS) { say(question); return Outcome("needs_answer", question) }
                val answer = trace.stage("ask") { ask(question) }?.trim()
                checkStop(stop)
                metrics.emit("askedOwner") { put("cmd", trace.cmdId); put("step", step); put("answered", if (answer.isNullOrEmpty()) 0 else 1) }
                if (answer.isNullOrEmpty()) { say(lm.noReply); return Outcome("needs_answer", lm.noReply) }
                if (dev.contralto.core.voice.StopWords.isStop(answer)) return Outcome("stopped", m.stopped)
                run.asked += question to answer
            }
            if (claim?.ask != null) continue
            // Not there yet, by its own words: the same screen is read again a moment later, a few times per command.
            if (claim != null && (claim.wait || proposed is Action.Done && dev.contralto.core.safety.ClaimCheck.stillLoading(proposed.summary))) {
                val waited = run.waits++ < GuidedRun.MAX_WAITS
                metrics.emit("wait") { put("cmd", trace.cmdId); put("step", step); put("n", run.waits) }
                if (waited) { delay(GuidedRun.WAIT_MS); continue }
                if (sendBack(proposed, "wait", "NOT RUN: waited long enough; finish with what the screen shows, or try another way")) continue
                say(lm.doneUnproven)
                return Outcome("unverified", lm.doneUnproven)
            }
            val unread = goal?.toRemember?.filter { it !in goal.memory }.orEmpty()
            val ending = proposed is Action.Done || proposed is Action.Answer
            if (ending && unread.isNotEmpty() && rememberReminders++ == 0) {
                // The model answered in a sentence instead of handing the value back: tell it once.
                metrics.emit("rememberMissing") { put("cmd", trace.cmdId); put("step", step) }
                history += proposed
                notes += "NOT DONE: put ${unread.joinToString(", ")} in \"remember\""
                continue
            }
            if (launch is LaunchResolver.Result.NotOpened) {
                // A blocked app stays blocked, installed or not.
                if (policy.check(proposed, screen) is Verdict.Block) gate(proposed, screen, trace, stop, confirmer)?.let { return it }
                if (!notOpened.add(proposed)) {
                    if (anotherWay(proposed, "NOT_OPENED")) continue
                    say(m.stuck); return Outcome("stuck", m.stuck) // told once already
                }
                history += proposed
                // The strong model is told what it may have meant; nothing is opened for it. The small models read 30 characters.
                notes += launch.note + if (run.on) LaunchResolver.similarNote((proposed as Action.LaunchApp).packageName, apps()) else ""
                continue
            }
            val chosen = retargetType((launch as? LaunchResolver.Result.Launch)?.let { Action.LaunchApp(it.packageName) } ?: proposed, screen)
            // The same text again into a field that already shows it: the typing is done (seen on the device: the
            // model re-typed the model name three times).
            if (chosen is Action.TypeText && alreadyTyped(chosen, history, screen)) {
                // For a long task the typing is one step of many: never a reason to call it finished.
                if (!run.on) return Outcome("ok", m.typed, ok = true)
                if (sendBack(chosen, "typed", "NOT RUN: that text is already in the field") || anotherWay(chosen, "TYPED")) continue
                say(m.stuck)
                return Outcome("stuck", m.stuck)
            }
            // Plain-contract brains have no richer claim to validate. Independently require an actual answer when the
            // owner's command is a question; typing something and returning Done is not a successful answer.
            val unanswered = dev.contralto.core.safety.ClaimCheck.unanswered(added.lastOrNull() ?: limitsOf, chosen)
            if (unanswered != null) {
                metrics.emit("claim") { put("cmd", trace.cmdId); put("step", step); put("unanswered", 1); put("ok", 0) }
                if (sendBack(chosen, "unanswered", unanswered)) continue
                say(lm.answerUnproven)
                return Outcome("unanswered", lm.answerUnproven)
            }
            // A claim counts only when the screens support it.
            if (claim != null && (chosen is Action.Done || chosen is Action.Answer)) {
                val done = chosen is Action.Done
                val why = if (chosen is Action.Answer) dev.contralto.core.safety.ClaimCheck.answer(chosen.text, claim, run.seen, run.ownerWords(limitsOf) + "\n" + talkNumbers)
                    else dev.contralto.core.safety.ClaimCheck.done(claim, screen)
                metrics.emit("claim") { put("cmd", trace.cmdId); put("step", step); put("done", if (done) 1 else 0); put("general", if (claim.general) 1 else 0); put("ok", if (why == null) 1 else 0) }
                if (why != null) {
                    if (!done) run.answerRejected = true
                    if (sendBack(chosen, "claim", why)) continue
                    val said = if (done) lm.doneUnproven else lm.answerUnproven
                    say(said)
                    return Outcome("unverified", said)
                }
            }
            // The other models give no evidence: what the screens showed is held against their claim.
            var unseen = false
            if (claim == null && !screenIndependent) {
                // A goal's app was opened for it: with nothing left to do there, it may be done at once.
                if (chosen is Action.Done && (goal == null || steps.isNotEmpty())) dev.contralto.core.safety.DoneCheck.why(run.ownerWords(limitsOf), steps, lastFailed, screen)?.let { why ->
                    metrics.emit("claim") { put("cmd", trace.cmdId); put("step", step); put("done", 1); put("plain", 1); put("ok", 0) }
                    if (!doneRejected) { doneRejected = true; if (sendBack(chosen, "claim", why)) continue }
                    say(lm.doneUnproven)
                    return Outcome("unverified", lm.doneUnproven)
                }
                if (chosen is Action.Answer && !pictured) dev.contralto.core.safety.ClaimCheck.unseenNumber(chosen.text, run.seen, run.ownerWords(limitsOf) + "\n" + talkNumbers)?.let { n ->
                    metrics.emit("claim") { put("cmd", trace.cmdId); put("step", step); put("done", 0); put("plain", 1); put("ok", 0) }
                    if (!run.answerRejected) { run.answerRejected = true; if (sendBack(chosen, "claim", "NOT ON SCREEN: ${n.take(14)}")) continue }
                    unseen = true
                }
            }
            var reported: Action = chosen
            // The summary is spoken: a number in it that was on no screen is not. The work itself is proven.
            if (claim != null && chosen is Action.Done && dev.contralto.core.safety.ClaimCheck.unseenNumber(chosen.summary, run.seen, run.ownerWords(limitsOf)) != null) {
                if (!run.summaryRejected) {
                    run.summaryRejected = true
                    if (sendBack(chosen, "claim", "NOT ACCEPTED: a number in the summary was on no screen; copy numbers as shown or leave them out")) continue
                }
                reported = Action.Done()
            }
            when (val a = reported) {
                is Action.Done -> {
                    // A command that only asked to see something never repeats a claim of the model to have changed it.
                    val said = if (SettingsAsk.neutral(added.lastOrNull() ?: limitsOf, a.summary, done = true)) mm.pageShown else a.summary.ifBlank { m.done }
                    // A goal's steps are not recorded: its text may hold remembered values (user content).
                    // With words added on the way it was another command than the one a recipe would be kept for.
                    if (goal != null || added.isNotEmpty()) return Outcome("ok", said, ok = true)
                    // Nor is what a long task typed, asked or sent: it may quote screens, and must not be replayed unasked.
                    if (run.on && (run.sent || run.asked.isNotEmpty() || steps.size > MAX_BRAIN_STEPS || steps.any { it.second is Action.TypeText || it.second is Action.OpenUrl }))
                        return Outcome("ok", said, ok = true)
                    // Only the direct path: a detour (a stretch that returns to the same screen) is cut out.
                    val endSig = ScreenSignature.of(screen)
                    val kept = RecipePath.direct(steps.map { ScreenSignature.of(it.first) }, endSig).map { steps[it] }
                    if (kept.size > 1 && !refersBack) multiStep.add(command, endSig)
                    for ((sc, act) in kept) recordRecipe(command, sc, listOf(act), trace)
                    return Outcome("ok", said, ok = true)
                }
                is Action.Answer -> {
                    // Only the last goal speaks; an earlier one is a step towards it.
                    // Called general knowledge only after no screen supported it: the owner is told so.
                    val text = if (unseen || claim?.general == true && run.answerRejected) lm.fromKnowledge(a.text) else a.text
                    if (goal == null || goal.last) say(if (SettingsAsk.neutral(added.lastOrNull() ?: limitsOf, a.text, done = false)) mm.pageShown else text)
                    return Outcome("ok", m.answered, ok = true)
                }
                is Action.Refuse -> {
                    if (!a.invalid) {
                        // Code decides whether a refusal may be questioned, and only once ([RefusalPolicy]).
                        if (refusals++ == 0 && RefusalPolicy.mayAskAgain(listOf(goal?.overall ?: command, command) + added, a.reason) &&
                            policy.check(Action.Back, screen) is Verdict.Allow && sendBack(a, "refusal", RefusalPolicy.NOTE)) continue
                        return Outcome("refused", a.reason)
                    }
                    // A node that is not there, broken JSON: not a decision. Nothing is executed; say what was wrong and ask again.
                    metrics.emit("invalidAnswer") { put("cmd", trace.cmdId); put("step", step) }
                    if (++invalid > MAX_INVALID) { say(m.stuck); return Outcome("stuck", m.stuck) }
                    history += a
                    notes += dev.contralto.core.brain.BrainPrompt.invalidNote(a)
                    continue
                }
                else -> {
                    // The model must not change a setting the command did not ask to change (it once turned
                    // Wi-Fi off to answer 「Wi-Fiはオンになってる？」). Not executed; the model is told once.
                    if (ToggleGuard.blocks(a, screen, mayChange, mayChoose && run.on)) {
                        metrics.emit("toggleGuard") { put("cmd", trace.cmdId); put("step", step) }
                        if (++toggleBlocks > 1) {
                            say(m.toggleRefused)
                            return Outcome("refused", m.toggleRefused)
                        }
                        history += a
                        notes += "NOT DONE: would change a setting"
                        continue
                    }
                    if (banned.any { it.second == a && ResolverHints.sameContent(it.first, screen) }) {
                        if (sendBack(a, "BANNED", "NOT RUN: tried, try another way")) continue
                        say(m.stuck)
                        return Outcome("stuck", m.stuck)
                    }
                    // The same action proposed again on a screen it did not change: the model is stuck
                    // (seen on the device: 5 identical clicks on the home screen). Never repeated: the model is told
                    // (at most [MAX_FEEDBACK] times), then the command stops.
                    // Back ↔ click round trips / Back after Back (seen on the device: 13 steps in the Settings pane).
                    val why = if (run.on) run.loops(a, screen, steps) else dev.contralto.core.mode.LoopGuard.check(ran, loopSig(a))
                    val backs = why == dev.contralto.core.mode.LoopGuard.Stop.TOO_MANY_BACKS
                    // Told to try something else, the model may: a target not tried yet is no round trip.
                    val other = !run.on && feedback > 0 && !backs && a != Action.Back && loopSig(a) !in ran
                    if (why != null && !other) {
                        metrics.emit("loopGuard") { put("cmd", trace.cmdId); put("step", step); put("why", why.name) }
                        if (sendBack(a, why.name, if (backs) "NOT RUN: too many backs" else "NOT RUN: loop, try another row") || anotherWay(a, why.name)) continue
                        val said = if (backs) mm.tooManyBacks else mm.loopStopped
                        say(said)
                        return Outcome("stuck", said)
                    }
                    val prev = last
                    // It switched something on or off, and only the history says so: the strong model may want it back. The third
                    // press is stopped above ([GuidedRun.loops]). A small one only presses again.
                    val switched = prev != null && !ResolverHints.sameChecks(prev.first, screen)
                    // A list that was still loading jumps back to its top, and the scroll is lost (Files, after a filter): once more works.
                    val again = run.on && (switched || a is Action.Scroll)
                    if (prev != null && prev.second == a && ResolverHints.sameContent(prev.first, screen) && !again && !run.worksUsually(a, screen, steps)) {
                        if (sendBack(a, "REPEAT", if (switched) "NOT RUN: it did switch on/off" else "NOT RUN: same, changed nothing") || anotherWay(a, "REPEAT")) continue
                        say(m.stuck)
                        return Outcome("stuck", m.stuck)
                    }
                    if (Unlisted.at(a, screen)) {
                        // Every check below judges by the list: read it once more before a press on something that is not in it.
                        val note = if (!Unlisted.at(a, snapshot(trace))) Unlisted.CHANGED else if (Unlisted.risky(run.ownerWords(limitsOf))) Unlisted.NOTHING else null
                        if (note != null) {
                            if (sendBack(a, "unlisted", note)) continue
                            say(m.stuck)
                            return Outcome("stuck", m.stuck)
                        }
                    }
                    var form: SendGuard.Look.Form? = null
                    if (run.on) {
                        if (!run.mayOpen(a, screen, trace.seen, limitsOf)) {
                            if (sendBack(a, "address", dev.contralto.core.safety.AddressGuard.NOTE)) continue
                            say(m.stuck)
                            return Outcome("stuck", m.stuck)
                        }
                        val verdict = policy.check(a, screen)
                        // A link of a page whose words look like buying is never pressed; once, the model may pick another one.
                        if (verdict is Verdict.Block && SafetyReasons.parse(verdict.reason) is SafetyReasons.Kind.Purchase && !run.buyRejected &&
                            dev.contralto.core.collect.BrowserPolicy.isBrowser(screen.packageName)) {
                            run.buyRejected = true
                            if (sendBack(a, "purchase", "NOT RUN: looks like buying or paying, never press it")) continue
                        }
                        if (verdict !is Verdict.Block) when (val look = SendGuard.look(a, screen, run.sendContext(limitsOf, screen))) {
                            SendGuard.Look.No -> {}
                            is SendGuard.Look.Refused -> {
                                metrics.emit("sendGuard") { put("cmd", trace.cmdId); put("step", step); put("why", look.code); put("start", if (run.startedIn != null) 1 else 0) }
                                if (sendBack(a, "send", look.note)) continue
                                say(lm.notSent)
                                return Outcome("not_sent", lm.notSent)
                            }
                            is SendGuard.Look.Form -> form = look
                            is SendGuard.Look.Ready -> {
                                val out = sendMessage(look, screen, trace, stop)
                                run.did(a)
                                if (out == null) { takeAdded(); continue }
                                metrics.emit("sendGuard") { put("cmd", trace.cmdId); put("step", step); put("why", out.code) }
                                run.sent = run.sent || out.ok
                                if (!out.ok || claim?.more != true) return out
                                history += a
                                notes += "SENT, do not send it again"
                                last = null
                                continue
                            }
                        }
                    }
                    last = screen to a
                    var press = a
                    if (form != null) {
                        trace.deleteAgreed = null
                        val c = confirmer ?: return Outcome("declined", m.noConfirmChannel(lm.formQuestion(form.texts)))
                        if (!trace.stage("confirm") { c.confirm(lm.formQuestion(form.texts)) }) return Outcome("declined", m.declined)
                        checkStop(stop)
                        val now = snapshot(trace)
                        val click = SendGuard.same(form, screen, now)
                        if (click == null || policy.check(click, now) is Verdict.Block) { say(lm.sendChanged); return Outcome("not_sent", lm.sendChanged) }
                        press = click
                        checkStop(stop)
                    } else gate(a, screen, trace, stop, confirmer)?.let { return it }
                    if (takeAdded()) continue
                    val r = trace.stage("execute", { r: dev.contralto.core.ExecResult -> mapOf("ok" to (if (r.ok) 1 else 0), "settleMs" to executor.lastSettleMs) }) { executor.execute(press) }
                    run.did(a)
                    if (r.ok) sayProgress(a)
                    lastFailed = !r.ok
                    trace.actions++
                    history += a
                    ran += loopSig(a)
                    trail.ran(history.size - 1, screen)
                    notes += (a as? Action.ClickNode)?.let { dev.contralto.core.brain.BrainPrompt.targetNote(screen, it.nodeId) }.orEmpty()
                    if (r.ok) { steps += screen to a; if (!whole) course.ran += screen to a }
                    if (!r.ok) Log.i(TAG, "brain action ${a::class.simpleName} failed: ${r.message}")
                    if (r.ok && br.followUps.isNotEmpty()) {
                        val h0 = history.size
                        br.followUps.forEach(run::did)
                        val more = runFollowUps(br.followUps.map { UserLimits.apply(it, limitsOf) }, screen, trace, stop, history, notes, steps, mayChange, mayChoose && run.on, limitsOf,
                            // Sending is always a step of its own, on a screen the model has seen.
                            expected = { f, now -> !(Unlisted.at(f, now) && Unlisted.risky(run.ownerWords(limitsOf))) && (!run.on || (run.mayOpen(f, now, trace.seen, limitsOf) && SendGuard.look(f, now, run.sendContext(limitsOf, now)) == SendGuard.Look.No)) })
                        metrics.emit("followUps") { put("cmd", trace.cmdId); put("step", step); put("proposed", br.followUps.size); put("ran", more.count) }
                        more.blocked?.let { return it }
                        ran += history.subList(h0, h0 + more.count).map(::loopSig)
                        if (more.failed) lastFailed = true
                        more.last?.let { last = it; trail.ran(h0 + more.count - 1, it.first) }
                    }
                }
            }
        }
        if (run.timeUp(trace)) return Outcome("max_time", m.timedOut)
        return Outcome("max_steps", m.maxSteps(if (run.on) run.steps + plain else MAX_BRAIN_STEPS))
    }

    /**
     * The one way a message leaves on a model's proposal: the owner hears recipient and text as they stand on the screen,
     * says yes, and the screen still shows both. Otherwise the button is not pressed. Null: the owner added something instead.
     */
    private suspend fun sendMessage(look: SendGuard.Look.Ready, seen: ScreenSnapshot, trace: CommandTrace, stop: AtomicBoolean): Outcome? {
        val c = confirmer ?: return Outcome("declined", m.noConfirmChannel(lm.notSent))
        val yes = trace.stage("confirm") { c.confirm(lm.sendQuestion(look.recipient, look.text, look.group)) }
        checkStop(stop)
        if (!yes) return Outcome("declined", m.declined)
        val now = snapshot(trace)
        val click = SendGuard.same(look, seen, now)
        if (click == null || policy.check(click, now) is Verdict.Block) { say(lm.sendChanged); return Outcome("not_sent", lm.sendChanged) }
        checkStop(stop)
        if (steer.has) return null
        val r = trace.stage("execute") { executor.execute(click) }
        trace.actions++
        val after = snapshot(trace)
        if (!r.ok || !SendGuard.left(look, after)) { say(lm.sendUnsure); return Outcome("send_unsure", lm.sendUnsure) }
        return lm.sent(look.recipient).let { say(it); Outcome("ok", it, ok = true) }
    }

    private class FollowUps(val count: Int, val last: Pair<ScreenSnapshot, Action>?, val blocked: Outcome?, val failed: Boolean = false)

    /**
     * Runs the rest of a brain plan made for [planned]: only while the screen keeps the same signature (the plan
     * was for that screen), each node target re-resolved on the current snapshot by its label (and resource id),
     * each through the SafetyPolicy. Done / Answer / Refuse in a plan are ignored: the next brain call judges the
     * final screen. Stops at the first step that cannot be carried over.
     */
    private suspend fun runFollowUps(
        plan: List<Action>, planned: ScreenSnapshot, trace: CommandTrace, stop: AtomicBoolean,
        history: MutableList<Action>, notes: MutableList<String>, steps: MutableList<Pair<ScreenSnapshot, Action>>,
        mayChange: Boolean, mayChoose: Boolean, userWords: String,
        /** False: the plan ends here (the next brain call decides). */
        expected: (Action, ScreenSnapshot) -> Boolean = { _, _ -> true },
    ): FollowUps {
        val sig = ScreenSignature.of(planned)
        var count = 0
        var last: Pair<ScreenSnapshot, Action>? = null
        var failed = false
        for (f in plan) {
            if (f is Action.Done || f is Action.Answer || f is Action.Refuse) break
            checkStop(stop)
            if (steer.has) break
            val now = snapshot(trace)
            if (now.secure || ScreenSignature.of(now) != sig) break
            val a = if (f is Action.LaunchApp) when (val l = resolveLaunch(f, userWords, now, history, trace)) {
                is LaunchResolver.Result.Launch -> Action.LaunchApp(l.packageName)
                is LaunchResolver.Result.NotOpened -> {
                    if (policy.check(f, now) is Verdict.Block) gate(f, now, trace, stop, confirmer)?.let { return FollowUps(count, last, it) }
                    history += f
                    notes += l.note
                    break
                }
            } else retarget(f, planned, now) ?: break
            if (ToggleGuard.blocks(a, now, mayChange, mayChoose)) break
            if (!expected(a, now)) break
            gate(a, now, trace, stop, confirmer)?.let { return FollowUps(count, last, it) }
            if (steer.has) break
            val r = trace.stage("execute", { r: dev.contralto.core.ExecResult -> mapOf("ok" to (if (r.ok) 1 else 0), "settleMs" to executor.lastSettleMs) }) { executor.execute(a) }
            trace.actions++
            history += a
            notes += (a as? Action.ClickNode)?.let { dev.contralto.core.brain.BrainPrompt.targetNote(now, it.nodeId) }.orEmpty()
            count++
            last = now to a
            if (!r.ok) { failed = true; break }
            steps += now to a
            if (!course.inline) course.ran += now to a
        }
        return FollowUps(count, last, null, failed)
    }

    /** [a] (node ids of [from]) as an action on [now], or null when its target cannot be found there unambiguously. */
    private fun retarget(a: Action, from: ScreenSnapshot, now: ScreenSnapshot): Action? = when (a) {
        is Action.ClickNode -> {
            val orig = from.nodes.firstOrNull { it.id == a.nodeId }
            val rid = orig?.resourceId
            val label = dev.contralto.core.brain.BrainPrompt.targetNote(from, a.nodeId)
            if (orig == null || label.isBlank()) null
            else (dev.contralto.core.rules.NodeMatcher(now).find(label) as? dev.contralto.core.rules.NodeMatcher.Result.Match)?.node
                ?.takeIf { rid == null || it.resourceId == rid || hasDescendant(now, it.id, rid) }
                ?.let { Action.ClickNode(it.id) }
        }
        is Action.TypeText -> if (a.nodeId == null) a else {
            val rid = from.nodes.firstOrNull { it.id == a.nodeId }?.resourceId
            rid?.let { r -> now.nodes.singleOrNull { it.resourceId == r && it.editable } }?.let { a.copy(nodeId = it.id) }
        }
        else -> a
    }

    private fun hasDescendant(s: ScreenSnapshot, root: Int, rid: String): Boolean {
        val kids = s.nodes.groupBy { it.parentId }
        val stack = ArrayDeque(kids[root].orEmpty())
        var guard = 0
        while (stack.isNotEmpty() && guard++ < 200) {
            val n = stack.removeLast()
            if (n.resourceId == rid) return true
            kids[n.id]?.let { stack.addAll(it) }
        }
        return false
    }

    private fun recordRecipe(command: String, screen: ScreenSnapshot, actions: List<Action>, trace: CommandTrace) {
        if (refersBack) return
        val replayable = actions.filter { it !is Action.Done }
        if (replayable.isEmpty() || replayable.any { it is Action.Answer || it is Action.Refuse }) return
        // Off the critical path: the cache persists to disk.
        scope.launch(Dispatchers.IO) {
            val t0 = System.nanoTime()
            runCatching { cache.record(command, screen, replayable) }.onFailure { Log.w(TAG, "recipe record failed", it) }
            metrics.emit("stage") { put("cmd", trace.cmdId); put("stage", "cacheRecord"); put("ms", Metrics.ms(System.nanoTime() - t0)) }
        }
    }

    private fun emitRetry(trace: CommandTrace, kind: String, n: Int, resolved: Boolean) =
        metrics.emit("retry") { put("cmd", trace.cmdId); put("type", kind); put("n", n); put("resolved", if (resolved) 1 else 0) }

    companion object {
        /**
         * The debug contralto.nav line for a read-only navigation question: the question's kind, whether it was answered and
         * the answer's length only. Never the destination, the ETA or any text read from Maps (where the owner goes).
         */
        fun navLogLine(nav: dev.contralto.core.mode.Driving.Nav, answered: Boolean, said: String): String =
            "nav answer kind=${nav::class.simpleName} answered=$answered chars=${said.length}"

        private const val TAG = "contralto.orch"
        const val MAX_BRAIN_STEPS = 8
        /** Unusable answers (no such node, broken JSON) per brain loop that are sent back to the model. */
        const val MAX_INVALID = 2
        /** Actions per brain loop that are not run but answered with a note (a loop, a repeat, a first refusal). */
        const val MAX_FEEDBACK = 2
        /** Steps a plain-contract brain has at least left when it is told to try another way. */
        private const val RECOVER_STEPS = 4
        const val SCREENSHOT_LONG_EDGE = BrainSettings.DEFAULT_LONG_EDGE
        /** Scroll-and-retry bound for "tap X" when X is off screen (then NeedsBrain). */
        const val MAX_SCROLL_RETRIES = 8
        const val MAX_SCROLLS_PER_AREA = 6
        /** Wait before re-reading a screen that looks transient (P0 failure mode 6). */
        const val TRANSIENT_RETRY_MS = 300L
        /** Japanese texts, kept for callers of the old constants; Contralto says [Messages] of the command's language. */
        val BRAIN_UNREACHABLE = Messages.Ja.brainUnreachable
        val BRAIN_SKIPPED_MEMORY = Messages.Ja.brainSkippedMemory
        /** Logcat (not metrics) line per brain step: action type and target resource id, never text. */
        @Volatile var DEBUG_STEPS = false
        val STUCK = Messages.Ja.stuck
        const val LAUNCH_WAIT_MS = 3000L
        /** Until an app that is starting says whose window it is. */
        private const val OPENING_MS = 5000L
        private const val MAX_REREADS = 2
        /**
         * Watchdog: no stage ending for this long ends the command. Above the longest single stage seen legitimately
         * (a 60 s brain timeout, then the on-device brain loading for up to 90 s).
         */
        const val STALL_MS = 180_000L
        private const val WATCH_TICK_MS = 1_000L
        /** How long an ended command's body may take to wind down before the next command starts anyway. */
        private const val WIND_DOWN_MS = 2_000L
        const val MAX_GOALS_RUN = 8
        const val MAX_REPLANS = 1
        val GOAL_FAILED = Messages.Ja.goalFailed
        /** Outcomes a re-plan cannot fix (safety said no, the user said no, nothing to ask). */
        private val HARD_STOPS = setOf("blocked", "declined", "stopped", "brain_error", "no_brain", "secure_screen", "error",
            // Said by a command with a stronger brain: the allowance is used up, only the owner can go on, or it may have been sent.
            "not_sent", "send_unsure", "needs_answer", "unverified", "max_time")

        /** {name} in a goal → the remembered value (unknown names stay as they are). */
        internal fun firstNumber(v: String): String? = Regex("\\d+(?:\\.\\d+)?").find(v)?.value

        /**
         * The remembered values a goal will use: its {name} placeholders, or, when it has none, every value so far
         * (the brain sees them all as notes).
         */
        internal fun usedKeys(goal: String, memory: Map<String, String>): List<String> {
            if (memory.isEmpty()) return emptyList()
            val named = PLACEHOLDER.findAll(goal).map { it.groupValues[1].trim() }.filter { it in memory }.toList().distinct()
            return named.ifEmpty { if (PLACEHOLDER.containsMatchIn(goal)) emptyList() else memory.keys.toList() }
        }

        /**
         * 「モデル名は SM-F956Q。これを使います」 (a long value is cut for speech). A value not found on the screen it was
         * read from says so: 「…。画面と一致を確認できていませんが、これを使います」. In the command's language.
         */
        internal fun readBackText(key: String, value: String, unverified: Boolean = false, lang: Lang = Lang.JA): String =
            Messages.of(lang).readBackText(key, value, unverified)

        private const val UNUSABLE_RETRIES = 3
        private const val MAX_UP_BACKS = 3
        private const val UNUSABLE_HINT = "zero-area/off-screen"
        private const val UNUSABLE_WAIT_MS = 300L
        private const val BLANK_WAITS = 5
        private const val DRAW_MS = 4000L
        private const val BLANK_WAIT_MS = 300L
        private val PLACEHOLDER = Regex("\\{([^\\{\\}]{1,24})\\}")

        internal fun fill(goal: String, memory: Map<String, String>): String =
            Regex("\\{([^\\{\\}]{1,24})\\}").replace(goal) { m -> memory[m.groupValues[1].trim()] ?: m.value }
        val TOGGLE_REFUSED = Messages.Ja.toggleRefused
    }
}
