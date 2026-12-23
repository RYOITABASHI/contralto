package dev.contralto.app.onboarding

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.StatusBarManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.view.Gravity
import dev.contralto.app.ui.Palette
import dev.contralto.app.ui.padForInsets
import dev.contralto.app.BrainSettings
import dev.contralto.app.EndpointGuard
import dev.contralto.app.ContraltoAccessibilityService
import dev.contralto.app.ContraltoTileService
import dev.contralto.app.LangSettings
import dev.contralto.app.MainActivity
import dev.contralto.app.R
import dev.contralto.app.bg.ExecutionSettings
import dev.contralto.app.bg.ShizukuShell
import dev.contralto.core.i18n.LangSetting
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * First-run setup (docs/first-run.md), plain Views like MainActivity. Opened by MainActivity on a fresh install and
 * from the settings screen ("Run the setup again"). Every screen can be skipped; nothing is sent anywhere except the
 * connection test, which only asks the configured server for its model list (no screen content).
 * The app's name is always R.string.app_name (never written into the strings).
 */
class OnboardingActivity : dev.contralto.app.ui.ContraltoActivity() {
    private lateinit var store: OnboardingStore
    private lateinit var device: Device
    private var step = Step.WELCOME
    private val app get() = getString(R.string.app_name)

    // AI server screen state (kept across re-renders, e.g. after returning from another app).
    private var brainChoice: BrainChoice? = null
    private var serverText: String? = null
    private var modelText: String? = null
    private var visionOn: Boolean? = null
    private var testResult: String? = null
    private var onDeviceOn: Boolean? = null
    private var odBinaryText: String? = null
    private var odModelText: String? = null
    private var odMessage: String? = null
    private var voiceRemote: Boolean? = null
    private var voiceUrlText: String? = null
    private var voiceMessage: String? = null

    // Protected apps screen state.
    private var launchable: List<Pair<String, String>>? = null // (label, package)
    private var protectedPicked: MutableSet<String>? = null

    private var tileResult: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = OnboardingStore(this)
        // Settle the protected-apps migration before this run writes any setting: a fresh install must start with
        // none protected (ExecutionSettings treats other saved settings as an earlier version's data).
        ExecutionSettings(this).protectedApps
        device = Device(Build.VERSION.SDK_INT, declaresPermission(this, "android.permission.POST_NOTIFICATIONS"))
        step = Step.parse(savedInstanceState?.getString(STATE_STEP)) ?: OnboardingFlow.resume(store.savedStep, device)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { goBack() }
        }
    }

    override fun onResume() {
        super.onResume()
        render() // permission / accessibility / Shizuku states may have changed in another screen
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_STEP, step.name)
    }

    @Deprecated("Android 12 back key; 13+ uses the OnBackInvokedCallback")
    override fun onBackPressed() { goBack() }

    private fun goBack() {
        val prev = OnboardingFlow.back(step, device)
        if (prev == null) finish() else go(prev)
    }

    private fun go(s: Step) {
        step = s
        if (!store.completed) store.savedStep = s
        render()
    }

    private fun next() = go(OnboardingFlow.next(step, device))

    private fun finishSetup() {
        store.complete()
        if (!intent.getBooleanExtra(EXTRA_RERUN, false)) startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    // ---- drawing (design: Welcome.dc.html / Access.dc.html) ----

    private val pad get() = ui.dp(24)
    /** The bottom actions of the screen being drawn (filled by [nav] / the screens). */
    private lateinit var actions: LinearLayout

    private fun text(t: CharSequence, size: Float = 15f) =
        ui.text(t, size, if (size >= 15f) Palette.BODY else Palette.INK2).apply { setTextIsSelectable(false); setPadding(0, ui.dp(8), 0, 0) }

    /** Buttons inside a screen: outlined pills, full width. */
    private fun button(t: String, onClick: () -> Unit) = ui.secondaryButton(t, onClick).apply {
        layoutParams = ui.matchWrap(top = 12)
    }

    private fun render() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Top bar: back (when there is a previous screen), progress.
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = ui.dp(48) }
        val back = OnboardingFlow.back(step, device)
        if (back != null) top.addView(ui.iconButton(dev.contralto.app.R.drawable.ic_back, getString(R.string.onb_back)) { go(back) }
            .apply { (layoutParams as LinearLayout.LayoutParams).marginStart = -ui.dp(12) })
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        OnboardingFlow.position(step, device)?.let { (i, n) ->
            val bars = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                contentDescription = getString(R.string.onb_progress, i, n)
            }
            for (k in 1..n) bars.addView(View(this).apply {
                background = ui.rounded(if (k <= i) Palette.BRASS else Palette.LINE, 2f)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ui.dp(if (k == i) 22 else 10), ui.dp(4)).apply { if (k > 1) marginStart = ui.dp(6) })
            top.addView(bars)
            top.addView(ui.text("$i / $n", 13f, Palette.INK3).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
                ui.wrap().apply { marginStart = ui.dp(12) })
        }
        root.addView(top, ui.matchWrap())

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(16)) }
        actions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        when (step) {
            Step.WELCOME -> welcome(col)
            Step.LANGUAGE -> language(col)
            Step.MIC -> mic(col)
            Step.ACCESSIBILITY -> accessibility(col)
            Step.NOTIFICATIONS -> notifications(col)
            Step.SHIZUKU -> shizuku(col)
            Step.AI_SERVER -> aiServer(col)
            Step.PROTECTED_APPS -> protectedApps(col)
            Step.LAUNCHER -> launcher(col)
            Step.DONE -> done(col)
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(col, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        root.addView(scroll, LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(actions, ui.matchWrap(top = 8))
        padForInsets(root, pad, ui.dp(12), pad, ui.dp(20))
        setContentView(root)
    }

    private fun title(col: LinearLayout, t: CharSequence) = col.addView(ui.heading(t, 26f), ui.matchWrap(top = 8, bottom = 8))

    /** A surface card holding notes (privacy, what is never done). */
    private fun noteCard(col: LinearLayout, vararg notes: CharSequence, shield: Boolean = false) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = ui.rounded(Palette.SURFACE, 16f, Palette.LINE)
            setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(16))
        }
        if (shield) card.addView(ui.icon(dev.contralto.app.R.drawable.ic_shield, 22, Palette.BRASS).apply {
            (layoutParams as LinearLayout.LayoutParams).apply { marginEnd = ui.dp(14); topMargin = ui.dp(2) }
        })
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        notes.forEachIndexed { i, n -> texts.addView(ui.text(n, 13f, Palette.INK2), ui.matchWrap(top = if (i > 0) 10 else 0)) }
        card.addView(texts, LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(card, ui.matchWrap(top = 16))
    }

    /** Skip (outlined) / Next (brass) at the bottom; Back is the arrow at the top. [onNext] false stays on the screen. */
    private fun nav(@Suppress("UNUSED_PARAMETER") col: LinearLayout, nextLabel: Int = R.string.onb_next, skip: Boolean = true, onNext: () -> Boolean = { true }) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (skip) row.addView(ui.secondaryButton(getString(R.string.onb_skip)) { next() },
            LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = ui.dp(12) })
        row.addView(ui.primaryButton(getString(nextLabel)) { if (onNext()) next() },
            LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 2f))
        actions.addView(row, ui.matchWrap())
    }

    // ---- screens ----

    private fun welcome(col: LinearLayout) {
        col.gravity = Gravity.CENTER_VERTICAL
        col.addView(ui.glyphDisc(dev.contralto.app.R.drawable.ic_glyph_c, 96, 60, Palette.SURFACE, Palette.BRASS, Palette.LINE),
            LinearLayout.LayoutParams(ui.dp(96), ui.dp(96)).apply { bottomMargin = ui.dp(16) })
        // 「Contralto へようこそ」 with the app's name in the wordmark face.
        val t = getString(R.string.onb_welcome_title, app)
        val span = android.text.SpannableString(t)
        t.indexOf(app).takeIf { it >= 0 }?.let { i ->
            span.setSpan(android.text.style.TypefaceSpan(dev.contralto.app.ui.Type.wordmark(this)), i, i + app.length, 0)
            span.setSpan(android.text.style.RelativeSizeSpan(1.2f), i, i + app.length, 0)
        }
        col.addView(ui.heading(span, 30f), ui.matchWrap(bottom = 8))
        col.addView(text(getString(R.string.onb_welcome_body, app)), ui.matchWrap(top = 8))
        noteCard(col, getString(R.string.onb_welcome_privacy, app), shield = true)
        col.addView(text(getString(R.string.onb_rerun_note), 12f), ui.matchWrap(top = 16))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(ui.secondaryButton(getString(R.string.onb_later)) { finishSetup() },
            LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = ui.dp(12) })
        row.addView(ui.primaryButton(getString(R.string.onb_start)) { next() },
            LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 2f))
        actions.addView(row, ui.matchWrap())
    }

    private fun language(col: LinearLayout) {
        val langs = LangSettings(this)
        title(col, getString(R.string.onb_language_title))
        col.addView(text(getString(R.string.onb_language_body, app)))
        val buttons = LangSetting.entries.associateWith { s ->
            RadioButton(this).apply {
                text = getString(when (s) {
                    LangSetting.AUTO -> R.string.lang_auto; LangSetting.JA -> R.string.lang_ja
                    LangSetting.EN -> R.string.lang_en; LangSetting.ZH -> R.string.lang_zh
                })
                id = View.generateViewId()
            }
        }
        col.addView(RadioGroup(this).apply {
            buttons.values.forEach { addView(it) }
            check(buttons.getValue(langs.setting).id)
            setOnCheckedChangeListener { _, checked -> langs.setting = buttons.entries.first { it.value.id == checked }.key }
        })
        nav(col, skip = false)
    }

    private var speechModels: dev.contralto.app.voice.SpeechModelPanel? = null

    override fun onDestroy() { speechModels?.close(); super.onDestroy() }

    private fun mic(col: LinearLayout) {
        title(col, getString(R.string.onb_mic_title))
        col.addView(text(getString(R.string.onb_mic_body, app)))
        val granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        col.addView(text(getString(if (granted) R.string.onb_mic_granted else R.string.onb_mic_not_granted)))
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) col.addView(text(getString(R.string.onb_mic_no_on_device, app)))
        speechModels?.close(); speechModels = null
        if (granted) speechModels = dev.contralto.app.voice.SpeechModelPanel(this, ui, listOf(LangSettings(this).lang)).also {
            col.addView(it.view, ui.matchWrap(top = 12))
        }
        if (!granted) {
            col.addView(button(getString(R.string.onb_mic_allow)) { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC) })
            if (store.micAsked && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
                col.addView(text(getString(R.string.onb_denied_app_info)))
                col.addView(button(getString(R.string.onb_open_app_info)) { openAppInfo() })
            }
        }
        nav(col)
    }

    private fun accessibility(col: LinearLayout) {
        val on = accessibilityEnabled()
        title(col, getString(R.string.onb_a11y_title))
        col.addView(text(getString(R.string.onb_a11y_disclosure, app)), ui.matchWrap(top = 4))
        noteCard(col, getString(R.string.onb_a11y_overlay, app))
        col.addView(text(getString(if (on) R.string.onb_a11y_on else R.string.onb_a11y_off, app)).apply {
            setTextColor(if (on) Palette.OK else Palette.BODY)
        }, ui.matchWrap(top = 16))
        if (!on) {
            if (Build.VERSION.SDK_INT >= 33) {
                col.addView(text(getString(R.string.onb_a11y_restricted, app), 13f), ui.matchWrap(top = 12))
                col.addView(button(getString(R.string.onb_open_app_info)) { openAppInfo() })
            }
            if (store.a11yDeclined) col.addView(text(getString(R.string.onb_a11y_declined_note, app), 13f), ui.matchWrap(top = 12))
            actions.addView(ui.primaryButton(getString(R.string.onb_a11y_agree)) { openAccessibilitySettings() }, ui.matchWrap())
            actions.addView(ui.quietButton(getString(R.string.onb_a11y_decline)) { store.a11yDeclined = true; next() }, ui.matchWrap(top = 8))
        } else nav(col, skip = false)
    }

    private fun notifications(col: LinearLayout) {
        title(col, getString(R.string.onb_notif_title))
        col.addView(text(getString(R.string.onb_notif_body, app)))
        val perm = "android.permission.POST_NOTIFICATIONS"
        val granted = checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
        col.addView(text(getString(if (granted) R.string.onb_notif_granted else R.string.onb_notif_not_granted)))
        if (!granted) col.addView(button(getString(R.string.onb_notif_allow)) { requestPermissions(arrayOf(perm), REQ_NOTIF) })
        nav(col)
    }

    private fun shizuku(col: LinearLayout) {
        title(col, getString(R.string.onb_shizuku_title))
        col.addView(text(getString(R.string.onb_shizuku_body, app)))
        val installed = installed(SHIZUKU_PACKAGE)
        val st = if (installed) ShizukuShell.status() else null
        col.addView(text(when {
            !installed -> getString(R.string.onb_shizuku_not_installed)
            st == ShizukuShell.Status.NO_PERMISSION && ShizukuShell.permanentlyDenied() -> getString(R.string.shizuku_denied)
            else -> getString(when (st!!) {
                ShizukuShell.Status.READY -> R.string.shizuku_ready
                ShizukuShell.Status.NOT_RUNNING -> R.string.shizuku_not_running
                ShizukuShell.Status.NO_PERMISSION -> R.string.shizuku_no_permission
                ShizukuShell.Status.TOO_OLD -> R.string.shizuku_too_old
            })
        }))
        when {
            !installed -> col.addView(button(getString(R.string.onb_shizuku_get)) { openUrl(SHIZUKU_URL) })
            st == ShizukuShell.Status.NOT_RUNNING || st == ShizukuShell.Status.TOO_OLD ->
                col.addView(button(getString(R.string.onb_shizuku_open)) {
                    packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)?.let { startActivity(it) }
                })
            st == ShizukuShell.Status.NO_PERMISSION && !ShizukuShell.permanentlyDenied() ->
                col.addView(button(getString(R.string.shizuku_request)) { ShizukuShell.requestPermission() })
        }
        val ready = st == ShizukuShell.Status.READY
        nav(col, nextLabel = if (ready) R.string.onb_next else R.string.onb_shizuku_no) {
            // "Don't use it": commands run on the visible screen from now on.
            if (!ready) dev.contralto.app.bg.ExecutionSettings(this).defaultMode = dev.contralto.core.mode.ExecutionMode.FOREGROUND
            true
        }
    }

    private fun aiServer(col: LinearLayout) {
        val settings = BrainSettings(this)
        val fit = BrainSetup.onDeviceFit(totalMem())
        val choice = brainChoice ?: BrainChoice.of(settings.endpoints).also { brainChoice = it }
        title(col, getString(R.string.onb_ai_title))
        col.addView(text(getString(R.string.onb_ai_body, app)))

        val ids = BrainChoice.entries.associateWith { View.generateViewId() }
        val group = RadioGroup(this)
        group.addView(RadioButton(this).apply { id = ids.getValue(BrainChoice.NONE); text = getString(R.string.onb_ai_none) })
        group.addView(RadioButton(this).apply { id = ids.getValue(BrainChoice.SERVER); text = getString(R.string.onb_ai_server) })
        group.check(ids.getValue(choice))
        group.setOnCheckedChangeListener { _, checked ->
            brainChoice = ids.entries.first { it.value == checked }.key; testResult = null; render()
        }
        col.addView(group)

        when (choice) {
            BrainChoice.NONE -> col.addView(text(getString(R.string.onb_ai_none_note, app), 13f))
            BrainChoice.SERVER -> {
                col.addView(text(getString(R.string.brain_url_label), 13f))
                col.addView(EditText(this).apply {
                    setText(currentServerText(settings))
                    hint = "http://192.168.1.10:8080/v1"
                    inputType = InputType.TYPE_TEXT_VARIATION_URI; isSingleLine = true
                    addTextChangedListener(watcher { serverText = it })
                })
                col.addView(text(getString(R.string.model_label), 13f))
                col.addView(EditText(this).apply {
                    setText(modelText ?: settings.model); isSingleLine = true
                    addTextChangedListener(watcher { modelText = it })
                })
                col.addView(text(getString(R.string.onb_ai_server_note, app), 13f))
                col.addView(CheckBox(this).apply {
                    text = getString(R.string.onb_ai_vision)
                    isChecked = visionOn ?: settings.vision
                    setOnCheckedChangeListener { _, on -> visionOn = on }
                })
                col.addView(button(getString(R.string.onb_ai_test)) { testConnection() })
                testResult?.let { col.addView(text(it, 13f)) }
            }
        }

        // The managed on-device AI (OnDeviceBrainManager): alone when no server is chosen, else the fallback.
        col.addView(ui.heading(getString(R.string.od_section), 20f), ui.matchWrap(top = 24))
        val odOn = (onDeviceOn ?: settings.onDeviceEnabled) && fit != BrainSetup.OnDeviceFit.TOO_SMALL
        col.addView(CheckBox(this).apply {
            text = if (choice == BrainChoice.NONE) getString(R.string.onb_od_only, app) else getString(R.string.onb_od_fallback)
            isChecked = odOn; isEnabled = fit != BrainSetup.OnDeviceFit.TOO_SMALL
            setOnCheckedChangeListener { _, on -> onDeviceOn = on; odMessage = null; render() }
        })
        if (fit == BrainSetup.OnDeviceFit.TOO_SMALL) col.addView(text(getString(R.string.onb_od_too_small), 13f))
        if (odOn) {
            col.addView(text(getString(R.string.onb_od_note, app, dev.contralto.core.brain.ModelPresets.byId(settings.onDevicePreset).label), 13f))
            if (fit == BrainSetup.OnDeviceFit.NODES_ONLY) col.addView(text(getString(R.string.onb_ai_nodes_only), 13f))
            col.addView(text(getString(R.string.od_binary_label), 13f))
            col.addView(EditText(this).apply {
                setText(odBinaryText ?: settings.onDeviceBinary); isSingleLine = true; inputType = InputType.TYPE_TEXT_VARIATION_URI
                hint = "/data/local/tmp/llama/bin/llama-server"
                addTextChangedListener(watcher { odBinaryText = it })
            })
            col.addView(text(getString(R.string.od_model_label), 13f))
            col.addView(EditText(this).apply {
                setText(odModelText ?: settings.onDeviceModel); isSingleLine = true; inputType = InputType.TYPE_TEXT_VARIATION_URI
                hint = "/data/local/tmp/llama/models/model.gguf"
                addTextChangedListener(watcher { odModelText = it })
            })
            val missing = BrainSetup.onDeviceMissing(odBinaryText ?: settings.onDeviceBinary, odModelText ?: settings.onDeviceModel)
            if (missing.isNotEmpty()) col.addView(text(missingText(missing), 13f))
            if (ShizukuShell.status() != ShizukuShell.Status.READY) col.addView(text(getString(R.string.onb_od_shizuku, app), 13f))
            odMessage?.let { col.addView(text(it, 13f)) }
        }

        // Reading voice (optional): this phone's offline voice, or the AI server's (TtsSettings, with fallback).
        if (choice == BrainChoice.SERVER) {
            val tts = dev.contralto.app.voice.TtsSettings(this)
            val remote = voiceRemote ?: (tts.engine == dev.contralto.app.voice.TtsSettings.Engine.REMOTE)
            col.addView(ui.heading(getString(R.string.tts_engine_label), 20f), ui.matchWrap(top = 24))
            val sysId = View.generateViewId(); val remId = View.generateViewId()
            col.addView(RadioGroup(this).apply {
                addView(RadioButton(this@OnboardingActivity).apply { id = sysId; text = getString(R.string.tts_engine_system) })
                addView(RadioButton(this@OnboardingActivity).apply { id = remId; text = getString(R.string.tts_engine_remote) })
                check(if (remote) remId else sysId)
                setOnCheckedChangeListener { _, checked -> voiceRemote = checked == remId; voiceMessage = null; render() }
            })
            if (remote) {
                col.addView(text(getString(R.string.tts_url_label), 13f))
                col.addView(EditText(this).apply {
                    setText(voiceUrlText ?: tts.remoteUrl); isSingleLine = true; inputType = InputType.TYPE_TEXT_VARIATION_URI
                    hint = "http://192.168.1.10:8092"
                    addTextChangedListener(watcher { voiceUrlText = it })
                })
            }
            voiceMessage?.let { col.addView(text(it, 13f)) }
        }
        nav(col) { saveBrain(choice, fit) }
    }

    private fun missingText(missing: Set<OnDeviceFile>): String = getString(R.string.onb_od_missing,
        missing.joinToString(", ") { getString(if (it == OnDeviceFile.BINARY) R.string.onb_od_file_binary else R.string.onb_od_file_model) })

    /** Saves the AI server, on-device and voice choices; false (and a message) when something needed is missing. */
    private fun saveBrain(choice: BrainChoice, fit: BrainSetup.OnDeviceFit): Boolean {
        val settings = BrainSettings(this)
        // Check everything first, then save (nothing half-saved when a field is refused).
        val endpoints: List<String> = when (choice) {
            BrainChoice.NONE -> emptyList()
            BrainChoice.SERVER -> when (val c = BrainSetup.checkServer(currentServerText(settings))) {
                ServerCheck.Empty -> { testResult = getString(R.string.onb_ai_url_missing); render(); return false }
                is ServerCheck.Refused -> { testResult = getString(R.string.onb_ai_url_refused, c.url); render(); return false }
                is ServerCheck.Ok -> c.endpoints
            }
        }
        val odOn = (onDeviceOn ?: settings.onDeviceEnabled) && fit != BrainSetup.OnDeviceFit.TOO_SMALL
        val binary = (odBinaryText ?: settings.onDeviceBinary).trim(); val model = (odModelText ?: settings.onDeviceModel).trim()
        if (odOn) {
            val missing = BrainSetup.onDeviceMissing(binary, model)
            if (missing.isNotEmpty()) { odMessage = missingText(missing); render(); return false }
        }
        val tts = dev.contralto.app.voice.TtsSettings(this)
        val remoteVoice = choice == BrainChoice.SERVER && (voiceRemote ?: (tts.engine == dev.contralto.app.voice.TtsSettings.Engine.REMOTE))
        var voiceUrl: String? = null
        if (remoteVoice) when (val c = BrainSetup.checkVoiceUrl(voiceUrlText ?: tts.remoteUrl)) {
            ServerCheck.Empty -> { voiceMessage = getString(R.string.tts_url_required); render(); return false }
            is ServerCheck.Refused -> { voiceMessage = getString(R.string.onb_ai_url_refused, c.url); render(); return false }
            is ServerCheck.Ok -> voiceUrl = c.endpoints.first()
        }

        settings.baseUrl = endpoints.joinToString(",")
        if (choice == BrainChoice.SERVER) {
            modelText?.takeIf { it.isNotBlank() }?.let { settings.model = it }
            settings.vision = visionOn ?: settings.vision
        }
        if (odOn) {
            settings.onDeviceBinary = binary; settings.onDeviceModel = model
            // A phone under 12 GB runs the on-device model without screenshots (docs/first-run.md 3).
            if (choice == BrainChoice.NONE && fit == BrainSetup.OnDeviceFit.NODES_ONLY) settings.vision = false
        }
        if (settings.onDeviceEnabled != odOn) {
            settings.onDeviceEnabled = odOn
            ContraltoAccessibilityService.instance?.onDeviceSettingsChanged()
        }
        if (choice == BrainChoice.SERVER) {
            tts.engine = if (remoteVoice) dev.contralto.app.voice.TtsSettings.Engine.REMOTE else dev.contralto.app.voice.TtsSettings.Engine.SYSTEM
            voiceUrl?.let { tts.remoteUrl = it }
        }
        return true
    }

    private fun currentServerText(settings: BrainSettings): String = serverText ?: settings.baseUrl

    /** GET <endpoint>/models through EndpointGuard: reachability, time and model names. No screen content is sent. */
    private fun testConnection() {
        val endpoint = when (val c = BrainSetup.checkServer(currentServerText(BrainSettings(this)))) {
            ServerCheck.Empty -> { testResult = getString(R.string.onb_ai_url_missing); render(); return }
            is ServerCheck.Refused -> { testResult = getString(R.string.onb_ai_url_refused, c.url); render(); return }
            is ServerCheck.Ok -> c.endpoints.first()
        }
        val key = BrainSettings(this).apiKey
        testResult = getString(R.string.onb_ai_testing); render()
        Thread {
            val t0 = System.nanoTime()
            val msg = runCatching {
                val http = EndpointGuard.guard(OkHttpClient.Builder()).connectTimeout(5, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
                val req = Request.Builder().url(BrainSetup.modelsUrl(endpoint)).apply { key?.let { header("Authorization", "Bearer $it") } }.build()
                http.newCall(req).execute().use { r ->
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    if (!r.isSuccessful) getString(R.string.onb_ai_test_http, r.code)
                    else {
                        val models = BrainSetup.parseModels(r.body?.string().orEmpty())
                        getString(R.string.onb_ai_test_ok, ms.toInt(), models.joinToString(", ").ifEmpty { "-" })
                    }
                }
            }.getOrElse { getString(R.string.onb_ai_test_failed, it.message ?: it::class.simpleName.orEmpty()) }
            runOnUiThread { testResult = msg; if (step == Step.AI_SERVER) render() }
        }.apply { isDaemon = true }.start()
    }

    private fun protectedApps(col: LinearLayout) {
        val exec = ExecutionSettings(this)
        val picked = protectedPicked ?: exec.protectedApps.toMutableSet().also { protectedPicked = it }
        title(col, getString(R.string.onb_protected_title))
        col.addView(text(getString(R.string.onb_protected_body, app)))
        val list = launchable
        if (list == null) {
            col.addView(text(getString(R.string.onb_loading), 13f))
            Thread {
                val apps = loadLaunchable()
                runOnUiThread { launchable = apps; if (step == Step.PROTECTED_APPS) render() }
            }.apply { isDaemon = true }.start()
        } else {
            for ((label, pkg) in list) col.addView(CheckBox(this).apply {
                text = label; isChecked = pkg in picked
                setOnCheckedChangeListener { _, on -> if (on) picked += pkg else picked -= pkg }
            })
        }
        nav(col) { exec.protectedApps = picked.toSet(); true }
    }

    private fun launcher(col: LinearLayout) {
        title(col, getString(R.string.onb_launcher_title))
        col.addView(text(getString(R.string.onb_launcher_button, app)))
        col.addView(button(getString(R.string.open_a11y_settings)) { openAccessibilitySettings() })
        col.addView(text(getString(R.string.onb_launcher_tile, app)))
        if (Build.VERSION.SDK_INT >= 33) {
            col.addView(button(getString(R.string.onb_tile_add)) { requestTile() })
            tileResult?.let { col.addView(text(it, 13f)) }
        } else {
            col.addView(text(getString(R.string.onb_tile_manual, app), 13f))
        }
        col.addView(ui.heading(getString(R.string.onb_stop_title), 20f), ui.matchWrap(top = 24))
        col.addView(text(getString(R.string.onb_stop_body, app)))
        nav(col, skip = false)
    }

    private fun requestTile() {
        if (Build.VERSION.SDK_INT < 33) return
        getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(this, ContraltoTileService::class.java), app,
            Icon.createWithResource(this, R.drawable.ic_glyph_c), mainExecutor,
        ) { result ->
            tileResult = getString(when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> R.string.onb_tile_added
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> R.string.onb_tile_already
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> R.string.onb_tile_not_added
                else -> R.string.onb_tile_failed
            }, app)
            if (step == Step.LAUNCHER) render()
        }
    }

    private fun done(col: LinearLayout) {
        title(col, getString(R.string.onb_done_title))
        val yes = getString(R.string.onb_state_yes); val no = getString(R.string.onb_state_no)
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val bs = BrainSettings(this)
        val ai = getString(when (BrainMode.of(BrainChoice.of(bs.endpoints), bs.onDeviceEnabled)) {
            BrainMode.NONE -> R.string.onb_mode_none; BrainMode.ON_DEVICE_ONLY -> R.string.onb_mode_on_device
            BrainMode.SERVER -> R.string.onb_mode_server; BrainMode.SERVER_WITH_ON_DEVICE -> R.string.onb_mode_server_on_device
        })
        noteCard(col, getString(R.string.onb_done_summary, if (accessibilityEnabled()) yes else no, if (mic) yes else no, ai,
            ExecutionSettings(this).protectedApps.size))
        if (!accessibilityEnabled()) col.addView(text(getString(R.string.onb_a11y_declined_note, app), 13f))
        col.addView(text(getString(R.string.onb_done_try, app)))
        col.addView(text(getString(R.string.onb_rerun_note), 12f), ui.matchWrap(top = 16))
        actions.addView(ui.primaryButton(getString(R.string.onb_finish, app)) { finishSetup() }, ui.matchWrap())
    }

    // ---- helpers ----

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == REQ_MIC) store.micAsked = true
        render()
    }

    private fun accessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val me = ComponentName(this, ContraltoAccessibilityService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    /** Contralto's own page in the accessibility settings where the system allows it, else the accessibility list. */
    private fun openAccessibilitySettings() {
        // Settings.ACTION_ACCESSIBILITY_DETAILS_SETTINGS is not in the public SDK; Settings falls back or refuses.
        val details = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
            .putExtra(Intent.EXTRA_COMPONENT_NAME, ComponentName(this, ContraltoAccessibilityService::class.java).flattenToString())
        try { startActivity(details) } catch (_: ActivityNotFoundException) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        catch (_: SecurityException) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    }

    private fun openAppInfo() =
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

    private fun openUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    private fun installed(pkg: String): Boolean =
        runCatching { packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    private fun totalMem(): Long =
        ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem

    /** Apps with a launcher icon (not this one), by label. */
    private fun loadLaunchable(): List<Pair<String, String>> {
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION") // the flags overload is API 33+; minSdk is 31
        return packageManager.queryIntentActivities(main, 0)
            .map { it.loadLabel(packageManager).toString() to it.activityInfo.packageName }
            .filter { it.second != packageName }.distinctBy { it.second }.sortedBy { it.first.lowercase() }
    }

    private fun watcher(onChange: (String) -> Unit) = object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: android.text.Editable?) { onChange(s?.toString().orEmpty()) }
    }

    companion object {
        const val EXTRA_RERUN = "rerun"
        private const val STATE_STEP = "step"
        private const val REQ_MIC = 21
        private const val REQ_NOTIF = 22
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        const val SHIZUKU_URL = "https://shizuku.rikka.app/"

        @Suppress("DEPRECATION") // the flags overload is API 33+; minSdk is 31
        fun declaresPermission(context: Context, permission: String): Boolean = runCatching {
            context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
                .requestedPermissions?.contains(permission) == true
        }.getOrDefault(false)
    }
}

/** SharedPreferences "onboarding": finished / skipped, the step of a run in progress, and what was asked. */
class OnboardingStore(context: Context) {
    private val ctx = context.applicationContext
    private val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    val completed: Boolean get() = prefs.getBoolean("completed", false)
    var savedStep: Step?
        get() = Step.parse(prefs.getString("step", null))
        set(v) = prefs.edit().putString("step", v?.name).apply()
    var micAsked: Boolean
        get() = prefs.getBoolean("micAsked", false)
        set(v) = prefs.edit().putBoolean("micAsked", v).apply()
    var a11yDeclined: Boolean
        get() = prefs.getBoolean("a11yDeclined", false)
        set(v) = prefs.edit().putBoolean("a11yDeclined", v).apply()

    fun complete() = prefs.edit().putBoolean("completed", true).remove("step").apply()

    /** Mark done without showing (an install from before the setup existed). */
    fun markExisting() = prefs.edit().putBoolean("completed", true).putBoolean("existingInstall", true).apply()

    /**
     * Settings or data from a version without the setup: brain / app choices / recipes / language / voice prefs, the
     * execution prefs other than the protected-apps entry (written on first read), metrics or recipes files.
     */
    fun priorData(): Boolean {
        val prefsWithData = listOf("brain", "app_choices", "recipes_multistep2", "lang", "contralto_tts").any {
            ctx.getSharedPreferences(it, Context.MODE_PRIVATE).all.isNotEmpty()
        }
        val exec = ctx.getSharedPreferences("execution", Context.MODE_PRIVATE).all.keys.any { it != "protectedApps" }
        val files = listOf("metrics.jsonl", "recipes.json").any { java.io.File(ctx.filesDir, it).exists() }
        return prefsWithData || exec || files
    }

    fun launch(): Launch = launchDecision(completed, savedStep, priorData())

    companion object { const val PREFS = "onboarding" }
}
