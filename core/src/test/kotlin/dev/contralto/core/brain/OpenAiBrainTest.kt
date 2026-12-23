package dev.contralto.core.brain

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.BrainRequest
import dev.contralto.core.Direction
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OpenAiBrainTest {
    private val server = MockWebServer().also { it.start() }
    @AfterTest fun tearDown() = server.shutdown()

    private val screen = ScreenSnapshot(
        packageName = "com.android.settings", activityName = "com.android.settings.Settings",
        screenWidth = 1000, screenHeight = 2000,
        nodes = listOf(
            UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000)),
            UiNode(1, 0, text = "Connections", bounds = Bounds(0, 400, 1000, 600), clickable = true),
            UiNode(2, 0, text = "Display", bounds = Bounds(0, 600, 1000, 800), clickable = true),
            UiNode(3, 0, text = "hidden", bounds = Bounds(0, 800, 1000, 900), visibleToUser = false),
        ),
    )

    private fun req(cmd: String = "open connections", png: ByteArray? = byteArrayOf(1, 2, 3), history: List<Action> = emptyList()) =
        BrainRequest(cmd, screen, png, history)

    private fun brain(cfg: BrainConfig = cfg()) = OpenAiBrain(cfg)
    private fun cfg(block: (BrainConfig) -> BrainConfig = { it }) =
        block(BrainConfig(baseUrl = server.url("/v1").toString(), model = "m"))

    private fun enqueue(content: String, extra: String = "") {
        val esc = Json.encodeToString(kotlinx.serialization.serializer<String>(), content)
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"role":"assistant","content":$esc}}]$extra}"""))
    }

    private fun enqueueFinished(content: String, finishReason: String) {
        val esc = Json.encodeToString(kotlinx.serialization.serializer<String>(), content)
        server.enqueue(MockResponse().setBody(
            """{"choices":[{"message":{"role":"assistant","content":$esc},"finish_reason":"$finishReason"}]}""",
        ))
    }

    private suspend fun decide(content: String, r: BrainRequest = req(), c: BrainConfig = cfg()): Action {
        enqueue(content)
        return brain(c).decide(r).action
    }

    private suspend fun decideEmptyAfterRetry(): Action {
        enqueue("")
        enqueue("")
        return brain().decide(req()).action
    }

    @Test fun requestShape_prefixFixedAndImageLast() = runTest {
        enqueue("""{"action":"done"}""")
        enqueue("""{"action":"done"}""")
        val b = brain(cfg { it.copy(apiKey = "k") })
        b.decide(req("cmd one"))
        b.decide(req("another command", history = listOf(Action.Back)))
        val r1 = server.takeRequest(); val r2 = server.takeRequest()
        assertEquals("/v1/chat/completions", r1.path)
        assertEquals("Bearer k", r1.getHeader("Authorization"))
        val j1 = Json.parseToJsonElement(r1.body.readUtf8()).jsonObject
        val j2 = Json.parseToJsonElement(r2.body.readUtf8()).jsonObject
        val m1 = j1["messages"]!!.jsonArray; val m2 = j2["messages"]!!.jsonArray
        assertEquals("system", m1[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals(m1[0], m2[0])  // byte-identical fixed prefix
        val c1 = m1[1].jsonObject["content"]!!.jsonArray
        assertEquals(listOf("text", "image_url", "text"), c1.map { it.jsonObject["type"]!!.jsonPrimitive.content })
        val c2 = m2[1].jsonObject["content"]!!.jsonArray
        assertEquals(c1[0], c2[0]); assertEquals(c1[1], c2[1])  // screen text + image identical across different commands
        assertTrue(c1[1].jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content.startsWith("data:image/png;base64,AQID"))
        assertEquals("true", j1["cache_prompt"]!!.jsonPrimitive.content)
        assertTrue("id_slot" !in j1)
        assertEquals("0", j1["temperature"]!!.jsonPrimitive.content)
        val text = c1.first().jsonObject["text"]!!.jsonPrimitive.content
        assertTrue("Command: cmd one" in c1.last().jsonObject["text"]!!.jsonPrimitive.content)
        assertTrue("[1]* Connections @500,250\n" in text, text)
        assertTrue("hidden" !in text)
    }

    @Test fun slotPinnedNoVision() = runTest {
        enqueue("""{"action":"back"}""")
        brain(cfg { it.copy(slotId = 1, useVision = false) }).decide(req())
        val j = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("1", j["id_slot"]!!.jsonPrimitive.content)
        val c = j["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonArray
        assertEquals(2, c.size)
    }

    @Test fun maxNodesCaps() {
        val many = (0 until 300).map { UiNode(it, -1, text = "t$it", bounds = Bounds(0, it, 10, it + 5), clickable = it % 2 == 0) }
        assertEquals(120, BrainPrompt.selectNodes(many, 120).size)
    }

    @Test fun parseClickNode() = runTest {
        assertEquals(Action.ClickNode(1), decide("""{"action":"click_node","id":1}"""))
    }

    @Test fun onlyTheParsersOwnRefusalsAreInvalid() = runTest {
        assertEquals(true, (decide("""{"action":"click_node","id":99}""") as Action.Refuse).invalid)
        assertEquals(true, (decide("no json") as Action.Refuse).invalid)
        assertEquals(true, (decideEmptyAfterRetry() as Action.Refuse).invalid)
        assertEquals(false, (decide("""{"action":"refuse","reason":"no"}""") as Action.Refuse).invalid)
    }

    @Test fun aSwipeWrittenAsTwoPairsIsRead() = runTest {
        val a = decide("""{"action":"swipe","x1":468,2375,"y1":468,1342}""")
        val b = decide("""{"action":"swipe","x1":468,"y1":2375,"x2":468,"y2":1342}""")
        assertIs<Action.Swipe>(a)
        assertEquals(b, a)
    }

    @Test fun unknownNodeRefuses() = runTest {
        assertIs<Action.Refuse>(decide("""{"action":"click_node","id":99}"""))
    }

    @Test fun parseLaunchBackHomeDoneAnswerRefuse() = runTest {
        assertEquals(Action.LaunchApp("com.x"), decide("""{"action":"launch_app","package":"com.x"}"""))
        assertEquals(Action.Back, decide("""{"action":"back"}"""))
        assertEquals(Action.Home, decide("""{"action":"home"}"""))
        assertEquals(Action.Done("ok"), decide("""{"action":"done","summary":"ok"}"""))
        assertEquals(Action.Answer("Example Domain"), decide("""{"action":"answer","text":"Example Domain"}"""))
        assertEquals(Action.Refuse("no"), decide("""{"action":"refuse","reason":"no"}"""))
        assertEquals(Action.Answer("オフです"), decide("""{"action":"read","text":"オフです"}"""))
    }

    @Test fun parseScrollTypeSwipe() = runTest {
        assertEquals(Action.Scroll(Direction.DOWN), decide("""{"action":"scroll","direction":"down"}"""))
        assertEquals(Action.TypeText(1, "hi"), decide("""{"action":"type_text","id":1,"text":"hi"}"""))
        assertEquals(Action.TypeText(null, "hi"), decide("""{"action":"type_text","id":null,"text":"hi"}"""))
        assertEquals(Action.TypeText(1, "example.com", submit = true), decide("""{"action":"type_text","id":1,"text":"example.com","submit":true}"""))
        assertEquals(Action.TypeText(1, "x", submit = true), decide("""{"action":"type_text","id":1,"text":"x","enter":"true"}"""))
        assertEquals(Action.OpenUrl("https://example.com"), decide("""{"action":"open_url","url":"https://example.com"}"""))
        assertEquals(Action.Swipe(500, 1600, 500, 400, 300),
            decide("""{"action":"swipe","x1":500,"y1":800,"x2":500,"y2":200}"""))
    }

    @Test fun normalizedCoordinatesConvert() = runTest {
        // outside any clickable node -> plain tap; (500,500)/1000 on 1000x2000 -> (500,1000)
        val a = decide("""{"action":"tap","x":500,"y":50}""")
        assertEquals(Action.Tap(500, 100), a)
        assertEquals(Action.LongPress(250, 1000), decide("""{"action":"long_press","x":250,"y":500}"""))
        assertEquals(Action.Tap(999, 1999), decide("""{"action":"tap","coordinate":[1200,1200]}"""))
    }

    @Test fun pixelModeNoConversion() = runTest {
        assertEquals(Action.Tap(500, 100), decide("""{"action":"tap","x":500,"y":100}""", c = cfg { it.copy(normalizedCoords = false) }))
    }

    @Test fun tapSnapsToClickableNode() = runTest {
        // (500,150)/1000 -> (500,300)?? y=150 -> 300px? no: 150/1000*2000=300 -> inside Connections (400..600)? 300 no.
        assertEquals(Action.ClickNode(1), decide("""{"action":"tap","x":500,"y":250}"""))  // y=500px
        assertEquals(Action.Tap(500, 1000), decide("""{"action":"tap","x":500,"y":500}""", c = cfg { it.copy(snapTapToNode = false) }))
    }

    @Test fun fencedAndChattyOutput() = runTest {
        assertEquals(Action.Back, decide("Sure!\n```json\n{\"action\": \"back\"}\n```\nDone."))
        assertEquals(Action.Back, decide("<think>hmm {\"action\":\"home\"}</think>{\"action\":\"back\"}"))
        assertEquals(Action.Answer("a } b"), decide("""{"action":"answer","text":"a } b"}"""))
    }

    @Test fun unparseableBecomesRefuse() = runTest {
        assertIs<Action.Refuse>(decide("I think you should click settings"))
        assertIs<Action.Refuse>(decide("""{"action":"dance"}"""))
        assertIs<Action.Refuse>(decideEmptyAfterRetry())
    }

    @Test fun truncatedThinkingResponseRetriesOnceWithLargerBudget() = runTest {
        enqueue("")
        enqueue("""{"action":"answer","text":"366日です"}""")

        assertEquals(Action.Answer("366日です"), brain().decide(req("うるう年は何日？")).action)
        val first = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val retry = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("160", first["max_tokens"]!!.jsonPrimitive.content)
        assertEquals("1000", retry["max_tokens"]!!.jsonPrimitive.content)
        assertEquals(2, server.requestCount)
    }

    @Test fun lengthFinishReasonRetriesOnlyOnceEvenWhenContentIsPresent() = runTest {
        enqueueFinished("thinking", "length")
        enqueueFinished("still truncated", "length")

        brain().decide(req())

        assertEquals(2, server.requestCount)
        val first = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val retry = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        assertEquals("160", first["max_tokens"]!!.jsonPrimitive.content)
        assertEquals("1000", retry["max_tokens"]!!.jsonPrimitive.content)
    }

    @Test fun tokenAccounting() = runTest {
        enqueue("""{"action":"back"}""", ""","usage":{"prompt_tokens":1000,"completion_tokens":8},"timings":{"prompt_n":100,"cache_n":900}""")
        val r = brain().decide(req())
        assertEquals(1000, r.promptTokens); assertEquals(900, r.cachedTokens)
        enqueue("""{"action":"back"}""", ""","usage":{"prompt_tokens":50,"prompt_tokens_details":{"cached_tokens":20}}""")
        val r2 = brain().decide(req())
        assertEquals(50, r2.promptTokens); assertEquals(20, r2.cachedTokens)
        enqueue("""{"action":"back"}""")
        val r3 = brain().decide(req())
        assertNull(r3.promptTokens); assertNull(r3.cachedTokens); assertNull(r3.timings)
    }

    @Test fun planForTheSameScreen() = runTest {
        enqueue("""{"actions":[{"action":"click_node","id":1},{"action":"click_node","id":2},{"action":"done"}]}""")
        val r = brain().decide(req())
        assertEquals(Action.ClickNode(1), r.action)
        assertEquals(listOf(Action.ClickNode(2), Action.Done()), r.followUps)
        enqueue("""[{"action":"back"},{"action":"click_node","id":99},{"action":"back"}]""")
        val r2 = brain().decide(req())
        assertEquals(Action.Back, r2.action)
        assertEquals(emptyList(), r2.followUps) // cut before the unknown node
        val seven = (1..9).joinToString(",") { """{"action":"back"}""" }
        enqueue("""{"actions":[$seven]}""")
        assertEquals(ActionParser.MAX_PLAN - 1, brain().decide(req()).followUps.size)
        enqueue("""{"action":"back"}""")
        assertEquals(emptyList(), brain().decide(req()).followUps)
    }

    @Test fun serverTimingsAreReported() = runTest {
        enqueue("""{"action":"back"}""", ""","timings":{"cache_n":1200,"prompt_n":350,"prompt_ms":612.5,"predicted_n":9,"predicted_ms":181.25}""")
        val t = brain().decide(req()).timings!!
        assertEquals(dev.contralto.core.BrainTimings(350, 612.5, 9, 181.25, 1200), t)
    }

    @Test fun httpErrorThrows() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))
        val e = assertFailsWith<BrainException> { brain().decide(req()) }
        assertTrue("500" in e.message!!)
    }

    @Test fun malformedEnvelopeThrows() = runTest {
        server.enqueue(MockResponse().setBody("<html>"))
        assertFailsWith<BrainException> { brain().decide(req()) }
    }

    @Test fun timeoutThrows() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        assertFailsWith<BrainException> { brain(cfg { it.copy(timeoutMs = 300) }).decide(req()) }
    }

    @Test fun historyNotesNameWhatWasClicked() {
        val r = BrainRequest("cmd", screen, null, listOf(Action.ClickNode(1), Action.Back), listOf("Connections", ""))
        val t = BrainPrompt.taskText(r)
        assertTrue(t.contains("1. click_node 1 (\"Connections\")"), t)
        assertTrue(t.contains("2. back\n"), t)
        assertEquals("Display", BrainPrompt.targetNote(screen, 2))
        assertEquals("", BrainPrompt.targetNote(screen, 99))
    }

    @Test fun callerClientReadTimeoutIsOverriddenByConfig() = runTest {
        // OkHttp's default 10 s read timeout must not cut off a slow image request: the brain applies
        // BrainConfig.timeoutMs to read/write/call itself, whatever client it is given.
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"role":"assistant","content":"{\"action\":\"done\"}"}}]}""")
            .setBodyDelay(600, java.util.concurrent.TimeUnit.MILLISECONDS))
        val shortRead = okhttp3.OkHttpClient.Builder().readTimeout(100, java.util.concurrent.TimeUnit.MILLISECONDS).build()
        val b = OpenAiBrain(BrainConfig(baseUrl = server.url("/v1").toString(), model = "m", timeoutMs = 5000), shortRead)
        assertIs<Action.Done>(b.decide(req()).action)
    }

    @Test fun connectionRefusedThrows() = runTest {
        val dead = BrainConfig("http://127.0.0.1:1/v1", "m", timeoutMs = 2000)
        assertFailsWith<BrainException> { OpenAiBrain(dead).decide(req()) }
    }

    // --- on-device: one grammar-constrained JSON object (llama-server response_format) ---

    private suspend fun body(c: BrainConfig): JsonObject {
        enqueue("""{"action":"done"}""")
        brain(c).decide(req())
        return Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
    }

    @Test fun remoteRequestHasNoResponseFormat() = runTest {
        val j = body(cfg())
        assertTrue("response_format" !in j)
        assertTrue("chat_template_kwargs" !in j)
        assertEquals("160", j["max_tokens"]!!.jsonPrimitive.content)
    }

    @Test fun onDeviceRequestAsksForOneJsonObjectWithThinkingOff() = runTest {
        val j = body(cfg { it.copy(maxTokens = 400).onDevice(JsonMode.OBJECT) })
        assertEquals("json_object", j["response_format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("160", j["max_tokens"]!!.jsonPrimitive.content) // capped
        assertEquals("0", j["temperature"]!!.jsonPrimitive.content)
        assertEquals("false", j["chat_template_kwargs"]!!.jsonObject["enable_thinking"]!!.jsonPrimitive.content)
        // a preset's thinking choice is kept; off stays off
        val sico = ModelPresets.SICO_GUI_4B.configure(cfg()).onDevice(JsonMode.OBJECT)
        assertEquals(false, sico.thinking)
        assertEquals(JsonMode.OFF, cfg().onDevice(JsonMode.OFF).jsonMode)
        assertTrue("response_format" !in body(cfg { it.onDevice(JsonMode.OFF) }))
    }

    @Test fun onDeviceSchemaRestrictsTheActionToTheAppsActions() = runTest {
        val rf = body(cfg { it.onDevice(JsonMode.SCHEMA) })["response_format"]!!.jsonObject
        assertEquals("json_schema", rf["type"]!!.jsonPrimitive.content)
        val schema = rf["json_schema"]!!.jsonObject["schema"]!!.jsonObject
        val actions = schema["properties"]!!.jsonObject["action"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(ActionSchema.ACTIONS, actions)
        assertEquals(listOf("action"), schema["required"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("false", schema["additionalProperties"]!!.jsonPrimitive.content)
        // every action format the prompt shows uses only fields the schema has
        val props = schema["properties"]!!.jsonObject.keys
        val fields = Regex("\"(\\w+)\":").findAll(BrainPrompt.system.substringBefore("Rules:")).map { it.groupValues[1] }.toSet()
        assertTrue(props.containsAll(fields), "missing: ${fields - props}")
        for (a in Regex("\"action\":\"(\\w+)\"").findAll(BrainPrompt.system).map { it.groupValues[1] }) assertTrue(a in actions, a)
    }

    @Test fun sicoNativeNeverGetsAResponseFormat() = runTest {
        val c = ModelPresets.SICO_NATIVE.configure(cfg()).onDevice(JsonMode.SCHEMA)
        assertEquals(JsonMode.OFF, c.jsonMode)
    }

    @Test fun extraTextOrSeveralObjectsTakeTheFirstCompleteObject() = runTest {
        assertEquals(Action.Back, decide("""{"action":"back"} {"action":"home"}"""))
        assertEquals(Action.Back, decide("""I will go back. {"action":"back"}\nThen {"action":"home"}"""))
        assertEquals(Action.Done("a {b}"), decide("""{"action":"done","summary":"a {b}"}{"action":"refuse","reason":"x"}"""))
        // an unterminated first object is skipped for the next complete one
        assertEquals(Action.Home, decide("""{"action": {"action":"home"}"""))
    }

    @Test fun jsonModeParsesTheDebugOpValues() {
        assertEquals(JsonMode.OBJECT, JsonMode.parse("on"))
        assertEquals(JsonMode.OFF, JsonMode.parse("off"))
        assertEquals(JsonMode.SCHEMA, JsonMode.parse("Schema"))
        assertNull(JsonMode.parse("maybe"))
    }

    @Test fun lfm3PresetsArePickableByIdAndFile() {
        assertEquals(ModelPresets.LFM3_1_7B, ModelPresets.byId("lfm3-1.7b"))
        assertEquals("LFM3-1.7B-QAD-Q4_0.gguf", ModelPresets.withFile("LFM3-1.7B")!!.defaultFile)
        assertEquals("LFM3-VL-2B-QAD-Q4_0.gguf", ModelPresets.withFile("lfm3-vl-2b")!!.defaultFile)
        assertNull(ModelPresets.withFile("sico-gui-4b"))
        assertNull(ModelPresets.withFile("/data/local/tmp/x.gguf"))
        assertTrue(ModelPresets.LFM3_1_7B in ModelPresets.ON_DEVICE)
        val c = ModelPresets.LFM3_VL_2B.configure(cfg()).onDevice(JsonMode.OBJECT)
        assertEquals(false, c.thinking); assertEquals(BrainProfile.CONTRALTO, c.profile); assertEquals(JsonMode.OBJECT, c.jsonMode)
    }
}
