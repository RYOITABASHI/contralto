package dev.contralto.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import dev.contralto.app.bg.ExecutionSettings
import dev.contralto.app.bg.ShizukuShell
import dev.contralto.app.icon.IconAssets
import dev.contralto.app.icon.IconActivity
import dev.contralto.app.icon.iconSettings
import dev.contralto.app.ui.ContraltoActivity
import dev.contralto.app.ui.Palette
import dev.contralto.app.ui.padForInsets
import dev.contralto.app.voice.TtsSettings
import dev.contralto.app.voice.VoiceDiagnostics
import dev.contralto.core.i18n.LangSetting
import dev.contralto.core.mode.ExecutionMode

/**
 * Settings (design: Settings.dc.html), grouped: 言語・声・見た目 / AI / 動かし方 / 呼びかけで起動 / 安全 / その他. Every
 * setting the old single screen had is here; the longer ones are rows that open to their editor.
 */
class SettingsActivity : ContraltoActivity() {
    private lateinit var settings: BrainSettings
    private lateinit var langs: LangSettings
    private lateinit var shizukuStatus: TextView
    private lateinit var onDeviceStatus: TextView
    private lateinit var diag: TextView
    private lateinit var wakeSwitch: Switch
    private lateinit var wakeStatus: TextView
    private lateinit var wake: dev.contralto.app.wake.WakeSettings
    private lateinit var chatGpt: dev.contralto.app.chatgpt.ChatGptPanel
    private var speechModels: dev.contralto.app.voice.SpeechModelPanel? = null
    private lateinit var phraseRow: View
    private lateinit var enrollRow: View
    private var phraseEditorColumn: LinearLayout? = null
    /** Row values recomputed on resume and after a save. */
    private val values = mutableListOf<Pair<TextView, () -> CharSequence>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = BrainSettings(this)
        langs = LangSettings(this)
        wake = dev.contralto.app.wake.WakeSettings(this)
        val exec = ExecutionSettings(this)
        val tts = TtsSettings(this)

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(ui.header(getString(R.string.set_title), getString(R.string.onb_back)) { finish() })

        // 言語・声・見た目
        section(col, getString(R.string.set_group_general)).apply {
            expandRow(this, getString(R.string.set_language), { langName(langs.setting) }) { languageEditor() }
                .also { if (savedInstanceState?.getBoolean(STATE_LANG_OPEN) == true) it.performClick() }
            expandRow(this, getString(R.string.tts_engine_label), {
                getString(if (tts.engine == TtsSettings.Engine.REMOTE) R.string.set_voice_remote else R.string.set_voice_system)
            }) { ttsEditor(tts) }
            linkRow(this, getString(R.string.icon_title), {
                val c = iconSettings(this@SettingsActivity).choice
                getString(IconAssets.glyphName(c.glyph)) + " · " + getString(IconAssets.colorName(c.colorway))
            }) { startActivity(Intent(this@SettingsActivity, IconActivity::class.java)) }
        }

        // AI
        chatGpt = dev.contralto.app.chatgpt.ChatGptPanel(this, ui) { refreshValues() }
        section(col, getString(R.string.set_group_ai)).apply {
            expandRow(this, getString(R.string.gpt_row), { chatGpt.value() }) { chatGpt.view }
            expandRow(this, getString(R.string.set_ai_server), {
                val n = settings.endpoints.size
                if (n == 0) getString(R.string.set_none) else getString(R.string.set_count_servers, n)
            }, { if (settings.endpoints.isEmpty()) Palette.INK2 else Palette.OK }) { brainEditor() }
            expandRow(this, getString(R.string.od_section), {
                if (!settings.onDeviceEnabled) getString(R.string.od_state_off)
                else dev.contralto.app.brain.OnDeviceBoard.status.let { s ->
                    MainActivity.onDeviceText(this@SettingsActivity, s?.state ?: dev.contralto.core.brain.OnDeviceState.STOPPED, s?.reason)
                }
            }) { onDeviceEditor() }
        }

        // 動かし方
        section(col, getString(R.string.set_group_run)).apply {
            expandRow(this, getString(R.string.set_exec_place), {
                getString(if (exec.defaultMode == ExecutionMode.BACKGROUND) R.string.set_exec_bg_short else R.string.set_exec_fg_short)
            }) { execEditor(exec) }
            linkRow(this, getString(R.string.onb_shizuku_title), { "" }) { openPage(dev.contralto.app.onboarding.Step.SHIZUKU) }
            row(this, ui.switchRow(getString(R.string.cleanup_setting), exec.cleanupTasks) { exec.cleanupTasks = it })
            row(this, ui.switchRow(getString(R.string.goals_setting), settings.goals) { settings.goals = it })
            row(this, ui.switchRow(getString(R.string.readback_setting), settings.readBack) { settings.readBack = it })
            row(this, ui.switchRow(getString(R.string.progress_setting), settings.progress) { settings.progress = it })
            val ask = AskSettings(this@SettingsActivity)
            row(this, ui.switchRow(getString(R.string.ask_setting), ask.enabled) { ask.enabled = it })
            expandRow(this, getString(R.string.ask_apps), { askAppsValue(ask) }) { askEditor(ask) }
            expandRow(this, getString(R.string.notice_row), {
                getString(if (NoticeSettings.on(this@SettingsActivity)) R.string.assist_state_on else R.string.assist_state_off)
            }) { noticeEditor() }
            val choices = AppChoices(this@SettingsActivity)
            lateinit var forget: TextView
            forget = actionRow(this, getString(R.string.forget_choices, choices.size)) {
                choices.clear(); forget.text = getString(R.string.forget_choices, 0)
            }
        }

        // 呼びかけで起動（試験的）
        section(col, getString(R.string.wake_section)).apply {
            wakeSwitch = ui.switchRow(getString(R.string.wake_switch, wakePhraseText()), wake.enabled) { on -> if (on) turnWakeOn() else turnWakeOff() }
            row(this, wakeSwitch)
            phraseRow = expandRow(this, getString(R.string.wake_phrase), { phraseValue() }) { phraseEditor() }
            enrollRow = linkRow(this, getString(R.string.enroll_row), { enrollValue() }) { openEnroll() }
            expandRow(this, getString(R.string.wake_sensitivity), { sensName(wake.sensitivity) }) { sensitivityEditor() }
            row(this, ui.switchRow(getString(R.string.wake_screen_off), wake.listenWithScreenOff) { wake.listenWithScreenOff = it })
            row(this, ui.switchRow(getString(R.string.wake_talk_over), wake.talkOver) { wake.talkOver = it })
            wakeStatus = ui.text("", 13f, Palette.INK2)
            row(this, FrameLayout(this@SettingsActivity).apply {
                setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12)); addView(wakeStatus)
            })
        }

        // 安全
        section(col, getString(R.string.set_group_safety)).apply {
            linkRow(this, getString(R.string.set_protected), {
                getString(R.string.set_count_apps, exec.protectedApps.size)
            }) { openPage(dev.contralto.app.onboarding.Step.PROTECTED_APPS) }
        }

        // 起動のしかた
        section(col, getString(R.string.assist_title)).apply {
            expandRow(this, getString(R.string.assist_row), {
                getString(if (AssistActivity.chosen(this@SettingsActivity)) R.string.assist_state_on else R.string.assist_state_off)
            }) { editorColumn().apply {
                add(note(getString(R.string.assist_body, getString(R.string.app_name))), top = 0)
                add(ui.secondaryButton(getString(R.string.assist_choose)) { AssistActivity.openChoice(this@SettingsActivity) }, top = 8)
                add(note(getString(R.string.assist_galaxy)), top = 8)
            } }
        }

        // その他
        section(col, getString(R.string.set_group_other)).apply {
            linkRow(this, getString(R.string.onb_rerun), { "" }) {
                startActivity(Intent(this@SettingsActivity, dev.contralto.app.onboarding.OnboardingActivity::class.java)
                    .putExtra(dev.contralto.app.onboarding.OnboardingActivity.EXTRA_RERUN, true))
            }
            linkRow(this, getString(R.string.open_a11y_settings), { "" }) { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            expandRow(this, getString(R.string.voice_diag), { "" }) {
                diag = ui.text("", 12f, Palette.INK2).apply { setTextIsSelectable(true) }
                runVoiceDiagnostics()
                diag
            }
            expandRow(this, getString(R.string.licenses), { "" }) { ui.text(licenseTexts(), 12f, Palette.INK2).apply { setTextIsSelectable(true) } }
        }

        val scroll = ScrollView(this).apply {
            addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        padForInsets(scroll, ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(24))
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        chatGpt.onResume()
        onNoticeAccess?.invoke()
        phraseEditorColumn?.let { fillPhraseEditor(it) } // a phrase may have been registered meanwhile
        refreshValues()
        if (::shizukuStatus.isInitialized) refreshShizuku()
        refreshWake()
        showOnDevice(dev.contralto.app.brain.OnDeviceBoard.status)
        dev.contralto.app.brain.OnDeviceBoard.listener = { st -> runOnUiThread { showOnDevice(st); refreshValues() } }
    }

    override fun onDestroy() {
        chatGpt.onDestroy()
        speechModels?.close()
        super.onDestroy()
    }

    /** Set while the screen is built again in the language just chosen: the language row opens again. */
    private var langChanged = false

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_LANG_OPEN, langChanged)
    }

    override fun onPause() {
        super.onPause()
        chatGpt.onPause()
        dev.contralto.app.brain.OnDeviceBoard.listener = null
    }

    /** The notices and license texts of what is inside the APK (assets/licenses; THIRD_PARTY_NOTICES.md lists the libraries). */
    private fun licenseTexts(): String = LICENSE_FILES.joinToString("\n\n\n") { f ->
        f.removeSuffix(".txt") + "\n\n" + assets.open("licenses/$f").bufferedReader().use { it.readText() }.trim()
    }

    // ------------------------------------------------------------------ rows

    private fun section(col: LinearLayout, title: String): LinearLayout {
        col.addView(ui.label(title).apply { setPadding(ui.dp(8), 0, ui.dp(8), 0); isAccessibilityHeading = true }, ui.matchWrap(top = 18, bottom = 6))
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.rounded(Palette.SURFACE, 14f, Palette.LINE)
            clipToOutline = true
        }
        col.addView(card, ui.matchWrap())
        return card
    }

    private fun row(card: LinearLayout, v: View) {
        if (card.childCount > 0) card.addView(ui.divider(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
        card.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** label … value › */
    private fun rowLine(label: String, value: () -> CharSequence, color: () -> Int, chevron: Boolean): Pair<LinearLayout, ImageView> {
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ui.dp(52)
            setPadding(ui.dp(16), ui.dp(8), ui.dp(12), ui.dp(8))
            background = ui.ripple(null, ui.rounded(Palette.WHITE, 0f))
            isClickable = true; isFocusable = true
        }
        line.addView(ui.text(label, 14f, Palette.IVORY), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val v = ui.valueText(value(), color())
        line.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = ui.dp(12)
        })
        v.maxWidth = (resources.displayMetrics.widthPixels * 0.42f).toInt()
        values += v to value
        valueColors[v] = color
        val chev = ui.icon(R.drawable.ic_chevron, 16, Palette.INK3).apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = ui.dp(4)
            visibility = if (chevron) View.VISIBLE else View.INVISIBLE
        }
        line.addView(chev)
        return line to chev
    }

    private val valueColors = mutableMapOf<TextView, () -> Int>()

    /** A row that opens / closes its editor below it (built on first open). */
    private fun expandRow(card: LinearLayout, label: String, value: () -> CharSequence, color: () -> Int = { Palette.INK2 }, editor: () -> View): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val (line, chev) = rowLine(label, value, color, true)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(16))
        }
        line.stateDescription = getString(R.string.set_collapsed)
        line.setOnClickListener {
            if (body.childCount == 0) body.addView(editor(), ui.matchWrap())
            val open = body.visibility != View.VISIBLE
            body.visibility = if (open) View.VISIBLE else View.GONE
            chev.rotation = if (open) 90f else 0f
            line.stateDescription = getString(if (open) R.string.set_expanded else R.string.set_collapsed)
        }
        box.addView(line); box.addView(body)
        row(card, box)
        return line
    }

    private fun linkRow(card: LinearLayout, label: String, value: () -> CharSequence, onClick: () -> Unit): View {
        val (line, _) = rowLine(label, value, { Palette.INK2 }, true)
        line.setOnClickListener { onClick() }
        row(card, line)
        return line
    }

    private fun actionRow(card: LinearLayout, label: String, onClick: () -> Unit): TextView {
        val t = ui.text(label, 14f, Palette.IVORY).apply {
            minHeight = ui.dp(52); gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8))
            background = ui.ripple(null, ui.rounded(Palette.WHITE, 0f))
            setOnClickListener { onClick() }
        }
        row(card, t)
        return t
    }

    /** One of the setup's optional pages. */
    private fun openPage(page: dev.contralto.app.onboarding.Step) =
        startActivity(Intent(this, dev.contralto.app.onboarding.OnboardingActivity::class.java)
            .putExtra(dev.contralto.app.onboarding.OnboardingActivity.EXTRA_PAGE, page.name))

    private fun refreshValues() {
        for ((v, f) in values) { v.text = f(); valueColors[v]?.let { v.setTextColor(it()) } }
    }

    // ------------------------------------------------------------------ editors

    private fun appLabel(pkg: String): String? =
        runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrNull()

    private fun askPick(chosen: String?, known: List<String>): String? =
        dev.contralto.core.ask.AskApps.pick(chosen, (known + listOfNotNull(chosen)).filter { appLabel(it) != null }, known)

    private fun askAppsValue(a: AskSettings): String = listOf(
        askPick(a.mailApp, dev.contralto.core.ask.AskApps.MAIL), askPick(a.calendarApp, dev.contralto.core.ask.AskApps.CALENDAR),
    ).joinToString(" / ") { p -> p?.let { appLabel(it) } ?: getString(R.string.set_none) }

    /** What is sent where, and which mail and calendar app may be read (only known ones that are installed). */
    private fun askEditor(a: AskSettings): View = editorColumn().apply {
        add(note(getString(R.string.ask_note)), top = 0)
        fun choose(title: String, known: List<String>, current: String?, set: (String?) -> Unit) {
            add(ui.text(title, 14f, Palette.IVORY), top = 12)
            val group = RadioGroup(this@SettingsActivity)
            for (p in listOf<String?>(null) + known.filter { appLabel(it) != null }) group.addView(RadioButton(this@SettingsActivity).apply {
                id = View.generateViewId()
                text = p?.let { appLabel(it) } ?: getString(R.string.ask_app_auto)
                setTextColor(Palette.IVORY)
                isChecked = p == current
                setOnClickListener { set(p); refreshValues() }
            })
            add(group, top = 0)
        }
        choose(getString(R.string.ask_mail_app), dev.contralto.core.ask.AskApps.MAIL, a.mailApp) { a.mailApp = it }
        choose(getString(R.string.ask_calendar_app), dev.contralto.core.ask.AskApps.CALENDAR, a.calendarApp) { a.calendarApp = it }
        add(calendarDirect(a), top = 12)
    }

    private var onCalendarPermission: () -> Unit = {}

    /** Reading notifications: what is read and what is not, the switch, then Android's own access. */
    private fun noticeEditor(): View {
        val col = editorColumn()
        fun fill() {
            col.removeAllViews()
            col.add(note(getString(R.string.notice_note)), top = 0)
            col.add(ui.switchRow(getString(R.string.notice_switch), NoticeSettings.wanted(this)) { on ->
                NoticeSettings.want(this, on); fill(); refreshValues()
            })
            if (!NoticeSettings.wanted(this)) return
            col.add(note(getString(if (NoticeSettings.allowed(this)) R.string.notice_allowed else R.string.notice_needs_access)))
            col.add(ui.secondaryButton(getString(R.string.notice_access)) { NoticeSettings.openAccess(this) })
        }
        onNoticeAccess = { fill() }
        fill()
        return col
    }
    private var onNoticeAccess: (() -> Unit)? = null

    /** Reading the calendar without its app: the permission, then whose calendars. */
    private fun calendarDirect(a: AskSettings): View {
        val store = CalendarStore(this)
        val col = editorColumn()
        fun fill() {
            col.removeAllViews()
            col.add(ui.text(getString(R.string.ask_cal_direct), 14f, Palette.IVORY), top = 0)
            if (!store.allowed()) {
                col.add(note(getString(R.string.ask_cal_note)), top = 4)
                col.add(android.widget.Button(this).apply {
                    text = getString(R.string.ask_cal_allow)
                    setOnClickListener {
                        onCalendarPermission = { fill(); refreshValues() }
                        requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), REQ_CALENDAR)
                    }
                })
                return
            }
            col.add(note(getString(R.string.ask_cal_on)), top = 4)
            val group = RadioGroup(this)
            for (p in listOf<String?>(null) + (store.accounts() + listOfNotNull(a.calendarAccount)).distinct()) group.addView(RadioButton(this).apply {
                id = View.generateViewId()
                text = p ?: getString(R.string.ask_cal_all)
                setTextColor(Palette.IVORY)
                isChecked = p == a.calendarAccount
                setOnClickListener { a.calendarAccount = p }
            })
            col.add(group, top = 0)
        }
        fill()
        return col
    }

    private fun note(t: String) = ui.text(t, 13f, Palette.INK2)
    private fun editorColumn() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun LinearLayout.add(v: View, top: Int = 8) = addView(v, ui.matchWrap(top = top))

    private fun langName(s: LangSetting) = getString(when (s) {
        LangSetting.AUTO -> R.string.set_lang_auto_short
        LangSetting.JA -> R.string.lang_ja
        LangSetting.EN -> R.string.lang_en
        LangSetting.ZH -> R.string.lang_zh
    })

    /** Contralto's language: "auto" by default (the device language if ja / en / zh, else English). */
    private fun languageEditor(): View = editorColumn().apply {
        add(note(getString(R.string.language_label)), 0)
        val buttons = LangSetting.entries.associateWith { setting ->
            RadioButton(this@SettingsActivity).apply {
                text = getString(when (setting) {
                    LangSetting.AUTO -> R.string.lang_auto
                    LangSetting.JA -> R.string.lang_ja
                    LangSetting.EN -> R.string.lang_en
                    LangSetting.ZH -> R.string.lang_zh
                })
                id = View.generateViewId(); minHeight = ui.dp(48)
            }
        }
        add(RadioGroup(this@SettingsActivity).apply {
            buttons.values.forEach { addView(it) }
            check(buttons.getValue(langs.setting).id)
            setOnCheckedChangeListener { _, checked ->
                langs.setting = buttons.entries.first { it.value.id == checked }.key
                langChanged = true
                recreate() // the texts of this screen change too
            }
        })
        add(note(getString(R.string.lang_voice_note)))
        speechModels?.close()
        speechModels = dev.contralto.app.voice.SpeechModelPanel(this@SettingsActivity, ui).also { add(it.view) }
    }

    /** Reading voice: this phone's system TTS (default) or the AI server's (docs/tts-server.md), with fallback. */
    private fun ttsEditor(tts: TtsSettings): View = editorColumn().apply {
        val ttsSystem = RadioButton(this@SettingsActivity).apply { text = getString(R.string.tts_engine_system); id = View.generateViewId(); minHeight = ui.dp(48) }
        val ttsRemote = RadioButton(this@SettingsActivity).apply { text = getString(R.string.tts_engine_remote); id = View.generateViewId(); minHeight = ui.dp(48) }
        add(RadioGroup(this@SettingsActivity).apply {
            addView(ttsSystem); addView(ttsRemote)
            check(if (tts.engine == TtsSettings.Engine.REMOTE) ttsRemote.id else ttsSystem.id)
        }, 0)
        add(note(getString(R.string.tts_url_label)))
        val ttsUrl = EditText(this@SettingsActivity).apply { setText(tts.remoteUrl); inputType = InputType.TYPE_TEXT_VARIATION_URI; isSingleLine = true }
        add(ttsUrl, 4)
        add(note(getString(R.string.tts_voice_label)))
        val ttsVoice = EditText(this@SettingsActivity).apply { setText(tts.voice); isSingleLine = true }
        add(ttsVoice, 4)
        add(note(getString(R.string.tts_timeout_label)))
        val ttsTimeout = EditText(this@SettingsActivity).apply { setText(tts.firstAudioMs.toString()); inputType = InputType.TYPE_CLASS_NUMBER; isSingleLine = true }
        add(ttsTimeout, 4)
        val ttsMsg = note("")
        add(ui.primaryButton(getString(R.string.save)) {
            val u = ttsUrl.text.toString().trim()
            val remote = ttsRemote.isChecked
            if (u.isNotEmpty() && !EndpointGuard.isLocal(u)) { ttsMsg.text = getString(R.string.save_refused); return@primaryButton }
            if (remote && u.isEmpty()) { ttsMsg.text = getString(R.string.tts_url_required); return@primaryButton }
            tts.remoteUrl = u
            tts.voice = ttsVoice.text.toString()
            tts.firstAudioMs = ttsTimeout.text.toString().trim().toIntOrNull() ?: TtsSettings.DEFAULT_FIRST_AUDIO_MS
            tts.engine = if (remote) TtsSettings.Engine.REMOTE else TtsSettings.Engine.SYSTEM
            ttsTimeout.setText(tts.firstAudioMs.toString())
            ttsVoice.setText(tts.voice)
            ttsMsg.text = getString(R.string.tts_saved)
            refreshValues()
        }, 12)
        add(ttsMsg)
    }

    private fun brainEditor(): View = editorColumn().apply {
        add(note(getString(R.string.brain_url_label)), 0)
        val url = EditText(this@SettingsActivity).apply { setText(settings.baseUrl); inputType = InputType.TYPE_TEXT_VARIATION_URI; isSingleLine = true }
        add(url, 4)
        add(note(getString(R.string.model_label)))
        val model = EditText(this@SettingsActivity).apply { setText(settings.model); isSingleLine = true }
        add(model, 4)
        add(note(getString(R.string.api_key_label)))
        val key = EditText(this@SettingsActivity).apply {
            setText(settings.apiKey.orEmpty()); isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        add(key, 4)
        val vision = CheckBox(this@SettingsActivity).apply { text = getString(R.string.send_screenshot); isChecked = settings.vision; minHeight = ui.dp(48) }
        add(vision)
        val large = CheckBox(this@SettingsActivity).apply { text = getString(R.string.large_screenshot); isChecked = settings.screenshotLongEdge == 768; minHeight = ui.dp(48) }
        add(large, 0)
        val saveMsg = note("")
        add(ui.primaryButton(getString(R.string.save)) {
            val list = BrainSettings.parseEndpoints(url.text.toString())
            // Empty = no brain (tier 0 only); otherwise every endpoint must pass EndpointGuard.
            if (!list.all { EndpointGuard.isLocal(it) }) {
                saveMsg.text = getString(R.string.save_refused)
                return@primaryButton
            }
            settings.baseUrl = list.joinToString(",")
            settings.model = model.text.toString()
            settings.apiKey = key.text.toString()
            settings.vision = vision.isChecked
            settings.screenshotLongEdge = if (large.isChecked) 768 else BrainSettings.DEFAULT_LONG_EDGE
            saveMsg.text = getString(R.string.saved)
            refreshValues()
        }, 12)
        add(saveMsg)
    }

    /**
     * 端末内のAI: on/off, model preset, the two paths on the phone and the memory floor, plus a status line
     * (OnDeviceBoard, posted by the service). Nothing is downloaded; the paths must be absolute.
     */
    private fun onDeviceEditor(): View = editorColumn().apply {
        val enable = CheckBox(this@SettingsActivity).apply { text = getString(R.string.od_enable); isChecked = settings.onDeviceEnabled; minHeight = ui.dp(48) }
        add(enable, 0)
        add(note(getString(R.string.od_preset_label)))
        val presets = dev.contralto.core.brain.ModelPresets.ON_DEVICE
        val preset = Spinner(this@SettingsActivity).apply {
            adapter = ArrayAdapter(this@SettingsActivity, android.R.layout.simple_spinner_dropdown_item, presets.map { it.label })
            setSelection(presets.indexOfFirst { it.id == settings.onDevicePreset }.coerceAtLeast(0))
            minimumHeight = ui.dp(48)
        }
        add(preset, 4)
        add(note(getString(R.string.od_binary_label)))
        val binary = EditText(this@SettingsActivity).apply { setText(settings.onDeviceBinary); isSingleLine = true; inputType = InputType.TYPE_TEXT_VARIATION_URI }
        add(binary, 4)
        add(note(getString(R.string.od_model_label)))
        val model = EditText(this@SettingsActivity).apply { setText(settings.onDeviceModel); isSingleLine = true; inputType = InputType.TYPE_TEXT_VARIATION_URI }
        add(model, 4)
        add(note(getString(R.string.od_mmproj_label)))
        val mmproj = EditText(this@SettingsActivity).apply { setText(settings.onDeviceMmproj); isSingleLine = true; inputType = InputType.TYPE_TEXT_VARIATION_URI }
        add(mmproj, 4)
        add(note(getString(R.string.od_floor_label)))
        var shownFloor = settings.onDeviceLoadFloorMb
        val floor = EditText(this@SettingsActivity).apply { setText(shownFloor.toString()); isSingleLine = true; inputType = InputType.TYPE_CLASS_NUMBER }
        add(floor, 4)
        val msg = note("")
        add(ui.primaryButton(getString(R.string.save)) {
            val b = binary.text.toString().trim(); val m = model.text.toString().trim()
            val mm = mmproj.text.toString().trim()
            // Off may be saved with empty paths; on needs both (LlamaServerCommand refuses anything else).
            if ((enable.isChecked || b.isNotEmpty() || m.isNotEmpty()) &&
                !(dev.contralto.core.brain.LlamaServerCommand.isPath(b) && dev.contralto.core.brain.LlamaServerCommand.isPath(m)) ||
                (mm.isNotEmpty() && !dev.contralto.core.brain.LlamaServerCommand.isPath(mm))) {
                msg.text = getString(R.string.od_save_refused); return@primaryButton
            }
            settings.onDeviceBinary = b
            settings.onDeviceModel = m
            settings.onDeviceMmproj = mm
            settings.onDevicePreset = presets[preset.selectedItemPosition.coerceIn(0, presets.size - 1)].id
            // Only a changed value is the owner's: another model keeps its own default.
            floor.text.toString().toIntOrNull()?.takeIf { it != shownFloor }?.let { settings.onDeviceLoadFloorMb = it }
            shownFloor = settings.onDeviceLoadFloorMb
            floor.setText(settings.onDeviceLoadFloorMb.toString())
            settings.onDeviceEnabled = enable.isChecked
            ContraltoAccessibilityService.instance?.onDeviceSettingsChanged()
            msg.text = getString(R.string.od_saved)
            showOnDevice(dev.contralto.app.brain.OnDeviceBoard.status)
            refreshValues()
        }, 12)
        add(msg)
        onDeviceStatus = note("")
        add(onDeviceStatus)
        showOnDevice(dev.contralto.app.brain.OnDeviceBoard.status)
    }

    private fun showOnDevice(s: dev.contralto.core.brain.OnDeviceStatus?) {
        if (!::onDeviceStatus.isInitialized) return
        val st = s?.state ?: if (settings.onDeviceEnabled) dev.contralto.core.brain.OnDeviceState.STOPPED else dev.contralto.core.brain.OnDeviceState.OFF
        onDeviceStatus.text = getString(R.string.od_status, MainActivity.onDeviceText(this, st, s?.reason))
    }

    /** Execution surface: "take the screen" (foreground) vs a background virtual display (Shizuku). */
    private fun execEditor(exec: ExecutionSettings): View = editorColumn().apply {
        add(note(getString(R.string.exec_place_label)), 0)
        val fgBtn = RadioButton(this@SettingsActivity).apply { text = getString(R.string.exec_foreground); id = View.generateViewId(); minHeight = ui.dp(48) }
        val bgBtn = RadioButton(this@SettingsActivity).apply { text = getString(R.string.exec_background); id = View.generateViewId(); minHeight = ui.dp(48) }
        add(RadioGroup(this@SettingsActivity).apply {
            addView(fgBtn); addView(bgBtn)
            check(if (exec.defaultMode == ExecutionMode.BACKGROUND) bgBtn.id else fgBtn.id)
            setOnCheckedChangeListener { _, checked ->
                exec.defaultMode = if (checked == bgBtn.id) ExecutionMode.BACKGROUND else ExecutionMode.FOREGROUND
                if (exec.defaultMode == ExecutionMode.BACKGROUND) ShizukuShell.requestPermission()
                refreshShizuku()
                refreshValues()
            }
        })
        shizukuStatus = note("")
        add(shizukuStatus)
        add(ui.secondaryButton(getString(R.string.shizuku_request)) { ShizukuShell.requestPermission(); refreshShizuku() }, 12)
        refreshShizuku()
    }

    private fun sensName(s: dev.contralto.core.wake.WakeSensitivity) = getString(when (s) {
        dev.contralto.core.wake.WakeSensitivity.LOW -> R.string.wake_sens_low
        dev.contralto.core.wake.WakeSensitivity.NORMAL -> R.string.wake_sens_normal
        dev.contralto.core.wake.WakeSensitivity.HIGH -> R.string.wake_sens_high
    })

    private fun sensitivityEditor(): View = editorColumn().apply {
        val sens = dev.contralto.core.wake.WakeSensitivity.entries.associateWith { s ->
            RadioButton(this@SettingsActivity).apply { id = View.generateViewId(); text = sensName(s); minHeight = ui.dp(48) }
        }
        add(RadioGroup(this@SettingsActivity).apply {
            sens.values.forEach { addView(it) }
            check(sens.getValue(wake.sensitivity).id)
            setOnCheckedChangeListener { _, checked ->
                sens.entries.firstOrNull { it.value.id == checked }?.let { wake.sensitivity = it.key; reloadWake(); refreshValues() }
            }
        }, 0)
    }

    // ------------------------------------------------------------------ always-on wake word (opt-in)

    private fun turnWakeOn() {
        if (!wake.introAccepted) {
            android.app.AlertDialog.Builder(this)
                .setTitle(R.string.wake_intro_title)
                .setMessage(getString(R.string.wake_intro_text, wakePhraseText(), getString(R.string.app_name)))
                .setPositiveButton(R.string.wake_intro_ok) { _, _ -> wake.introAccepted = true; turnWakeOn() }
                .setNegativeButton(R.string.wake_intro_cancel) { _, _ -> wakeSwitch.isChecked = false }
                .setOnCancelListener { wakeSwitch.isChecked = false }
                .show()
            return
        }
        val need = buildList {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) add(Manifest.permission.RECORD_AUDIO)
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Manifest.permission.RECORD_AUDIO in need) { requestPermissions(need.toTypedArray(), REQ_WAKE); return }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), REQ_WAKE_NOTIF) // optional: FGS runs without it
        wake.enabled = true
        dev.contralto.app.wake.WakeService.start(this) // Contralto's screen is in front: a microphone FGS may start
        wakeStatus.postDelayed({ refreshWake() }, 1_500)
    }

    private fun turnWakeOff() {
        wake.enabled = false
        dev.contralto.app.wake.WakeService.stop(this)
        refreshWake()
    }

    /** Phrase or sensitivity changed: a running service switches detector in place (no need to toggle the switch). */
    private fun reloadWake() {
        if (!wake.enabled) return
        dev.contralto.app.wake.WakeService.reload(this)
        wakeStatus.postDelayed({ refreshWake() }, 1_500)
    }

    private fun wakeLang() = langs.lang.speechTag.substringBefore('-')

    /** The chosen phrase's text (else the language phrase); the app name without a valid wake_models.json. */
    private fun wakePhraseText(): String =
        dev.contralto.app.wake.WakeDetectors.phraseText(this, wake.phraseId, wakeLang()) ?: getString(R.string.app_name)

    /** 「呼び方」 row value: 「コントラルト」, 「コントラルト」（自動）, or why there is nothing to choose from. */
    private fun phraseValue(): CharSequence {
        val spec = dev.contralto.app.wake.WakeDetectors.readSpec(this) ?: return wakeStatusText()
        val p = spec.resolve(wake.phraseId, wakeLang()) ?: return wakeStatusText()
        return getString(when {
            spec.phrase(wake.phraseId) == null -> R.string.wake_phrase_value_auto
            p.custom -> R.string.wake_phrase_value_custom
            else -> R.string.wake_phrase_value
        }, p.text)
    }

    // 「自分の呼び方を登録（お試し）」

    private fun customPhrase() = dev.contralto.app.wake.WakeDetectors.readSpec(this)?.phrases?.firstOrNull { it.custom }

    private fun enrollValue(): CharSequence {
        dev.contralto.app.wake.Enrollment.problem(this)?.let { return getString(it) }
        return customPhrase()?.let { getString(R.string.wake_phrase_value, it.text) } ?: getString(R.string.enroll_none)
    }

    private fun openEnroll(text: String? = null) {
        startActivity(Intent(this, dev.contralto.app.wake.EnrollActivity::class.java)
            .putExtra(dev.contralto.app.wake.EnrollActivity.EXTRA_TEXT, text ?: customPhrase()?.text))
    }

    private fun confirmDeletePhrase(text: String) {
        android.app.AlertDialog.Builder(this)
            .setMessage(getString(R.string.enroll_delete_confirm, text))
            .setPositiveButton(R.string.enroll_delete) { _, _ ->
                if (dev.contralto.app.wake.Enrollment.delete(this)) reloadWake()
                phraseEditorColumn?.let { fillPhraseEditor(it) }
                refreshValues(); refreshWake()
            }
            .setNegativeButton(R.string.enroll_cancel, null)
            .show()
    }

    /** 「呼び方」: 言語に合わせる（自動）, then each phrase text of wake_models.json once, then the owner's own. */
    private fun phraseEditor(): View = editorColumn().also { phraseEditorColumn = it; fillPhraseEditor(it) }

    private fun fillPhraseEditor(col: LinearLayout) = col.run {
        removeAllViews()
        val spec = dev.contralto.app.wake.WakeDetectors.readSpec(this@SettingsActivity)
        if (spec == null) { add(note(wakeStatusText()), 0); return@run }
        val choices = spec.choices(wakeLang())
        fun radio(label: String) = RadioButton(this@SettingsActivity).apply { id = View.generateViewId(); text = label; minHeight = ui.dp(48) }
        val auto = radio(getString(R.string.wake_phrase_auto))
        val buttons = choices.associateWith { radio(getString(if (it.custom) R.string.wake_phrase_value_custom else R.string.wake_phrase_value, it.text)) }
        // The saved id may be one hidden by de-duplication (same text, other language): check its visible twin.
        val saved = spec.phrase(wake.phraseId)
        val checked = saved?.let { s -> choices.firstOrNull { it.id == s.id } ?: choices.firstOrNull { !it.custom && it.text == s.text } }
        add(RadioGroup(this@SettingsActivity).apply {
            addView(auto); buttons.values.forEach { addView(it) }
            check(checked?.let { buttons.getValue(it).id } ?: auto.id)
            setOnCheckedChangeListener { _, id ->
                val pick = buttons.entries.firstOrNull { it.value.id == id }?.key
                if (id != auto.id && pick == null) return@setOnCheckedChangeListener
                if (pick != null && spec.phrase(wake.phraseId)?.let { it.text == pick.text && it.custom == pick.custom } == true) return@setOnCheckedChangeListener // already this one
                wake.phraseId = pick?.id
                reloadWake()
                refreshValues()
                refreshWake()
            }
        }, 0)
        choices.firstOrNull { it.custom }?.let { mine ->
            add(note(getString(R.string.enroll_picker_note)))
            add(ui.quietButton(getString(R.string.enroll_again)) { openEnroll(mine.text) }
                .apply { isEnabled = dev.contralto.app.wake.Enrollment.problem(this@SettingsActivity) == null; alpha = if (isEnabled) 1f else 0.5f })
            add(ui.quietButton(getString(R.string.enroll_delete)) { confirmDeletePhrase(mine.text) }, 0)
        }
    }

    private fun wakeStatusText(): String =
        when (val l = dev.contralto.app.wake.WakeDetectors.locate(this, wake.phraseId, wakeLang())) {
            is dev.contralto.app.wake.WakeDetectors.Located.Ready -> getString(R.string.wake_status_ready, l.phrase.text)
            is dev.contralto.app.wake.WakeDetectors.Located.Missing -> when (l.why) {
                dev.contralto.app.wake.WakeUnavailable.RUNTIME_NOT_BUILT -> getString(R.string.wake_status_no_runtime)
                dev.contralto.app.wake.WakeUnavailable.NO_MODELS -> getString(R.string.wake_status_no_models, l.detail)
                dev.contralto.app.wake.WakeUnavailable.BAD_SPEC -> getString(R.string.wake_status_bad_spec)
                dev.contralto.app.wake.WakeUnavailable.MISSING_FILE -> getString(R.string.wake_status_missing, l.detail)
                dev.contralto.app.wake.WakeUnavailable.LOAD_FAILED -> getString(R.string.wake_status_load_failed, l.detail)
            }
        }

    private fun refreshWake() {
        if (!::wakeStatus.isInitialized) return
        if (wakeSwitch.isChecked != wake.enabled) wakeSwitch.isChecked = wake.enabled
        wakeSwitch.text = getString(R.string.wake_switch, wakePhraseText())
        wakeStatus.text = wakeStatusText()
        val choosable = dev.contralto.app.wake.WakeDetectors.readSpec(this) != null
        phraseRow.isEnabled = choosable
        phraseRow.alpha = if (choosable) 1f else 0.5f
        val canEnroll = dev.contralto.app.wake.Enrollment.problem(this) == null
        enrollRow.isEnabled = canEnroll
        enrollRow.alpha = if (canEnroll) 1f else 0.5f
    }

    private fun refreshShizuku() {
        if (!::shizukuStatus.isInitialized) return
        val st = ShizukuShell.status()
        shizukuStatus.text = when {
            st == ShizukuShell.Status.NO_PERMISSION && ShizukuShell.permanentlyDenied() ->
                getString(R.string.shizuku_denied)
            else -> getString(when (st) {
                ShizukuShell.Status.READY -> R.string.shizuku_ready
                ShizukuShell.Status.NOT_RUNNING -> R.string.shizuku_not_running
                ShizukuShell.Status.NO_PERMISSION -> R.string.shizuku_no_permission
                ShizukuShell.Status.TOO_OLD -> R.string.shizuku_too_old
            })
        } + getString(R.string.shizuku_fallback_note)
    }

    private fun runVoiceDiagnostics() {
        if (::diag.isInitialized) VoiceDiagnostics.report(this, langs.lang.speechTag) { diag.text = it }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == REQ_CALENDAR) {
            onCalendarPermission()
            // Refused for good: Android shows no question any more, only its own settings page can change it.
            if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED && !shouldShowRequestPermissionRationale(Manifest.permission.READ_CALENDAR)) {
                android.widget.Toast.makeText(this, R.string.ask_cal_refused, android.widget.Toast.LENGTH_LONG).show()
            }
        }
        if (requestCode == REQ_WAKE) {
            val mic = permissions.indexOf(Manifest.permission.RECORD_AUDIO)
            if (mic >= 0 && grantResults.getOrNull(mic) == PackageManager.PERMISSION_GRANTED) turnWakeOn()
            else { wakeSwitch.isChecked = false; wakeStatus.text = getString(R.string.wake_need_permissions) }
        }
    }

    companion object {
        private const val REQ_WAKE = 2
        private const val REQ_WAKE_NOTIF = 3
        private const val REQ_CALENDAR = 4
        private const val STATE_LANG_OPEN = "langOpen"
        internal val LICENSE_FILES = listOf("NOTICE.txt", "Apache-2.0.txt", "MIT-Shizuku-API.txt", "OFL-CormorantGaramond.txt")
    }
}
