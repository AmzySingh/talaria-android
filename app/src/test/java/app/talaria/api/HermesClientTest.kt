package app.talaria.api

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Error mapping and request shapes, with OkHttp's MockWebServer. */
class HermesClientTest {
    private val server = MockWebServer()
    private lateinit var client: HermesClient

    @Before fun setUp() { server.start(); client = HermesClient(server.url("/p/work/"), { "k" }, HermesClient.defaultHttp()) }
    @After fun tearDown() = server.shutdown()

    private fun err(code: Int, errCode: String, vararg headers: Pair<String, String>) = MockResponse().setResponseCode(code)
        .setBody("""{"error":{"message":"m","type":"invalid_request_error","param":null,"code":"$errCode"}}""")
        .apply { headers.forEach { (k, v) -> addHeader(k, v) } }

    private fun expect(kind: ApiException.Kind, block: suspend () -> Unit): ApiException = runBlocking {
        try { block(); fail("expected $kind"); throw IllegalStateException() } catch (e: ApiException) { assertEquals(kind, e.kind); e }
    }

    @Test fun profileBaseUrlAndAuthHeader() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"object":"list","data":[{"id":"api_1","title":"T","last_active":1795950000.5,"pinned":true}],"has_more":true}"""))
        val page = client.listSessions(30)
        val r = server.takeRequest()
        assertEquals("/p/work/api/sessions?limit=30&offset=30&source=api_server", r.path)
        assertEquals("Bearer k", r.getHeader("Authorization"))
        assertTrue(page.has_more); assertEquals(1795950000.5, page.data[0].last_active!!, 0.0)
    }

    /** A redirect is never followed: the key (and the words) go only to the address the owner gave. */
    @Test fun aRedirectIsNotFollowed() {
        val other = MockWebServer().apply { start() }
        try {
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", other.url("/api/sessions").toString()))
            runCatching { runBlocking { client.listSessions(30) } }
            assertEquals("the other server was never asked", 0, other.requestCount)
            assertEquals(1, server.requestCount)
        } finally { other.shutdown() }
    }

    /** An answer too large to hold (a wrong address serving a big file) is refused, not read into memory. */
    @Test fun aHugeAnswerIsRefused() {
        server.enqueue(MockResponse().setBody(okio.Buffer().write(ByteArray((HermesClient.MAX_BODY + 10).toInt()) { 'a'.code.toByte() })))
        val e = expect(ApiException.Kind.Server) { client.listSessions(30) }
        assertTrue(e.said!!.contains("too large"))
    }

    @Test fun healthHasNoAuth() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"status":"ok","platform":"hermes-agent","version":"0.23.4"}"""))
        assertEquals("0.23.4", client.health().version)
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test fun errorKinds() {
        server.enqueue(err(401, "invalid_api_key")); expect(ApiException.Kind.Unauthorized) { client.capabilities() }
        server.enqueue(err(404, "run_not_found")); expect(ApiException.Kind.NotFound) { client.runStatus("r") }
        server.enqueue(err(409, "stale_generation")).also { }
        val stale = expect(ApiException.Kind.Conflict) { client.approve("r", Prompt(Prompt.Kind.Approval, "p", 1), "once") }
        assertEquals("stale_generation", stale.code)
        server.enqueue(err(503, "runtime_draining", "Retry-After" to "7"))
        val draining = expect(ApiException.Kind.Unavailable) { client.startRun(kotlinx.serialization.json.JsonPrimitive("x"), "s", "key") }
        assertEquals(7L, draining.retryAfterS)
        server.enqueue(err(429, "rate_limit_exceeded", "Retry-After" to "1")); expect(ApiException.Kind.RateLimited) { client.startRun(kotlinx.serialization.json.JsonPrimitive("x"), "s", "key") }
        server.enqueue(err(409, "run_not_accepting_steer")); assertEquals("run_not_accepting_steer", expect(ApiException.Kind.Conflict) { client.steer("r", "t") }.code)
        server.enqueue(err(409, "session_active_turn")); expect(ApiException.Kind.Conflict) { client.deleteSession("s") }
        server.enqueue(MockResponse().setBody("not json")); expect(ApiException.Kind.Server) { client.capabilities() }
    }

    /** Council: nothing is posted twice by the HTTP layer, whatever the answer says about trying again. */
    @Test fun aPostIsPostedOnce() {
        val p = Prompt(Prompt.Kind.Approval, "p", 1)
        for ((i, post) in listOf<suspend () -> Unit>({ client.steer("r", "t") }, { client.approve("r", p, "once") }, { client.clarify("r", p, "a") }, { client.stop("r") }).withIndex()) for (code in listOf(408, 503)) {
            val before = server.requestCount
            server.enqueue(err(code, "x", "Retry-After" to "0")); server.enqueue(MockResponse().setBody("{}"))
            runBlocking { runCatching { post() } }
            assertEquals("$i $code", before + 1, server.requestCount)
            runBlocking { runCatching { client.capabilities() } } // uses up the answer that must not have been asked for
        }
    }

    @Test fun startRunSendsKeyAndReadsReplayHeader() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(202).addHeader("Idempotency-Replayed", "true").setBody("""{"run_id":"run_1","status":"running"}"""))
        val started = client.startRun(kotlinx.serialization.json.JsonPrimitive("hello"), "api_1", "idem-123", model = "m", provider = "p", modelOptions = null)
        val r = server.takeRequest()
        assertEquals("idem-123", r.getHeader("Idempotency-Key"))
        assertTrue(started.replayed)
        assertEquals("""{"input":"hello","session_id":"api_1","model":"m","provider":"p"}""", r.body.readUtf8())
    }

    @Test fun messagesUseLatestPagingWithoutInlineImages() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"object":"list","data":[{"id":5,"role":"assistant","content":[{"type":"text","text":"hi"},{"type":"image_url"}],"display_kind":null}]}"""))
        val page = client.messages("api_1", 30, 60)
        assertEquals("/p/work/api/sessions/api_1/messages?order=latest&limit=30&offset=60", server.takeRequest().path)
        assertEquals("hi", page.data[0].text); assertEquals(1, page.data[0].imageCount)
    }

    /** A row's time (seconds), read from an answer that began [beganAgoS] ago and has only now been read whole ([tookMs] after it was asked for, by the phone's clock), from an agent whose clock is [aheadS] ahead. */
    private fun timeRead(rowS: Long, beganAgoS: Long, aheadS: Long = 0, tookMs: Long = 200): Double = runBlocking {
        val came = (System.currentTimeMillis() / 1000 - beganAgoS) * 1000 + 500 // the answer's date has whole seconds only: never quite the same
        val slow = HermesClient.defaultHttp().newBuilder().addInterceptor { c -> c.proceed(c.request()).newBuilder().sentRequestAtMillis(came - tookMs).receivedResponseAtMillis(came).build() }.build()
        val date = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(java.time.Instant.ofEpochMilli(came + aheadS * 1000).atZone(java.time.ZoneOffset.UTC))
        server.enqueue(MockResponse().setHeader("Date", date).setBody("""{"object":"list","data":[{"id":5,"role":"assistant","content":"hi","timestamp":$rowS}]}"""))
        HermesClient(server.url("/"), { "k" }, slow).messages("api_1").data.single().timestamp!!
    }
    /** The agent's clock is read off its answer as it came in: a long history over a weak link isn't a clock that is behind. */
    @Test fun aSlowAnswerIsNotAClockThatIsBehind() {
        assertEquals(1_795_950_000.0, timeRead(1_795_950_000, beganAgoS = 90), 0.0)
        assertEquals("a clock three hours ahead, however slow the answer", 1_795_950_000.0 - 10_800, timeRead(1_795_950_000, beganAgoS = 90, aheadS = 10_800), 1.5)
        assertEquals("one two minutes behind", 1_795_950_000.0 + 120, timeRead(1_795_950_000, beganAgoS = 0, aheadS = -120), 1.5)
        for (set in listOf(-3_600_000L, 3_600_000L)) assertEquals("the phone's own clock was set right meanwhile", 1_795_950_000.0, timeRead(1_795_950_000, beganAgoS = 0, tookMs = set), 0.0)
    }

    /** #159: what lists messages never keeps a picture's bytes, only that one is there. */
    @Test fun aListOfMessagesKeepsNoPicturesBytes() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"object":"list","data":[
            {"id":5,"role":"user","content":[{"type":"text","text":"Look"},{"type":"image_url","image_url":{"url":"data:image/png;base64,$B64"}},{"type":"image_url","image_url":{"url":"https://example.com/a.png"}}],"timestamp":100},
            {"id":6,"role":"user","content":[{"type":"input_image","image_url":"data:image/svg+xml;base64,$B64"},{"type":"image","source":{"type":"base64","data":"$B64"}}]},
            {"id":7,"role":"tool","tool_call_id":"c","content":[{"type":"text","text":"$B64 in words stays"}]},
            {"id":8,"role":"assistant","content":"Plain words","timestamp":101}]}"""))
        val rows = client.messages("api_1").data
        assertEquals("Look", rows[0].text); assertEquals(2, rows[0].imageCount); assertEquals(100.0, rows[0].timestamp!!, 0.0); assertEquals(2, rows[1].imageCount)
        assertTrue(rows[0].content.toString(), B64 !in rows[0].content.toString()); assertTrue(rows[1].content.toString(), B64 !in rows[1].content.toString())
        assertEquals("$B64 in words stays", rows[2].text); assertEquals("Plain words", rows[3].text)
    }

    /** #159: a step's picture can also come in an object, as Hermes hands it to a model, instead of a list. */
    @Test fun aStepsPictureInAnObjectGoesToo() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"object":"list","data":[{"id":5,"role":"tool","tool_call_id":"c","content":{"_multimodal":true,"content":[{"type":"text","text":"A login page"},{"type":"image_url","image_url":{"url":"data:image/png;base64,$B64"}}],"text_summary":"Looked at it"}}]}"""))
        val kept = client.messages("api_1").data.single().content.toString()
        assertTrue(kept, B64 !in kept); assertTrue(kept, "A login page" in kept && "Looked at it" in kept && "image_url" in kept)
    }

    /** #159: words that sit on a picture's own part are the message's words. */
    @Test fun wordsOnAPicturesPartStay() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"object":"list","data":[{"id":5,"role":"user","content":[{"type":"text","text":"Look: "},{"type":"image_url","text":"the red one","image_url":{"url":"data:image/png;base64,AAAA"}}]}]}"""))
        assertEquals("Look: the red one", client.messages("api_1").data.single().text)
    }
    private companion object { const val B64 = "QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVo=" }

    @Test fun keysWithHiddenCharactersAreRejectedNotCrashing() {
        assertTrue(HermesClient.keyLooksValid("abc-DEF_123.456"))
        assertTrue(!HermesClient.keyLooksValid("abc\u200bdef"))
        assertTrue(!HermesClient.keyLooksValid("“abc”"))
        val bad = HermesClient(server.url("/"), { "abc\u200bdef" }, HermesClient.defaultHttp())
        expect(ApiException.Kind.Unauthorized) { bad.capabilities() } // an ApiException, never a crash
    }

    @Test fun pathIdsCannotEscape() {
        expect(ApiException.Kind.BadRequest) { client.runStatus("../../api/sessions") }
    }

    @Test fun baseUrlRules() {
        assertEquals(null, HermesClient.parseBaseUrl("http://agent.ts.net:8443", allowCleartextLocalhost = true))
        assertEquals(null, HermesClient.parseBaseUrl("http://localhost:8642", allowCleartextLocalhost = false))
        assertEquals("http://localhost:8642/", HermesClient.parseBaseUrl("http://localhost:8642/", allowCleartextLocalhost = true).toString())
        assertEquals("https://h.ts.net:8443/p/a", HermesClient.parseBaseUrl(" https://h.ts.net:8443/p/a/ ", false).toString())
    }
}
