package dev.contralto.app

import java.net.InetAddress
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EndpointGuardTest {
    private fun ip(s: String) = InetAddress.getByName(s) // literals only: no DNS

    @Test fun phoneLanAndTailscaleAreAllowed() {
        for (u in listOf("http://127.0.0.1:8080/v1", "http://localhost:8080/v1", "http://10.0.0.5:8091/v1",
            "http://172.16.0.1/v1", "http://172.31.255.254/v1", "http://192.168.1.10:8091/v1",
            "http://100.64.0.10:8091/v1", "http://100.127.255.254/v1", "https://gpu.tail1234.ts.net/v1",
            "http://[::1]:8080/v1", "http://[fd7a:115c:a1e0::1]:8091/v1")) assertTrue(EndpointGuard.isLocal(u), u)
    }

    @Test fun everythingElseIsRefused() {
        for (u in listOf("https://api.openai.com/v1", "http://8.8.8.8/v1", "http://100.63.255.255/v1",
            "http://100.128.0.1/v1", "http://172.32.0.1/v1", "http://192.169.0.1/v1", "http://server.local/v1",
            "http://ts.net/v1", "http://evil.ts.net.example.com/v1", "http://[2001:db8::1]/v1", "http://1.2.3/v1",
            "http://10.0.0.256/v1", "not a url", "")) assertFalse(EndpointGuard.isLocal(u), u)
    }

    @Test fun resolvedAddressesMustBeLocalToo() {
        // A *.ts.net (or any) name that resolves to a public address is refused at connection time.
        assertEquals(listOf(ip("100.101.1.2")), EndpointGuard.vetResolved("gpu.x.ts.net", listOf(ip("100.101.1.2"))))
        assertEquals(listOf(ip("192.168.0.2")), EndpointGuard.vetResolved("h", listOf(ip("93.184.216.34"), ip("192.168.0.2"))))
        assertFailsWith<UnknownHostException> { EndpointGuard.vetResolved("gpu.x.ts.net", listOf(ip("93.184.216.34"))) }
    }

    @Test fun guardedClientFollowsNoRedirects() {
        val c = EndpointGuard.guard(okhttp3.OkHttpClient.Builder()).build()
        assertFalse(c.followRedirects)
        assertFalse(c.followSslRedirects)
        assertTrue(c.interceptors.isNotEmpty())
    }
}
