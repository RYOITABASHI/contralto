package dev.contralto.app

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import dev.contralto.app.bg.BackgroundChip
import dev.contralto.app.bg.ExecutionSettings
import dev.contralto.app.bg.ExecutionSurfaces
import dev.contralto.app.bg.VirtualDisplayExecutor
import dev.contralto.app.bg.VirtualDisplayHost
import dev.contralto.app.bg.ShizukuTaskShell
import dev.contralto.app.bg.TaskTracker
import kotlinx.serialization.json.put
import dev.contralto.app.voice.Speaker
import dev.contralto.core.mode.ExecutionMode
import java.io.File
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Contralto's hands and eyes. Owns the executor, app catalog, STOP overlay and the orchestrator.
 * Entry points (voice in MainActivity, the QS tile, the accessibility button; adb DebugCommandReceiver in debug
 * builds) reach it via [instance].
 */
class ContraltoAccessibilityService : AccessibilityService() {
    val events = EventClock()
    /** Events from Contralto's background virtual display only (settle detection there). */
    val vdEvents = EventClock()
    lateinit var surfaces: ExecutionSurfaces
        private set
    private lateinit var vdHost: VirtualDisplayHost
    private lateinit var chip: BackgroundChip
    lateinit var orchestrator: Orchestrator
        private set
    lateinit var executor: AndroidActionExecutor
        private set
    lateinit var apps: AppCatalog
        private set
    private lateinit var activities: ActivityTracker
    private lateinit var overlay: StopOverlay
    private lateinit var badge: RunBadgeOverlay
    private lateinit var badgeSettings: BadgeSettings
    /** Contralto's own floating button (opt-in in the アイコン screen). */
    private var floating: FloatingButton? = null
    @Volatile private var running = false
    @Volatile private var listener: dev.contralto.app.voice.VoiceInput? = null
    private var speaker: Speaker? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        // Follow the Shizuku binder across server restarts (a restarted server otherwise left us "not ready").
        dev.contralto.app.bg.ShizukuShell.init(this)
        KeyboardHider.recover(this)
        activities = ActivityTracker(packageManager)
        executor = AndroidActionExecutor(this, events, activities)
        // Opt-in screen collector (debug op collect:on; off by default, debuggable builds only).
        collector = ScreenCollector(this, activities, executor::knownSecure, ::screenLocked, ::busy).also { it.refresh() }
        val choices = AppChoices(this)
        apps = AppCatalog(this, choices).also { it.start() }
        val sp = Components.speaker(this).also { speaker = it }
        val langs = LangSettings(this)
        val settings = BrainSettings(this)
        val m = Metrics(File(filesDir, "metrics.jsonl"))
        onDeviceCommand = BrainSettings(this).onDeviceCommand
        onDevice = dev.contralto.app.brain.OnDeviceSupport(
            this, settings,
            onEvent = { e, why ->
                // Counts-only: event and reason codes (onDeviceUnload kept for the existing reports).
                if (e == "unload") m.emit("onDeviceUnload") { put("reason", why ?: "") }
                else m.emit("onDevice") { put("event", e); why?.let { put("reason", it) } }
            },
            // Loading takes a few seconds: say so once per cold start, in the running command's language.
            onLoadStart = {
                val text = dev.contralto.core.i18n.Messages.of(CommandLang.current).onDevicePreparing
                main.post { speaker?.speak(text) }; ContraltoStatus.post(text)
            },
        )
        startIdleTicker()
        net.start()
        overlay = StopOverlay(this) { orchestrator.stop() }
        badgeSettings = BadgeSettings(this)
        badge = RunBadgeOverlay(this, badgeSettings, onLong = { correctRunning() }) { stopAll() }
        // Same as the tile: listen, or stop while busy (then it shows STOP itself).
        floating = FloatingButton(this, ::busy, onLong = { correctRunning() }) { toggleListening() }.also { it.start() }
        val execSettings = ExecutionSettings(this)
        // 「保護するアプリ」 (empty on a fresh install; an existing install keeps what was always protected).
        dev.contralto.core.mode.Panes.protectedApps = execSettings.protectedApps
        val taskMetrics = Metrics(File(filesDir, "metrics.jsonl"))
        val launcher = runCatching {
            packageManager.resolveActivity(android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
        }.getOrNull()
        val tasks = TaskTracker(ShizukuTaskShell, { execSettings.cleanupTasks }, { setOfNotNull(launcher, packageName) }, report = { r ->
            // Counts only (package names stay in the tracker for the debug op).
            taskMetrics.emit("taskCleanup") {
                put("mode", if (r.background) "background" else "foreground")
                put("created", r.created); put("removed", r.removed); put("owned", r.owned); put("left", r.left)
            }
        }, vdId = { if (::vdHost.isInitialized) vdHost.displayId else -1 }, displayBox = ::displayBox)
        taskTracker = tasks
        // Front wins, also between commands: Contralto's background task of an app the owner opened goes within 30 s.
        ticker = java.util.concurrent.Executors.newSingleThreadScheduledExecutor().also {
            it.scheduleWithFixedDelay({ runCatching { tasks.sweep() } }, 30, 30, java.util.concurrent.TimeUnit.SECONDS)
        }
        vdHost = VirtualDisplayHost(this, keepWhileTasks = { execSettings.cleanupTasks }, onReleased = { tasks.onDisplayReleased(it) })
        chip = BackgroundChip(this, vdHost) { orchestrator.stop() }
        val paneGate = dev.contralto.app.bg.AndroidPaneGate(this, { apps.apps() }, execSettings)
        executor.paneBackCheck = { p -> paneGate.backAllowed(p) }
        // Silent (media volume 0 / muted): show what Contralto says, at the top of the work pane or the screen, never over
        // a protected pane.
        val caption = CaptionOverlay(this)
        sp.onSilent = { text, plan ->
            val region = runCatching {
                val wm = getSystemService(android.view.WindowManager::class.java).currentWindowMetrics.bounds
                dev.contralto.core.mode.SilentCaption.placement(dev.contralto.core.Bounds(wm.left, wm.top, wm.right, wm.bottom),
                    paneGate.panes(), execSettings.workPane)
            }.getOrNull()
            caption.show(text, plan, region)
        }
        sp.onPromptDone = { caption.promptDone() }
        executor.paneSay = { text -> main.post { speaker?.speak(text) }; ContraltoStatus.post(text) }
        surfaces = ExecutionSurfaces(
            execSettings, executor, VirtualDisplayExecutor(this, vdHost, vdEvents, activities), vdHost,
            announce = { text -> main.post { speaker?.speak(text) }; ContraltoStatus.post(text) },
            tasks = tasks,
            frontPackage = { runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull() },
            urlPackage = { a ->
                a.packageName ?: runCatching {
                    packageManager.resolveActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(a.url)), 0)?.activityInfo?.packageName
                }.getOrNull()
            },
            panes = paneGate,
            paneLauncher = dev.contralto.app.bg.PaneLauncher(dev.contralto.app.bg.ShizukuPaneShell, ::displayBox),
        )
        // Driving: never commit a Maps change without 「はい」; in driving mode nothing outside the Maps pane but answers.
        val policy = dev.contralto.core.mode.Driving.DrivingLimits(
            dev.contralto.core.mode.Driving.NavigationGuard(Components.safetyPolicy({ apps.apps() }, { settings.harness }), { DrivingContext.confirmed },
                { CommandLang.current }) { DrivingContext.command },
            { CommandLang.current },
        ) { dev.contralto.core.mode.Driving.active(execSettings.drivingMode, paneGate.mapsNavigating()) }
        // Multi-window layouts the owner asks for (WMShell through Shizuku; only the named apps are started / moved).
        val askVoice = Components.asker(this, sp) { orchestrator.stop() }
        val confirmVoice = Components.confirmer(this, sp) { orchestrator.stop() }
        val layoutBuilder = dev.contralto.app.bg.LayoutBuilder(
            dev.contralto.app.bg.ShizukuLayoutShell { pkg -> packageManager.getLaunchIntentForPackage(pkg)?.component?.flattenToShortString() },
            screen = {
                val b = getSystemService(android.view.WindowManager::class.java).currentWindowMetrics.bounds
                dev.contralto.core.Bounds(b.left, b.top, b.right, b.bottom)
            },
            ask = askVoice, confirm = { q -> confirmVoice.confirm(q) },
            label = { pkg -> apps.apps().firstOrNull { it.packageName == pkg }?.label ?: pkg },
            focusedPkg = { runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull() },
            lang = { CommandLang.current },
        )
        val layoutCommand: suspend (String) -> String? = { cmd ->
            // 「カレンダーの選択を忘れて」 (tier 0): forget a remembered app choice so Contralto asks again next time.
            val lang = CommandLang.current
            val mm = dev.contralto.core.i18n.ModeMessages.of(lang)
            dev.contralto.core.rules.ChoiceForget.parse(cmd, lang)?.let { word ->
                if (choices.forget(word) > 0) mm.choiceForgotten(word) else mm.choiceNothing(word)
            } ?: dev.contralto.core.mode.Layouts.parse(cmd, apps.apps(), lang)?.let { req ->
                // An app name that is not on the phone: said right away (no Shizuku needed), never a silent ok.
                if (req is dev.contralto.core.mode.Layouts.Request.Unknown) return@let LayoutOutcome.notFound(req.name, lang)
                if (surfaces.inBackground) {
                    LayoutOutcome.blocked = true
                    return@let mm.layoutNeedsScreen
                }
                val named = when (req) {
                    is dev.contralto.core.mode.Layouts.Request.Split -> req.apps
                    is dev.contralto.core.mode.Layouts.Request.Popup -> listOf(req.app)
                    else -> emptyList()
                }
                val empty = dev.contralto.core.ScreenSnapshot("", null, 0, 0, emptyList())
                // Same rules as any launch: blocked apps, driving mode, harness limits.
                val blocked = named.firstNotNullOfOrNull { p ->
                    (policy.check(dev.contralto.core.Action.LaunchApp(p), empty) as? dev.contralto.core.Verdict.Block)?.reason
                }
                LayoutOutcome.blocked = blocked != null
                blocked?.let { safetyBlocked(it) }
                    ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { layoutBuilder.run(req) }
            }
        }
        val showResult: suspend () -> Pair<Boolean, String> = {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val mm = dev.contralto.core.i18n.ModeMessages.of(CommandLang.current)
                if (paneGate.panes().size > 1) false to mm.showWhileSplit
                else when (tasks.showLatest()) {
                    dev.contralto.app.bg.TaskTracker.Shown.DONE -> true to mm.resultShown
                    dev.contralto.app.bg.TaskTracker.Shown.NOTHING -> false to mm.noResultToShow
                    dev.contralto.app.bg.TaskTracker.Shown.FAILED -> false to mm.resultNotShown
                }
            }
        }
        orchestrator = Orchestrator(
            executor = surfaces,
            showResult = showResult,
            apps = { apps.apps() },
            resolver = Components.resolver(langs::decide),
            // Driving: never commit a Maps change without 「はい」; in driving mode nothing outside the Maps pane but answers.
            policy = policy,
            cache = Components.recipeCache(this),
            brainProvider = { Components.brain(settings, onDevice, ::onBrainSkipped, ::onSkipServed, net::vpnUp, chatGpt, ::onBrainServed) },
            confirmer = Components.confirmer(this, sp) { orchestrator.stop() },
            announcer = { text -> main.post { speaker?.speak(text) }; ContraltoStatus.post(text) },
            metrics = Metrics(File(filesDir, "metrics.jsonl")) { surfaces.metricsTags(it) },
            visionEnabled = { settings.vision },
            multiStep = Components.multiStepCommands(this),
            screenshotLongEdge = { settings.screenshotLongEdge },
            screenshotSizing = { settings.screenshotSizing },
            onStart = { id ->
                // The on-device brain is not stopped for the running floor / idleness while this command runs
                // (released in onFinish, which always follows; it also expires by itself).
                onDevice?.manager?.hold(id)
                val bg = surfaces.activeMode == ExecutionMode.BACKGROUND
                running = true
                floating?.refresh()
                badge.show(if (bg) dev.contralto.core.mode.RunBadge.State.BACKGROUND else dev.contralto.core.mode.RunBadge.State.FOREGROUND)
                // The old STOP chip / button only when the owner turned it on (debug op "stopbutton:on").
                if (badgeSettings.showStopButton) { if (bg) chip.show() else overlay.show() }
            },
            onFinish = { r ->
                onDevice?.manager?.release(r.cmdId)
                running = false
                floating?.refresh()
                overlay.hide(); chip.hide(); if (listener == null) badge.hide()
                runCatching { executor.releaseFocus() }
                // What was said; ids, tiers and times are in the metrics.
                ContraltoStatus.post(r.message.ifBlank { r.outcome })
            },
            layouts = layoutCommand,
            currentDestination = { DrivingContext.destination },
            deviceStatus = { q -> deviceStatus(q) },
            notices = { q, lang ->
                val s = dev.contralto.core.ask.NoticeSpeech.of(lang)
                val list = if (NoticeSettings.on(this)) NoticeListener.current(this, execSettings.protectedApps) else null
                val said = when {
                    !NoticeSettings.on(this) -> s.off
                    list == null -> s.notReady
                    else -> dev.contralto.core.ask.NoticeReader.answer(q, list, runCatching { screenLocked() }.getOrDefault(true), lang)
                }
                main.post { speaker?.speakOnPhone(said, s.noVoice) }
                list != null
            },
            openSettingsPage = { page, cmd -> openSettingsPage(page, cmd, paneGate, policy) },
            settingsPageStayed = ::settingsPageStayed,
            navigationActive = { runCatching { paneGate.mapsNavigating() }.getOrDefault(false) },
            debugLog = { msg -> if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) android.util.Log.d("contralto.nav", msg) },
            navigateTo = { place, avoid ->
                // Checked as if on Maps' screen: the intent goes to Maps itself, and driving mode (on once guidance
                // runs) blocks anything "outside Maps" — an empty package here blocked 「有料道路を避けて」 (2026-12-18).
                val onMaps = dev.contralto.core.ScreenSnapshot(dev.contralto.core.mode.Driving.MAPS, null, 0, 0, emptyList())
                val block = (policy.check(dev.contralto.core.Action.LaunchApp(dev.contralto.core.mode.Driving.MAPS), onMaps) as? dev.contralto.core.Verdict.Block)?.reason
                when {
                    block != null -> safetyBlocked(block)
                    // Split screen with Maps not shown: never start it over a pane.
                    surfaces.activeMode == ExecutionMode.BACKGROUND -> dev.contralto.core.i18n.ModeMessages.of(CommandLang.current).noMapsOnScreen
                    else -> runCatching {
                        startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse("google.navigation:q=" + android.net.Uri.encode(place) + (avoid?.let { "&avoid=$it" } ?: "")))
                            .setPackage(dev.contralto.core.mode.Driving.MAPS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                        DrivingContext.destination = place
                        null
                    }.getOrElse { dev.contralto.core.i18n.ModeMessages.of(CommandLang.current).navNotStarted }
                }
            },
            surfaces = surfaces,
            plansEnabled = { settings.plans },
            goalsEnabled = { settings.goals },
            chooser = Components.chooser(this, sp, ChoiceOverlay(this)) { orchestrator.stop() },
            rememberChoice = { spoken, pkg -> choices.remember(spoken, pkg) },
            readBackEnabled = { settings.readBack },
            progressEnabled = { settings.progress },
            speakOnly = { text -> main.post { speaker?.speak(text) } },
            langOf = langs::decide,
            screenLocked = ::screenLocked,
            clockMs = { android.os.SystemClock.elapsedRealtime() },
            ask = AskSettings(this).let { a ->
                val store = CalendarStore(this)
                MailCalendarAsk(
                    enabled = { a.enabled }, mailApp = { a.mailApp }, calendarApp = { a.calendarApp }, apps = { apps.apps() }, policy = policy,
                    model = {
                        Components.askModel(settings, net::vpnUp, chatGpt, apps = {
                            val installed = apps.apps().map { it.packageName }
                            val pick = dev.contralto.core.ask.AskApps
                            setOfNotNull(pick.pick(a.mailApp, installed, pick.MAIL), pick.pick(a.calendarApp, installed, pick.CALENDAR))
                        }, onServed = ::onBrainServed)
                    },
                    askOwner = Components.asker(this, sp) { orchestrator.stop() },
                    ownPackage = packageName,
                    sorts = { a.sortsQuestions },
                    calendarStore = { if (store.allowed()) ({ from, until -> store.read(a.calendarAccount, from, until) }) else null },
                )
            },
            askOwner = Components.asker(this, sp) { orchestrator.stop() },
            keepAwake = { on -> if (on) commandWake.acquire(WAKE_MAX_MS) else if (commandWake.isHeld) commandWake.release() },
        )
        registerUnlockReceiver()
        Orchestrator.DEBUG_STEPS = applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        instance = this
        Log.i(TAG, "service connected")
        // Always-on wake word (opt-in): started from here so it also comes back after a reboot. Whether a bound
        // accessibility service may start a microphone FGS from the background is undocumented; WakeService falls
        // back to a "start listening?" notification when the system refuses (docs/wakeword.md §3).
        if (dev.contralto.app.wake.WakeSettings(this).enabled) dev.contralto.app.wake.WakeService.start(this)
    }

    /**
     * 「設定でWi-Fiを開いて」 at tier 0: the page's intent (or a fallback this device has). In a split, only into a
     * Settings pane that is shown, and into THAT pane's task (`am start --task`, via Shizuku): a plain start reused an
     * older fullscreen Settings task and hid the split (device, 2026-12-18). Checked afterwards (tasks in `am stack
     * list`, else the windows' bounds): if the split did not stay as it was, Contralto says so — never "opened" as ok.
     * What is said follows the command language.
     */
    private suspend fun openSettingsPage(page: dev.contralto.core.mode.SettingsPages.Page, cmd: String,
                                         paneGate: dev.contralto.app.bg.AndroidPaneGate,
                                         policy: dev.contralto.core.SafetyPolicy): dev.contralto.core.mode.SettingsPages.Opened? {
        val sp = dev.contralto.core.mode.SettingsPages
        val lang = CommandLang.current
        val mm = dev.contralto.core.i18n.ModeMessages.of(lang)
        val settingsPkg = sp.SETTINGS
        val onSettings = dev.contralto.core.ScreenSnapshot(settingsPkg, null, 0, 0, emptyList())
        val block = (policy.check(dev.contralto.core.Action.LaunchApp(settingsPkg), onSettings) as? dev.contralto.core.Verdict.Block)?.reason
        if (block != null) return dev.contralto.core.mode.SettingsPages.Opened(safetyBlocked(block), "blocked")
        val choice = runCatching { paneGate.choose(cmd) }.getOrNull()
        // Split screen: into the pane Panes.settingsPane picked — a Settings pane that is shown, else the pane it
        // replaces (not protected, the focused one first); its task takes the page, no new window. Background only
        // when asked (「裏で」) or no pane may be replaced.
        val target = choice as? dev.contralto.core.mode.Panes.Choice.Target
        val here = choice == null || choice is dev.contralto.core.mode.Panes.Choice.Whole || target != null
        // A background run (「裏で…」) stays on its virtual display: the usual path.
        if (!here || surfaces.activeMode == ExecutionMode.BACKGROUND) return null
        // The page's action, else a fallback this device has; none → say so (no brain hunt).
        val action = sp.resolve(page) { a -> packageManager.resolveActivity(android.content.Intent(a), 0) != null }
            ?: return dev.contralto.core.mode.SettingsPages.Opened(mm.settingsNotAvailable, sp.UNAVAILABLE)
        val shell = target != null && runCatching { dev.contralto.app.bg.ShizukuShell.status() == dev.contralto.app.bg.ShizukuShell.Status.READY }.getOrDefault(false)
        fun stack() = runCatching { dev.contralto.app.bg.ShizukuShell.exec("am", "stack", "list", quiet = true).out }.getOrDefault("")
        val shownBefore = if (shell) dev.contralto.core.mode.Layouts.shown(stack()) else emptyList()
        val paneTask = if (target != null) sp.paneTask(shownBefore, target.pane.bounds, target.pane.pkg ?: settingsPkg) else null
        // Another app's pane without its task (no Shizuku): a plain start would cover the split. The usual path instead.
        if (target != null && paneTask == null && target.pane.pkg != settingsPkg) return null
        val windowsBefore = if (target != null) runCatching { dev.contralto.core.mode.Panes.layout(paneGate.panes()) }.getOrNull() else null
        settingsOver = if (target == null) frontPkg() else null
        val started = runCatching {
            // Into the pane's own task (NEW_TASK flag; the task id pins it there). Unsupported → the plain start below.
            val intoPane = paneTask != null && dev.contralto.app.bg.ShizukuShell.exec("am", "start", "--task", "$paneTask",
                "-a", action, "-f", "${android.content.Intent.FLAG_ACTIVITY_NEW_TASK}", "--display", "0", quiet = true).code == 0
            if (!intoPane) startActivity(android.content.Intent(action).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            Log.i(TAG, "settings page ${page.name}: $action " + if (intoPane) "into pane task $paneTask" else "plain start")
            true
        }.getOrDefault(false)
        if (!started) return dev.contralto.core.mode.SettingsPages.Opened(mm.settingsNotAvailable, sp.UNAVAILABLE)
        if (target == null) return dev.contralto.core.mode.SettingsPages.Opened(sp.opened(sp.shownBy(page, action), lang))
        // Polled: One UI's Settings trampolines (deep-link homepage → the page again) and WMShell then re-seats the
        // pane; at a single 700 ms check that transition read as "split not kept" while it ended correct (device).
        var keptTasks = false; var keptWindows = false
        val until = android.os.SystemClock.uptimeMillis() + PANE_CHECK_MAX_MS
        while (true) {
            kotlinx.coroutines.delay(PANE_CHECK_STEP_MS)
            keptTasks = paneTask == null || sp.stayedInPane(shownBefore, dev.contralto.core.mode.Layouts.shown(stack()), paneTask)
            keptWindows = windowsBefore == null ||
                runCatching { dev.contralto.core.mode.Panes.layout(paneGate.panes()) == windowsBefore }.getOrDefault(true)
            if (keptTasks && keptWindows || android.os.SystemClock.uptimeMillis() >= until) break
        }
        if (keptTasks && keptWindows) return dev.contralto.core.mode.SettingsPages.Opened(sp.opened(sp.shownBy(page, action), lang))
        Log.w(TAG, "settings page ${page.name}: split not kept (tasks=$keptTasks windows=$keptWindows)")
        return dev.contralto.core.mode.SettingsPages.Opened(mm.settingsPaneLost, sp.PANE_LOST)
    }

    /** The app in front when a settings page was last started full screen; null: a split, or unknown. */
    @Volatile private var settingsOver: String? = null
    private fun frontPkg() = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()

    /**
     * False when the page closed by itself: the app it was opened over is in front again (emulator, 12-20: the mobile
     * network page was gone after a second while Contralto said "opened"). Opened over Settings itself: not seen here.
     */
    private suspend fun settingsPageStayed(): Boolean {
        val over = settingsOver?.takeIf { it != dev.contralto.core.mode.SettingsPages.SETTINGS } ?: return true
        kotlinx.coroutines.delay(SETTINGS_STAY_MS)
        return frontPkg() != over
    }

    /** The keyguard is up or the screen is off: commands that need the screen wait for the unlock. */
    private fun screenLocked(): Boolean {
        val km = getSystemService(android.app.KeyguardManager::class.java)
        val pm = getSystemService(android.os.PowerManager::class.java)
        return km?.isKeyguardLocked == true || pm?.isInteractive == false
    }

    /** One per running command (reference counted, with a cap): the CPU must not sleep mid-command with the screen off. */
    private val commandWake by lazy {
        getSystemService(android.os.PowerManager::class.java).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "contralto:command")
            .apply { setReferenceCounted(true) }
    }

    /**
     * The owner unlocked (ACTION_USER_PRESENT), or turned the screen on without a keyguard: the command held while locked
     * runs now (if not older than 60 s). Contralto only waits for this; it never dismisses the keyguard itself.
     * The keyguard may still report "locked" for a moment around USER_PRESENT: look again for up to [UNLOCK_SETTLE_MS].
     */
    private val unlockReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: android.content.Intent) {
            val action = intent.action
            val pending = ::orchestrator.isInitialized && orchestrator.hasPending()
            Log.i(TAG, "unlock receiver: $action locked=${screenLocked()} pending=$pending")
            if (!pending) return
            when (action) {
                android.content.Intent.ACTION_USER_PRESENT -> resumeWhenUnlocked(android.os.SystemClock.uptimeMillis() + UNLOCK_SETTLE_MS)
                // Screen on without a keyguard (none set): only then; with a keyguard, USER_PRESENT follows the unlock.
                android.content.Intent.ACTION_SCREEN_ON -> if (!screenLocked()) resumeWhenUnlocked(0)
            }
        }
    }

    private fun resumeWhenUnlocked(until: Long) {
        if (!screenLocked()) {
            val id = orchestrator.resumeAfterUnlock()
            Log.i(TAG, "unlocked: held command " + (id?.let { "resumed as #$it" } ?: "gone (none, or older than 60 s)"))
            return
        }
        if (android.os.SystemClock.uptimeMillis() >= until) { Log.i(TAG, "unlock: still locked; the held command keeps waiting"); return }
        main.postDelayed({ resumeWhenUnlocked(until) }, 100)
    }
    @Volatile private var unlockRegistered = false

    private fun registerUnlockReceiver() {
        if (unlockRegistered) return
        val f = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_USER_PRESENT)
            addAction(android.content.Intent.ACTION_SCREEN_ON)
        }
        // EXPORTED on purpose: USER_PRESENT is sent by SystemUI (its own uid, not the system uid), and a NOT_EXPORTED
        // receiver only gets broadcasts from the system uid or our own (device, 2026-12-18: USER_PRESENT never arrived).
        // Both actions are protected broadcasts: no other app can send them.
        unlockRegistered = runCatching { registerReceiver(unlockReceiver, f, android.content.Context.RECEIVER_EXPORTED); true }
            .onFailure { Log.w(TAG, "unlock receiver not registered", it) }.getOrDefault(false)
        Log.i(TAG, "unlock receiver registered=$unlockRegistered (pid ${android.os.Process.myPid()})")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        // Contralto's own screen came to the front (or left): the floating button hides / shows.
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) floating?.windowChanged()
        if (pkg == packageName) return // our own overlay
        val vd = if (::vdHost.isInitialized) vdHost.displayId else android.view.Display.INVALID_DISPLAY
        if (vd != android.view.Display.INVALID_DISPLAY && android.os.Build.VERSION.SDK_INT >= 33 && event.displayId == vd) {
            vdEvents.mark()
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                event.className?.toString()?.let { activities.onWindowStateChanged(pkg, it) }
            }
            return
        }
        events.mark()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            event.className?.toString()?.let { activities.onWindowStateChanged(pkg, it, event.windowId) }
        }
        collector?.onEvent(event.eventType, pkg)
    }

    override fun onInterrupt() {}

    private var onDevice: dev.contralto.app.brain.OnDeviceSupport? = null
    /** What the managed server was, or would have been, started with. */
    private var onDeviceCommand: String? = null
    /** Opt-in screen collector; inert unless turned on (debug op collect:on). */
    @Volatile var collector: ScreenCollector? = null
        private set
    private val bgScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    @Volatile private var lastSkipNoteMs = 0L

    /** The managed on-device server is watched every 2 s while up (memory / heat / crash / idle), else every 30 s. */
    private fun startIdleTicker() {
        bgScope.launch {
            while (true) {
                kotlinx.coroutines.delay(onDevice?.tickMs ?: 30_000)
                runCatching { onDevice?.manager?.tick() }
            }
        }
    }

    /** The settings screen changed the on-device brain: stop Contralto's server when it was turned off. */
    fun onDeviceSettingsChanged() {
        val od = onDevice ?: return
        // A server started with other files is stopped; the next request starts the new one.
        val command = BrainSettings(this).onDeviceCommand
        if (command != onDeviceCommand) { onDeviceCommand = command; bgScope.launch { runCatching { od.manager.unload() } } }
        if (!BrainSettings(this).onDeviceEnabled && BrainSettings(this).onDeviceStartCommand.isBlank()) {
            bgScope.launch { runCatching { od.manager.disable() } }
        } else od.manager.refresh()
    }

    /**
     * MemoryGuard skipped the on-device brain: counts-only metric, one short spoken note per 5 minutes, and Contralto's own
     * kept tasks go now (TaskTracker.onMemoryPressure: never the one in front, never other apps).
     */
    /** 「安全のため実行しません。…」 in the running command's language (a coded reason is worded, a worded one kept). */
    private fun safetyBlocked(reason: String): String {
        val m = dev.contralto.core.i18n.Messages.of(CommandLang.current)
        return m.blockedForSafety(m.safetyReason(reason))
    }

    private fun onBrainSkipped(endpoint: String, reason: String) {
        Metrics(File(filesDir, "metrics.jsonl")).emit("brainSkip") { put("reason", reason) }
        Log.i(TAG, "on-device brain skipped: $reason")
        if (reason != "thermal") bgScope.launch { runCatching { taskTracker?.onMemoryPressure() } }
    }

    /**
     * The on-device brain was skipped but another endpoint answered: one short note per 5 minutes. (When nothing
     * answered, the orchestrator says it all in one sentence instead.)
     */
    private fun onSkipServed(reason: String) {
        val hot = reason == "thermal"
        val now = System.currentTimeMillis()
        if (now - lastSkipNoteMs > 5 * 60_000) {
            lastSkipNoteMs = now
            val m = dev.contralto.core.i18n.Messages.of(CommandLang.current)
            main.post { speaker?.speak(if (hot) m.hotSkipNote else m.memorySkipNote) }
        }
    }

    private val chatGpt by lazy { dev.contralto.app.chatgpt.ChatGpt.of(this) }
    private val servedNote = dev.contralto.core.chatgpt.ServedNote()
    @Volatile private var chatGptWasOn = false
    @Volatile private var lastServedQuiet = false

    /**
     * A brain answered. While the ChatGPT plan is on, the owner hears and sees when another brain takes over, and when the
     * plan is back. A screen that may not be sent is only shown, not said: it can happen often. The metrics get the name only.
     */
    private fun onBrainServed(provider: String, trouble: dev.contralto.core.chatgpt.PlanTrouble?) {
        Metrics(File(filesDir, "metrics.jsonl")).emit("brainServed") { put("provider", provider) }
        val on = chatGpt.on
        if (on != chatGptWasOn) { chatGptWasOn = on; servedNote.reset() }
        if (!on) return
        val change = servedNote.served(provider == Components.CHATGPT, trouble) ?: return
        val private = change.trouble == dev.contralto.core.chatgpt.PlanTrouble.PRIVATE
        val quiet = private || (change.plan && lastServedQuiet)
        lastServedQuiet = private
        val m = dev.contralto.core.i18n.Messages.of(CommandLang.current)
        val text = if (change.plan) m.chatGptAgain else change.trouble?.let { m.chatGptToOther(it, onPhone = provider == "phone") } ?: return
        ContraltoStatus.post(text)
        main.post {
            android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show()
            if (!quiet) speaker?.speak(text)
        }
    }

    private var taskTracker: TaskTracker? = null

    /** Full bounds of display 0 (rotation-aware real size) or of Contralto's virtual display; null otherwise. */
    private fun displayBox(id: Int): dev.contralto.core.mode.TaskCleanup.Box? = runCatching {
        if (id == android.view.Display.DEFAULT_DISPLAY) {
            val p = android.graphics.Point()
            @Suppress("DEPRECATION")
            getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(id).getRealSize(p)
            dev.contralto.core.mode.TaskCleanup.Box(0, 0, p.x, p.y)
        } else vdHost.info?.takeIf { it.displayId == id }?.let { dev.contralto.core.mode.TaskCleanup.Box(0, 0, it.width, it.height) }
    }.getOrNull()
    private var ticker: java.util.concurrent.ScheduledExecutorService? = null

    /**
     * Memory pressure (RUNNING_LOW / CRITICAL, or BACKGROUND and above): Contralto's kept tasks go (not the one in front on
     * display 0) and the virtual display is released. Never a force-stop, never other apps.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // The on-device model decides from the level itself (it unloads at RUNNING_LOW and above).
        onDevice?.manager?.let { u -> bgScope.launch { runCatching { u.onTrimMemory(level) } } }
        if (level !in 10..15 && level < 40) return
        Thread {
            runCatching { taskTracker?.onMemoryPressure() }
            if (::surfaces.isInitialized) runCatching { surfaces.releaseDisplay() }
            Log.i(TAG, "memory pressure ($level): Contralto's tasks removed")
        }.start()
    }

    /** Tap on the badge / tile while busy: stop the command and any listening. */
    fun stopAll() {
        listener?.cancel(); listener = null
        speaker?.stop()
        if (::orchestrator.isInitialized) orchestrator.stop()
        badge.hide()
        floating?.refresh()
    }

    /** The アイコン screen changed the floating button's settings or the icon. */
    fun floatingSettingsChanged() { floating?.refresh() }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        floating?.relayout()
    }

    fun busy(): Boolean = running || listener != null

    /** The wake word would lead nowhere now: listening already, or a command (or its question) that takes no words. */
    fun deaf(talkOver: Boolean): Boolean = listener != null || running && !(talkOver && orchestrator.hears())

    /** Wi-Fi / Bluetooth state from the system services (ACCESS_NETWORK_STATE / ACCESS_WIFI_STATE; no runtime grant). */
    private fun deviceStatus(q: dev.contralto.core.mode.DeviceStatus.Query): String? = runCatching {
        when (q) {
            dev.contralto.core.mode.DeviceStatus.Query.INTERNET -> {
                val cm = getSystemService(android.net.ConnectivityManager::class.java)
                @Suppress("DEPRECATION")
                val nets = cm.allNetworks.mapNotNull { n -> cm.getNetworkCapabilities(n) }
                    .filter { it.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) }
                    .map { c -> dev.contralto.core.mode.DeviceStatus.Net(buildSet {
                        if (c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) add("WIFI")
                        if (c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) add("CELLULAR")
                        if (c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) add("VPN")
                    }) }
                dev.contralto.core.mode.DeviceStatus.internetAnswer(nets, CommandLang.current)
            }
            dev.contralto.core.mode.DeviceStatus.Query.WIFI -> {
                val cm = getSystemService(android.net.ConnectivityManager::class.java)
                @Suppress("DEPRECATION")
                val nets = cm.allNetworks.mapNotNull { n -> cm.getNetworkCapabilities(n) }.map { c ->
                    dev.contralto.core.mode.DeviceStatus.Net(buildSet {
                        if (c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) add("WIFI")
                        if (c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) add("CELLULAR")
                        if (c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) add("VPN")
                    })
                }
                val enabled = getSystemService(android.net.wifi.WifiManager::class.java).isWifiEnabled
                dev.contralto.core.mode.DeviceStatus.wifiAnswer(enabled, dev.contralto.core.mode.DeviceStatus.wifiConnected(nets), CommandLang.current)
            }
            dev.contralto.core.mode.DeviceStatus.Query.BLUETOOTH ->
                getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.let { dev.contralto.core.mode.DeviceStatus.bluetoothAnswer(it.isEnabled, CommandLang.current) }
            dev.contralto.core.mode.DeviceStatus.Query.BATTERY -> {
                val bm = getSystemService(android.os.BatteryManager::class.java)
                dev.contralto.core.mode.DeviceStatus.batteryAnswer(bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY), bm.isCharging, CommandLang.current)
            }
            dev.contralto.core.mode.DeviceStatus.Query.TIME -> java.time.LocalTime.now().let { dev.contralto.core.mode.DeviceStatus.timeAnswer(it.hour, it.minute, CommandLang.current) }
            dev.contralto.core.mode.DeviceStatus.Query.DATE -> java.time.LocalDate.now().let { dev.contralto.core.mode.DeviceStatus.dateAnswer(it.monthValue, it.dayOfMonth, it.dayOfWeek.value, CommandLang.current) }
            dev.contralto.core.mode.DeviceStatus.Query.VOLUME -> getSystemService(android.media.AudioManager::class.java).let { a ->
                val s = android.media.AudioManager.STREAM_MUSIC
                dev.contralto.core.mode.DeviceStatus.volumeAnswer(a.getStreamVolume(s), a.getStreamMaxVolume(s), a.isStreamMute(s), CommandLang.current)
            }
            dev.contralto.core.mode.DeviceStatus.Query.RINGER -> dev.contralto.core.mode.DeviceStatus.ringerAnswer(getSystemService(android.media.AudioManager::class.java).ringerMode, CommandLang.current)
            dev.contralto.core.mode.DeviceStatus.Query.AIRPLANE -> dev.contralto.core.mode.DeviceStatus.onOffAnswer(q,
                android.provider.Settings.Global.getInt(contentResolver, android.provider.Settings.Global.AIRPLANE_MODE_ON, 0) == 1, CommandLang.current)
            dev.contralto.core.mode.DeviceStatus.Query.MOBILE_DATA -> dev.contralto.core.mode.DeviceStatus.onOffAnswer(q,
                getSystemService(android.telephony.TelephonyManager::class.java).isDataEnabled, CommandLang.current)
            dev.contralto.core.mode.DeviceStatus.Query.LOCATION -> dev.contralto.core.mode.DeviceStatus.onOffAnswer(q,
                getSystemService(android.location.LocationManager::class.java).isLocationEnabled, CommandLang.current)
            dev.contralto.core.mode.DeviceStatus.Query.DND -> dev.contralto.core.mode.DeviceStatus.onOffAnswer(q,
                getSystemService(android.app.NotificationManager::class.java).currentInterruptionFilter > android.app.NotificationManager.INTERRUPTION_FILTER_ALL, CommandLang.current)
        }
    }.getOrNull()

    /** Debug: the running dot for 10 s (foreground blue or background orange) without running a command. */
    fun demoBadge(background: Boolean) {
        badge.show(if (background) dev.contralto.core.mode.RunBadge.State.BACKGROUND else dev.contralto.core.mode.RunBadge.State.FOREGROUND)
        main.postDelayed({ if (!busy()) badge.hide() }, 10_000)
    }

    /**
     * Accessibility button / Quick Settings tile: start listening for one command; while listening or running, stop.
     */
    fun toggleListening() = main.post {
        if (busy()) { stopAll(); return@post }
        startListening()
    }

    /**
     * The wake word was heard (dev.contralto.app.wake.WakeService): listen for one command, or for words to the running one.
     * Unlike [toggleListening] it never stops a running command. Returns false when nothing was started. Main thread.
     */
    fun listenFromWake(): Boolean {
        if (running) return correctRunning()
        if (busy()) return false
        main.post { if (!busy()) startListening() }
        return true
    }

    /**
     * Long press on the floating button or the running dot: the owner adds to the running command or changes it. It holds
     * still while they speak and then goes on. False: nothing runs that can take words (a tap still stops).
     */
    fun correctRunning(): Boolean {
        if (listener != null || !running || checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) return false
        if (!orchestrator.hold()) return false
        listen(correcting = true)
        return true
    }

    /** The running dot again after listening, or none when the command has ended meanwhile. */
    private fun badgeAfterListening() {
        val state = if (surfaces.activeMode == ExecutionMode.BACKGROUND) dev.contralto.core.mode.RunBadge.State.BACKGROUND else dev.contralto.core.mode.RunBadge.State.FOREGROUND
        if (running) badge.show(state) else badge.hide()
    }

    /** Contralto is reading something aloud that the wake word must not interrupt ([talkOver]: the owner lets it interrupt the rest). */
    fun speaking(talkOver: Boolean): Boolean = speaker?.let { it.isSpeaking() && !(talkOver && it.talkOver) } == true

    private fun startListening() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            speaker?.speak(dev.contralto.core.i18n.Messages.of(LangSettings(this).lang).noMicPermission); return
        }
        listen(correcting = false)
    }

    /** One utterance: a new command, or ([correcting]) words for the running one, which is held until this ends. */
    private fun listen(correcting: Boolean, prefix: String = "") {
        speaker?.stop() // the owner has the word; and the microphone must not hear Contralto
        val v = Components.voiceInput(this).also { listener = it; it.forCommand = true }
        badge.show(dev.contralto.core.mode.RunBadge.State.LISTENING)
        floating?.refresh()
        v.start(object : dev.contralto.app.voice.VoiceListener {
            override fun onPartial(text: String) {}
            override fun onFinal(text: String, latencyMs: Long) {
                // "On screen," and a pause: the command itself is still to come.
                if (!correcting && prefix.isEmpty() && dev.contralto.core.voice.CommandHearing.isOnlyPrefix(text)) {
                    main.post { if (listener === v) { v.destroy(); listen(correcting = false, prefix = text) } }
                    return
                }
                listener = null
                floating?.refresh()
                if (correcting) badgeAfterListening()
                if (v.lostWords) sayNotHeard()
                if (text.isBlank()) { if (correcting) orchestrator.release() else badge.hide(); return }
                // The command may have ended while they spoke: then it is a new one.
                if (!correcting || !orchestrator.correct(text)) orchestrator.submit("$prefix $text".trim())
            }
            override fun onStopWord() { listener = null; floating?.refresh(); orchestrator.stop(); badge.hide() }
            override fun onError(code: Int, message: String) {
                listener = null; floating?.refresh()
                if (correcting) { orchestrator.release(); badgeAfterListening() } else badge.hide()
                if (v.lostWords) sayNotHeard()
                if (dev.contralto.app.voice.VoiceInput.isModelMissing(code)) {
                    val lang = LangSettings(this@ContraltoAccessibilityService).lang
                    speaker?.speak(dev.contralto.core.i18n.Messages.of(lang).noSpeechModel(lang))
                }
            }
        })
    }

    private fun sayNotHeard() { speaker?.speak(dev.contralto.core.i18n.Messages.of(LangSettings(this).lang).notHeard) }

    /** VPN state and network changes: a changed network re-probes the brain endpoints marked dead. */
    private val net by lazy {
        dev.contralto.app.brain.NetworkWatch(this) {
            if (chatGpt.on) chatGpt.plan.pause.networkChanged()
            bgScope.launch { runCatching { val n = Components.reprobeBrain(); if (n > 0) Log.i(TAG, "brain endpoints back after network change: $n") } }
        }
    }

    override fun onDestroy() {
        collector?.stop(); collector = null
        if (unlockRegistered) { runCatching { unregisterReceiver(unlockReceiver) }; unlockRegistered = false }
        net.stop()
        if (::badge.isInitialized) badge.hide()
        floating?.stop(); floating = null
        listener?.cancel(); listener = null
        KeyboardHider.recover(this)
        instance = null
        ticker?.shutdownNow()
        bgScope.cancel()
        if (::orchestrator.isInitialized) orchestrator.shutdown()
        if (::overlay.isInitialized) overlay.hide()
        if (::chip.isInitialized) chip.hide()
        if (::vdHost.isInitialized) vdHost.shutdown()
        if (::apps.isInitialized) apps.stop()
        speaker?.shutdown(); speaker = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "contralto.service"
        /** Wait before checking that a Settings page opened in the split pane kept the split (task start + layout), polled up to the max. */
        private const val PANE_CHECK_STEP_MS = 250L
        private const val PANE_CHECK_MAX_MS = 2_000L
        private const val SETTINGS_STAY_MS = 1500L
        /** Cap of the per-command wake lock (above the orchestrator's watchdog, so it never outlives a stuck command long). */
        private const val WAKE_MAX_MS = 10 * 60_000L
        /** After USER_PRESENT, how long the keyguard may still read as locked before the held command is left waiting. */
        private const val UNLOCK_SETTLE_MS = 3_000L
        /** Spoken when the on-device brain is skipped for memory (at most once per 5 minutes). */
        val MEMORY_SKIP_NOTE = dev.contralto.core.i18n.Messages.Ja.memorySkipNote
        @Volatile var instance: ContraltoAccessibilityService? = null
            private set
    }
}
