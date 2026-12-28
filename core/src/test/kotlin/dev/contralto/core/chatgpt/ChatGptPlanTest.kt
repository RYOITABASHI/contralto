package dev.contralto.core.chatgpt

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.Brain
import dev.contralto.core.BrainRequest
import dev.contralto.core.BrainResult
import dev.contralto.core.PlanRequest
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.ask.AskKind
import dev.contralto.core.ask.AskMessage
import dev.contralto.core.ask.AskModel
import dev.contralto.core.ask.AskModelException
import dev.contralto.core.ask.AskSorter
import dev.contralto.core.ask.ChoiceModel
import dev.contralto.core.brain.BrainException
import dev.contralto.core.brain.BrainPassException
import dev.contralto.core.brain.FailoverBrain
import dev.contralto.core.mode.SettingsPages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChatGptPlanTest {
    private val server = MockWebServer()
    private var now = 1_800_000_000_000L
    private var stored: String? = null
    private var enabled = true
    private var status = PlanAuth.Status.SIGNED_IN
    private var model: String? = "gpt-x"
    private val rejected = mutableListOf<String?>()
    private val pause = PlanPause({ stored }, { stored = it }, { now })
    private lateinit var client: ResponsesClient
    private lateinit var plan: ChatGptPlan

    @BeforeTest fun start() {
        server.start()
        client = ResponsesClient(OkHttpClient(), { r -> rejected += r; if (r == null) "tok-1" else "tok-2" }, { if (it == "com.example.quiet") "みなと銀行" else null },
            "http://127.0.0.1:${server.port}/v1")
        plan = ChatGptPlan(client, { status }, pause, { enabled }, { model }, { model = it })
    }
    @AfterTest fun stop() { server.shutdown() }

    private fun esc(s: String) = JsonPrimitive(s).toString()
    private fun sse(vararg events: String) = MockResponse().setHeader("Content-Type", "text/event-stream; charset=utf-8")
        .setBody(events.joinToString("") { "event: x\ndata: $it\n\n" })
    private fun says(text: String) = sse(
        """{"type":"response.created"}""", """{"type":"response.output_text.delta","delta":${esc(text.take(3))}}""",
        """{"type":"response.completed","response":{"output":[{"type":"reasoning"},{"type":"message","content":[{"type":"output_text","text":${esc(text)}}]}],"usage":{"input_tokens":900,"input_tokens_details":{"cached_tokens":500}}}}""")
    private fun calls(args: String) = sse("""{"type":"response.output_item.done","item":{"type":"function_call","namespace":"contralto","name":"f","arguments":${esc(args)}}}""",
        """{"type":"response.completed","response":{"output":[]}}""")
    private fun failed(code: String) = sse("""{"type":"response.output_text.delta","delta":"{"}""", """{"type":"response.failed","response":{"error":{"code":"$code","message":"secret text"}}}""")
    private fun error(status: Int, code: String, param: String? = null) =
        MockResponse().setResponseCode(status).setBody("""{"error":{"code":"$code","message":"about someone@example.com","param":${param?.let { "\"$it\"" }}}}""")
    private fun sent(): JsonObject = Json.parseToJsonElement(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()).jsonObject

    private fun screen(pkg: String, secure: Boolean = false) =
        ScreenSnapshot(pkg, null, 1000, 2000, listOf(UiNode(0, -1, text = "残高 123", bounds = Bounds(0, 0, 100, 100), clickable = true)), secure)
    private fun request(pkg: String = "com.example.app", secure: Boolean = false, seen: Set<String> = emptySet(), visible: Set<String>? = setOf(pkg)) =
        BrainRequest("押して", screen(pkg, secure), byteArrayOf(1, 2, 3), emptyList(), seenPackages = seen, visiblePackages = { visible })
    private val brain get() = ChatGptBrain(plan)
    private val click = """{"action":"click_node","id":0}"""

    private class Home(var up: Boolean = true) : Brain {
        var calls = 0
        override suspend fun decide(request: BrainRequest): BrainResult { calls++; if (!up) throw BrainException("down"); return BrainResult(Action.Done("home"), "home", latencyMs = 1) }
    }
    private val served = mutableListOf<Pair<String, PlanTrouble?>>()
    private fun chain(home: Home) = FailoverBrain(listOf(FailoverBrain.Endpoint("chatgpt", brain, pass = plan::unready), FailoverBrain.Endpoint("home", home)),
        clock = { now }, onServed = { e, p -> served += e to (p as PlanException?)?.trouble })

    // --- requests and streams

    @Test fun readsTheStreamWhateverItsTypeIsCalled() = runBlocking {
        for (type in listOf(null, "application/octet-stream", "application/json")) {
            server.enqueue(says(click).apply { removeHeader("Content-Type"); type?.let { setHeader("Content-Type", it) } })
            assertEquals(Action.ClickNode(0), brain.decide(request()).action, "$type")
        }
    }

    @Test fun decidesWithTheUsualPromptAndParser() = runBlocking {
        server.enqueue(says(click))
        val r = brain.decide(request())
        assertEquals(Action.ClickNode(0), r.action)
        assertEquals(900, r.promptTokens); assertEquals(500, r.cachedTokens); assertEquals(3, r.imageBytes)
        val raw = server.takeRequest()
        assertEquals("/v1/responses", raw.path)
        assertEquals("Bearer tok-1", raw.getHeader("Authorization"))
        val b = Json.parseToJsonElement(raw.body.readUtf8()).jsonObject
        assertEquals(setOf("model", "instructions", "input", "store", "stream", "reasoning"), b.keys)
        assertEquals("false", b["store"].toString()); assertEquals("true", b["stream"].toString())
        val parts = b["input"]!!.jsonArray.single().jsonObject["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("input_text", "input_image", "input_text"), parts.map { it["type"]!!.jsonPrimitive.content })
        assertEquals("data:image/png;base64,AQID", parts[1]["image_url"]!!.jsonPrimitive.content)
    }

    @Test fun onlyCompletedIsAnAnswer() = runBlocking {
        val delta = """{"type":"response.output_text.delta","delta":${esc(click)}}"""
        server.enqueue(sse(delta))
        assertEquals("stream_cut", assertFailsWith<PlanException> { brain.decide(request()) }.code)
        pause.clear(); server.enqueue(sse(delta, """{"type":"response.incomplete","response":{}}"""))
        assertEquals("incomplete", assertFailsWith<PlanException> { brain.decide(request()) }.code)
        pause.clear(); server.enqueue(says(click).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        assertEquals(PlanTrouble.OUTAGE, assertFailsWith<PlanException> { brain.decide(request()) }.trouble)
        pause.clear(); server.enqueue(sse(delta, """{"type":"error","code":"subscription_sharing_usage_unavailable"}"""))
        assertEquals(PlanTrouble.OUTAGE, assertFailsWith<PlanException> { brain.decide(request()) }.trouble)
    }

    @Test fun aRefusedOptionalFieldIsLeftOutOnce() = runBlocking {
        server.enqueue(error(400, "subscription_sharing_unsupported_capability", "reasoning.effort")); server.enqueue(says(click)); server.enqueue(says(click))
        brain.decide(request())
        assertTrue("reasoning" in sent()); assertFalse("reasoning" in sent())
        brain.decide(request())
        assertFalse("reasoning" in sent())
        server.enqueue(error(400, "subscription_sharing_unsupported_capability", "input"))
        assertEquals(PlanTrouble.REJECTED, assertFailsWith<PlanException> { brain.decide(request()) }.trouble)
        sent()
        assertEquals(4, server.requestCount)
    }

    @Test fun aRefusedTokenIsReplacedOnce() = runBlocking {
        server.enqueue(error(401, "x")); server.enqueue(says(click))
        brain.decide(request())
        assertEquals(listOf(null, "tok-1"), rejected)
        assertEquals("Bearer tok-1", server.takeRequest().getHeader("Authorization")); assertEquals("Bearer tok-2", server.takeRequest().getHeader("Authorization"))
        server.enqueue(error(401, "subscription_sharing_invalid_user")); server.enqueue(error(401, "subscription_sharing_invalid_user"))
        assertEquals(PlanTrouble.OUTAGE, assertFailsWith<PlanException> { brain.decide(request()) }.trouble)
        assertEquals(4, server.requestCount)
    }

    @Test fun stopDropsTheRequestAtOnce() = runBlocking {
        server.enqueue(says(click).setHeadersDelay(3, TimeUnit.SECONDS))
        val job = launch(Dispatchers.Default) { brain.decide(request()) }
        withContext(Dispatchers.IO) { assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
        val t0 = System.nanoTime()
        job.cancelAndJoin()
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 1_000)
        assertNull(pause.state(), "STOP is no trouble of the plan")
    }

    @Test fun stopInTheMiddleOfTheAnswer() = runBlocking {
        server.enqueue(says(click).setBodyDelay(3, TimeUnit.SECONDS))
        val job = launch(Dispatchers.Default) { brain.decide(request()) }
        withContext(Dispatchers.IO) { assertNotNull(server.takeRequest(5, TimeUnit.SECONDS)); Thread.sleep(200) }
        val t0 = System.nanoTime()
        job.cancelAndJoin()
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 1_000)
        assertNull(pause.state())
    }

    @Test fun aSlowAnswerIsATimeout() = runBlocking {
        server.enqueue(says(click).setHeadersDelay(3, TimeUnit.SECONDS))
        val body = PlanRequestBody("s", ChatGptBrain.says("u"))
        assertEquals(PlanTrouble.TIMEOUT, assertFailsWith<PlanException> { plan.ask(body, CloudPolicy.Subject.quoting(emptySet()), 100) }.trouble)
        assertEquals(PlanTrouble.TIMEOUT, pause.now()!!.trouble)
        pause.clear(); server.enqueue(says(click).setHeadersDelay(3, TimeUnit.SECONDS))
        assertFailsWith<PlanException> { plan.ask(body, CloudPolicy.Subject.quoting(emptySet()), 100, brief = true) }
        assertNull(pause.now())
    }

    @Test fun modelsOfTheAccount() = runBlocking {
        val list = """{"models":[{"slug":"b","display_name":"Bee","visibility":"list"},{"slug":"h","visibility":"hide"},{"slug":"a","visibility":"list"}]}"""
        server.enqueue(MockResponse().setBody(list))
        assertEquals(listOf(PlanModel("b", "Bee"), PlanModel("a", "a")), client.models())
        // None chosen yet: the first one, and it stays.
        model = null
        server.enqueue(MockResponse().setBody(list)); server.enqueue(says(click))
        brain.decide(request())
        assertEquals("b", model)
    }

    @Test fun closedQuestionsUseAFunctionOrText() = runBlocking {
        server.enqueue(calls("""{"page":"WIFI"}"""))
        assertEquals(SettingsPages.Page.WIFI, brain.choosePage("ネットが変"))
        val tool = sent()["tools"]!!.jsonArray.single().jsonObject
        assertEquals("namespace", tool["type"]!!.jsonPrimitive.content)
        assertEquals("function", tool["tools"]!!.jsonArray.single().jsonObject["type"]!!.jsonPrimitive.content)
        // Functions not accepted: the same question, answered in text.
        server.enqueue(error(400, "subscription_sharing_unsupported_capability", "tools[0]")); server.enqueue(says("""Sure: {"page":"SOUND"}"""))
        assertEquals(SettingsPages.Page.SOUND, brain.choosePage("うるさい"))
        server.enqueue(calls("""{"page":"ABOUT_PHONE","then":"TELL"}"""))
        assertEquals(dev.contralto.core.brain.PageChoice(SettingsPages.Page.ABOUT_PHONE, tell = true), brain.choosePageFor("型番は?"))
        server.enqueue(says("""{"page":"rm -rf","then":"TELL"}"""))
        assertNull(brain.choosePage("x"))
    }

    // --- the mail and calendar questions

    private class HomeAsk(val text: String) : AskModel, ChoiceModel {
        override suspend fun reply(messages: List<AskMessage>) = text
        override suspend fun choose(messages: List<AskMessage>, options: List<String>) = options.last()
    }

    @Test fun askLoopAndSorter() = runBlocking {
        val who = mutableListOf<Pair<Boolean, PlanTrouble?>>()
        val m = ChatGptAskModel(plan, { setOf("com.google.android.gm") }, HomeAsk("home")) { p, t -> who += p to t }
        server.enqueue(says("""{"tool":"answer"}"""))
        assertEquals("""{"tool":"answer"}""", m.reply(listOf(AskMessage("system", "rules"), AskMessage("user", "q"), AskMessage("assistant", "a"), AskMessage("user", "r"))))
        val b = sent()
        assertEquals("rules", b["instructions"]!!.jsonPrimitive.content)
        assertEquals(listOf("user", "assistant", "user"), b["input"]!!.jsonArray.map { it.jsonObject["role"]!!.jsonPrimitive.content })
        server.enqueue(calls("""{"answer":"PUBLIC"}"""))
        assertEquals(AskKind.PUBLIC, AskSorter.sort(m, "祝日いつ"))
        server.enqueue(error(429, "subscription_sharing_usage_limit_exceeded"))
        assertEquals("home", m.reply(listOf(AskMessage("user", "q"))))
        assertEquals(listOf(true to null, true to null, false to PlanTrouble.LIMIT), who)
        // No server and a limit: an error without content.
        assertEquals("chatgpt limit", assertFailsWith<AskModelException> { ChatGptAskModel(plan, { emptySet() }, null).reply(listOf(AskMessage("user", "q"))) }.code)
        // A money app chosen as the mail app: never.
        pause.clear(); val n = server.requestCount
        assertEquals("home", ChatGptAskModel(plan, { setOf("jp.co.rakuten_bank") }, HomeAsk("home")).reply(listOf(AskMessage("user", "q"))))
        assertEquals(n, server.requestCount)
    }

    @Test fun theMailIsReadByTheHomeServerWhenThePlanFails() = runBlocking {
        val pkg = dev.contralto.core.ask.FakePhone.MAIL
        suspend fun read(app: String): dev.contralto.core.ask.AskResult {
            val phone = dev.contralto.core.ask.FakePhone(listOf(dev.contralto.core.ask.FakeMail("早川 理沙", "試食会", "2026-12-14T10:05", "12月22日です。")), waits = false)
            val now = dev.contralto.core.ask.FakePhone.NOW
            val gate = dev.contralto.core.ask.ReadGate(phone, dev.contralto.core.safety.DefaultSafetyPolicy(), pkg, false) { now }
            val home = HomeAsk("""{"tool":"answer","quote":"早川 理沙","from":"早川 理沙","person":"","say":"早川 理沙さんからです"}""")
            return dev.contralto.core.ask.MailByScreen(ChatGptAskModel(plan, { setOf(app) }, home), gate, dev.contralto.core.i18n.Lang.JA, now).answer("試食会のメール、誰から？")
        }
        server.enqueue(says("""{"tool":"scroll","dir":"down"}"""))
        server.enqueue(error(429, "subscription_sharing_usage_limit_exceeded"))
        val r = read(pkg)
        assertEquals(dev.contralto.core.ask.AskEnd.ANSWERED, r.end, r.toString())
        assertEquals(2, r.steps)
        // An app of which nothing may be sent: the plan is not asked at all.
        pause.clear(); val n = server.requestCount
        assertEquals(dev.contralto.core.ask.AskEnd.ANSWERED, read("jp.co.rakuten_bank").end)
        assertEquals(n, server.requestCount)
    }

    // --- what may be sent

    @Test fun privateScreensGoHome() = runBlocking {
        val home = Home(); val f = chain(home)
        val private = listOf(
            request(secure = true), request("jp.ne.paypay.android.app"), request("jp.co.smbc.direct"), request("com.google.android.apps.authenticator2"),
            request("com.x8bit.bitwarden"), request("com.android.vending"), request("com.example.mywallet"), request("com.example.quiet"), request("com.google.android.gms"), request(""),
            request(seen = setOf("jp.co.rakuten.pay")), // a value read there earlier
            request(visible = setOf("com.example.app", "jp.ne.paypay.android.app")), // beside it in a split screen
            request(visible = null),
            request().copy(visiblePackages = null),
        )
        for ((i, r) in private.withIndex()) {
            assertEquals("home", f.decide(r).rawText, "case $i")
            assertEquals("home" to PlanTrouble.PRIVATE, served.last(), "case $i")
        }
        assertEquals(0, server.requestCount)
        assertNull(pause.state())
        assertFailsWith<PlanException> { brain.plan(PlanRequest("x", problem = "y", seenPackages = setOf("jp.ne.paypay.android.app"))) }
        assertEquals(0, server.requestCount)
        // The plan is asked again for the next screen.
        server.enqueue(says(click))
        assertEquals(Action.ClickNode(0), f.decide(request()).action)
        server.enqueue(says(click))
        f.decide(request("com.google.android.gm")) // mail is allowed
        assertEquals(2, server.requestCount)
    }

    /** Until 12-28 "Why is the sky blue?" was refused as a screen of an unknown app. Nothing but the words may go out that way. */
    @Test fun aGeneralQuestionGoesOutWithoutAScreen() = runBlocking {
        val home = Home(); val f = chain(home)
        val bare = BrainRequest("空はなぜ青い？", ScreenSnapshot("", null, 1000, 2000, emptyList()), null, emptyList(), withoutScreen = true)
        val s = screen("com.example.app")
        for ((i, r) in listOf(
            bare.copy(withoutScreen = false), bare.copy(screen = bare.screen.copy(nodes = s.nodes)), bare.copy(screen = bare.screen.copy(secure = true)),
            bare.copy(screen = bare.screen.copy(packageName = "jp.co.smbc.direct")), bare.copy(screenshotPng = byteArrayOf(1)), bare.copy(lateScreenshot = { byteArrayOf(1) }),
            bare.copy(memory = mapOf("a" to "123")), bare.copy(historyResults = listOf("\"残高\" opened")), bare.copy(seenPackages = setOf("jp.co.smbc.direct")),
        ).withIndex()) assertEquals("home", f.decide(r).rawText, "case $i")
        assertEquals(0, server.requestCount)
        server.enqueue(says("""{"action":"answer","text":"光が散るからです","source":"general"}"""))
        assertEquals(Action.Answer("光が散るからです"), f.decide(bare).action)
        val body = sent().toString()
        assertTrue("空はなぜ青い" in body && "Screen: not shown" in body)
    }

    /** What comes to the front while the token is being replaced counts too. */
    @Test fun theLookIsTakenRightBeforeSending() = runBlocking {
        var front = setOf("com.example.app")
        val c = ResponsesClient(OkHttpClient(), { front = setOf("jp.co.smbc.direct"); "t" }, apiBase = "http://127.0.0.1:${server.port}/v1")
        val e = assertFailsWith<PlanException> { c.run("m", PlanRequestBody("s", ChatGptBrain.says("u")), CloudPolicy.Subject.screen(screen("com.example.app"), emptySet()) { front }, 5_000) }
        assertEquals("money_or_auth", e.code)
        assertEquals(0, server.requestCount)
    }

    // --- order, limits, pauses

    @Test fun aLimitPausesAndTheServerTakesOver() = runBlocking {
        val home = Home(); val f = chain(home)
        for (r in listOf(error(429, "subscription_sharing_usage_limit_exceeded"), failed("subscription_sharing_usage_limit_exceeded"))) {
            val n = server.requestCount
            server.enqueue(r)
            assertEquals("home", f.decide(request()).rawText)
            assertEquals("home", f.decide(request()).rawText)
            assertEquals(n + 1, server.requestCount)
            assertFalse(f.isDead("chatgpt"))
            // Remembered over a restart.
            assertEquals(PlanTrouble.LIMIT, PlanPause({ stored }, {}, { now }).now()!!.trouble)
            pause.networkChanged(); assertNotNull(pause.now())
            now += PlanPause.LIMIT_MS
            server.enqueue(says(click))
            assertEquals(Action.ClickNode(0), f.decide(request()).action)
            assertNull(stored)
        }
        assertEquals("home" to PlanTrouble.LIMIT, served[0]); assertEquals("home" to PlanTrouble.LIMIT, served[1]); assertEquals("chatgpt" to null, served[2])
    }

    @Test fun outagesBackOffAndBlocksWait() = runBlocking {
        val home = Home(); val f = chain(home)
        for (min in listOf(1, 2, 4, 8, 15, 15)) {
            server.enqueue(error(503, "subscription_sharing_usage_unavailable"))
            f.decide(request())
            assertEquals(now + min * 60_000L, pause.now()!!.untilMs)
            now += min * 60_000L
            assertNull(pause.now())
        }
        server.enqueue(error(503, "")); f.decide(request()); pause.networkChanged(); assertNull(pause.now())
        server.enqueue(error(403, "subscription_sharing_user_not_eligible")); f.decide(request())
        now += 30L * 24 * 3_600_000
        assertEquals(PlanTrouble.BLOCKED, pause.now()!!.trouble)
        assertNull(pause.now()!!.untilMs)
    }

    @Test fun offOrSignedOutNothingIsAsked() = runBlocking {
        val home = Home(); val f = chain(home)
        enabled = false; f.decide(request())
        enabled = true; status = PlanAuth.Status.ENDED; f.decide(request())
        assertEquals(0, server.requestCount)
        assertEquals(listOf<Pair<String, PlanTrouble?>>("home" to PlanTrouble.SIGN_IN, "home" to PlanTrouble.SIGN_IN), served)
        // Nothing else to ask: the reason is what the caller gets.
        val alone = FailoverBrain(listOf(FailoverBrain.Endpoint("chatgpt", brain, pass = plan::unready)))
        assertFailsWith<BrainPassException> { alone.decide(request()) }
        // The server is down too: that is the message.
        home.up = false
        assertFalse(assertFailsWith<BrainException> { f.decide(request()) } is BrainPassException)
    }

    @Test fun theChangeIsToldOnce() {
        val n = ServedNote()
        assertNull(n.served(true, null))
        assertEquals(ServedNote.Change(false, PlanTrouble.LIMIT), n.served(false, PlanTrouble.LIMIT))
        assertNull(n.served(false, PlanTrouble.LIMIT))
        assertEquals(ServedNote.Change(true, null), n.served(true, null))
    }
}
