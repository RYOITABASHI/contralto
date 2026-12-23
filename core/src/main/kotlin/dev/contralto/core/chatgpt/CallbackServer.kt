package dev.contralto.core.chatgpt

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

/**
 * Waits on 127.0.0.1 for the browser to come back from the sign-in page. Any app on the phone can connect here, so only a
 * GET of the exact path with this attempt's state counts; everything else gets 404 and changes nothing. Each connection
 * is served on its own: browsers open spare ones that stay silent.
 */
class CallbackServer private constructor(private val socket: ServerSocket, private val page: String) : Closeable {
    val port: Int get() = socket.localPort
    /** The state to wait for; until it is set nothing is accepted (the port must be known before the attempt exists). */
    @Volatile var state: String = ""
    private val result = CompletableDeferred<Map<String, String>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        scope.launch {
            while (!socket.isClosed) {
                val s = try { socket.accept() } catch (_: IOException) { break }
                launch { s.use { runCatching { serve(it) } } }
            }
        }
    }

    /** The callback's parameters, or null when the owner did not come back in time. */
    suspend fun await(timeoutMs: Long): Map<String, String>? = withTimeoutOrNull(timeoutMs) { result.await() }

    private fun serve(s: Socket) {
        s.soTimeout = 5_000
        val input = s.getInputStream().buffered()
        val line = StringBuilder()
        while (line.length < MAX_HEAD) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            line.append(c.toChar())
        }
        // The rest of the header is read too: closing with unread bytes would cut the page off.
        var inLine = 0
        for (n in 0 until MAX_HEAD) {
            val c = input.read()
            if (c < 0) break
            if (c == '\n'.code) { if (inLine == 0) break; inLine = 0 } else if (c != '\r'.code) inLine++
        }
        val q = query(line.toString().trim(), state)
        val body = (if (q != null) page else "").toByteArray()
        s.getOutputStream().apply {
            write(("HTTP/1.1 ${if (q != null) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\n" +
                "Content-Length: ${body.size}\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n").toByteArray())
            write(body)
            flush()
        }
        if (q != null) result.complete(q)
    }

    override fun close() {
        runCatching { socket.close() }
        scope.cancel()
        result.cancel()
    }

    companion object {
        private const val MAX_HEAD = 16_384

        /** Listens on [first]; when it is in use, [anyPort] (allowed for later sign-ins only) takes a free one. [page] is shown in the browser. */
        @Throws(IOException::class)
        fun open(anyPort: Boolean, page: String, first: Int = PlanProtocol.PORT): CallbackServer {
            val host = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            val s = try { ServerSocket(first, 8, host) } catch (e: IOException) { if (!anyPort) throw e; ServerSocket(0, 8, host) }
            return CallbackServer(s, page)
        }

        /** The parameters of a request line that is this attempt's callback; a parameter given twice makes it none. */
        internal fun query(line: String, state: String): Map<String, String>? {
            val p = line.split(' ')
            if (state.isEmpty() || p.size != 3 || p[0] != "GET" || !p[1].startsWith(PlanProtocol.PATH + "?")) return null
            val m = HashMap<String, String>()
            for (kv in p[1].substringAfter('?').split('&')) {
                val k = runCatching { URLDecoder.decode(kv.substringBefore('='), "UTF-8") }.getOrNull() ?: return null
                val v = runCatching { URLDecoder.decode(kv.substringAfter('=', ""), "UTF-8") }.getOrNull() ?: return null
                if (m.put(k, v) != null) return null
            }
            return m.takeIf { it["state"] == state }
        }
    }
}
