package dev.contralto.app.chatgpt

import okhttp3.ConnectionSpec
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The second network gate, next to EndpointGuard and only for the ChatGPT plan: one client reaches exactly one of
 * auth.openai.com and api.openai.com, over HTTPS on its usual port, and follows no redirect. Nothing else of Contralto uses it,
 * and it changes nothing of what EndpointGuard allows.
 */
object OpenAiGuard {
    const val AUTH_HOST = "auth.openai.com"
    const val API_HOST = "api.openai.com"

    fun allowed(url: HttpUrl, host: String): Boolean =
        host in setOf(AUTH_HOST, API_HOST) && url.isHttps && url.host == host && url.port == 443 && url.username.isEmpty() && url.password.isEmpty()

    fun client(host: String): OkHttpClient {
        val check = Interceptor { chain ->
            if (!allowed(chain.request().url, host)) throw IOException("refused: not the OpenAI address")
            chain.proceed(chain.request())
        }
        return OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false)
            // A request whose fate is unknown is not sent twice behind our back: a refresh token works once.
            .retryOnConnectionFailure(false)
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            .connectTimeout(5, TimeUnit.SECONDS).writeTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(check).addNetworkInterceptor(check)
            .build()
    }
}
