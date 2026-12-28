package dev.contralto.app.wake

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import dev.contralto.app.ContraltoAccessibilityService
import dev.contralto.app.LangSettings
import dev.contralto.app.R
import dev.contralto.app.ui.ContraltoActivity
import dev.contralto.app.ui.Palette
import dev.contralto.app.ui.padForInsets
import dev.contralto.core.wake.WakeGate
import dev.contralto.core.wake.WakePipeline
import dev.contralto.core.wake.WakeScorer
import dev.contralto.core.wake.WakeStream
import dev.contralto.core.wake.enroll.ClipCheck
import dev.contralto.core.wake.enroll.ClipEndpointer
import dev.contralto.core.wake.enroll.ClipProblem
import dev.contralto.core.wake.enroll.EnrollSession
import dev.contralto.core.wake.enroll.EnrollSession.Phase
import dev.contralto.core.wake.enroll.EnrollStage
import dev.contralto.core.wake.enroll.PhraseAdvice
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 「自分の呼び方を登録（お試し）」: type the phrase, record it five times, train on this phone, check it three times with the
 * real detector, then register it. [EnrollSession] owns the recordings (memory only) and wipes them.
 *
 * Leaving the screen in any way ([onStop], [onDestroy]) stops the work, wipes the recordings and lets the wake listener
 * have the microphone again; the screen then closes itself, as nothing is left to come back to.
 */
class EnrollActivity : ContraltoActivity() {
    private val session = EnrollSession()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "contralto-enroll") }
    private val lang by lazy { LangSettings(this).lang.speechTag.substringBefore('-') }
    private lateinit var body: LinearLayout

    /** Why the last take of a slot was refused, shown in its row. */
    private val problems = arrayOfNulls<Int>(session.clipsNeeded)
    /** A line above the buttons (microphone problem, training failed, …). */
    private var message: Int? = null
    private var draft = ""

    /** Bumped to end whatever is using the microphone. */
    @Volatile private var micRun = 0
    private var recordingSlot = -1
    private var checking = false
    private var level: View? = null
    private var live: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Enrollment.problem(this) != null) { finish(); return }
        draft = intent.getStringExtra(EXTRA_TEXT).orEmpty()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(ui.header(getString(R.string.enroll_title), getString(R.string.onb_back)) { finish() })
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(body, ui.matchWrap(top = 12))
        val scroll = ScrollView(this).apply {
            addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        padForInsets(scroll, ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(24))
        setContentView(scroll)
        render()
    }

    override fun onStart() {
        super.onStart()
        if (!isFinishing) WakeService.holdForEnrollment(this)
    }

    override fun onPause() {
        if (isFinishing) leave() // onStop may come seconds later
        super.onPause()
    }

    override fun onStop() {
        leave()
        super.onStop()
        finish()
    }

    override fun onDestroy() {
        leave()
        worker.shutdown()
        super.onDestroy()
    }

    /** Idempotent: every way out of the screen ends here. */
    private fun leave() {
        micRun++
        session.close()
        WakeService.releaseEnrollment(this)
    }

    private fun busy() = ContraltoAccessibilityService.instance?.let { it.busy() || it.speaking(false) } == true

    private fun onUi(block: () -> Unit) = runOnUiThread { if (!isFinishing && !isDestroyed && session.phase != Phase.CLOSED) block() }

    // ------------------------------------------------------------------ screens

    private fun render() {
        body.removeAllViews()
        level = null; live = null
        val training = session.phase == Phase.TRAIN
        window.run {
            if (training || recordingSlot >= 0 || checking) addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        when (session.phase) {
            Phase.PHRASE -> phraseScreen()
            Phase.RECORD -> recordScreen()
            Phase.TRAIN -> trainScreen()
            Phase.VERIFY -> verifyScreen()
            Phase.CLOSED -> Unit
        }
    }

    private fun add(v: View, top: Int = 12) = body.addView(v, ui.matchWrap(top = top))
    private fun note(t: CharSequence) = ui.text(t, 13f, Palette.INK2)
    private fun warning(t: CharSequence) = ui.text(t, 13f, Palette.BRASS)
    private fun card(t: CharSequence) = ui.card().apply { addView(note(t)) }

    /** Announced by TalkBack when it changes. */
    private fun liveText(t: CharSequence, size: Float = 15f, color: Int = Palette.IVORY) =
        ui.text(t, size, color).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }

    private fun showMessage() { message?.let { add(liveText(getString(it), 14f, Palette.BRASS)) } }

    private fun phraseScreen() {
        add(ui.text(getString(R.string.enroll_intro)), 0)
        add(ui.label(getString(R.string.enroll_phrase_label)), 20)
        val warn = warning("").apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        fun advise(t: String) {
            val w = PhraseAdvice.warnings(t, lang)
            warn.text = listOfNotNull(
                getString(R.string.enroll_warn_short).takeIf { PhraseAdvice.Warning.SHORT in w },
                getString(R.string.enroll_warn_everyday).takeIf { PhraseAdvice.Warning.EVERYDAY in w },
            ).joinToString("\n")
            warn.visibility = if (warn.text.isEmpty()) View.GONE else View.VISIBLE
        }
        val field = EditText(this).apply {
            setText(draft)
            hint = getString(R.string.enroll_phrase_hint)
            inputType = InputType.TYPE_CLASS_TEXT; isSingleLine = true
            filters = arrayOf(InputFilter.LengthFilter(PhraseAdvice.MAX_CHARS))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) { draft = s.toString(); advise(draft) }
            })
        }
        add(field, 4)
        add(warn, 8)
        advise(draft)
        add(card(getString(R.string.enroll_privacy)), 20)
        add(note(getString(R.string.enroll_limits)))
        showMessage()
        add(ui.primaryButton(getString(R.string.enroll_next)) {
            if (session.begin(draft)) { message = null; problems.fill(null) } else message = R.string.enroll_phrase_bad
            render()
        }, 20)
        add(ui.quietButton(getString(R.string.enroll_cancel)) { finish() }, 4)
    }

    private fun recordScreen() {
        add(ui.heading(getString(R.string.enroll_record_title, session.text), 20f), 0)
        add(note(getString(R.string.enroll_record_tip)), 8)
        val list = ui.card(padH = 16, padV = 4)
        for (i in 0 until session.clipsNeeded) {
            if (i > 0) list.addView(ui.divider(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
            list.addView(takeRow(i), ui.matchWrap())
        }
        add(list, 16)
        showMessage()
        if (recordingSlot >= 0) {
            meter()
            add(ui.secondaryButton(getString(R.string.enroll_stop)) { stopTake = true })
        } else {
            if (session.complete) {
                if (session.spokenShort) add(warning(getString(R.string.enroll_spoken_short)))
                add(ui.primaryButton(getString(R.string.enroll_train)) { train() }, 20)
            } else {
                val next = session.nextSlot()
                add(ui.primaryButton(getString(R.string.enroll_record, next + 1)) { record(next) }, 20)
            }
            add(ui.quietButton(getString(R.string.enroll_cancel)) { finish() }, 4)
        }
    }

    private fun takeRow(i: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = ui.dp(52)
        val ms = session.speechMs(i)
        val text = LinearLayout(this@EnrollActivity).apply { orientation = LinearLayout.VERTICAL }
        text.addView(ui.text(getString(R.string.enroll_take, i + 1), 14f, Palette.IVORY))
        text.addView(when {
            problems[i] != null -> ui.text(getString(problems[i]!!), 13f, Palette.BRASS)
            ms != null -> ui.text(getString(R.string.enroll_take_ok, String.format(Locale.ROOT, "%.1f", ms / 1000f)), 13f, Palette.OK)
            else -> ui.text(getString(R.string.enroll_take_empty), 13f, Palette.INK3)
        })
        setPadding(0, ui.dp(8), 0, ui.dp(8))
        addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (recordingSlot < 0 && (ms != null || problems[i] != null)) {
            addView(ui.quietButton(getString(R.string.enroll_redo)) { record(i) }.apply {
                contentDescription = getString(R.string.enroll_take, i + 1) + " " + getString(R.string.enroll_redo)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    /** The prompt and the level bar, filled by [showLevel]. */
    private fun meter() {
        live = liveText(getString(R.string.enroll_wait_mic), 18f).apply { gravity = Gravity.CENTER }
        add(live!!, 20)
        val bar = View(this).apply { background = ui.rounded(Palette.BRASS, 5f); scaleX = 0f; pivotX = 0f }
        add(FrameLayout(this).apply {
            background = ui.rounded(Palette.LINE, 5f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(10)))
        })
        level = bar
    }

    /** -60 dBFS (silence) .. -10 dBFS (loud). */
    private fun showLevel(chunk: ShortArray) {
        val v = ((WakeGate.dbfs(chunk).coerceIn(-60.0, -10.0) + 60) / 50).toFloat()
        runOnUiThread { level?.scaleX = v }
    }

    // ------------------------------------------------------------------ recording

    @Volatile private var stopTake = false

    private fun canUseMic(): Boolean {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return false
        }
        if (busy()) { message = R.string.enroll_busy; render(); return false }
        return true
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        message = if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) null else R.string.enroll_need_mic
        render()
    }

    private fun record(slot: Int) {
        if (recordingSlot >= 0 || session.phase != Phase.RECORD || !canUseMic()) return
        val run = ++micRun
        recordingSlot = slot; stopTake = false; message = null; problems[slot] = null
        render()
        worker.execute {
            val raw = ShortArray((ClipEndpointer.MAX_RECORD_MS / ClipEndpointer.CHUNK_MS + 2) * WakePipeline.CHUNK_SAMPLES)
            var n = 0
            val end = ClipEndpointer()
            val ok = EnrollMic(this).read({ onUi { live?.text = getString(R.string.enroll_speak_now) } }) { chunk ->
                showLevel(chunk)
                chunk.copyInto(raw, n); n += chunk.size
                run == micRun && !stopTake && !end.push(chunk) && n < raw.size
            }
            val take = raw.copyOf(n)
            raw.fill(0)
            // offer() wipes the raw recording, also when the screen has closed meanwhile.
            val check = if (ok) session.offer(slot, take) else null
            take.fill(0)
            onUi {
                recordingSlot = -1
                if (!ok) message = R.string.enroll_mic_failed
                problems[slot] = (check as? ClipCheck.Rejected)?.let { reason(it.why) }
                render()
            }
        }
    }

    private fun reason(p: ClipProblem) = when (p) {
        ClipProblem.NO_SPEECH -> R.string.enroll_bad_silent
        ClipProblem.TOO_QUIET -> R.string.enroll_bad_quiet
        ClipProblem.CLIPPED -> R.string.enroll_bad_clipped
        ClipProblem.TOO_NOISY -> R.string.enroll_bad_noisy
        ClipProblem.TOO_SHORT -> R.string.enroll_bad_short
        ClipProblem.TOO_LONG -> R.string.enroll_bad_long
    }

    // ------------------------------------------------------------------ training

    private var bar: ProgressBar? = null
    private var stage: TextView? = null

    private fun trainScreen() {
        add(ui.heading(getString(R.string.enroll_training_title, session.text), 20f), 0)
        add(note(getString(R.string.enroll_training_note)), 8)
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(Palette.BRASS)
        }
        add(bar!!, 24)
        stage = liveText(getString(R.string.enroll_stage_prepare), 14f, Palette.INK2)
        add(stage!!, 8)
        add(ui.secondaryButton(getString(R.string.enroll_cancel)) {
            session.cancelTraining(); message = R.string.enroll_train_cancelled; render()
        }, 24)
    }

    private fun train() {
        if (busy()) { message = R.string.enroll_busy; render(); return }
        message = null
        worker.execute {
            var waiting = false
            var shown = -1
            var current = EnrollStage.PREPARE
            fun label() = getString(when {
                waiting -> R.string.enroll_stage_waiting
                current == EnrollStage.PREPARE -> R.string.enroll_stage_prepare
                current == EnrollStage.FIT -> R.string.enroll_stage_fit
                else -> R.string.enroll_stage_calibrate
            })
            fun showStage() { val t = label(); onUi { stage?.let { if (it.text != t) it.text = t } } }
            val failed = runCatching {
                session.train { clips, stopIfCancelled ->
                    onUi { render() }
                    val checkpoint = {
                        stopIfCancelled()
                        while (busy()) { // never compete with a running command
                            if (!waiting) { waiting = true; showStage() }
                            SystemClock.sleep(200)
                            stopIfCancelled()
                        }
                        if (waiting) { waiting = false; showStage() }
                    }
                    Enrollment.train(this, clips, checkpoint) { s, p ->
                        if (s != current) { current = s; showStage() }
                        val total = (1000 * when (s) {
                            EnrollStage.PREPARE -> 0.75f * p
                            EnrollStage.FIT -> 0.75f + 0.23f * p
                            EnrollStage.CALIBRATE -> 0.98f + 0.02f * p
                        }).toInt()
                        if (total != shown) { shown = total; onUi { bar?.setProgress(total, true) } }
                    }
                }
            }.exceptionOrNull()
            if (failed != null) Log.w(TAG, "training failed: ${failed.javaClass.simpleName}")
            onUi {
                if (failed != null) message = R.string.enroll_train_failed
                if (session.phase != Phase.TRAIN) render()
            }
        }
    }

    // ------------------------------------------------------------------ check with the live detector

    private fun verifyScreen() {
        add(ui.heading(getString(R.string.enroll_verify_title, session.text), 20f), 0)
        add(note(getString(R.string.enroll_verify_note)), 8)
        val done = session.verified
        if (done.isNotEmpty()) add(ui.card(padH = 16, padV = 8).apply {
            done.forEachIndexed { i, heard ->
                addView(ui.statusLine(getString(R.string.enroll_take, i + 1) + "  " + getString(if (heard) R.string.enroll_heard else R.string.enroll_missed), heard),
                    ui.matchWrap(top = 4, bottom = 4))
            }
        }, 16)
        showMessage()
        if (checking) {
            meter()
            add(ui.quietButton(getString(R.string.enroll_cancel)) { finish() }, 20)
            return
        }
        if (done.size < session.checksNeeded) {
            add(ui.primaryButton(getString(R.string.enroll_verify_start)) { check() }, 20)
            add(ui.quietButton(getString(R.string.enroll_cancel)) { finish() }, 4)
            return
        }
        val missed = done.count { !it }
        add(if (missed == 0) ui.text(getString(R.string.enroll_verify_good), 15f, Palette.OK)
            else warning(getString(R.string.enroll_verify_bad, missed)), 16)
        val again: () -> Unit = { session.recordAgain(); problems.fill(null); message = null; render() }
        val use: Button
        if (missed == 0) {
            use = ui.primaryButton(getString(R.string.enroll_save_use)) { save(true) }
            add(use, 20)
        } else {
            add(ui.primaryButton(getString(R.string.enroll_again), again), 20)
            use = ui.secondaryButton(getString(R.string.enroll_save_use)) { save(true) }
            add(use)
        }
        add(ui.secondaryButton(getString(R.string.enroll_save_only)) { save(false) })
        add(ui.quietButton(getString(R.string.enroll_verify_again)) { session.retryCheck(); check() }, 4)
        if (missed == 0) add(ui.quietButton(getString(R.string.enroll_again), again), 0)
        add(ui.quietButton(getString(R.string.enroll_cancel)) { finish() }, 0)
    }

    private fun check() {
        val result = session.result ?: return
        if (checking || !canUseMic()) return
        session.retryCheck()
        val run = ++micRun
        checking = true; message = null
        render()
        val sensitivity = WakeSettings(this).sensitivity
        worker.execute {
            val ok = runCatching {
                Enrollment.detector(this, result.head).use { det ->
                    val stream = WakeStream(WakeScorer(result.thresholds.of(sensitivity))) { det.score(it) }
                    var warm = 0     // chunks fed to fill the detector before the first prompt
                    var left = 0     // chunks left for the current attempt
                    var pause = 0    // chunks until the next prompt (longer than the detector's own 2 s pause)
                    EnrollMic(this).read({}) { chunk ->
                        showLevel(chunk)
                        when {
                            run != micRun || session.phase != Phase.VERIFY -> return@read false
                            warm < WakePipeline.WARMUP_CHUNKS -> { det.score(chunk); if (++warm == WakePipeline.WARMUP_CHUNKS) left = prompt() }
                            pause > 0 -> { stream.push(chunk); if (--pause == 0) left = prompt() }
                            else -> {
                                val heard = stream.push(chunk)
                                if (heard || --left == 0) {
                                    session.checked(heard)
                                    if (session.verified.size >= session.checksNeeded) return@read false
                                    pause = PAUSE_CHUNKS
                                    onUi { render(); live?.text = getString(R.string.enroll_verify_next) }
                                }
                            }
                        }
                        true
                    }
                }
            }.onFailure { Log.w(TAG, "check failed: ${it.javaClass.simpleName}") }.getOrDefault(false)
            onUi {
                checking = false
                if (!ok) { session.retryCheck(); message = R.string.enroll_mic_failed }
                render()
            }
        }
    }

    /** Shows 「どうぞ（n / 3）」; returns how many chunks the attempt may take. */
    private fun prompt(): Int {
        val n = session.verified.size + 1
        onUi { live?.text = getString(R.string.enroll_verify_now, n) }
        return ATTEMPT_CHUNKS
    }

    private fun save(select: Boolean) {
        val result = session.result ?: return
        val changed = runCatching { Enrollment.save(this, session.text, result, select) }.getOrElse {
            Log.w(TAG, "save failed: ${it.javaClass.simpleName}")
            message = R.string.enroll_save_failed; render(); return
        }
        if (changed && WakeSettings(this).enabled) WakeService.reload(this)
        finish()
    }

    companion object {
        const val EXTRA_TEXT = "text"
        private const val TAG = "contralto.enroll"
        private const val ATTEMPT_CHUNKS = 6_000 / WakeScorer.FRAME_MS
        private const val PAUSE_CHUNKS = WakeScorer.REFRACTORY_FRAMES + 5
    }
}
