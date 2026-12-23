package dev.contralto.core.chatgpt

import kotlinx.coroutines.runBlocking
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CallbackServerTest {
    private val host = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private fun free() = ServerSocket(0, 1, host).use { it.localPort }
    private fun get(port: Int, path: String): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.connectTimeout = 3_000; c.readTimeout = 3_000
        return c.responseCode to if (c.responseCode == 200) c.inputStream.reader().readText() else ""
    }

    @Test fun onlyThisAttemptsCallbackCounts() = runBlocking {
        CallbackServer.open(anyPort = false, page = "<p>back</p>", first = free()).use { s ->
            assertEquals(404, get(s.port, "/auth/callback?state=&code=x").first)
            s.state = "abc"
            Socket(host, s.port).use { // a spare connection that stays silent holds nobody up
                assertEquals(404, get(s.port, "/auth/callback?state=zzz&code=evil").first)
                assertEquals(404, get(s.port, "/callback?state=abc&code=x").first)
                assertEquals(404, get(s.port, "/auth/callback?state=abc&state=zzz&code=x").first)
                assertEquals(404, get(s.port, "/favicon.ico").first)
                assertNull(s.await(50))
                assertEquals(200 to "<p>back</p>", get(s.port, "/auth/callback?state=abc&code=c%2F1&scope=openid+profile"))
                assertEquals(mapOf("state" to "abc", "code" to "c/1", "scope" to "openid profile"), s.await(1_000))
            }
        }
    }

    @Test fun aTakenPort() {
        ServerSocket(0, 1, host).use { taken ->
            assertFailsWith<java.io.IOException> { CallbackServer.open(anyPort = false, page = "", first = taken.localPort) }
            CallbackServer.open(anyPort = true, page = "", first = taken.localPort).use { assertNotEquals(taken.localPort, it.port); assertTrue(it.port > 0) }
        }
    }

    @Test fun onlyAGet() {
        assertNull(CallbackServer.query("POST /auth/callback?state=s HTTP/1.1", "s"))
        assertNull(CallbackServer.query("GET /auth/callback?state= HTTP/1.1", ""))
        assertNull(CallbackServer.query("GET /auth/callback?state=s&code=%zz HTTP/1.1", "s"))
        assertEquals("access_denied", CallbackServer.query("GET /auth/callback?error=access_denied&state=s HTTP/1.1", "s")!!["error"])
    }
}
