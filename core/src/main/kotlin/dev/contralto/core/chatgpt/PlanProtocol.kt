package dev.contralto.core.chatgpt

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

/** OpenAI's documented "ChatGPT plan usage for open-source and locally hosted apps" (preview; read 2026-12-20). */
object PlanProtocol {
    const val AUTH = "https://auth.openai.com"
    const val API = "https://api.openai.com/v1"
    const val ISSUER = "https://auth.openai.com"
    const val RESOURCE = "https://api.openai.com/v1"
    const val AGENT_NAME = "Contralto"
    /** Only for the first registration; the sign-in returns the id to use from then on. */
    const val FIRST_CLIENT = "dynamic_agent_client"
    const val PORT = 1455
    const val PATH = "/auth/callback"
    const val PLAN_SCOPE = "chatgpt.tokens.use.direct"
    const val SCOPE = "openid profile email offline_access resource.invoke $PLAN_SCOPE"
    const val USAGE_URL = "https://chatgpt.com/settings/usage"

    fun redirect(port: Int) = "http://127.0.0.1:$port$PATH"

    /** The page to open in the browser. Holds the old id token on a later sign-in: never logged. */
    fun authorizeUrl(a: Attempt, hostId: String, idTokenHint: String?, authBase: String = AUTH): String =
        "$authBase/api/accounts/authorize".toHttpUrl().newBuilder().apply {
            addQueryParameter("client_id", a.clientId ?: FIRST_CLIENT)
            if (a.clientId == null) addQueryParameter("agent_name_hint", AGENT_NAME)
            addQueryParameter("ext_agent_host_id", hostId)
            if (a.clientId != null && idTokenHint != null) addQueryParameter("id_token_hint", idTokenHint)
            addQueryParameter("response_type", "code")
            addQueryParameter("redirect_uri", a.redirectUri)
            addQueryParameter("scope", SCOPE)
            addQueryParameter("resource", RESOURCE)
            addQueryParameter("state", a.state)
            addQueryParameter("nonce", a.nonce)
            addQueryParameter("code_challenge_method", "S256")
            addQueryParameter("code_challenge", challenge(a.verifier))
        }.build().toString()

    /** One sign-in attempt: fresh secrets each time. [clientId] null = the first registration. */
    class Attempt(val clientId: String?, val redirectUri: String, random: SecureRandom = SecureRandom()) {
        val state: String = token(random)
        val nonce: String = token(random)
        val verifier: String = token(random)
        override fun toString() = "Attempt"
        private fun token(r: SecureRandom) = B64.encodeToString(ByteArray(32).also(r::nextBytes))
    }

    fun challenge(verifier: String): String =
        B64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    private val B64 = Base64.getUrlEncoder().withoutPadding()
}

/** What is kept between runs, in the app's encrypted store. toString never shows a value. */
@Serializable
data class PlanState(
    /** urn:uuid of this installation: an opaque id, not a secret and not a person. */
    val hostId: String,
    val registration: Registration? = null,
    val session: Session? = null,
) {
    /** [subject]: the account the client id belongs to, once verified. [idToken] only as a hint for the next sign-in. */
    @Serializable
    data class Registration(val clientId: String, val subject: String? = null, val idToken: String? = null) {
        override fun toString() = "Registration"
    }

    @Serializable
    data class Session(val accessToken: String, val refreshToken: String, val expiresAtMs: Long, val scopes: List<String>) {
        val plan: Boolean get() = PlanProtocol.PLAN_SCOPE in scopes
        override fun toString() = "Session"
    }

    override fun toString() = "PlanState(registered=${registration != null}, signedIn=${session != null})"
}

/** Checks an id token. Every failure is null: the token never gets into an exception. */
object IdTokens {
    private const val SKEW_S = 300L
    private val json = Json { ignoreUnknownKeys = true }

    /** The token's subject when the signature, issuer, audience, expiry and nonce are right. */
    fun verify(token: String, jwks: String, clientId: String, nonce: String, nowMs: Long): String? = runCatching {
        val parts = token.split('.')
        if (parts.size != 3) return null
        val header = obj(parts[0])
        if (header.str("alg") != "RS256") return null
        val kid = header.str("kid") ?: return null
        val key = ((json.parseToJsonElement(jwks) as JsonObject)["keys"] as JsonArray).map { it as JsonObject }
            .singleOrNull { it.str("kid") == kid && it.str("kty") == "RSA" && it.str("use").let { u -> u == null || u == "sig" } } ?: return null
        val n = BigInteger(1, decode(key.str("n")!!))
        if (n.bitLength() < 2048) return null
        val pub = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(n, BigInteger(1, decode(key.str("e")!!))))
        val good = Signature.getInstance("SHA256withRSA").run {
            initVerify(pub)
            update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
            verify(decode(parts[2]))
        }
        if (!good) return null
        val c = obj(parts[1])
        val aud = when (val a = c["aud"]) {
            is JsonArray -> a.map { (it as JsonPrimitive).content }
            is JsonPrimitive -> listOf(a.content)
            else -> emptyList()
        }
        val azp = c.str("azp")
        val exp = (c["exp"] as? JsonPrimitive)?.longOrNull ?: return null
        if (c.str("iss") != PlanProtocol.ISSUER || clientId !in aud) return null
        if ((azp != null && azp != clientId) || (aud.size > 1 && azp == null)) return null
        if (exp + SKEW_S < nowMs / 1000 || c.str("nonce") != nonce) return null
        c.str("sub")?.takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun decode(s: String): ByteArray = Base64.getUrlDecoder().decode(s)
    private fun obj(part: String) = json.parseToJsonElement(String(decode(part), Charsets.UTF_8)) as JsonObject
}

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
