package app.talaria.ui

import app.talaria.Tailscale
import app.talaria.api.HermesClient
import app.talaria.data.AgentConfig
import app.talaria.fake.FakeHermes
import app.talaria.ui.agents.AgentHealth
import app.talaria.ui.agents.AgentStatus
import app.talaria.ui.agents.Reach
import app.talaria.ui.agents.ReachFix
import app.talaria.ui.agents.backWords
import app.talaria.ui.agents.reachLine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #203: the words for how an agent is, and what [AgentHealth] keeps of it. */
class ReachRulesTest {
    private val far = AgentConfig("a", "Cloud", "https://cloud.tail1.ts.net:8443", 0L)
    private val near = AgentConfig("b", "Local", "https://192.168.1.5:8443", 0L)

    @Test fun eachStateHasItsWords() {
        fun line(s: AgentStatus?, a: AgentConfig = far) = reachLine(a, s).let { Triple(it.words, it.short, it.fix) }
        assertEquals(Triple("Cloud is ready", "Online", null), line(AgentStatus(Reach.Online)))
        assertEquals(Triple("Checking Cloud…", "Checking…", null), line(null)); assertEquals(line(null), line(AgentStatus(Reach.Checking)))
        assertEquals(Triple("Tailscale is off, so Cloud can't be reached.", "Tailscale is off", ReachFix.OpenTailscale), line(AgentStatus(Reach.Unreachable, tailscaleOff = true)))
        assertEquals(Triple("Can't reach Cloud.", "Unreachable", ReachFix.TryAgain), line(AgentStatus(Reach.Unreachable)))
        assertEquals("not through Tailscale", Triple("Can't reach Local.", "Unreachable", ReachFix.TryAgain), line(AgentStatus(Reach.Unreachable, tailscaleOff = true), near))
        assertEquals(Triple("Cloud rejected the key.", "Key rejected", null), line(AgentStatus(Reach.KeyRejected)))
        assertEquals(Triple("Couldn't read Cloud's key on this phone.", "Couldn't read the key on this phone", null), line(AgentStatus(Reach.KeyUnreadable)))
    }

    @Test fun readyIsOnlySaidOfAnAgentThatAnswered() {
        for (r in Reach.entries) for (again in listOf(false, true)) for (off in listOf(false, true)) for (a in listOf(far, near, null))
            assertEquals("$r $again $off", r == Reach.Online && !again && a != null, "ready" in reachLine(a, AgentStatus(r, rechecking = again, tailscaleOff = off)).words)
        assertFalse("ready" in reachLine(far, null).words)
    }

    @Test fun whichAddressesGoThroughTailscale() {
        for (u in listOf("https://m.tail1.ts.net:8443", "https://M.TAIL1.TS.NET/p/x", "https://100.64.0.1", "https://100.127.9.9:8443", "https://[fd7a:115c:a1e0::1]:8443")) assertTrue(u, Tailscale.carries(u))
        for (u in listOf("http://127.0.0.1:8642", "https://192.168.1.5", "https://100.63.0.1", "https://100.128.0.1", "https://ts.net.example.com", "https://hermes.example.com", "nonsense")) assertFalse(u, Tailscale.carries(u))
    }

    @Test fun severalBackAreOneSentence() {
        assertNull(backWords(emptyList())); assertEquals("X is available again.", backWords(listOf("X")))
        assertEquals("X and Y are available again.", backWords(listOf("X", "Y"))); assertEquals("X, Y and Z are available again.", backWords(listOf("X", "Y", "Z")))
    }

    // ---- what is kept ----

    private val one = FakeHermes(); private val two = FakeHermes()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    @After fun tearDown() { scope.cancel(); one.close(); two.close() }
    private lateinit var health: AgentHealth
    private fun client(f: FakeHermes): HermesClient = HermesClient(f.baseUrl.toHttpUrl(), { f.apiKey }, HermesClient.defaultHttp(), onAnswer = { health.answered("a", it) })
    @Volatile private var clock = 0L
    private val yes = MutableStateFlow(true); private val no = MutableStateFlow(false)
    private fun health(clients: (String) -> HermesClient?) = AgentHealth(clients, scope, now = { clock }).also { health = it }
    private fun off(f: FakeHermes, off: Boolean) { f.reachable = !off; if (off) f.dropAllConnections() }

    /** A connection that comes and goes: said once, not each time. Later it is news again. */
    @Test fun comingAndGoingIsNotSaidOverAndOver() = runBlocking {
        val c = client(one).let { x -> { _: String -> x } }; val hl = health(c)
        suspend fun flap(): Set<String>? {
            off(one, true); hl.refresh(listOf("a")); assertEquals(Reach.Unreachable, hl.status.value["a"]?.reach); hl.seenOff(listOf("a"))
            off(one, false); hl.refresh(listOf("a")); assertEquals(Reach.Online, hl.status.value["a"]?.reach)
            return withTimeoutOrNull(1_000) { hl.nextBack(yes, no) }
        }
        assertEquals(setOf("a"), flap()); clock += 5_000; assertNull(flap()); clock += AgentHealth.QUIET_MS; assertEquals(setOf("a"), flap())
    }

    @Test fun itIsOnlyGivenInFrontAndUnlocked() = runBlocking {
        val c = client(one).let { x -> { _: String -> x } }; val hl = health(c); val front = MutableStateFlow(false); val locked = MutableStateFlow(true)
        off(one, true); hl.refresh(listOf("a")); hl.seenOff(listOf("a")); off(one, false); hl.refresh(listOf("a"))
        val next = async { hl.nextBack(front, locked) }
        assertNull(withTimeoutOrNull(300) { next.join() }); front.value = true; assertNull(withTimeoutOrNull(300) { next.join() })
        locked.value = false; assertEquals(setOf("a"), withTimeout(3_000) { next.await() })
        assertNull("once", withTimeoutOrNull(300) { hl.nextBack(front, locked) })
    }

    /** Another address: nothing known of the old one is true of it, and it isn't "back" either. */
    @Test fun anEditedAddressStartsAfresh() = runBlocking {
        var c = client(one); val hl = health { c }
        hl.refresh(listOf("a")); assertEquals(Reach.Online, hl.status.value["a"]?.reach)
        two.healthDelayMs = 800; val old = c; c = client(two); val w = launch { hl.refresh(listOf("a")) }
        withTimeout(3_000) { hl.status.first { it["a"]?.reach == Reach.Checking } }
        old.listSessions(0, 1); assertEquals("the old address's answer", Reach.Checking, hl.status.value["a"]?.reach); w.join()
        off(two, true); hl.refresh(listOf("a")); hl.seenOff(listOf("a")); c = client(one); hl.refresh(listOf("a"))
        assertEquals(Reach.Online, hl.status.value["a"]?.reach); assertNull(withTimeoutOrNull(300) { hl.nextBack(yes, no) })
    }

    @Test fun oneCheckAtATime() = runBlocking {
        val c = client(one).let { x -> { _: String -> x } }; val hl = health(c); one.healthDelayMs = 300
        val a = launch { hl.refresh(listOf("a")) }; val b = launch { hl.refresh(listOf("a")) }; a.join(); b.join()
        assertEquals(1, one.requests("GET", "/health").size); assertEquals("0.23.4", hl.status.value["a"]?.version)
    }

    /** An answer in the second after a change may be from before it: not "ready" until the check that is due has said so. */
    @Test fun rightAfterAChangeAnAnswerIsntEnough() = runBlocking {
        val c = client(one).let { x -> { _: String -> x } }; val hl = health(c); hl.refresh(listOf("a"))
        scope.launch { hl.checkAgain({ listOf("a") }) { true } }.join(); assertEquals(true, hl.status.value["a"]?.rechecking)
        hl.answered("a", c("a")); scope.launch { }.join()
        assertEquals("the check is still to come", true, hl.status.value["a"]?.rechecking); assertEquals(1, one.requests("GET", "/health").size)
        withTimeout(5_000) { hl.status.first { it["a"]?.rechecking == false } }
        assertEquals(Reach.Online, hl.status.value["a"]?.reach); assertEquals(2, one.requests("GET", "/health").size)
    }

    /** A check that began before the agent answered something, and then fails: the answer is newer. */
    @Test fun anAnswerBeatsAnOlderCheck() = runBlocking {
        val c = client(one).let { x -> { _: String -> x } }; val hl = health(c); hl.refresh(listOf("a")); one.healthDelayMs = 800
        val w = launch { hl.refresh(listOf("a")) }; withTimeout(3_000) { hl.status.first { it["a"]?.rechecking == true } }; delay(200)
        hl.answered("a", c("a")); scope.launch { }.join(); off(one, true); w.join()
        assertEquals(Reach.Online, hl.status.value["a"]?.reach); assertEquals(false, hl.status.value["a"]?.rechecking)
    }

    /** One answers half a second after the other: still one message. */
    @Test fun thoseBackWithTheSameCheckAreGivenTogether() = runBlocking {
        val both = mapOf("a" to client(one), "b" to client(two)); val ids = both.keys.toList(); val hl = health { both[it] }
        off(one, true); off(two, true); hl.refresh(ids); hl.seenOff(ids); assertEquals(listOf(Reach.Unreachable, Reach.Unreachable), ids.map { hl.status.value[it]?.reach })
        off(one, false); off(two, false); two.healthDelayMs = 500; val w = launch { hl.refresh(ids) }
        assertEquals(setOf("a", "b"), withTimeout(5_000) { hl.nextBack(yes, no) }); w.join()
    }

    /** The address changes while the old one is being checked: the new one gets a check of its own, not "Checking" for good. */
    @Test fun anAddressEditedDuringACheckIsCheckedItself() = runBlocking {
        var c = client(one); val hl = health { c }; one.healthDelayMs = 600; val w = launch { hl.refresh(listOf("a")) }
        withTimeout(3_000) { hl.status.first { it["a"]?.reach == Reach.Checking } }; delay(200); c = client(two); w.join()
        assertEquals(Reach.Online, hl.status.value["a"]?.reach); assertEquals(1, two.requests("GET", "/health").size)
    }
}
