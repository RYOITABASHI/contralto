package dev.contralto.core.brain

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.BrainRequest
import dev.contralto.core.Direction
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SicoProfileTest {
    private val screen = ScreenSnapshot(
        packageName = "com.android.settings", activityName = "com.android.settings.Settings",
        screenWidth = 1000, screenHeight = 2000,
        nodes = listOf(
            UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000)),
            UiNode(1, 0, text = "Connections", bounds = Bounds(0, 400, 1000, 600), clickable = true),
            UiNode(2, 0, text = "Display", bounds = Bounds(0, 600, 1000, 800), clickable = true),
        ),
    )
    private fun req(history: List<Action> = emptyList(), toRemember: List<String> = emptyList()) =
        BrainRequest("open display", screen, byteArrayOf(1), history, toRemember = toRemember)

    private fun parse(raw: String, r: BrainRequest = req()) = SicoProfile.parse(raw, r, snap = true)

    @Test fun clickSnapsToNode() {
        val a = parse("<think>x</think>\n<summary>Open Display.</summary>\n<tool_call>{\"action_type\":\"click\",\"coordinate\":[500,350]}</tool_call>")
        assertEquals(Action.ClickNode(2), a) // y 350/1000 of 2000 = 700 → Display row
    }

    @Test fun clickOutsideNodesIsTap() {
        assertEquals(Action.Tap(500, 1800), parse("<tool_call>{\"action_type\":\"click\",\"coordinate\":[500,900]}</tool_call>"))
    }

    @Test fun reasoningBeforeThinkCloseIsIgnored() {
        // without a reasoning parser the server returns the reasoning in content, ending with </think>
        val a = parse("I think {\"action_type\":\"navigate_home\"} first</think><summary></summary><tool_call>{\"action_type\":\"navigate_back\"}</tool_call>")
        assertEquals(Action.Back, a)
    }

    @Test fun otherActions() {
        assertEquals(Action.Home, parse("<tool_call>{\"action_type\":\"navigate_home\"}</tool_call>"))
        assertEquals(Action.Scroll(Direction.DOWN), parse("<tool_call>{\"action_type\":\"scroll\",\"direction\":\"down\"}</tool_call>"))
        assertEquals(Action.Answer("オン"), parse("<tool_call>{\"action_type\":\"answer\",\"text\":\"オン\"}</tool_call>"))
        assertEquals(Action.TypeText(null, "abc", false), parse("<tool_call>{\"action_type\":\"input_text\",\"text\":\"abc\"}</tool_call>"))
        assertIs<Action.Done>(parse("<tool_call>{\"action_type\":\"status\",\"goal_status\":\"complete\"}</tool_call>"))
        assertIs<Action.Refuse>(parse("<tool_call>{\"action_type\":\"status\",\"goal_status\":\"infeasible\"}</tool_call>"))
        assertIs<Action.Refuse>(parse("<tool_call>{\"action_type\":\"wait\"}</tool_call>"))
        assertIs<Action.Refuse>(parse("no json at all"))
        val s = parse("<tool_call>{\"action_type\":\"drag\",\"start_coordinate\":[500,800],\"end_coordinate\":[500,200]}</tool_call>")
        assertEquals(Action.Swipe(500, 1600, 500, 400), s)
    }

    @Test fun keyboardEnterSubmitsThePreviousTyping() {
        val typed = Action.TypeText(7, "example.com", false)
        assertEquals(typed.copy(submit = true), parse("<tool_call>{\"action_type\":\"keyboard_enter\"}</tool_call>", req(listOf(typed))))
        assertIs<Action.Refuse>(parse("<tool_call>{\"action_type\":\"keyboard_enter\"}</tool_call>", req(listOf(Action.Back))))
    }

    @Test fun userTextNamesTheReplyLanguageOnlyWhenNotJapanese() {
        val cfg = BrainConfig("http://x", "m", profile = BrainProfile.SICO)
        assertEquals("Task:\nopen display\n\nHistory:\n", SicoProfile.userText(req().copy(language = null), cfg))
        assertEquals("Task:\nopen display\nReply language: English.\n\nHistory:\n", SicoProfile.userText(req().copy(language = "en"), cfg))
    }

    @Test fun userTextFollowsTheHarnessTemplate() {
        val cfg = BrainConfig("http://x", "m", profile = BrainProfile.SICO)
        assertEquals("Task:\nopen display\n\nHistory:\n", SicoProfile.userText(req(), cfg))
        val t = SicoProfile.userText(BrainRequest("open display", screen, null, listOf(Action.ClickNode(1), Action.Back), listOf("Connections", "")), cfg)
        assertEquals("Task:\nopen display\n\nHistory:\n1. click_node 1 (\"Connections\")\n2. back", t)
        assertFalse(t.contains("Screen elements"))
        assertTrue(SicoProfile.userText(req(), cfg.copy(sicoNodes = true)).contains("[2]* Display @500,350"))
    }

    @Test fun answerFillsTheValueToRemember() {
        val r = req(toRemember = listOf("model"))
        assertEquals(mapOf("model" to "SM-F956Q"), SicoProfile.remember(Action.Answer(" SM-F956Q "), r))
        val r2 = req(toRemember = listOf("a", "b"))
        assertEquals(mapOf("a" to "1", "b" to "x y"), SicoProfile.remember(Action.Answer("a=1; b=x y"), r2))
        assertEquals(emptyMap(), SicoProfile.remember(Action.Answer("x"), req()))
    }

    private val server = MockWebServer().also { it.start() }
    @AfterTest fun tearDown() = server.shutdown()

    @Test fun requestShapeAndRememberThroughOpenAiBrain() = runTest {
        val content = Json.encodeToString(kotlinx.serialization.serializer<String>(),
            "<think></think><summary>Read it.</summary><tool_call>{\"action_type\":\"answer\",\"text\":\"SM-F956Q\"}</tool_call>")
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"role":"assistant","content":$content}}]}"""))
        val brain = OpenAiBrain(BrainConfig(server.url("/v1").toString(), "m", profile = BrainProfile.SICO, thinking = false))
        val res = brain.decide(req(toRemember = listOf("model")))
        assertIs<Action.Done>(res.action)
        assertEquals(mapOf("model" to "SM-F956Q"), res.remember)
        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        val msgs = body["messages"]!!.jsonArray
        assertEquals(SicoProfile.SYSTEM, msgs[0].jsonObject["content"]!!.jsonPrimitive.content)
        val parts = msgs[1].jsonObject["content"] as JsonArray
        assertTrue(parts[0].jsonObject["text"]!!.jsonPrimitive.content.startsWith("Task:\nopen display"))
        assertEquals("image_url", parts[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("false", (body["chat_template_kwargs"] as JsonObject)["enable_thinking"]!!.jsonPrimitive.content)
    }

    @Test fun defaultProfileSendsNoTemplateKwargs() {
        val body = OpenAiBrain(BrainConfig("http://127.0.0.1:1/v1", "m")).buildBody(req())
        assertNull(body["chat_template_kwargs"])
        assertEquals(BrainPrompt.system, body["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonPrimitive.content)
    }
}

class RepairIdsTest {
    @Test fun nodeLineIdsAreRepaired() {
        assertEquals("""{"action":"click_node","id":25}""", ActionParser.repairNodeIds("""{"action":"click_node","id":[25]}"""))
        assertEquals("""{"action":"click_node","id":16}""", ActionParser.repairNodeIds("""{"action":"click_node","id":[16]* 7 @177,627}"""))
        assertEquals("""{"action":"click_node","id":44}""", ActionParser.repairNodeIds("""{"action":"click_node","id":[44]* {割り算} @823,528}"""))
        val ok = """{"action":"tap","x":1,"y":2}"""
        assertEquals(ok, ActionParser.repairNodeIds(ok))
    }
}

class ModelPresetsTest {
    @Test fun endpointFragmentSelectsPreset() {
        assertEquals("http://100.64.0.10:8091/v1" to ModelPresets.DEFAULT, ModelPresets.forEndpoint("http://100.64.0.10:8091/v1"))
        val (url, p) = ModelPresets.forEndpoint("http://127.0.0.1:8080/v1#sico-gui-4b")
        assertEquals("http://127.0.0.1:8080/v1", url)
        assertEquals("sico-gui-4b", p.id)
        assertEquals(false, p.configure(BrainConfig(url, "m")).thinking)
        assertEquals(ModelPresets.CUSTOM, ModelPresets.forEndpoint("http://127.0.0.1:8080/v1#my-model").second)
        assertFalse(ModelPresets.CUSTOM.verified)
        assertTrue(ModelPresets.CUSTOM.configure(BrainConfig(url, "m")).repairIds)
    }

    @Test fun textOnlyPresetGetsNoImageAndThePromptSaysSo() {
        val screen = ScreenSnapshot("p", null, 100, 100, listOf(UiNode(0, -1, text = "a", bounds = Bounds(0, 0, 100, 100))))
        val req = BrainRequest("x", screen, ByteArray(5), emptyList())
        fun brain(p: ModelPreset) = OpenAiBrain(p.configure(BrainConfig("http://127.0.0.1:1/v1", "m")))
        val text = brain(ModelPresets.LFM3_1_7B)
        assertFalse(text.readsImages)
        val body = text.buildBody(req).toString()
        assertFalse("image_url" in body)
        assertTrue("No screenshot; use the nodes only." in body)
        assertTrue(brain(ModelPresets.DEFAULT).readsImages)
        assertTrue("image_url" in brain(ModelPresets.DEFAULT).buildBody(req).toString())
    }

    @Test fun defaultPresetLeavesTheConfigUnchanged() {
        val c = BrainConfig("http://x/v1", "qwen3vl")
        assertEquals(c, ModelPresets.DEFAULT.configure(c))
    }
}
