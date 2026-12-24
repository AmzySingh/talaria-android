package app.talaria.api

import app.talaria.fake.FakeHermes
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread

/** #142 review r1: a `/switch/status` answer that stalls or trickles can't hold the call, and cancelling it ends it at once. */
class SwitchStatusTest {
    private val fake = FakeHermes()
    @After fun tearDown() { fake.close(); outside.cancel() }

    /** Not this test's children: a red run must fail, not wait for a read that never ends. */
    private val outside = kotlinx.coroutines.CoroutineScope(Dispatchers.IO)

    private fun client(base: String) = HermesClient(base.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp())

    private fun waitFor(ms: Long, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(20) }
        return cond()
    }

    /** Headers came, then the body stalls: cancelling the asking returns at once and hangs up on the switcher. */
    @Test fun cancellingDuringAStalledBodyEndsTheCallPromptly() = runBlocking {
        fake.switchStall = true
        val job = outside.launch(start = CoroutineStart.UNDISPATCHED) { runCatching { client(fake.baseUrl).switchStatus() } }
        assertTrue("the request is open, its body stalled", waitFor(3_000) { fake.switchOpen.get() == 1 })
        Thread.sleep(300) // well into the body read
        val t0 = System.currentTimeMillis()
        job.cancel()
        assertNotNull("the cancelled asking returns at once, not at the read timeout", withTimeoutOrNull(1_000) { job.join() })
        assertTrue("the switcher's connection is closed", waitFor(1_500) { fake.switchOpen.get() == 0 })
        assertTrue("promptly: ${System.currentTimeMillis() - t0} ms", System.currentTimeMillis() - t0 < 2_000)
    }

    /** A body trickling a byte at a time never meets the read timeout; the whole call still has a short limit. */
    @Test fun aTricklingBodyMeetsTheCallsLimit() = runBlocking {
        val server = ServerSocket(0)
        val serving = thread(isDaemon = true) {
            runCatching {
                server.accept().use { s ->
                    val inp = s.getInputStream().bufferedReader()
                    while (inp.readLine().orEmpty().isNotEmpty()) Unit
                    val out = s.getOutputStream()
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 100000\r\n\r\n{".toByteArray()); out.flush()
                    while (true) { out.write(' '.code); out.flush(); Thread.sleep(200) }
                }
            }
        }
        try {
            val t0 = System.currentTimeMillis()
            val result = outside.async { runCatching { client("http://127.0.0.1:${server.localPort}").switchStatus() } }
            val r = withTimeoutOrNull(HermesClient.SWITCH_CALL_TIMEOUT_MS + 3_000) { result.await() }
            if (r == null) { result.cancel(); fail("still reading after ${System.currentTimeMillis() - t0} ms") }
            val e = r!!.exceptionOrNull()
            assertTrue("a network failure, not a status: $e", e is ApiException && e.kind == ApiException.Kind.Network)
        } finally { server.close(); serving.interrupt() }
    }

    /** The ordinary answer still reads, without the agent's key. */
    @Test fun aStatusIsRead() = runBlocking {
        fake.switchStatus = kotlinx.serialization.json.buildJsonObject { put("current", kotlinx.serialization.json.JsonPrimitive("q")); put("loading", kotlinx.serialization.json.JsonPrimitive("glimmer-1.5")) }
        assertEquals("glimmer-1.5", client(fake.baseUrl).switchStatus().loading)
        assertTrue(fake.requests.filter { it.path == "/switch/status" }.all { it.header("authorization") == null })
    }
}
