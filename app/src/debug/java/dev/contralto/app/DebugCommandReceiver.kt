package dev.contralto.app

import dev.contralto.core.brain.ImageSizing
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.util.Log
import dev.contralto.core.Action
import dev.contralto.core.Direction
import dev.contralto.core.mode.ExecutionMode
import dev.contralto.core.settings.SettingsBundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import java.io.File

/**
 * adb entry point. Protected by android.permission.DUMP in the manifest, so only the adb shell
 * and the system can send these broadcasts.
 *
 *   -a dev.contralto.app.COMMAND --es text "設定を開いて" [--es mode background|foreground]
 *   -a dev.contralto.app.STOP
 *   -a dev.contralto.app.ACTION  [--es mode background|foreground] --es op back|home|scroll:down|launch:<pkg>|click:<id>|tap:<x>,<y>|vision:on|vision:off|
 *                                  lang:auto|lang:ja|lang:en|lang:zh|edge:512|edge:768|plans:on|plans:off|goals:on|goals:off|ask:on|ask:off|ask:mail=<pkg>|ask:calendar=<pkg>|readback:on|readback:off|tts:norm:on|tts:norm:off|tts:janum:full|tts:janum:dec|tts:engine:system|tts:engine:remote|tts:url:<url>|tts:voice:<id>|tts:timeout:<ms>|tasks|tasks:on|tasks:off|sizing:area|sizing:edge|memfloor:<mb>|ondevicecmd:<cmd>|ondevicecmd:off|ondevice:on|off|status|bin=<p>|model=<p>|model=<preset>|floor=<mb>|preset=<id>|json=on|json=off|json=schema|choices:clear|choose:<answer>|harness:<pkg,…>|harness:off|protect:<pkg,…>|protect:off|endpoints:<url>[,<url>...]|voicediag|snapshot|dump|vd:release|
 *                                  prefs:export|prefs:import (settings transfer, works without the service)|
 *                                  plan:ping (three fixed questions to the ChatGPT plan, nothing of the screen in them)|
 *                                  collect:on|collect:off|collect:status|collect:clear (opt-in screen collector, works without the service)
 *       (ACTION ops still go through the SafetyPolicy, without a confirmation channel: a Confirm verdict
 *        is declined, never executed. "dump" writes filesDir/snapshot.json and is only available in
 *        debuggable builds. "endpoints" and "tts:url" accept only hosts that pass EndpointGuard. "voicediag" logs the
 *        VoiceDiagnostics report to logcat tag contralto.voice. "vd:release" drops the background virtual display now.)
 */
class DebugCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Settings transfer works without the accessibility service (a fresh install has it off).
        val op = intent.getStringExtra("op").orEmpty()
        if (intent.action == "dev.contralto.app.ACTION" && op.startsWith("prefs:")) { prefs(context, op.removePrefix("prefs:")); return }
        // Screen collector: works without the service too (the setting is read when the service connects).
        if (intent.action == "dev.contralto.app.ACTION" && op == "plan:ping") { planPing(context); return }
        if (intent.action == "dev.contralto.app.ACTION" && op.startsWith("collect:")) { collect(context, op.removePrefix("collect:")); return }
        val svc = ContraltoAccessibilityService.instance
        if (svc == null) { Log.w(TAG, "accessibility service not running"); return }
        when (intent.action) {
            "dev.contralto.app.COMMAND" -> {
                val text = intent.getStringExtra("text")?.trim().orEmpty()
                if (text.isEmpty()) { Log.w(TAG, "missing --es text"); return }
                val mode = ExecutionMode.parse(intent.getStringExtra("mode"))
                val id = svc.orchestrator.submit(text, mode)
                Log.i(TAG, "submitted cmd $id mode=${mode ?: "default"}")
            }
            "dev.contralto.app.STOP" -> Log.i(TAG, "stop -> ${svc.orchestrator.stop()}")
            "dev.contralto.app.ACTION" ->
                handleOp(context, svc, intent.getStringExtra("op").orEmpty(), ExecutionMode.parse(intent.getStringExtra("mode")))
        }
    }

    private fun handleOp(context: Context, svc: ContraltoAccessibilityService, op: String, mode: ExecutionMode?) {
        val (name, arg) = op.split(':', limit = 2).let { it[0] to it.getOrNull(1) }
        val action: Action? = when (name) {
            "back" -> Action.Back
            "home" -> Action.Home
            "scroll" -> Action.Scroll(Direction.valueOf(arg!!.uppercase()))
            "launch" -> Action.LaunchApp(arg!!)
            "click" -> Action.ClickNode(arg!!.toInt())
            "tap" -> arg!!.split(',').let { Action.Tap(it[0].toInt(), it[1].toInt()) }
            // "type:<node id>|<text>": into that field, then Enter (virtual phone tests).
            "type" -> arg!!.split('|', limit = 2).let { Action.TypeText(it[0].toInt(), it[1], submit = true) }
            else -> null
        }
        if (action != null) { svc.orchestrator.submitActions(listOf(action), mode); return }
        when (name) {
            "vd" -> if (arg == "release") { svc.surfaces.releaseDisplay(); Log.i(TAG, "vd released") }
            "vision" -> { BrainSettings(context).vision = arg == "on"; Log.i(TAG, "vision=${arg == "on"}") }
            "plans" -> { BrainSettings(context).plans = arg != "off"; Log.i(TAG, "plans=${arg != "off"}") }
            "goals" -> { BrainSettings(context).goals = arg != "off"; Log.i(TAG, "goals=${arg != "off"}") }
            "sizing" -> {
                BrainSettings(context).screenshotSizing = if (arg == "edge") ImageSizing.Mode.EDGE else ImageSizing.Mode.AREA
                Log.i(TAG, "screenshotSizing=${BrainSettings(context).screenshotSizing}")
            }
            "lang" -> {
                // auto | ja | en | zh: Contralto's language setting (voice and TTS follow on the next service connect).
                val l = LangSettings(context)
                l.setting = dev.contralto.core.i18n.LangSetting.parse(arg)
                Log.i(TAG, "lang=${l.setting} (now ${l.lang})")
            }
            // Questions about mail and calendar: ask:on|off|sort:on|sort:off|mail=<pkg>|calendar=<pkg> (empty package = automatic).
            "ask" -> {
                val a = AskSettings(context)
                when {
                    arg == "on" || arg == "off" -> a.enabled = arg == "on"
                    arg == "sort:on" || arg == "sort:off" -> a.sortsQuestions = arg == "sort:on"
                    arg?.startsWith("mail=") == true -> a.mailApp = arg.removePrefix("mail=")
                    arg?.startsWith("account=") == true -> a.calendarAccount = arg.removePrefix("account=")
                    arg?.startsWith("calendar=") == true -> a.calendarApp = arg.removePrefix("calendar=")
                }
                Log.i(TAG, "ask enabled=${a.enabled} sort=${a.sortsQuestions} mail=${a.mailApp ?: "auto"} calendar=${a.calendarApp ?: "auto"} store=${CalendarStore(context).allowed()} account=${if (a.calendarAccount == null) "all" else "chosen"}")
            }
            "readback" -> { BrainSettings(context).readBack = arg != "off"; Log.i(TAG, "readBack=${arg != "off"}") }
            // Reading normalizer before TTS (device A/B, docs/tts-eval.md): norm:on|off, janum:full|dec.
            "tts" -> {
                val t = dev.contralto.app.voice.TtsSettings(context)
                when (arg) {
                    "norm:on", "norm:off" -> t.normalize = arg == "norm:on"
                    "janum:full", "janum:dec" -> t.jaFullNumbers = arg == "janum:full"
                    // Remote voice (docs/tts-server.md): engine, server URL (EndpointGuard only), voice id, first-audio wait.
                    "engine:system", "engine:remote" -> t.engine =
                        if (arg == "engine:remote") dev.contralto.app.voice.TtsSettings.Engine.REMOTE else dev.contralto.app.voice.TtsSettings.Engine.SYSTEM
                    else -> when {
                        arg?.startsWith("url:") == true -> arg.removePrefix("url:").let { u ->
                            if (u.isEmpty() || EndpointGuard.isLocal(u)) t.remoteUrl = u else Log.w(TAG, "tts url refused (not local/Tailscale)")
                        }
                        arg?.startsWith("voice:") == true -> t.voice = arg.removePrefix("voice:")
                        arg?.startsWith("timeout:") == true -> arg.removePrefix("timeout:").toIntOrNull()?.let { t.firstAudioMs = it }
                        else -> Log.w(TAG, "tts: expected norm:on|off, janum:full|dec, engine:system|remote, url:<url>, voice:<id>, timeout:<ms>, got $arg")
                    }
                }
                Log.i(TAG, "tts normalize=${t.normalize} jaFullNumbers=${t.jaFullNumbers} engine=${t.engine} url=${t.remoteUrl.isNotEmpty()} " +
                    "usable=${t.remoteEndpoint != null} voice=${t.voice} firstAudioMs=${t.firstAudioMs}")
            }
            // Task cleanup: on/off, or (no argument) log the last command's cleanup (debug builds: package names).
            "tasks" -> when (arg) {
                "on", "off" -> { dev.contralto.app.bg.ExecutionSettings(context).cleanupTasks = arg == "on"; Log.i(TAG, "cleanupTasks=${arg == "on"}") }
                else -> {
                    val r = svc.surfaces.tasks?.last
                    Log.i(TAG, "tasks: cleanup=${dev.contralto.app.bg.ExecutionSettings(context).cleanupTasks} last=" + (r?.let {
                        "${if (it.background) "bg" else "fg"} created=${it.created} removed=${it.removed} owned=${it.owned} left=${it.left}" +
                            if (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
                                " removedPkgs=${it.removedPkgs} owned=${svc.surfaces.tasks?.owned()?.map { r -> "${r.taskId}@${r.displayId}:${r.pkg}" }}" else ""
                    } ?: "none"))
                }
            }
            // 「保護するアプリ」: protect:<pkg,…> | protect:off; no argument: log the count.
            "protect" -> {
                val ex = dev.contralto.app.bg.ExecutionSettings(context)
                if (arg != null) ex.protectedApps = if (arg == "off") emptySet() else dev.contralto.core.mode.ProtectedApps.parse(arg)
                Log.i(TAG, "protectedApps=${ex.protectedApps.size}")
            }
            // Split screen work pane: left|right|top|bottom|auto (the pane without a protected app), off; no argument: log state.
            "pane" -> {
                if (arg != null) dev.contralto.app.bg.ExecutionSettings(context).workPane = dev.contralto.core.mode.Panes.Side.parse(arg)
                Log.i(TAG, "workPane=${dev.contralto.app.bg.ExecutionSettings(context).workPane} launchIntoPaneDisabled=${svc.surfaces.paneLaunchDisabled} layoutChanged=${svc.surfaces.layoutChanged}")
            }
            // Accessibility windows (type, title, bounds; no content): split / divider / IME diagnostics.
            "windows" -> svc.windows.forEach { w ->
                val r = android.graphics.Rect().also { w.getBoundsInScreen(it) }
                Log.i(TAG, "window id=${w.id} d=${w.displayId} type=${w.type} layer=${w.layer} title=${w.title} bounds=$r focused=${w.isFocused}")
                // windows:nodes → also the nodes of system windows (divider handle menu, pane handles): labels / ids only,
                // never application windows (the owner's content).
                if (arg == "nodes" && w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION &&
                    w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    val q = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>()
                    w.root?.let { q.add(it) }
                    var n = 0
                    while (q.isNotEmpty() && n++ < 80) {
                        val x = q.removeFirst()
                        val b = android.graphics.Rect().also { x.getBoundsInScreen(it) }
                        Log.i(TAG, "  node w=${w.id} pkg=${x.packageName} cls=${x.className} id=${x.viewIdResourceName} " +
                            "text=${x.text} desc=${x.contentDescription} click=${x.isClickable} bounds=$b")
                        for (i in 0 until x.childCount) x.getChild(i)?.let { q.add(it) }
                    }
                }
            }
            "driving" -> {
                dev.contralto.core.mode.Driving.Mode.parse(arg)?.let { dev.contralto.app.bg.ExecutionSettings(context).drivingMode = it }
                Log.i(TAG, "drivingMode=${dev.contralto.app.bg.ExecutionSettings(context).drivingMode}")
            }
            "choices" -> if (arg == "clear") { AppChoices(context).clear(); Log.i(TAG, "app choices cleared") }
                else if (arg?.startsWith("forget:") == true) Log.i(TAG, "app choices forgotten=${AppChoices(context).forget(arg.removePrefix("forget:"))}")
            // Answers a pending "which app?" question as if spoken ("1つ目", "tv", "やめて").
            // Running badge colours ("badge:fg:#0A84FF", "badge:bg:#FF9500") and the old STOP button ("stopbutton:on|off").
            "badge" -> {
                val b = BadgeSettings(context)
                val (which, value) = arg.orEmpty().split(":", limit = 2).let { it.getOrNull(0) to it.getOrNull(1) }
                // "badge:demo:fg" / "badge:demo:bg": show the running dot for 10 s without a command (debug builds only).
                if (which == "demo" && context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                    ContraltoAccessibilityService.instance?.demoBadge(value == "bg")
                    Log.i(TAG, "badge demo ${value ?: "fg"}")
                    return
                }
                val c = value?.let { dev.contralto.core.mode.RunBadge.parseColor(it) }
                if (c != null && which == "fg") b.foreground = c
                if (c != null && which == "bg") b.background = c
                Log.i(TAG, "badge fg=%08X bg=%08X".format(b.foreground, b.background))
            }
            "stopbutton" -> { BadgeSettings(context).showStopButton = arg == "on"; Log.i(TAG, "stopButton=${BadgeSettings(context).showStopButton}") }
            "choose" -> Log.i(TAG, "choose answered=${ChoiceInbox.answer(arg.orEmpty())}")
            "memfloor" -> {
                arg?.toIntOrNull()?.let { BrainSettings(context).memoryFloorMb = it }
                Log.i(TAG, "memoryFloorMb=${BrainSettings(context).memoryFloorMb}")
            }
            "ondevicecmd" -> {
                // Contralto starts/stops the on-device server only with a command set here (off by default; debug builds only).
                if (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) { Log.w(TAG, "ondevicecmd: debug builds only"); return }
                BrainSettings(context).onDeviceStartCommand = if (arg == null || arg == "off") "" else arg
                Log.i(TAG, "onDeviceStartCommand ${if (BrainSettings(context).onDeviceStartCommand.isEmpty()) "off" else "set"}")
            }
            "ondevice" -> {
                // The settings screen's on-device brain, for adb-driven tests: ondevice:on|off|status,
                // ondevice:bin=<path>, ondevice:model=<path>|<preset id>, ondevice:floor=<mb>, ondevice:preset=<id>,
                // ondevice:mmproj=<path>|none, ondevice:json=on|off|schema.
                val bs = BrainSettings(context)
                when {
                    arg == "on" || arg == "off" -> bs.onDeviceEnabled = arg == "on"
                    arg?.startsWith("bin=") == true -> bs.onDeviceBinary = arg.orEmpty().removePrefix("bin=")
                    arg?.startsWith("model=") == true -> {
                        // A path, or a preset id with a known file (e.g. model=lfm3-1.7b): that file in the model
                        // folder, and that preset.
                        val v = arg.orEmpty().removePrefix("model=")
                        val p = dev.contralto.core.brain.ModelPresets.withFile(v)
                        if (p == null) bs.onDeviceModel = v else {
                            bs.onDeviceModel = "${BrainSettings.ON_DEVICE_MODEL_DIR}/${p.defaultFile}"
                            bs.onDevicePreset = p.id
                        }
                    }
                    arg?.startsWith("mmproj=") == true -> bs.onDeviceMmproj = arg.orEmpty().removePrefix("mmproj=").takeIf { it != "none" }.orEmpty()
                    arg?.startsWith("json=") == true -> dev.contralto.core.brain.JsonMode.parse(arg.orEmpty().removePrefix("json="))?.let { bs.onDeviceJson = it }
                    arg?.startsWith("floor=") == true -> arg.orEmpty().removePrefix("floor=").toIntOrNull()?.let { bs.onDeviceLoadFloorMb = it }
                    arg?.startsWith("preset=") == true -> bs.onDevicePreset = arg.orEmpty().removePrefix("preset=")
                }
                ContraltoAccessibilityService.instance?.onDeviceSettingsChanged()
                Log.i(TAG, "onDevice enabled=${bs.onDeviceEnabled} command=${if (bs.onDeviceCommand == null) "none" else "ok"} " +
                    "preset=${bs.onDevicePreset} json=${bs.onDeviceJson} floorMb=${bs.onDeviceLoadFloorMb} status=${dev.contralto.app.brain.OnDeviceBoard.status}")
            }
            "connecttimeout" -> {
                arg?.toIntOrNull()?.let { BrainSettings(context).connectTimeoutMs = it }
                Log.i(TAG, "connectTimeoutMs=${BrainSettings(context).connectTimeoutMs}")
            }
            "confirm" -> Log.i(TAG, "confirm answered=${ConfirmInbox.answer(arg.orEmpty())}")
            "harness" -> {
                BrainSettings(context).harness = if (arg == null || arg == "off") emptySet() else arg.split(',').toSet()
                Log.i(TAG, "harness=${BrainSettings(context).harness.size} packages")
            }
            "edge" -> {
                val st = BrainSettings(context)
                st.screenshotLongEdge = arg?.toIntOrNull() ?: BrainSettings.DEFAULT_LONG_EDGE
                Log.i(TAG, "screenshotLongEdge=${st.screenshotLongEdge}")
            }
            "endpoints" -> {
                val list = BrainSettings.parseEndpoints(arg.orEmpty())
                if (list.isEmpty() || !list.all { EndpointGuard.isLocal(it) }) Log.w(TAG, "endpoints refused")
                else { BrainSettings(context).baseUrl = list.joinToString(","); Log.i(TAG, "endpoints set: ${list.size}") }
            }
            // The last command's outcome and message (what Contralto said). Debug builds only; may name things on the screen.
            // forgetrecipe:<command>: drop what was learned for one command (so a test does not leave a recipe behind).
            "forgetrecipe" -> {
                context.getSharedPreferences("recipes_multistep2", Context.MODE_PRIVATE).edit()
                    .remove(dev.contralto.core.rules.CommandText.commandKey(arg.orEmpty())).apply()
                Log.i(TAG, "forgetrecipe -> ${Components.recipes?.forgetCommand(arg.orEmpty()) ?: -1}")
            }
            "laststatus" -> Log.i(TAG, "last: ${ContraltoStatus.last?.lineSequence()?.firstOrNull()}")
            "voicediag" -> dev.contralto.app.voice.VoiceDiagnostics.report(context, LangSettings(context).lang.speechTag) { report ->
                report.lineSequence().forEach { Log.i("contralto.voice", it) }
            }
            "snapshot", "dump" -> {
                val pending = goAsync()
                CoroutineScope(Dispatchers.Default).launch {
                    try {
                        val t0 = System.nanoTime()
                        // A background dump never falls back to the user's screen: no virtual display → empty snapshot.
                        val s = if (mode == ExecutionMode.BACKGROUND && !svc.surfaces.hasDisplay()) {
                            dev.contralto.core.ScreenSnapshot("", null, 0, 0, emptyList())
                        } else svc.surfaces.executorFor(mode).snapshot()
                        val ms = Metrics.ms(System.nanoTime() - t0)
                        Log.i(TAG, "snapshot nodes=${s.nodes.size} secure=${s.secure} ms=$ms sig=${dev.contralto.core.cache.ScreenSignature.of(s)}")
                        val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
                        if (name == "dump" && debuggable) {
                            File(context.filesDir, "snapshot.json").writeText(Json.encodeToString(s))
                            Log.i(TAG, "dumped snapshot.json")
                            if (mode != null && (mode != ExecutionMode.BACKGROUND || svc.surfaces.hasDisplay())) {
                                val t1 = System.nanoTime()
                                val shot = svc.surfaces.executorFor(mode).capture(1024)
                                Log.i(TAG, "capture bytes=${shot.png?.size ?: 0} secure=${shot.secure} ms=${Metrics.ms(System.nanoTime() - t1)}")
                                shot.png?.let { File(context.filesDir, "shot.png").writeBytes(it) }
                            }
                        }
                    } finally { pending.finish() }
                }
            }
            else -> Log.w(TAG, "unknown op")
        }
    }

    /** Asks the plan for a text, a closed choice and a picture's colour. Logs codes, times and right or wrong; waits in no pause. */
    private fun planPing(context: Context) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val plan = dev.contralto.app.chatgpt.ChatGpt.of(context).plan
                plan.pause.clear()
                val none = dev.contralto.core.chatgpt.CloudPolicy.Subject.quoting(emptySet())
                suspend fun probe(name: String, ask: suspend () -> Boolean) {
                    val t = System.nanoTime()
                    val r = try { if (ask()) "right" else "wrong" } catch (e: dev.contralto.core.chatgpt.PlanException) { "${e.trouble} ${e.code}" }
                    Log.i(TAG, "plan $name: $r ${(System.nanoTime() - t) / 1_000_000} ms")
                }
                fun body(content: kotlinx.serialization.json.JsonArray) = dev.contralto.core.chatgpt.PlanRequestBody("Answer with one word or number only.",
                    kotlinx.serialization.json.JsonArray(listOf(kotlinx.serialization.json.JsonObject(mapOf(
                        "role" to kotlinx.serialization.json.JsonPrimitive("user"), "content" to content)))))
                fun part(type: String, key: String, value: String) = kotlinx.serialization.json.JsonObject(mapOf(
                    "type" to kotlinx.serialization.json.JsonPrimitive(type), key to kotlinx.serialization.json.JsonPrimitive(value)))
                probe("text") { "2028" in plan.ask(body(kotlinx.serialization.json.JsonArray(listOf(part("input_text", "text", "The next leap year after 2026?")))), none).text }
                probe("choice") { dev.contralto.core.chatgpt.ChatGptBrain(plan).choosePageFor("空き容量を見られる画面を出して") == dev.contralto.core.brain.PageChoice(dev.contralto.core.mode.SettingsPages.Page.STORAGE) }
                probe("tell") { dev.contralto.core.chatgpt.ChatGptBrain(plan).choosePageFor("設定で、このスマホのAndroidのバージョンを調べて教えて") == dev.contralto.core.brain.PageChoice(dev.contralto.core.mode.SettingsPages.Page.ABOUT_PHONE, tell = true) }
                val png = java.io.ByteArrayOutputStream().also { out ->
                    android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }
                        .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                }.toByteArray()
                probe("image") {
                    "red" in plan.ask(body(kotlinx.serialization.json.JsonArray(listOf(part("input_text", "text", "Colour of this picture, in English?"),
                        part("input_image", "image_url", "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png))))), none).text.lowercase()
                }
            } finally { pending.finish() }
        }
    }

    /**
     * Opt-in screen collector ([ScreenCollector], server/eval/collect/README.md): collect:on|off|status|clear.
     * status logs enabled, sample count, bytes used / cap, full, last capture time. Counts only, never content.
     */
    private fun collect(context: Context, what: String) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val store = ScreenCollector.store(context)
                when (what) {
                    "on", "off" -> {
                        ScreenCollector.setOn(context, what == "on")
                        ContraltoAccessibilityService.instance?.collector?.refresh()
                    }
                    "clear" -> { val n = store.clear(); ScreenCollector.sharedGate.reset(); Log.i(TAG, "collect cleared files=$n") }
                    "status" -> {}
                    else -> { Log.w(TAG, "collect: expected on|off|status|clear"); return@launch }
                }
                val st = store.status()
                val last = if (st.lastMs > 0) java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", java.util.Locale.ROOT)
                    .format(java.util.Date(st.lastMs)) else "never"
                Log.i(TAG, "collect enabled=${ScreenCollector.isOn(context)} service=${ContraltoAccessibilityService.instance != null} " +
                    "samples=${st.samples} bytes=${st.bytes}/${store.capBytes} full=${st.full} last=$last")
            } catch (e: Exception) {
                Log.w(TAG, "collect $what failed: ${e.javaClass.simpleName}")
            } finally { pending.finish() }
        }
    }

    /**
     * prefs:export writes filesDir/settings-export.json; prefs:import reads filesDir/settings-import.json, merges it
     * into this install's settings and deletes it. Non-secret settings only ([SettingsBundle]); values are never logged.
     * See docs/migration-contralto-to-contralto.md.
     */
    private fun prefs(context: Context, what: String) {
        val mode = Context.MODE_PRIVATE
        try {
            when (what) {
                "export" -> {
                    val prefs = SettingsBundle.PREF_FILES.associateWith { context.getSharedPreferences(it, mode).all }
                        .filterValues { it.isNotEmpty() }
                    val files = SettingsBundle.FILES.mapNotNull { n -> File(context.filesDir, n).takeIf { it.isFile }?.let { n to it.readText() } }.toMap()
                    File(context.filesDir, EXPORT).writeText(SettingsBundle.encode(prefs, files))
                    Log.i(TAG, "prefs exported: ${prefs.size} pref files (${prefs.values.sumOf { it.size }} keys), ${files.size} files -> files/$EXPORT")
                }
                "import" -> {
                    val f = File(context.filesDir, IMPORT)
                    if (!f.isFile) { Log.w(TAG, "prefs import: files/$IMPORT not found"); return }
                    val b = SettingsBundle.decode(f.readText())
                    for ((name, values) in b.prefs) {
                        val e = context.getSharedPreferences(name, mode).edit()
                        for ((k, v) in values) when (v) {
                            is String -> e.putString(k, v)
                            is Boolean -> e.putBoolean(k, v)
                            is Int -> e.putInt(k, v)
                            is Long -> e.putLong(k, v)
                            is Float -> e.putFloat(k, v)
                            is Set<*> -> e.putStringSet(k, v.filterIsInstance<String>().toSet())
                        }
                        e.commit()
                    }
                    for ((n, text) in b.files) File(context.filesDir, n).writeText(text)
                    f.delete()
                    Log.i(TAG, "prefs imported: ${b.prefs.size} pref files (${b.prefs.values.sumOf { it.size }} keys), ${b.files.size} files; " +
                        "restart the service (Accessibility off/on) so every setting is re-read")
                }
                else -> Log.w(TAG, "prefs: expected export|import")
            }
        } catch (e: Exception) {
            Log.w(TAG, "prefs $what failed: ${e.javaClass.simpleName}")
        }
    }

    companion object {
        private const val TAG = "contralto.debug"
        private const val EXPORT = "settings-export.json"
        private const val IMPORT = "settings-import.json"
    }
}
