package dev.contralto.app.brain

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OnDeviceSupportTest {
    @Test fun onlyLoopbackIsOnDevice() {
        assertTrue(isOnDevice("http://127.0.0.1:8080/v1#sico-gui-4b"))
        assertTrue(isOnDevice("http://localhost:8080/v1"))
        assertTrue(isOnDevice("http://[::1]:8080/v1"))
        assertFalse(isOnDevice("http://100.64.0.10:8091/v1"))
        assertFalse(isOnDevice("http://ai-server.tail1234.ts.net:8091/v1"))
        assertFalse(isOnDevice("not a url"))
    }
}
