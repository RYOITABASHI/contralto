package dev.contralto.core.chatgpt

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.BrainRequest
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.brain.LoopPrompt
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The richer contract over the wire, and what is counted about each question. */
class PlanCallTest {
    private val server = MockWebServer()
    private val calls = ArrayList<PlanCall>()
    @BeforeTest fun up() = server.start()
    @AfterTest fun down() = server.shutdown()

    private fun plan() = ChatGptPlan(ResponsesClient(OkHttpClient(), { "t" }, apiBase = server.url("/v1").toString()), { PlanAuth.Status.SIGNED_IN },
        PlanPause({ null }, {}), { true }, { "m" }, {}).also { it.onCall = { c -> calls += c } }
    private fun says(text: String) = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
        """data: {"type":"response.completed","response":{"output":[{"type":"message","content":[{"type":"output_text","text":${JsonPrimitive(text)}}]}],"usage":{"input_tokens":2100,"output_tokens":90}}}""" + "\n\n")
    private fun request(pkg: String = "com.example.app") = BrainRequest("押して",
        ScreenSnapshot(pkg, null, 1000, 2000, listOf(UiNode(0, -1, text = "次へ", bounds = Bounds(0, 0, 100, 100), clickable = true))), null, emptyList(), visiblePackages = { setOf(pkg) })

    @Test fun aStepIsCountedWithPurposeAndTokens() = runBlocking {
        server.enqueue(says("""{"notes":"押す","actions":[{"action":"click_node","id":0}]}"""))
        val r = ChatGptBrain(plan(), now = { null }).decide(request())
        assertEquals(Action.ClickNode(0), r.action); assertEquals("押す", r.loop?.notes); assertEquals(90, r.outputTokens)
        val c = calls.single()
        assertEquals(listOf("step", 2100, 90, null), listOf(c.purpose, c.inputTokens, c.outputTokens, c.trouble))
        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals(LoopPrompt.SYSTEM, body["instructions"]!!.jsonPrimitive.content)
        assertEquals("false", body["store"]!!.jsonPrimitive.content)
    }

    @Test fun aLimitIsCountedWithItsTime() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"code":"subscription_sharing_usage_limit_exceeded","message":"m"}}"""))
        val p = plan()
        assertFailsWith<PlanException> { ChatGptBrain(p).decide(request()) }
        assertEquals(PlanTrouble.LIMIT, calls.single().trouble)
        assertTrue(calls.single().untilMs!! > System.currentTimeMillis())
        assertFailsWith<PlanException> { ChatGptBrain(p).decide(request()) }
        assertEquals(1, calls.size) // not tried, not counted
    }

    @Test fun aBankIsNeverSent() = runBlocking {
        assertFailsWith<PlanException> { ChatGptBrain(plan()).decide(request("jp.co.smbc.direct")) }
        assertEquals(PlanTrouble.PRIVATE, calls.single().trouble)
        assertEquals(0, server.requestCount)
    }

    @Test fun aQuestionIsNoAction() = runBlocking {
        server.enqueue(says("""{"actions":[{"action":"ask","question":"どちら？"}]}"""))
        val r = ChatGptBrain(plan()).decide(request())
        assertEquals("どちら？", r.loop?.ask)
        assertTrue(r.action is Action.Refuse && r.followUps.isEmpty())
    }
}
