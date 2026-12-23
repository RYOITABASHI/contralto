package dev.contralto.core.chatgpt

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The encrypted store: one text, replaced as a whole. [read] gives null only when nothing was ever saved; a store that
 * cannot be read throws, so a lost key never looks like "signed out" and nothing is written over it by itself.
 */
interface PlanVault {
    @Throws(IOException::class) fun read(): String?
    @Throws(IOException::class) fun write(text: String)
    fun clear()
}

/**
 * Sign-in with ChatGPT for this phone: the first registration, later sign-ins, the rotating tokens and sign-out. One
 * account at a time. [http] may only reach auth.openai.com (the app's OpenAiGuard). Nothing here logs.
 */
class PlanAuth(
    private val http: OkHttpClient,
    private val vault: PlanVault,
    private val authBase: String = PlanProtocol.AUTH,
    private val clock: () -> Long = System::currentTimeMillis,
    private val retryMs: Long = 1_000,
) {
    enum class Status {
        SIGNED_OUT, SIGNED_IN,
        /** Signed in, but the use of the plan was not granted. */
        NO_PLAN,
        /** Was signed in; the sign-in has ended. */
        ENDED,
        /** The store cannot be read: only [reset] helps. */
        UNREADABLE,
    }

    enum class SignIn { OK, NO_PLAN, DENIED, WRONG_ACCOUNT, EXPIRED, NETWORK, FAILED }

    private val json = Json { ignoreUnknownKeys = true }
    /** One change of the state at a time. */
    private val mutex = Mutex()
    /** A refresh is not tied to its caller: a cancelled command must not lose the rotated token. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var loaded = false
    @Volatile private var state: PlanState? = null
    /** The last write failed: [state] is newer than the store. */
    @Volatile private var unsaved = false
    @Volatile private var leaving = false

    /** From memory after the first call. */
    fun status(): Status {
        val s = try { load() } catch (_: IOException) { return Status.UNREADABLE }
        val session = s?.session
        return when {
            leaving -> Status.SIGNED_OUT
            session != null -> if (session.plan) Status.SIGNED_IN else Status.NO_PLAN
            s?.registration?.idToken != null -> Status.ENDED
            else -> Status.SIGNED_OUT
        }
    }

    /** A client id is kept from an earlier sign-in. */
    val registered: Boolean get() = runCatching { load()?.registration != null }.getOrDefault(false)

    @Synchronized
    private fun load(): PlanState? {
        if (!loaded) {
            state = vault.read()?.let {
                try { json.decodeFromString(PlanState.serializer(), it) } catch (_: IllegalArgumentException) { throw IOException("plan store damaged") }
            }
            loaded = true
        }
        return state
    }

    /** [must]: fail when it cannot be stored. Otherwise the new state is used now and stored at the next chance. */
    @Synchronized
    private fun save(s: PlanState, must: Boolean) {
        val text = json.encodeToString(PlanState.serializer(), s)
        try {
            vault.write(text)
            unsaved = false
        } catch (_: IOException) {
            if (must) throw PlanException(PlanTrouble.SIGN_IN, "store")
            unsaved = true
        }
        state = s
        loaded = true
    }

    /** Forgets everything, also a store that cannot be read. */
    suspend fun reset() = mutex.withLock {
        synchronized(this) { vault.clear(); state = null; loaded = true; unsaved = false }
    }

    /** Forgets which account was used, so that the next sign-in can be another one. Does nothing while signed in. */
    suspend fun forgetAccount() {
        mutex.withLock { load()?.let { if (it.session == null) save(it.copy(registration = null), must = true) } }
    }

    /** An attempt with the saved client id, or the first registration, and the page to open. [port] is already listened on. */
    suspend fun begin(port: Int): Pair<PlanProtocol.Attempt, String> = mutex.withLock {
        val s = load() ?: PlanState("urn:uuid:" + UUID.randomUUID()).also { save(it, must = true) }
        val a = PlanProtocol.Attempt(s.registration?.clientId, PlanProtocol.redirect(port))
        a to PlanProtocol.authorizeUrl(a, s.hostId, s.registration?.idToken, authBase)
    }

    /** [callback]: the parameters the browser came back with. */
    suspend fun finish(a: PlanProtocol.Attempt, callback: Map<String, String>): SignIn = mutex.withLock { complete(a, callback) }

    private suspend fun complete(a: PlanProtocol.Attempt, callback: Map<String, String>): SignIn {
        if (callback["state"] != a.state) return SignIn.FAILED
        callback["error"]?.let { return if (it == "access_denied") SignIn.DENIED else SignIn.FAILED }
        val code = callback["code"]?.takeIf { it.isNotBlank() } ?: return SignIn.FAILED
        val issued = callback["client_id"]?.takeIf { it.isNotBlank() }
        if (a.clientId != null && issued != null && issued != a.clientId) return SignIn.WRONG_ACCOUNT
        val clientId = a.clientId ?: issued?.takeIf { it != PlanProtocol.FIRST_CLIENT } ?: return SignIn.FAILED
        val before = load() ?: return SignIn.FAILED
        // Kept before the exchange: the registration exists at OpenAI now, also when the next step fails.
        if (a.clientId == null) save(before.copy(registration = PlanState.Registration(clientId), session = null), must = true)
        val reply = try {
            retrying {
                post("$authBase/api/accounts/oauth/token", "grant_type" to "authorization_code", "client_id" to clientId, "code" to code,
                    "code_verifier" to a.verifier, "redirect_uri" to a.redirectUri, "resource" to PlanProtocol.RESOURCE)
            }
        } catch (_: IOException) { return SignIn.NETWORK }
        if (reply.status != 200) return when {
            errorCode(reply.body) == "invalid_grant" -> SignIn.EXPIRED
            reply.status >= 500 -> SignIn.NETWORK
            else -> SignIn.FAILED
        }
        val o = parse(reply.body) ?: return SignIn.FAILED
        val idToken = o.str("id_token") ?: return SignIn.FAILED
        val jwks = try { retrying { get("$authBase/.well-known/jwks.json") } } catch (_: IOException) { return SignIn.NETWORK }
        if (jwks.status != 200) return SignIn.NETWORK
        val subject = IdTokens.verify(idToken, jwks.body, clientId, a.nonce, clock()) ?: return SignIn.FAILED
        val known = before.registration?.subject
        if (a.clientId != null && known != null && known != subject) return SignIn.WRONG_ACCOUNT
        val session = session(o, null) ?: return SignIn.FAILED
        save(PlanState(before.hostId, PlanState.Registration(clientId, subject, idToken), session), must = true)
        return if (session.plan) SignIn.OK else SignIn.NO_PLAN
    }

    /**
     * A token that is good for a while. [rejected]: the one the server just refused (401), so that it is replaced even
     * when its time is not over. Cancelling the caller does not cancel a refresh that is on its way.
     */
    suspend fun accessToken(rejected: String? = null): String {
        val s = ready()
        if (!unsaved && fresh(s, rejected)) return s.accessToken
        return scope.async {
            mutex.withLock {
                val now = ready()
                if (unsaved) save(state!!, must = false)
                if (fresh(now, rejected)) now.accessToken else refresh(now).accessToken
            }
        }.await()
    }

    private fun fresh(s: PlanState.Session, rejected: String?) = s.accessToken != rejected && s.expiresAtMs - clock() > EARLY_MS

    private fun ready(): PlanState.Session {
        if (leaving) throw PlanException(PlanTrouble.SIGN_IN, "signed_out")
        val s = try { load()?.session } catch (_: IOException) { throw PlanException(PlanTrouble.SIGN_IN, "store") }
        if (s == null) throw PlanException(PlanTrouble.SIGN_IN, "signed_out")
        if (!s.plan) throw PlanException(PlanTrouble.SIGN_IN, "no_plan_scope")
        return s
    }

    private suspend fun refresh(old: PlanState.Session): PlanState.Session {
        val st = state!!
        val reply = try {
            post("$authBase/api/accounts/oauth/token", "grant_type" to "refresh_token", "client_id" to st.registration!!.clientId,
                "refresh_token" to old.refreshToken, "resource" to PlanProtocol.RESOURCE)
        } catch (_: IOException) { throw PlanException(PlanTrouble.OUTAGE, "refresh_network") }
        if (reply.status == 200) {
            val new = parse(reply.body)?.let { session(it, old) } ?: throw PlanException(PlanTrouble.OUTAGE, "refresh_reply")
            save(st.copy(session = new), must = false)
            if (!new.plan) throw PlanException(PlanTrouble.SIGN_IN, "no_plan_scope")
            return new
        }
        val code = errorCode(reply.body)
        if (code in ENDED) {
            save(st.copy(session = null), must = false)
            throw PlanException(PlanTrouble.SIGN_IN, code)
        }
        throw PlanException(PlanTrouble.OUTAGE, code.ifEmpty { "refresh_http_${reply.status}" })
    }

    /**
     * Ends the sign-in here and at OpenAI. True when OpenAI confirmed it; false = only this phone has forgotten the tokens
     * and the owner should disconnect the app in ChatGPT's settings. The client id stays for a later sign-in.
     */
    suspend fun signOut(): Boolean {
        leaving = true
        try {
            return mutex.withLock {
                val st = load()
                val refresh = st?.session?.refreshToken
                val confirmed = refresh == null || revoke(refresh, st.registration?.clientId.orEmpty())
                if (st != null) save(st.copy(registration = st.registration?.copy(idToken = null), session = null), must = true)
                confirmed
            }
        } finally { leaving = false }
    }

    private suspend fun revoke(token: String, clientId: String): Boolean = try {
        val found = try { get("$authBase/.well-known/openid-configuration") } catch (_: IOException) { null }
            ?.takeIf { it.status == 200 }?.let { parse(it.body)?.str("revocation_endpoint") }?.takeIf { it.startsWith("$authBase/") }
        retrying {
            post(found ?: "$authBase/api/accounts/oauth/revoke", "token" to token, "token_type_hint" to "refresh_token", "client_id" to clientId)
        }.status == 200
    } catch (_: IOException) { false }

    private fun session(o: JsonObject, old: PlanState.Session?): PlanState.Session? {
        val access = o.str("access_token")?.takeIf { it.isNotBlank() } ?: return null
        val refresh = o.str("refresh_token")?.takeIf { it.isNotBlank() } ?: old?.refreshToken ?: return null
        val lasts = (o["expires_in"] as? JsonPrimitive)?.longOrNull?.coerceIn(0, 86_400) ?: 3_600
        val scopes = o.str("scope")?.split(' ')?.filter { it.isNotBlank() } ?: old?.scopes.orEmpty()
        return PlanState.Session(access, refresh, clock() + lasts * 1000, scopes)
    }

    // --- HTTP

    private class Reply(val status: Int, val body: String)

    /** Up to three tries: a phone may hold back the network of an app that is behind the browser. 5xx counts as a failed try. */
    private suspend fun retrying(call: suspend () -> Reply): Reply {
        repeat(2) { i ->
            val r = try { call() } catch (_: IOException) { null }
            if (r != null && r.status < 500) return r
            delay(retryMs * (i + 1))
        }
        return call()
    }

    private suspend fun get(url: String) = send(Request.Builder().url(url).build())

    private suspend fun post(url: String, vararg form: Pair<String, String>) =
        send(Request.Builder().url(url).post(FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build()).build())

    private suspend fun send(request: Request): Reply = suspendCancellableCoroutine { cont ->
        val call = http.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(IOException("auth request failed")) }
            override fun onResponse(call: Call, response: Response) {
                val r = try { response.use { Reply(it.code, it.body?.string().orEmpty()) } } catch (_: IOException) { null }
                if (!cont.isActive) return
                if (r == null) cont.resumeWithException(IOException("auth reply cut")) else cont.resume(r)
            }
        })
    }

    private fun parse(body: String): JsonObject? = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()

    /** {"error":"code"} or {"error":{"code":"code"}}. */
    private fun errorCode(body: String): String = PlanException.safeCode(when (val e = parse(body)?.get("error")) {
        is JsonPrimitive -> e.contentOrNull
        is JsonObject -> e.str("code")
        else -> null
    })

    companion object {
        /** A token is replaced this long before it ends. */
        const val EARLY_MS = 300_000L
        private val ENDED = setOf("invalid_grant", "invalid_refresh_token", "token_expired", "refresh_token_expired",
            "refresh_token_invalidated", "refresh_token_reused", "invalid_client")
    }
}
