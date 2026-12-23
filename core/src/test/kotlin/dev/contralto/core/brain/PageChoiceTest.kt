package dev.contralto.core.brain

import dev.contralto.core.Action
import dev.contralto.core.Brain
import dev.contralto.core.BrainRequest
import dev.contralto.core.BrainResult
import dev.contralto.core.mode.SettingsPages.Page
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PageChoiceTest {
    private val server = MockWebServer().also { it.start() }
    @AfterTest fun tearDown() = server.shutdown()

    @Test fun onlyAnExactKeyIsAPage() {
        assertEquals(Page.ABOUT_PHONE, PagePrompt.parse("""{"page":"ABOUT_PHONE"}"""))
        for (raw in listOf("""{"page":"NONE"}""", """{"page":"BACKUP"}""", """{"page":"about_phone"}""", """{"page":"android.settings.WIFI_SETTINGS"}""",
            """{"action":"WIFI"}""", "WIFI", "", "{")) assertNull(PagePrompt.parse(raw), raw)
        for (p in Page.entries) assertTrue("\n${p.name}: " in PagePrompt.SYSTEM, p.name) // every page is described
    }

    @Test fun theQuestionIsTextOnlyAndConstrainedToTheKeys() = runTest {
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"{\"page\":\"TEXT_SIZE\"}"}}]}"""))
        val page = OpenAiBrain(BrainConfig(server.url("/v1").toString(), "m", apiKey = "k")).choosePage("字を大きくできる画面を出して")
        assertEquals(Page.TEXT_SIZE, page)
        val r = server.takeRequest()
        assertEquals("Bearer k", r.getHeader("Authorization"))
        val b = Json.parseToJsonElement(r.body.readUtf8()).jsonObject
        assertEquals("字を大きくできる画面を出して", b["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonPrimitive.content)
        val keys = b["response_format"]!!.jsonObject["json_schema"]!!.jsonObject["schema"]!!.jsonObject["properties"]!!
            .jsonObject["page"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(PagePrompt.KEYS, keys)
        server.enqueue(MockResponse().setResponseCode(400))
        assertFailsWith<BrainException> { OpenAiBrain(BrainConfig(server.url("/v1").toString(), "m")).choosePage("x") }
        server.enqueue(MockResponse().setBody("<html>"))
        assertNull(OpenAiBrain(BrainConfig(server.url("/v1").toString(), "m")).choosePage("x"))
    }

    private class Fake(val page: Page?, val fail: Throwable? = null) : Brain, PageChooser {
        var asked = 0
        override suspend fun decide(request: BrainRequest) = BrainResult(Action.Done(), "", latencyMs = 1)
        override suspend fun choosePage(command: String): Page? { asked++; fail?.let { throw it }; return page }
    }
    private fun ep(name: String, b: Brain, onDevice: Boolean = false, up: Boolean = true) =
        FailoverBrain.Endpoint(name, b, onDevice = onDevice, reachable = { up })

    @Test fun theOnDeviceModelIsNeverAsked() = runTest {
        val phone = Fake(Page.WIFI)
        assertNull(FailoverBrain(listOf(ep("p", phone, onDevice = true))).choosePage("x"))
        assertNull(FailoverBrain(listOf(ep("r", Fake(Page.WIFI), up = false), ep("p", phone, onDevice = true))).choosePage("x"))
        assertEquals(0, phone.asked)
    }

    @Test fun onlyAFailedConnectionMarksTheServerDead() = runTest {
        val slow = Fake(null, BrainException("timeout", java.io.InterruptedIOException("timeout")))
        val f = FailoverBrain(listOf(ep("slow", slow)))
        assertNull(f.choosePage("x")); assertFalse(f.isDead("slow"))
        val down = Fake(null, BrainException("refused", java.net.ConnectException("refused")))
        val second = Fake(Page.DATE)
        val g = FailoverBrain(listOf(ep("down", down), ep("b", second)))
        assertEquals(Page.DATE, g.choosePage("x")); assertTrue(g.isDead("down"))
        assertEquals(Page.DATE, g.choosePage("x")); assertEquals(1, down.asked) // a server known to be down is not tried
    }
}
