package dev.contralto.app.chatgpt

import dev.contralto.app.EndpointGuard
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.file.Files
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChatGptAppTest {
    // --- network

    @Test fun exactlyTwoHostsOverHttps() {
        assertTrue(OpenAiGuard.allowed("https://auth.openai.com/api/accounts/oauth/token".toHttpUrl(), OpenAiGuard.AUTH_HOST))
        assertTrue(OpenAiGuard.allowed("https://api.openai.com/v1/responses".toHttpUrl(), OpenAiGuard.API_HOST))
        for (u in listOf("http://api.openai.com/v1/responses", "https://api.openai.com:8443/v1", "https://api.openai.com.evil.example/v1", "https://evil.api.openai.com/v1",
            "https://openai.com/", "https://chatgpt.com/backend-api", "https://user:pw@api.openai.com/v1", "https://auth.openai.com/", "http://127.0.0.1/v1", "https://1.1.1.1/"))
            assertFalse(OpenAiGuard.allowed(u.toHttpUrl(), OpenAiGuard.API_HOST), u)
        assertFalse(OpenAiGuard.allowed("https://example.com/".toHttpUrl(), "example.com"))
    }

    @Test fun theClientRefusesBeforeConnecting() {
        val c = OpenAiGuard.client(OpenAiGuard.API_HOST)
        assertFalse(c.followRedirects); assertFalse(c.followSslRedirects); assertFalse(c.retryOnConnectionFailure)
        for (u in listOf("http://127.0.0.1:9/", "https://auth.openai.com/"))
            assertEquals("refused: not the OpenAI address", assertFailsWith<IOException> { c.newCall(Request.Builder().url(u).build()).execute() }.message)
    }

    @Test fun theOtherGateStaysShut() {
        for (u in listOf("https://api.openai.com/v1", "https://auth.openai.com/", "https://chatgpt.com/")) assertFalse(EndpointGuard.isLocal(u), u)
    }

    // --- the encrypted file, with a software key in place of the Keystore's

    private class Keys : SecretFile.Keys {
        var key: SecretKey? = null
        var broken = false
        override fun find(): SecretKey? { if (broken) throw IllegalStateException("keystore down"); return key }
        override fun create() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }
        override fun delete() { key = null }
    }
    private val dir = Files.createTempDirectory("contralto-secret").toFile()
    private val file = File(dir, "s.bin")
    private val keys = Keys()
    private val store = SecretFile(file, keys)

    @Test fun roundTripAndNothingReadable() {
        assertNull(store.read())
        store.write("{\"refresh\":\"tok-123\"}")
        assertEquals("{\"refresh\":\"tok-123\"}", SecretFile(file, keys).read())
        assertFalse("tok-123" in String(file.readBytes(), Charsets.ISO_8859_1))
        val first = file.readBytes()
        store.write("{\"refresh\":\"tok-123\"}")
        assertFalse(first.contentEquals(file.readBytes()), "a new IV each time")
        assertEquals(listOf("s.bin"), dir.list()!!.toList())
    }

    @Test fun damageOrALostKeyIsAnErrorAndNotEmpty() {
        store.write("one")
        val good = file.readBytes()
        file.writeBytes(good.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() })
        assertFailsWith<IOException> { store.read() }
        file.writeBytes(byteArrayOf(1, 2)); assertFailsWith<IOException> { store.read() }
        file.writeBytes(good)
        keys.broken = true; assertFailsWith<IOException> { store.read() }; assertFailsWith<IOException> { store.write("two") }
        keys.broken = false; keys.key = null
        assertFailsWith<IOException> { store.read() }
        assertFailsWith<IOException> { store.write("two") }
        assertTrue(good.contentEquals(file.readBytes()), "never overwritten by itself")
        store.clear()
        assertNull(store.read())
        store.write("three"); assertEquals("three", store.read())
    }

    // --- sources

    @Test fun secretsAreKeptOutOfBackupAndLogs() {
        assertTrue("android:allowBackup=\"false\"" in File("src/main/AndroidManifest.xml").readText())
        val sources = File("src/main/java/dev/contralto/app/chatgpt").listFiles()!!.toList() + File("../core/src/main/kotlin/dev/contralto/core/chatgpt").listFiles()!!
        assertTrue(sources.size >= 8)
        for (f in sources) {
            val t = f.readText()
            for (x in listOf("Log.", "println", "printStackTrace", "HttpLoggingInterceptor")) assertFalse(x in t, "${f.name}: $x")
        }
        assertTrue("noBackupFilesDir" in File("src/main/java/dev/contralto/app/chatgpt/SecretFile.kt").readText())
    }
}
