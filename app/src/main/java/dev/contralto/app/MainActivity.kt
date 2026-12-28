package dev.contralto.app

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.contralto.app.ui.ContraltoActivity
import dev.contralto.app.ui.Palette
import dev.contralto.app.ui.padForInsets
import dev.contralto.app.voice.VoiceInput
import dev.contralto.app.voice.VoiceListener
import dev.contralto.app.voice.VoiceStatus
import dev.contralto.core.i18n.Lang
import dev.contralto.core.i18n.Messages
import dev.contralto.core.i18n.SpeechLocales

/**
 * Contralto's main screen (design: Home.dc.html): status, the talk button and the last result. Every setting lives in
 * [SettingsActivity]. Plain Views (no Compose, no AppCompat: keeps the APK small).
 */
class MainActivity : ContraltoActivity() {
    private lateinit var statusBox: LinearLayout
    private lateinit var a11yButton: View
    private lateinit var prompt: TextView
    private lateinit var lastResult: TextView
    private lateinit var examples: LinearLayout
    private lateinit var voiceStatus: TextView
    private lateinit var micButton: ImageButton
    private lateinit var outerRing: View
    private lateinit var settings: BrainSettings
    private lateinit var langs: LangSettings
    private var voice: VoiceInput? = null
    private var listening = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dev.contralto.app.bg.ShizukuShell.init(this)
        // First-run setup on a fresh install; an install from before the setup existed is never interrupted.
        val onboarding = dev.contralto.app.onboarding.OnboardingStore(this)
        when (onboarding.launch()) {
            dev.contralto.app.onboarding.Launch.SHOW -> {
                startActivity(Intent(this, dev.contralto.app.onboarding.OnboardingActivity::class.java)); finish(); return
            }
            dev.contralto.app.onboarding.Launch.SKIP_EXISTING -> onboarding.markExisting()
            dev.contralto.app.onboarding.Launch.NONE -> {}
        }
        settings = BrainSettings(this)
        langs = LangSettings(this)

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // Header: glyph + wordmark, settings.
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = ui.dp(48) }
        header.addView(ui.icon(R.drawable.ic_glyph_c, 26, Palette.BRASS).apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = ui.dp(10)
        })
        header.addView(ui.wordmark(26f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(ui.iconButton(R.drawable.ic_settings, getString(R.string.set_title)) {
            startActivity(Intent(this, SettingsActivity::class.java))
        })
        col.addView(header)

        statusBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(statusBox, ui.matchWrap(top = 12))
        a11yButton = ui.secondaryButton(getString(R.string.open_a11y_settings)) {
            // Not the system settings directly: the setup's page says what it is for and how to get past "Restricted setting".
            startActivity(Intent(this, dev.contralto.app.onboarding.OnboardingActivity::class.java)
                .putExtra(dev.contralto.app.onboarding.OnboardingActivity.EXTRA_PAGE, dev.contralto.app.onboarding.Step.ACCESSIBILITY.name))
        }
        col.addView(a11yButton, ui.matchWrap(top = 12))

        // Centre: prompt, the talk button in two rings, the hint / what was heard.
        val center = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        prompt = ui.heading(getString(R.string.home_prompt), 26f).apply { gravity = Gravity.CENTER }
        center.addView(prompt, ui.wrap())
        outerRing = View(this).apply { background = ui.oval(0, Palette.LINE) }
        val rings = FrameLayout(this)
        rings.addView(outerRing, FrameLayout.LayoutParams(ui.dp(200), ui.dp(200), Gravity.CENTER))
        rings.addView(View(this).apply { background = ui.oval(0, Palette.LINE2) },
            FrameLayout.LayoutParams(ui.dp(164), ui.dp(164), Gravity.CENTER))
        micButton = ImageButton(this).apply {
            setImageResource(R.drawable.ic_mic)
            imageTintList = android.content.res.ColorStateList.valueOf(Palette.NIGHT)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val p = ui.dp(42); setPadding(p, p, p, p)
            background = ui.ripple(ui.oval(Palette.BRASS))
            contentDescription = getString(R.string.home_talk)
            setOnClickListener { onMic() }
        }
        rings.addView(micButton, FrameLayout.LayoutParams(ui.dp(128), ui.dp(128), Gravity.CENTER))
        center.addView(rings, LinearLayout.LayoutParams(ui.dp(200), ui.dp(200)).apply { topMargin = ui.dp(28) })
        voiceStatus = ui.text("", 14f, Palette.INK2).apply {
            gravity = Gravity.CENTER; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        center.addView(voiceStatus, ui.matchWrap(top = 28))
        examples = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        examples.addView(ui.text(getString(R.string.home_examples), 13f, Palette.INK3).apply { gravity = Gravity.CENTER }, ui.matchWrap())
        for (id in listOf(R.string.home_example_1, R.string.home_example_2, R.string.home_example_3)) {
            val command = getString(id)
            examples.addView(ui.quietButton(command) { if (!listening) run(command) }, ui.matchWrap())
        }
        center.addView(examples, ui.matchWrap(top = 20))
        col.addView(center, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = ui.dp(24); bottomMargin = ui.dp(24)
        })

        // Last result.
        val card = ui.card()
        card.addView(ui.label(getString(R.string.last_result)))
        lastResult = ui.text("", 14f, Palette.IVORY).apply { setTextIsSelectable(true) }
        card.addView(lastResult, ui.matchWrap(top = 8))
        col.addView(card, ui.matchWrap())

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        padForInsets(scroll, ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(24))
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        if (!::statusBox.isInitialized) return
        if (!listening) { voice?.destroy(); voice = null } // the language may have changed in the settings
        refreshStatus()
        lastResult.text = ContraltoStatus.last ?: getString(R.string.status_none)
        ContraltoStatus.listener = { lastResult.text = it }
        val setup = dev.contralto.app.onboarding.OnboardingStore(this)
        if (ContraltoStatus.last != null) setup.ranCommand = true
        examples.visibility = if (setup.ranCommand) View.GONE else View.VISIBLE
        if (!listening) showHint()
        dev.contralto.app.brain.OnDeviceBoard.listener = { runOnUiThread { refreshStatus() } }
    }

    private fun refreshStatus() {
        statusBox.removeAllViews()
        val on = isServiceEnabled()
        val connected = ContraltoAccessibilityService.instance != null
        val a11y = if (on) getString(R.string.a11y_on, getString(if (connected) R.string.a11y_connected else R.string.a11y_disconnected))
            else getString(R.string.a11y_off)
        statusBox.addView(ui.statusLine(a11y, on && connected))
        val gpt = dev.contralto.app.chatgpt.ChatGpt.of(this)
        if (gpt.on) {
            val ready = gpt.plan.unready() == null
            statusBox.addView(ui.statusLine(getString(if (ready) R.string.gpt_using else R.string.gpt_home_not_ready), ready), ui.matchWrap(top = 8))
        }
        val endpoints = settings.endpoints
        if (endpoints.isNotEmpty() || !gpt.on) statusBox.addView(ui.statusLine(
            if (endpoints.isEmpty()) getString(R.string.home_ai_none) else getString(R.string.home_ai_set, endpoints.size),
            endpoints.isNotEmpty()), ui.matchWrap(top = 8))
        if (settings.onDeviceEnabled) {
            val s = dev.contralto.app.brain.OnDeviceBoard.status
            val st = s?.state ?: dev.contralto.core.brain.OnDeviceState.STOPPED
            statusBox.addView(ui.statusLine(getString(R.string.home_od, onDeviceText(this, st, s?.reason)),
                st == dev.contralto.core.brain.OnDeviceState.READY), ui.matchWrap(top = 8))
        }
        a11yButton.visibility = if (on) View.GONE else View.VISIBLE
    }

    /** 「タップして話しかける」, plus the wake phrase when the wake word is on and ready. */
    private fun showHint() {
        val wake = dev.contralto.app.wake.WakeSettings(this)
        val phrase = if (!wake.enabled) null else runCatching {
            (dev.contralto.app.wake.WakeDetectors.locate(this, wake.phraseId, langs.lang.speechTag.substringBefore('-'))
                as? dev.contralto.app.wake.WakeDetectors.Located.Ready)?.phrase?.text
        }.getOrNull()
        voiceStatus.text = getString(R.string.home_hint) + (phrase?.let { "\n" + getString(R.string.home_hint_wake, it) } ?: "")
    }

    override fun onPause() {
        super.onPause()
        ContraltoStatus.listener = null
        dev.contralto.app.brain.OnDeviceBoard.listener = null
        if (listening) { voice?.cancel(); done() }
    }

    override fun onDestroy() {
        voice?.destroy(); voice = null
        super.onDestroy()
    }

    private fun isServiceEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val me = ComponentName(this, ContraltoAccessibilityService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun setListening(on: Boolean) {
        listening = on
        micButton.setImageResource(if (on) R.drawable.ic_stop else R.drawable.ic_mic)
        micButton.contentDescription = getString(if (on) R.string.mic_listening else R.string.home_talk)
        outerRing.background = ui.oval(0, if (on) Palette.BRASS else Palette.LINE, if (on) 1.5f else 1f)
        prompt.text = getString(if (on) R.string.listening else R.string.home_prompt)
    }

    /** Runs a command that was tapped instead of spoken. */
    private fun run(command: String) {
        val svc = ContraltoAccessibilityService.instance
        voiceStatus.text = if (svc == null) getString(R.string.enable_a11y_first) else command
        svc?.orchestrator?.submit(command)
    }

    private fun onMic() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO)
            return
        }
        if (listening) { voice?.stop(); return }
        val svc = ContraltoAccessibilityService.instance
        if (svc == null) { voiceStatus.text = getString(R.string.enable_a11y_first); return }
        val v = voice ?: Components.voiceInput(this).also { voice = it; it.forCommand = true }
        setListening(true)
        voiceStatus.text = ""
        val want = langs.lang
        if (want == Lang.JA) { v.language = want.speechTag; v.start(listener()); return } // as Contralto always did
        // Another language: listen with its on-device model, or with one that is installed (and say so).
        v.status { st ->
            val installed = when (st) {
                is VoiceStatus.Ready -> st.installedLanguages
                is VoiceStatus.ModelMissing -> st.installed
                VoiceStatus.Unavailable -> null
            }
            val choice = SpeechLocales.recognizer(want, installed)
            v.language = choice.tag
            if (!listening) return@status
            if (choice.fellBackFrom(want)) voiceStatus.text = Messages.of(want).recognizerFallback(want, choice.lang)
            v.start(listener())
        }
    }

    private fun listener() = object : VoiceListener {
        override fun onPartial(text: String) { voiceStatus.text = text }
        override fun onFinal(text: String, latencyMs: Long) {
            done()
            if (text.isBlank()) { voiceStatus.text = getString(R.string.not_heard); return }
            voiceStatus.text = getString(R.string.heard, text, latencyMs)
            ContraltoAccessibilityService.instance?.orchestrator?.submit(text)
        }
        override fun onStopWord() {
            ContraltoAccessibilityService.instance?.orchestrator?.stop()
            done()
            voiceStatus.text = getString(R.string.stopped)
        }
        override fun onError(code: Int, message: String) { done()
            voiceStatus.text = if (VoiceInput.isModelMissing(code)) Messages.of(langs.lang).noSpeechModel(langs.lang)
                else getString(R.string.stt_error, message)
        }
    }

    private fun done() = setListening(false)

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == REQ_AUDIO && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) onMic()
        else if (requestCode == REQ_AUDIO) voiceStatus.text = getString(R.string.mic_denied)
    }

    companion object {
        private const val REQ_AUDIO = 1

        /** 端末内のAI's state, worded. */
        fun onDeviceText(ctx: android.content.Context, st: dev.contralto.core.brain.OnDeviceState, reason: String?): String = when (st) {
            dev.contralto.core.brain.OnDeviceState.OFF -> ctx.getString(R.string.od_state_off)
            dev.contralto.core.brain.OnDeviceState.STOPPED -> ctx.getString(R.string.od_state_stopped)
            dev.contralto.core.brain.OnDeviceState.LOADING -> ctx.getString(R.string.od_state_loading)
            dev.contralto.core.brain.OnDeviceState.READY -> ctx.getString(R.string.od_state_ready)
            dev.contralto.core.brain.OnDeviceState.SKIPPED_MEMORY -> ctx.getString(R.string.od_state_skipped_memory)
            dev.contralto.core.brain.OnDeviceState.SKIPPED_THERMAL -> ctx.getString(R.string.od_state_skipped_thermal)
            dev.contralto.core.brain.OnDeviceState.FAILED -> ctx.getString(R.string.od_state_failed, reason ?: "?")
        }
    }
}
