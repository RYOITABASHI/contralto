package dev.contralto.app.chatgpt

import android.content.Context
import dev.contralto.core.chatgpt.CallbackServer
import dev.contralto.core.chatgpt.ChatGptPlan
import dev.contralto.app.Metrics
import dev.contralto.core.chatgpt.PlanAuth
import dev.contralto.core.chatgpt.PlanCall
import dev.contralto.core.chatgpt.PlanModel
import dev.contralto.core.chatgpt.PlanPause
import dev.contralto.core.chatgpt.PlanTrouble
import dev.contralto.core.chatgpt.ResponsesClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException

/** The owner's choices about the ChatGPT plan (SharedPreferences). No secret in here; not part of the settings transfer. */
class ChatGptSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("chatgpt", Context.MODE_PRIVATE)
    /**
     * Off until the owner turns it on with the switch, after a sign-in, once the dialog has shown what is sent. Signing in
     * alone never turns it on.
     */
    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(v) = prefs.edit().putBoolean("enabled", v).apply()
    var model: String?
        get() = prefs.getString("model", null)?.takeIf { it.isNotBlank() }
        set(v) = prefs.edit().putString("model", v).apply()
    /** "You're using your ChatGPT plan" was shown. */
    var noticeShown: Boolean
        get() = prefs.getBoolean("noticeShown", false)
        set(v) = prefs.edit().putBoolean("noticeShown", v).apply()
    var pause: String?
        get() = prefs.getString("pause", null)
        set(v) = prefs.edit().putString("pause", v).apply()
}

/** Everything about the owner's ChatGPT plan in one place, for the brain and for the settings page. One per process. */
class ChatGpt private constructor(private val app: Context) {
    enum class SignInEnd { OK, NO_PLAN, DENIED, WRONG_ACCOUNT, EXPIRED, NETWORK, FAILED, TIMED_OUT, PORT_IN_USE, NO_BROWSER, STORE }

    val settings: ChatGptSettings = ChatGptSettings(app)
    private val apiHttp = OpenAiGuard.client(OpenAiGuard.API_HOST)
    val auth: PlanAuth = PlanAuth(OpenAiGuard.client(OpenAiGuard.AUTH_HOST), SecretFile.of(app))
    private val client: ResponsesClient = ResponsesClient(apiHttp, auth::accessToken, ::label)
    val plan: ChatGptPlan = ChatGptPlan(client, auth::status, PlanPause({ settings.pause }, { settings.pause = it }),
        { settings.enabled }, { settings.model }, { settings.model = it })
        .also { it.onCall = ::record }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var signIn: Job? = null

    /** How much of the plan is used for what: a fixed word, codes, counts and times only. */
    private fun record(c: PlanCall) {
        val metrics = Metrics(File(app.filesDir, "metrics.jsonl"))
        metrics.emit("planCall") {
            put("purpose", c.purpose); put("ms", c.ms); put("ok", if (c.trouble == null) 1 else 0)
            c.inputTokens?.let { put("inputTokens", it) }; c.cachedTokens?.let { put("cachedTokens", it) }; c.outputTokens?.let { put("outputTokens", it) }
            c.trouble?.let { put("trouble", it.name) }
        }
        if (c.trouble == PlanTrouble.LIMIT) metrics.emit("planLimit") { put("purpose", c.purpose); put("at", System.currentTimeMillis()); c.untilMs?.let { put("until", it) } }
    }

    /** Switched on by the owner; whether it can be asked right now is [ChatGptPlan.unready]. */
    val on: Boolean get() = settings.enabled

    /** The app's name, for the check of money and sign-in apps. */
    private fun label(pkg: String): String? =
        runCatching { app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrNull()

    val signingIn: Boolean get() = signIn?.isActive == true
    /** The settings page while it is in front: how a sign-in ended (main thread). */
    var listener: ((SignInEnd?) -> Unit)? = null
        set(v) { field = v; if (v != null) unseen?.let { unseen = null; v(it) } }
    /** An end that came while no page was listening. */
    private var unseen: SignInEnd? = null

    /**
     * Listens on 127.0.0.1, lets [open] show the page in the browser (false = there is none) and waits for the way back.
     * Main thread. [returned]: the browser has come back, the app may come to the front. [page]: shown in the browser.
     */
    fun signIn(page: String, open: (String) -> Boolean, returned: () -> Unit) {
        signIn?.cancel()
        signIn = scope.launch {
            val end = try { run(page, open, returned) } catch (e: CancellationException) { throw e } catch (_: IOException) { SignInEnd.STORE }
            signIn = null
            listener?.invoke(end) ?: run { unseen = end }
        }
    }

    fun cancelSignIn() { signIn?.cancel(); signIn = null }

    private suspend fun run(page: String, open: (String) -> Boolean, returned: () -> Unit): SignInEnd {
        val fresh = withContext(Dispatchers.IO) { auth.status() } in setOf(PlanAuth.Status.SIGNED_OUT, PlanAuth.Status.NO_PLAN)
        val server = try { withContext(Dispatchers.IO) { CallbackServer.open(anyPort = auth.registered, page = page) } }
            catch (_: IOException) { return SignInEnd.PORT_IN_USE }
        return server.use {
            val (attempt, url) = withContext(Dispatchers.IO) { auth.begin(it.port) }
            it.state = attempt.state
            if (!open(url)) return@use SignInEnd.NO_BROWSER
            val back = it.await(WAIT_MS) ?: return@use SignInEnd.TIMED_OUT
            returned()
            val r = withContext(Dispatchers.IO) { auth.finish(attempt, back) }
            if (r == PlanAuth.SignIn.OK) {
                plan.pause.clear()
                // Signing in never turns it on: the owner does that with the switch, after seeing what is sent. After a
                // sign-in that had only ended, the switch stays as it was.
                if (fresh) settings.enabled = false
            }
            SignInEnd.valueOf(r.name)
        }
    }

    /** Another account next time. */
    suspend fun forgetAccount() = withContext(Dispatchers.IO) { if (auth.status() == PlanAuth.Status.UNREADABLE) auth.reset() else auth.forgetAccount(); settings.model = null }

    /** True when OpenAI confirmed it. Requests on their way are dropped first. */
    suspend fun signOut(): Boolean = withContext(Dispatchers.IO) {
        settings.enabled = false
        apiHttp.dispatcher.cancelAll()
        auth.signOut().also { plan.pause.clear(); settings.model = null }
    }

    suspend fun models(): List<PlanModel> = withContext(Dispatchers.IO) { client.models() }

    companion object {
        /** Time for the owner to sign in in the browser. */
        private const val WAIT_MS = 10 * 60_000L
        @Volatile private var one: ChatGpt? = null
        fun of(context: Context): ChatGpt = one ?: synchronized(this) { one ?: ChatGpt(context.applicationContext).also { one = it } }
    }
}
