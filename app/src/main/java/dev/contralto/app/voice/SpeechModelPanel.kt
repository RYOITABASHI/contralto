package dev.contralto.app.voice

import android.app.Activity
import android.os.Build
import android.speech.ModelDownloadListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.content.Intent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import dev.contralto.app.R
import dev.contralto.app.ui.Palette
import dev.contralto.app.ui.Ui
import dev.contralto.core.i18n.Lang
import dev.contralto.core.i18n.SpeechLocales

/**
 * Which languages this phone can listen in, with a button to download a missing one. The download is Android's: its
 * on-device recognizer fetches its own model (API 33+; progress from API 34). Main thread only; [close] when done.
 */
class SpeechModelPanel(private val activity: Activity, private val ui: Ui, langs: List<Lang> = Lang.entries) {
    private inner class Row(val lang: Lang) {
        val name: String = activity.getString(when (lang) { Lang.JA -> R.string.lang_ja; Lang.EN -> R.string.lang_en; Lang.ZH -> R.string.lang_zh })
        val state: TextView = ui.text("", 13f, Palette.INK2)
        var tag = lang.speechTag
        /** A download was asked for here: its own words stay until it ends. */
        var busy = false
        val button: Button = ui.secondaryButton(activity.getString(R.string.speech_download, name)) { download(this) }.apply { visibility = View.GONE }
        fun say(res: Int, vararg more: Any) { state.text = activity.getString(res, name, *more) }
    }

    private val rows = langs.map { Row(it) }
    private val recognizer: SpeechRecognizer? =
        if (Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(activity))
            SpeechRecognizer.createOnDeviceSpeechRecognizer(activity) else null
    private var closed = false

    val view: View = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        addView(ui.label(activity.getString(R.string.speech_title)))
        for (r in rows) { addView(r.state, ui.matchWrap(top = 8)); addView(r.button, ui.matchWrap(top = 8)) }
        if (recognizer == null) visibility = View.GONE
    }

    init { refresh() }

    fun close() {
        if (closed) return
        closed = true
        recognizer?.destroy()
    }

    private fun intent(tag: String) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)

    private fun refresh() {
        val r = recognizer ?: return
        if (closed || Build.VERSION.SDK_INT < 33) return
        r.checkRecognitionSupport(intent(rows.first().tag), activity.mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(s: RecognitionSupport) { if (!closed) rows.forEach { show(it, s) } }
            override fun onError(error: Int) {
                if (!closed) rows.filter { !it.busy }.forEach { it.say(R.string.speech_unknown); it.button.visibility = View.VISIBLE }
            }
        })
    }

    private fun show(row: Row, s: RecognitionSupport) {
        if (Build.VERSION.SDK_INT < 33) return
        if (SpeechLocales.tagIn(row.lang, s.installedOnDeviceLanguages) != null) {
            row.busy = false; row.say(R.string.speech_ready); row.button.visibility = View.GONE; return
        }
        if (row.busy) return
        val offered = SpeechLocales.tagIn(row.lang, s.supportedOnDeviceLanguages)
        val pending = SpeechLocales.tagIn(row.lang, s.pendingOnDeviceLanguages)
        row.tag = offered ?: pending ?: row.lang.speechTag
        row.say(when {
            pending != null -> R.string.speech_scheduled
            offered != null -> R.string.speech_missing
            else -> R.string.speech_unsupported
        })
        row.button.visibility = if (offered != null || pending != null) View.VISIBLE else View.GONE
    }

    private fun download(row: Row) {
        val r = recognizer ?: return
        if (closed || Build.VERSION.SDK_INT < 33) return
        row.busy = true
        row.button.visibility = View.GONE
        row.say(R.string.speech_loading)
        if (Build.VERSION.SDK_INT < 34) {
            // No word on how it goes: the state is read again when the screen is opened.
            r.triggerModelDownload(intent(row.tag)); return
        }
        r.triggerModelDownload(intent(row.tag), activity.mainExecutor, object : ModelDownloadListener {
            override fun onProgress(completedPercent: Int) { if (!closed) row.say(R.string.speech_progress, completedPercent) }
            override fun onSuccess() { if (!closed) { row.busy = false; row.say(R.string.speech_ready); refresh() } }
            override fun onScheduled() { if (!closed) { row.busy = false; row.say(R.string.speech_scheduled); row.button.visibility = View.VISIBLE } }
            override fun onError(error: Int) {
                if (!closed) { row.busy = false; row.say(R.string.speech_failed, error); row.button.visibility = View.VISIBLE }
            }
        })
    }
}
