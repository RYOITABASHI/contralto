package dev.contralto.core.chatgpt

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.io.IOException
import java.net.URLDecoder
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** All against a local mock server; the tokens here are made up. */
class PlanAuthTest {
    private class Vault : PlanVault {
        var text: String? = null
        var unreadable = false
        var full = false
        var writes = 0
        override fun read(): String? = if (unreadable) throw IOException("key lost") else text
        override fun write(text: String) { if (full) throw IOException("full"); writes++; this.text = text }
        override fun clear() { text = null; unreadable = false }
    }

    private val server = MockWebServer()
    private val forms = CopyOnWriteArrayList<Map<String, String>>()
    private var now = 1_800_000_000_000L
    private val vault = Vault()
    private val http = OkHttpClient()
    private lateinit var base: String
    private lateinit var auth: PlanAuth

    private var exchange: (Map<String, String>) -> MockResponse = { MockResponse().setResponseCode(500) }
    private var refresh: (Map<String, String>) -> MockResponse = { MockResponse().setResponseCode(500) }
    private var revoke: () -> MockResponse = { MockResponse() }

    @BeforeTest fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val form = request.body.readUtf8().split('&').filter { it.isNotEmpty() }
                    .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
                if (request.method == "POST") forms += form + ("path" to request.path!!)
                return when (request.path) {
                    "/.well-known/jwks.json" -> MockResponse().setBody(jwks())
                    "/.well-known/openid-configuration" -> MockResponse().setBody("""{"revocation_endpoint":"$base/api/accounts/oauth/revoke"}""")
                    "/api/accounts/oauth/revoke" -> revoke()
                    "/api/accounts/oauth/token" -> if (form["grant_type"] == "refresh_token") refresh(form) else exchange(form)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        base = "http://127.0.0.1:${server.port}"
        auth = make()
    }
    @AfterTest fun stop() { server.shutdown() }

    private fun make() = PlanAuth(http, vault, base, { now }, retryMs = 1)

    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    private fun jwks(): String {
        val k = KEY.public as RSAPublicKey
        return """{"keys":[{"kty":"RSA","use":"sig","kid":"k1","n":"${b64(k.modulus.toByteArray())}","e":"${b64(k.publicExponent.toByteArray())}"}]}"""
    }
    private fun idToken(nonce: String, aud: String = "client-1", sub: String = "user-1", iss: String = PlanProtocol.ISSUER, exp: Long = now / 1000 + 3600,
        alg: String = "RS256", kid: String = "k1", spoil: Boolean = false): String {
        val head = b64("""{"alg":"$alg","kid":"$kid"}""".toByteArray()) + "." +
            b64("""{"iss":"$iss","aud":"$aud","sub":"$sub","exp":$exp,"nonce":"$nonce","email":"someone@example.com"}""".toByteArray())
        val sig = Signature.getInstance("SHA256withRSA").run { initSign(KEY.private); update((if (spoil) "x$head" else head).toByteArray()); sign() }
        return "$head.${b64(sig)}"
    }
    private fun tokens(n: Int, id: String? = null, scope: String = PlanProtocol.SCOPE) = MockResponse().setBody(
        """{"access_token":"access-$n","refresh_token":"refresh-$n","token_type":"Bearer","expires_in":3600,"scope":"$scope"${id?.let { ""","id_token":"$it"""" }.orEmpty()}}""")
    private fun error(code: String, status: Int = 400) = MockResponse().setResponseCode(status).setBody("""{"error":"$code"}""")

    private suspend fun signIn(nonceOf: (String) -> String = { it }, client: String = "client-1", sub: String = "user-1", scope: String = PlanProtocol.SCOPE): PlanAuth.SignIn {
        val (a, _) = auth.begin(1455)
        exchange = { tokens(1, idToken(nonceOf(a.nonce), sub = sub), scope) }
        return auth.finish(a, mapOf("state" to a.state, "code" to "code-1", "client_id" to client, "scope" to scope))
    }

    @Test fun firstSignInRegistersAndKeepsTheIssuedClient() = runBlocking {
        val (a, url) = auth.begin(1455)
        val u = url.toHttpUrl()
        assertEquals("/api/accounts/authorize", u.encodedPath)
        assertEquals("dynamic_agent_client", u.queryParameter("client_id"))
        assertEquals("Contralto", u.queryParameter("agent_name_hint"))
        assertTrue(Regex("urn:uuid:[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(u.queryParameter("ext_agent_host_id")!!))
        assertEquals("code", u.queryParameter("response_type"))
        assertEquals("http://127.0.0.1:1455/auth/callback", u.queryParameter("redirect_uri"))
        assertEquals("openid profile email offline_access resource.invoke chatgpt.tokens.use.direct", u.queryParameter("scope"))
        assertEquals("https://api.openai.com/v1", u.queryParameter("resource"))
        assertEquals("S256", u.queryParameter("code_challenge_method"))
        assertEquals(PlanProtocol.challenge(a.verifier), u.queryParameter("code_challenge"))
        assertNull(u.queryParameter("id_token_hint"))
        assertTrue(a.verifier !in url)

        exchange = { tokens(1, idToken(a.nonce)) }
        assertEquals(PlanAuth.SignIn.OK, auth.finish(a, mapOf("state" to a.state, "code" to "code-1", "client_id" to "client-1")))
        assertEquals(mapOf("path" to "/api/accounts/oauth/token", "grant_type" to "authorization_code", "client_id" to "client-1", "code" to "code-1",
            "code_verifier" to a.verifier, "redirect_uri" to "http://127.0.0.1:1455/auth/callback", "resource" to "https://api.openai.com/v1"), forms.single())
        assertEquals(PlanAuth.Status.SIGNED_IN, auth.status())
        assertEquals("access-1", auth.accessToken())
        // Another process finds the same.
        assertEquals("access-1", make().accessToken())
    }

    /** RFC 7636, appendix B. */
    @Test fun challengeIsS256() = assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", PlanProtocol.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))

    @Test fun laterSignInUsesTheSavedClientAndHint() = runBlocking {
        signIn()
        val first = auth.begin(1455).first
        val (a, url) = auth.begin(50_123)
        val u = url.toHttpUrl()
        assertEquals("client-1", u.queryParameter("client_id"))
        assertNull(u.queryParameter("agent_name_hint"))
        assertTrue(u.queryParameter("id_token_hint")!!.count { it == '.' } == 2)
        assertEquals("http://127.0.0.1:50123/auth/callback", u.queryParameter("redirect_uri"))
        assertNotEquals(first.state, a.state); assertNotEquals(first.nonce, a.nonce); assertNotEquals(first.verifier, a.verifier)
        // Another client or another person: nothing is replaced.
        exchange = { tokens(2, idToken(a.nonce)) }
        assertEquals(PlanAuth.SignIn.WRONG_ACCOUNT, auth.finish(a, mapOf("state" to a.state, "code" to "c", "client_id" to "client-2")))
        exchange = { tokens(2, idToken(a.nonce, sub = "user-2")) }
        assertEquals(PlanAuth.SignIn.WRONG_ACCOUNT, auth.finish(a, mapOf("state" to a.state, "code" to "c")))
        assertEquals("access-1", auth.accessToken())
        // The callback may leave the client id out.
        exchange = { tokens(2, idToken(a.nonce)) }
        assertEquals(PlanAuth.SignIn.OK, auth.finish(a, mapOf("state" to a.state, "code" to "c")))
        assertEquals("access-2", auth.accessToken())
    }

    @Test fun callbacksThatAreNoSignIn() = runBlocking {
        val (a, _) = auth.begin(1455)
        assertEquals(PlanAuth.SignIn.DENIED, auth.finish(a, mapOf("state" to a.state, "error" to "access_denied")))
        assertEquals(PlanAuth.SignIn.FAILED, auth.finish(a, mapOf("state" to "other", "error" to "access_denied")))
        assertEquals(PlanAuth.SignIn.FAILED, auth.finish(a, mapOf("state" to "other", "code" to "c", "client_id" to "client-1")))
        assertEquals(PlanAuth.SignIn.FAILED, auth.finish(a, mapOf("state" to a.state, "code" to "c")))
        assertEquals(PlanAuth.SignIn.FAILED, auth.finish(a, mapOf("state" to a.state, "code" to "c", "client_id" to "dynamic_agent_client")))
        assertTrue(forms.isEmpty())
        assertEquals(PlanAuth.Status.SIGNED_OUT, auth.status())
    }

    @Test fun badIdTokensAreRefused() = runBlocking {
        val (a, _) = auth.begin(1455)
        val bad = listOf(
            idToken("other"), idToken(a.nonce, aud = "client-9"), idToken(a.nonce, iss = "https://evil.example"), idToken(a.nonce, exp = now / 1000 - 301),
            idToken(a.nonce, spoil = true), idToken(a.nonce, alg = "none"), idToken(a.nonce, kid = "k2"), idToken(a.nonce, sub = ""), "x.y.z",
        )
        for (t in bad) {
            exchange = { tokens(1, t) }
            assertEquals(PlanAuth.SignIn.FAILED, auth.finish(a, mapOf("state" to a.state, "code" to "c", "client_id" to "client-1")))
            assertEquals(PlanAuth.Status.SIGNED_OUT, auth.status())
        }
        exchange = { tokens(1, idToken(a.nonce)) }
        assertEquals(PlanAuth.SignIn.OK, auth.finish(a, mapOf("state" to a.state, "code" to "c", "client_id" to "client-1")))
    }

    @Test fun aFailedExchangeKeepsTheRegistration() = runBlocking {
        val (a, _) = auth.begin(1455)
        exchange = { error("invalid_grant") }
        assertEquals(PlanAuth.SignIn.EXPIRED, auth.finish(a, mapOf("state" to a.state, "code" to "c", "client_id" to "client-1")))
        assertEquals("client-1", auth.begin(1455).second.toHttpUrl().queryParameter("client_id"))
        // A hiccup is tried again.
        val (b, _) = auth.begin(1455)
        var n = 0
        exchange = { if (++n < 3) MockResponse().setResponseCode(503) else tokens(1, idToken(b.nonce)) }
        assertEquals(PlanAuth.SignIn.OK, auth.finish(b, mapOf("state" to b.state, "code" to "c")))
    }

    @Test fun withoutThePlanScopeNothingIsSent() = runBlocking {
        assertEquals(PlanAuth.SignIn.NO_PLAN, signIn(scope = "openid profile email offline_access resource.invoke"))
        assertEquals(PlanAuth.Status.NO_PLAN, auth.status())
        assertEquals("no_plan_scope", assertFailsWith<PlanException> { auth.accessToken() }.code)
    }

    @Test fun refreshRotatesOnceForAllCallers() = runBlocking {
        signIn(); forms.clear()
        now += 3_600_000
        var n = 1
        refresh = { tokens(++n).setBodyDelay(100, java.util.concurrent.TimeUnit.MILLISECONDS) }
        val got = List(8) { async(Dispatchers.Default) { auth.accessToken() } }.awaitAll()
        assertEquals(setOf("access-2"), got.toSet())
        assertEquals(mapOf("path" to "/api/accounts/oauth/token", "grant_type" to "refresh_token", "client_id" to "client-1", "refresh_token" to "refresh-1",
            "resource" to "https://api.openai.com/v1"), forms.single())
        // The next one uses the replacement, also in a new process.
        now += 3_600_000; forms.clear()
        assertEquals("access-3", make().accessToken())
        assertEquals("refresh-2", forms.single()["refresh_token"])
    }

    @Test fun aRefusedTokenIsReplacedBeforeItsTime() = runBlocking {
        signIn()
        refresh = { tokens(2) }
        assertEquals("access-2", auth.accessToken(rejected = "access-1"))
        assertEquals("access-2", auth.accessToken(rejected = "access-1"))
    }

    @Test fun aCancelledCallerDoesNotLoseTheRotatedToken() = runBlocking {
        signIn(); now += 3_600_000
        val arrived = CompletableDeferred<Unit>()
        refresh = { arrived.complete(Unit); Thread.sleep(200); tokens(2) }
        val t0 = System.nanoTime()
        val job = launch(Dispatchers.Default) { auth.accessToken() }
        arrived.await(); job.cancelAndJoin()
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 1_000)
        repeat(100) { if ("refresh-2" !in vault.text!!) delay(20) }
        refresh = { error("refresh_token_reused") }
        assertEquals("access-2", auth.accessToken())
    }

    @Test fun endedSignInKeepsTheClient() = runBlocking {
        for (code in listOf("invalid_grant", "refresh_token_expired", "refresh_token_reused", "refresh_token_invalidated")) {
            vault.clear(); auth = make(); signIn(); now += 3_600_000
            refresh = { error(code) }
            assertEquals(PlanTrouble.SIGN_IN, assertFailsWith<PlanException> { auth.accessToken() }.trouble)
            assertEquals(PlanAuth.Status.ENDED, auth.status())
            assertFalse("refresh-1" in vault.text!!)
            assertEquals("client-1", auth.begin(1455).second.toHttpUrl().queryParameter("client_id"))
        }
    }

    @Test fun anOutageEndsNothing() = runBlocking {
        signIn(); now += 3_600_000
        refresh = { MockResponse().setResponseCode(503) }
        assertEquals(PlanTrouble.OUTAGE, assertFailsWith<PlanException> { auth.accessToken() }.trouble)
        refresh = { tokens(2) }
        assertEquals("access-2", auth.accessToken())
    }

    @Test fun anUnreadableStoreIsNotSignedOutAndNotOverwritten() = runBlocking {
        signIn(); val kept = vault.text
        vault.unreadable = true
        auth = make()
        assertEquals(PlanAuth.Status.UNREADABLE, auth.status())
        assertFailsWith<PlanException> { auth.accessToken() }
        assertFailsWith<IOException> { auth.begin(1455) }
        assertEquals(kept, vault.text)
        auth.reset()
        assertEquals(PlanAuth.Status.SIGNED_OUT, auth.status())
    }

    @Test fun aRotatedTokenThatCouldNotBeStoredIsStoredLater() = runBlocking {
        signIn(); now += 3_600_000
        refresh = { tokens(2) }
        vault.full = true
        assertEquals("access-2", auth.accessToken())
        assertTrue("refresh-1" in vault.text!!)
        vault.full = false
        assertEquals("access-2", auth.accessToken())
        assertTrue("refresh-2" in vault.text!!)
    }

    @Test fun signOutRevokes() = runBlocking {
        signIn(); forms.clear()
        assertTrue(auth.signOut())
        assertEquals(mapOf("path" to "/api/accounts/oauth/revoke", "token" to "refresh-1", "token_type_hint" to "refresh_token", "client_id" to "client-1"), forms.single())
        assertEquals(PlanAuth.Status.SIGNED_OUT, auth.status())
        for (secret in listOf("access-1", "refresh-1", "eyJ")) assertFalse(secret in vault.text!!)
        assertNull(auth.begin(1455).second.toHttpUrl().queryParameter("id_token_hint"))
        assertTrue(auth.registered)
        auth.forgetAccount()
        assertEquals("dynamic_agent_client", auth.begin(1455).second.toHttpUrl().queryParameter("client_id"))
    }

    @Test fun signOutWithoutConfirmationStillForgetsTheTokens() = runBlocking {
        signIn(); revoke = { MockResponse().setResponseCode(503) }; forms.clear()
        assertFalse(auth.signOut())
        assertEquals(3, forms.size)
        assertFalse("refresh-1" in vault.text!!)
        assertEquals(PlanAuth.Status.SIGNED_OUT, auth.status())
    }

    @Test fun nothingSecretInTexts() = runBlocking {
        val (a, _) = auth.begin(1455)
        assertFalse(a.verifier in a.toString())
        val s = PlanState("h", PlanState.Registration("client-1", "user-1", "idt"), PlanState.Session("acc", "ref", 1, emptyList()))
        for (t in listOf(s.toString(), s.registration.toString(), s.session.toString())) for (x in listOf("client-1", "user-1", "idt", "acc", "ref,")) assertFalse(x in t, t)
        for (x in listOf("Someone@example.com", "some one", "someone@example.com", "a".repeat(65))) assertFalse(x in PlanException(PlanTrouble.OUTAGE, x).message!!)
        assertEquals("chatgpt limit (subscription_sharing_usage_limit_exceeded)", PlanException(PlanTrouble.LIMIT, "subscription_sharing_usage_limit_exceeded").message)
    }

    private companion object { val KEY = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()!! }
}
