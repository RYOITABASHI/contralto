package dev.contralto.app.chatgpt

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import dev.contralto.app.ContraltoAccessibilityService
import dev.contralto.app.R
import dev.contralto.app.ui.Palette
import dev.contralto.app.ui.Ui
import dev.contralto.core.chatgpt.PlanAuth
import dev.contralto.core.chatgpt.PlanModel
import dev.contralto.core.chatgpt.PlanProtocol
import dev.contralto.core.chatgpt.PlanTrouble
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.IOException

/** The "ChatGPT plan" part of the settings and of the first-run setup: what is sent, sign-in, switch, model, usage, sign-out. */
class ChatGptPanel(private val activity: Activity, private val ui: Ui, private val onChange: () -> Unit) {
    private val gpt = ChatGpt.of(activity)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val col = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private var models: List<PlanModel>? = null
    private var message = ""
    private var busy = false
    private var loading = false

    /** Also when it was already shown in a screen that is being drawn again. */
    val view: View get() = col.also { (it.parent as? ViewGroup)?.removeView(it); fill() }

    private fun s(id: Int) = activity.getString(id)

    /** The row's value. */
    fun value(): String = s(when (gpt.auth.status()) {
        PlanAuth.Status.SIGNED_OUT -> R.string.gpt_state_out
        PlanAuth.Status.SIGNED_IN -> if (!gpt.on) R.string.gpt_state_off else if (gpt.plan.pause.now() != null) R.string.gpt_state_paused else R.string.gpt_state_on
        PlanAuth.Status.NO_PLAN -> R.string.gpt_state_no_plan
        PlanAuth.Status.ENDED, PlanAuth.Status.UNREADABLE -> R.string.gpt_state_ended
    })

    fun onResume() {
        gpt.listener = { end ->
            end?.let { message = s(text(it)) }
            refresh()
            notice()
        }
        refresh()
        notice()
    }
    fun onPause() { gpt.listener = null }
    fun onDestroy() { scope.cancel() }

    private fun refresh() { if (col.childCount > 0) fill(); onChange() }

    private fun text(e: ChatGpt.SignInEnd): Int = when (e) {
        ChatGpt.SignInEnd.OK -> R.string.gpt_end_ok
        ChatGpt.SignInEnd.NO_PLAN -> R.string.gpt_end_no_plan
        ChatGpt.SignInEnd.DENIED -> R.string.gpt_end_denied
        ChatGpt.SignInEnd.WRONG_ACCOUNT -> R.string.gpt_end_wrong_account
        ChatGpt.SignInEnd.EXPIRED, ChatGpt.SignInEnd.FAILED -> R.string.gpt_end_failed
        ChatGpt.SignInEnd.NETWORK -> R.string.gpt_end_network
        ChatGpt.SignInEnd.TIMED_OUT -> R.string.gpt_end_timeout
        ChatGpt.SignInEnd.PORT_IN_USE -> R.string.gpt_end_port
        ChatGpt.SignInEnd.NO_BROWSER -> R.string.gpt_end_no_browser
        ChatGpt.SignInEnd.STORE -> R.string.gpt_unreadable
    }

    private fun add(v: View, top: Int = 12) = col.addView(v, ui.matchWrap(top = top))
    private fun note(t: String, top: Int = 8) = add(ui.text(t, 13f, Palette.INK2), top)

    private fun fill() {
        col.removeAllViews()
        if (message.isNotEmpty()) add(ui.text(message, 14f, Palette.IVORY), 0)
        if (gpt.signingIn) {
            note(s(R.string.gpt_waiting))
            add(ui.secondaryButton(s(R.string.gpt_cancel)) { gpt.cancelSignIn(); message = ""; refresh() })
            return
        }
        when (gpt.auth.status()) {
            PlanAuth.Status.SIGNED_OUT -> {
                note(s(R.string.gpt_about))
                note(s(R.string.gpt_what_is_sent))
                add(ui.primaryButton(s(R.string.gpt_continue)) { start() })
                if (gpt.auth.registered) add(ui.quietButton(s(R.string.gpt_other_account)) { work { gpt.forgetAccount(); start() } })
            }
            PlanAuth.Status.ENDED -> {
                note(s(R.string.gpt_ended)); note(s(R.string.gpt_what_is_sent))
                add(ui.primaryButton(s(R.string.gpt_continue)) { start() })
                add(ui.quietButton(s(R.string.gpt_sign_out)) { signOut() })
            }
            PlanAuth.Status.UNREADABLE -> {
                note(s(R.string.gpt_unreadable))
                add(ui.primaryButton(s(R.string.gpt_start_over)) { work { gpt.forgetAccount(); message = "" } })
            }
            PlanAuth.Status.NO_PLAN -> {
                note(s(R.string.gpt_end_no_plan)); note(s(R.string.gpt_what_is_sent))
                add(ui.primaryButton(s(R.string.gpt_continue)) { start() })
                add(ui.quietButton(s(R.string.gpt_sign_out)) { signOut() })
            }
            PlanAuth.Status.SIGNED_IN -> signedIn()
        }
    }

    private fun signedIn() {
        add(ui.switchRow(s(R.string.gpt_switch), gpt.on) { on ->
            message = ""
            if (on && !gpt.on) confirmOn() else { gpt.settings.enabled = on; col.post { refresh() } }
        }, 0)
        if (gpt.on) add(ui.text(s(R.string.gpt_using), 14f, Palette.IVORY)) else note(s(R.string.gpt_off_note))
        gpt.plan.pause.state()?.let { p ->
            note(s(when (p.trouble) {
                PlanTrouble.LIMIT -> R.string.gpt_pause_limit
                PlanTrouble.BLOCKED -> R.string.gpt_pause_blocked
                PlanTrouble.REJECTED -> if (p.code == "model") R.string.gpt_pause_model else R.string.gpt_pause_other
                else -> R.string.gpt_pause_other
            }))
            add(ui.secondaryButton(s(R.string.gpt_try_again)) { gpt.plan.pause.clear(); refresh() })
        }
        add(ui.secondaryButton(s(R.string.gpt_manage)) { browse(PlanProtocol.USAGE_URL) })
        note(s(R.string.gpt_model))
        add(modelChoice(), 4)
        note(s(R.string.gpt_what_is_sent))
        add(ui.quietButton(s(R.string.gpt_sign_out)) { signOut() })
        if (models == null && !loading) load()
    }

    private fun load() {
        loading = true
        scope.launch {
            models = try { gpt.models() } catch (_: IOException) { emptyList() }
            loading = false
            if (gpt.settings.model == null) models?.firstOrNull()?.let { gpt.settings.model = it.slug }
            refresh()
        }
    }

    private fun modelChoice(): View {
        val list = models ?: return ui.text(s(R.string.gpt_models_loading), 14f, Palette.IVORY)
        if (list.isEmpty()) return ui.quietButton(s(R.string.gpt_models_none)) { models = null; refresh() }
        val chosen = gpt.settings.model
        // A model that is no longer offered stays visible as what it is: a choice to change.
        val all = if (chosen != null && list.none { it.slug == chosen }) listOf(PlanModel(chosen, chosen)) + list else list
        return Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, all.map { it.name })
            setSelection(all.indexOfFirst { it.slug == chosen }.coerceAtLeast(0))
            minimumHeight = ui.dp(48)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, i: Int, id: Long) {
                    if (all[i].slug == gpt.settings.model) return
                    gpt.settings.model = all[i].slug
                    if (gpt.plan.pause.state()?.trouble == PlanTrouble.REJECTED) gpt.plan.pause.clear()
                    col.post { refresh() }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
    }

    private fun start() {
        // The running service keeps this process awake and on the network while the browser is in front.
        if (ContraltoAccessibilityService.instance == null) { message = s(R.string.gpt_need_a11y); refresh(); return }
        message = ""; models = null
        val app = activity.applicationContext
        val page = "<!DOCTYPE html><meta charset=utf-8><meta name=viewport content=\"width=device-width\"><body style=\"font:18px sans-serif;margin:15% 8%\">" +
            android.text.TextUtils.htmlEncode(s(R.string.gpt_browser_done))
        // Back to the screen that asked (the settings or the setup).
        val asked = Intent(app, activity.javaClass).putExtras(activity.intent)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        gpt.signIn(page, open = { browse(it) }, returned = {
            runCatching { app.startActivity(asked) }
        })
        refresh()
    }

    /** A Custom Tab of the owner's browser (it stays above this screen), or the browser itself. The address is never logged. */
    private fun browse(url: String): Boolean = try {
        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
            .putExtras(Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) }))
        true
    } catch (_: ActivityNotFoundException) { false }

    private fun signOut() = work {
        message = s(if (gpt.signOut()) R.string.gpt_signed_out else R.string.gpt_signed_out_unconfirmed)
        models = null
    }

    private fun work(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() } catch (_: IOException) { message = s(R.string.gpt_unreadable) } finally { busy = false }
            refresh()
        }
    }

    /**
     * Turning it on: shows what goes to OpenAI first. Only "Turn on" switches it on; anything else leaves it off. The usage
     * notice is part of this dialog, so it is not shown again.
     */
    private fun confirmOn() {
        if (activity.isFinishing) { col.post { refresh() }; return }
        var chosen = false
        AlertDialog.Builder(activity).setTitle(R.string.gpt_on_title)
            .setMessage(s(R.string.gpt_what_is_sent) + "\n\n" + s(R.string.gpt_notice_text))
            .setPositiveButton(R.string.gpt_on_confirm) { _, _ -> chosen = true; gpt.settings.enabled = true; gpt.settings.noticeShown = true }
            .setNegativeButton(R.string.gpt_cancel, null)
            .setOnDismissListener { if (!chosen) gpt.settings.enabled = false; col.post { refresh() } }
            .show()
    }

    /** Once, after it was first switched on (older installs that were switched on before the dialog existed). */
    private fun notice() {
        if (gpt.settings.noticeShown || !gpt.on || gpt.auth.status() != PlanAuth.Status.SIGNED_IN || activity.isFinishing) return
        gpt.settings.noticeShown = true
        AlertDialog.Builder(activity).setTitle(R.string.gpt_notice_title).setMessage(R.string.gpt_notice_text)
            .setPositiveButton(R.string.gpt_notice_ok, null)
            .setNeutralButton(R.string.gpt_manage) { _, _ -> browse(PlanProtocol.USAGE_URL) }
            .show()
    }
}
