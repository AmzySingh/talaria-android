package app.talaria.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.talaria.Networks
import app.talaria.api.HermesClient
import app.talaria.fake.FakeHermes
import app.talaria.run.Timing
import app.talaria.ui.agents.Reach
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** #203: an agent that can't be reached is said to be so, and that it is back; the app finds out by itself, with the app in front. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ReachTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    private val desk = FakeHermes()
    private lateinit var h: UiHarness
    private val toaster = Toaster()
    private val nav = Navigator(Screen.List)
    /** Every message about agents being back, in order. */
    private val back = LinkedHashMap<Long, String>()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    /** Every call the app makes, once each: "Local GET /health". */
    private val calls = CopyOnWriteArrayList<String>()
    @Volatile private var hook: (String) -> Unit = {}
    /** Agents at Tailscale addresses, answered by the fakes. */
    private val http = HermesClient.defaultHttp().newBuilder().addInterceptor(Interceptor { chain ->
        val r = chain.request(); val fake = if (r.url.host.startsWith("local")) local else if (r.url.host.startsWith("cloud")) cloud else if (r.url.host.startsWith("desk")) desk else null
        val what = "${if (fake === cloud) "Cloud" else if (fake === desk) "Desk" else "Local"} ${r.method} ${r.url.encodedPath}"
        calls += what; hook(what)
        if (fake == null) chain.proceed(r)
        else fake.baseUrl.toHttpUrl().let { to -> chain.proceed(r.newBuilder().url(r.url.newBuilder().scheme("http").host(to.host).port(to.port).build()).build()) }
    }).build()

    @After fun tearDown() { gate.countDown(); gates.values.forEach { it.countDown() }; local.close(); cloud.close(); desk.close(); app.talaria.home.HomeSurfaces.live = null; app.talaria.notify.Notifier.private = false }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun step() { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); toaster.plain?.takeIf { "available again" in it.text }?.let { back[it.id] = it.text }; note() }
    override fun until(ms: Long, cond: () -> Boolean) = compose.waitUntil(ms) { step(); cond() }
    /** The app's time and the phone's go on together. */
    private fun pass(ms: Long) { repeat((ms / 20).toInt()) { compose.mainClock.advanceTimeBy(20); step(); Thread.sleep(3) }; compose.waitForIdle() }
    private fun reach(i: Int) = h.graph.health.status.value["agent-$i"]?.reach
    private fun checks(who: String) = calls.count { it == "$who GET /health" } to calls.count { it == "$who GET /v1/capabilities" }

    /** What the screen reader is told by the chat, each time it changes. */
    private val spoken = mutableListOf<String>()
    private var speaking = ""
    private fun note() {
        val now = runCatching { compose.onAllNodes(hasTestTag("announcer"), useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()?.config?.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("") }.getOrNull().orEmpty()
        if (now != speaking) { speaking = now; if (now.isNotEmpty()) spoken += now }
    }

    /** What the phone's network looks like, and its news of the change. */
    private fun networks(vpn: Boolean) {
        val shadow = Shadows.shadowOf(ctx.getSystemService(ConnectivityManager::class.java)); shadow.clearAllNetworks()
        fun add(id: Int, transport: Int) { val n = ShadowNetwork.newInstance(id); shadow.addNetwork(n, null)
            shadow.setNetworkCapabilities(n, ShadowNetworkCapabilities.newInstance().also { Shadows.shadowOf(it).addTransportType(transport) }) }
        add(0, NetworkCapabilities.TRANSPORT_WIFI); if (vpn) add(102, NetworkCapabilities.TRANSPORT_VPN)
        shadow.setDefaultNetworkActive(true)
    }
    private val news get() = h.graph.networks!!
    private var ids = 200
    private fun fresh() = ShadowNetwork.newInstance(ids++)
    /** Another default network, as when a VPN goes on or off. Two of the three listeners are told. */
    private fun changed() = compose.runOnUiThread { fresh().let { news.inUse.onAvailable(it); news.vpns.onAvailable(it) } }
    /** As [pass], in longer steps. */
    private fun long(ms: Long) { repeat((ms / 100).toInt()) { compose.mainClock.advanceTimeBy(100); ShadowLooper.idleMainLooper(80, TimeUnit.MILLISECONDS); step(); Thread.sleep(8) }; compose.waitForIdle() }
    private fun tailscale(on: Boolean) { networks(vpn = on); for (f in listOf(local, cloud)) { f.reachable = on; if (!on) f.dropAllConnections() }; changed() }

    /** [home]: the first agent is on the home network, not at a Tailscale address. */
    private fun start(vararg agents: Pair<String, FakeHermes> = arrayOf("Local" to local, "Cloud" to cloud), home: Boolean = false, fontScale: Float = 1f, wait: Boolean = true, vpn: Boolean = true) {
        networks(vpn); vpnAtStart = vpn
        h = UiHarness(*agents, http = http, observeProcess = true, timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(100, 100)))
        val w = Thread { runBlocking { agents.forEachIndexed { i, (name, f) -> if (!home || i > 0) h.graph.store.upsertAgent(h.graph.store.agentsNow()[i].copy(baseUrl = "https://${name.lowercase()}.tail1.ts.net"), f.apiKey) } } }.apply { start() }
        val end = System.currentTimeMillis() + 10_000 // nothing is drawn yet
        while (!(!w.isAlive && h.graph.agents.value.count { ".ts.net" in it.baseUrl } == agents.size - (if (home) 1 else 0) && !h.graph.locked.value)) { assertTrue("set up in time", System.currentTimeMillis() < end); ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(5) }
        compose.runOnUiThread { h.graph.foreground.value = true }
        compose.runOnUiThread { news.inUse.onAvailable(ShadowNetwork.newInstance(0)); there() }
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { TalariaTheme { TalariaRoot(h.graph, nav, toaster = toaster) } } }
        until { hasTag("newChat") }
        // The first check itself is over, not only its first good answer: another asked for meanwhile would join it.
        if (wait) { until { agents.indices.all { i -> h.graph.health.status.value["agent-$i"].let { it != null && it.reach != Reach.Checking && (it.reach != Reach.Online || it.version != null) } } }; pass(300) }
    }
    /** Android names those there already as the listening starts: no news. */
    private fun there() { news.real.onAvailable(ShadowNetwork.newInstance(0)); if (vpnAtStart) news.vpns.onAvailable(ShadowNetwork.newInstance(102)) }
    private var vpnAtStart = true
    private fun newChat() { compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") } }
    private fun openChat(id: String) { compose.runOnUiThread { nav.push(Screen.Chat("agent-0", app.talaria.api.SessionDto(id))) }; until { hasTag("composer") && has("Hello there.") }; pass(500) }
    private fun chat() = with(local) { newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Hello there.")) }.id }

    // ---- 1, 2: the new chat's line and the agent buttons ----

    @Test fun anAgentThatIsOffIsNeverReady() {
        cloud.reachable = false; start(); newChat(); until { has("Local is ready") }
        compose.onNodeWithTag("choose-agent-1").performClick(); until { has("Can't reach Cloud.") }
        assertFalse(has("Cloud is ready"))
        compose.onNodeWithTag("reachFix").assertHeightIsAtLeast(48.dp).assertIsDisplayed()
        cloud.reachable = true; compose.onNodeWithText("Try again").performClick(); until { has("Cloud is ready") }
    }

    @Test fun withTailscaleOffTheLineAndTheButtonSaySo() {
        start(home = true); tailscale(on = false); until { reach(0) == Reach.Unreachable && reach(1) == Reach.Unreachable }; newChat()
        until { has("Can't reach Local.") } // not through Tailscale: it isn't blamed
        compose.onNodeWithTag("choose-agent-1").performClick(); until { has("Tailscale is off, so Cloud can't be reached.") }
        assertTrue(compose.onAllNodes(hasText("Tailscale is off") and hasAnyAncestor(hasTestTag("choose-agent-1")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodes(hasText("Unreachable") and hasAnyAncestor(hasTestTag("choose-agent-0")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithTag("picker").performClick(); until { hasTag("agent-agent-1") }
        assertTrue("the picker too", compose.onAllNodes(hasText("Tailscale is off", substring = true) and hasAnyAncestor(hasTestTag("agent-agent-1")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("Done").performClick(); pass(500)
        compose.onNodeWithText("Open Tailscale").performClick(); compose.waitForIdle()
        assertEquals("market://details?id=com.tailscale.ipn", Shadows.shadowOf(ctx as android.app.Application).nextStartedActivity.dataString)
    }

    @Test fun aRejectedKeyIsNotReady() { cloud.refuseAll = 401; start(); newChat(); compose.onNodeWithTag("choose-agent-1").performClick(); until { has("Cloud rejected the key.") }; assertFalse(has("Cloud is ready")) }

    /** The answer isn't in yet: checking, not ready. */
    private val gate = CountDownLatch(1)
    @Test fun whileItIsBeingCheckedItIsNotReady() {
        start(); newChat(); until { has("Local is ready") }
        hook = { if (it == "Local GET /health") gate.await(20, TimeUnit.SECONDS) }
        changed(); until { has("Checking Local…") }; pass(1_500); assertTrue(has("Checking Local…")); assertFalse(has("Local is ready"))
        gate.countDown(); until { has("Local is ready") }
    }

    /** 0.0.3: back in the app, or on another network, all are asked anew and answer one by one. The buttons stay where they are, so a tap on a name gives that agent. */
    private val gates = java.util.concurrent.ConcurrentHashMap<String, CountDownLatch>()
    private fun theButtonsStay(names: List<String>, asked: () -> Unit) {
        start(*names.map { it to mapOf("Local" to local, "Cloud" to cloud, "Desk" to desk).getValue(it) }.toTypedArray()); newChat(); until { has("Local is ready") }; pass(1_000)
        fun places() = names.indices.map { compose.onNodeWithTag("choose-agent-$it").fetchSemanticsNode().boundsInRoot }
        fun waiting(i: Int) = h.graph.health.status.value.getValue("agent-$i").rechecking
        val at = places()
        fun orders(of: List<Int>): List<List<Int>> = if (of.size < 2) listOf(of) else of.flatMap { x -> orders(of - x).map { listOf(x) + it } }
        hook = { w -> if (w.endsWith(" GET /health")) gates[w.substringBefore(' ')]?.await(20, TimeUnit.SECONDS) }
        for (order in orders(names.indices.toList())) {
            names.forEach { gates[it] = CountDownLatch(1) }
            asked(); until { names.indices.all(::waiting) }; pass(1_300); assertTrue("$order", names.indices.all(::waiting)); assertEquals("$order: all asked", at, places())
            for (i in order) { gates.getValue(names[i]).countDown(); until { !waiting(i) }; compose.waitForIdle(); assertEquals("$order: $i answered", at, places()) }
            pass(500)
        }
        compose.onRoot().performTouchInput { click(at.last().center) }; until { has("${names.last()} is ready") }
    }
    private fun away() { compose.runOnUiThread { h.graph.foreground.value = false }; pass(1_500); changed(); pass(200); compose.runOnUiThread { h.graph.foreground.value = true } }
    @Test fun backInTheAppTwoButtonsStay() = theButtonsStay(listOf("Local", "Cloud"), ::away)
    @Test fun backInTheAppThreeButtonsStay() = theButtonsStay(listOf("Local", "Cloud", "Desk"), ::away)
    @Test fun onAnotherNetworkTwoButtonsStay() = theButtonsStay(listOf("Local", "Cloud")) { changed() }
    @Test fun onAnotherNetworkThreeButtonsStay() = theButtonsStay(listOf("Local", "Cloud", "Desk")) { changed() }

    // ---- 3: the open chat ----

    @Test fun anOpenChatSaysItAndTakesItBack() {
        val s = chat(); start(); openChat(s); assertFalse(hasTag("reachStrip"))
        tailscale(on = false); until { hasTag("reachStrip") && has("Tailscale is off, so Local can't be reached.") }
        compose.onNodeWithTag("reachFix").assertHeightIsAtLeast(48.dp).assertIsDisplayed()
        tailscale(on = true); until { !hasTag("reachStrip") }
    }

    /** The card of a message that wasn't sent says it: not twice. */
    @Test fun anErrorCardThatSaysItIsEnough() {
        val s = chat(); start(); openChat(s); tailscale(on = false); until { hasTag("reachStrip") }
        compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick()
        until(20_000) { hasTag("errorCard") }; until { !hasTag("reachStrip") }
        assertEquals(1, compose.onAllNodes(hasText("can't be reached", substring = true)).fetchSemanticsNodes().size)
    }

    @Test @Config(qualifiers = "w320dp-h400dp-night-xhdpi") // about what the keyboard leaves
    fun atTwiceTheTextSizeTheBoxStaysWhereItWas() {
        val s = chat(); start(fontScale = 2f); openChat(s)
        fun top(t: String) = compose.onNodeWithTag(t).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("composer").performTextInput("a"); pass(300); val box = top("composer"); val send = top("send")
        tailscale(on = false); until { hasTag("reachStrip") }; pass(300)
        assertEquals(box, top("composer")); assertEquals(send, top("send"))
        val strip = compose.onNodeWithTag("reachStrip").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("$strip over $box", strip.bottom <= box.top + 1 && strip.height > 0)
        assertTrue("it leaves room for the conversation: $strip", strip.height <= with(compose.density) { 130.dp.toPx() })
    }

    /** A check in between that finds the same says nothing. */
    @Test fun theScreenReaderIsToldOnce() {
        val s = chat(); start(); openChat(s); tailscale(on = false); until { spoken.any { "Local can't be reached" in it } }
        changed(); pass(5_000); changed(); pass(5_000)
        assertEquals(listOf("Tailscale is off, so Local can't be reached."), spoken.filter { "reach" in it })
    }

    // ---- 4: it corrects itself ----

    @Test fun offAndOnAgainWithoutATap() {
        start(); newChat(); until { has("Local is ready") }
        tailscale(on = false); until { has("Tailscale is off, so Local can't be reached.") && reach(1) == Reach.Unreachable }; pass(200); assertFalse(has("ready"))
        tailscale(on = true); until { has("Local is ready") }
        until { back.isNotEmpty() }; pass(6_000)
        assertEquals("both, in one message, once", listOf("Local and Cloud are available again."), back.values.toList())
    }

    /** No network at all is news too. */
    @Test fun theNetworkGoneIsAChange() {
        start(); newChat(); until { has("Local is ready") }
        local.reachable = false; local.dropAllConnections()
        compose.runOnUiThread { news.inUse.onLost(fresh()) }
        until { has("Can't reach Local.") }
    }

    /** Changes close together are one check. */
    @Test fun quicklyOffAndOnIsOneCheckAndNoMessage() {
        start(); newChat(); until { has("Local is ready") }; val (a, b) = checks("Local")
        tailscale(on = false); pass(300); tailscale(on = true); pass(300); changed(); pass(4_000)
        assertEquals(a + 1 to b + 1, checks("Local")); assertTrue(has("Local is ready")); assertEquals(emptyMap<Long, String>(), back)
    }

    @Test fun awayNothingIsAskedAndComingBackAsksOnce() {
        start(); newChat(); until { has("Local is ready") }; pass(500); calls.clear()
        compose.runOnUiThread { h.graph.foreground.value = false }; changed(); pass(3_000)
        assertEquals("away", emptyList<String>(), calls.toList())
        compose.runOnUiThread { h.graph.foreground.value = true }; pass(5_000)
        assertEquals(1 to 1, checks("Local")); assertEquals(1 to 1, checks("Cloud"))
        pass(20_000); assertEquals("nothing on a timer", 1 to 1, checks("Local"))
    }

    /** Left within the second: not asked from behind another app. */
    @Test fun leftBeforeTheCheckNothingIsAsked() {
        start(); newChat(); until { has("Local is ready") }; pass(500); calls.clear()
        changed(); pass(200); compose.runOnUiThread { h.graph.foreground.value = false }; pass(3_000)
        assertEquals(emptyList<String>(), calls.toList())
    }

    // ---- the networks themselves ----

    /** Tailscale stays the app's network, whatever happens to Wi-Fi under it. */
    @Test fun underAVpnThatStaysTheNetworkGoesAndReturns() {
        start("Local" to local); newChat(); until { has("Local is ready") }
        compose.runOnUiThread { there() }; val (n, _) = checks("Local"); pass(3_000); assertEquals("those there already are no news", n, checks("Local").first)
        local.reachable = false; local.dropAllConnections(); compose.runOnUiThread { news.real.onLost(ShadowNetwork.newInstance(0)) }
        until { has("Can't reach Local.") }; long(30_000) // nothing looks by itself any more
        val m = checks("Local").first; local.reachable = true; long(5_000); assertEquals(m, checks("Local").first); assertTrue(has("Can't reach Local."))
        compose.runOnUiThread { news.real.onAvailable(fresh()) }; until { has("Local is ready") }; pass(3_000)
        assertEquals("one check", m + 1, checks("Local").first); assertEquals(listOf("Local is available again."), back.values.toList())
    }

    /** A Tailscale Android doesn't make the app's network. (The test phone's own networks stay as they are: changing them is news to every listener.) */
    @Test fun aVpnThatIsntTheDefaultComesAndGoes() {
        local.reachable = false; start("Local" to local); newChat(); until { has("Can't reach Local.") }; pass(1_500) // what was asked at the start is done
        val vpn = fresh(); local.reachable = true; pass(3_000); assertTrue("not by itself", has("Can't reach Local."))
        compose.runOnUiThread { news.vpns.onAvailable(vpn) }; until { has("Local is ready") }; pass(500)
        local.reachable = false; local.dropAllConnections(); pass(3_000); assertTrue("not by itself", has("Local is ready"))
        compose.runOnUiThread { news.vpns.onLost(vpn) }; until { has("Can't reach Local.") }
    }

    @Test fun bothKindsAreListenedToWithOrWithoutInternet() {
        start(); val all = Shadows.shadowOf(ctx.getSystemService(ConnectivityManager::class.java)).networkCallbacks
        assertTrue(all.containsAll(listOf(news.inUse, news.real, news.vpns)))
        val (real, vpns) = Networks.realOnes() to Networks.vpnsOnly()
        for (q in listOf(real, vpns)) assertFalse(q.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        assertFalse(vpns.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)); assertTrue(vpns.hasTransport(NetworkCapabilities.TRANSPORT_VPN)); assertTrue(real.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
        val mine = listOf(news.inUse, news.real, news.vpns); news.stop()
        assertTrue(Shadows.shadowOf(ctx.getSystemService(ConnectivityManager::class.java)).networkCallbacks.none { it in mine })
    }

    /** A running task's stream is taken up again once when its way may be gone, not for a network more; nothing is sent. */
    @Test fun aRunningStreamIsTakenUpAgainOnlyWhenItsWayMayBeGone() {
        val s = chat(); start("Local" to local); openChat(s)
        compose.runOnUiThread { h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[0], s, "check disks", app.talaria.run.ModelChoice(null, null, null))) }
        fun streams() = calls.count { it.startsWith("Local GET ") && it.endsWith("/events") }
        until { local.runs.isNotEmpty() && streams() == 1 }; pass(1_000); calls.clear()
        val more = fresh(); compose.runOnUiThread { news.real.onAvailable(more) }; pass(3_000); assertEquals("one more network", 0, streams())
        compose.runOnUiThread { news.real.onLost(more); news.real.onLost(ShadowNetwork.newInstance(0)) }; pass(2_000); assertEquals("none left", 0, streams())
        compose.runOnUiThread { news.real.onAvailable(fresh()) }; until { streams() == 1 }; pass(3_000); assertEquals("back", 1, streams())
        fresh().let { n -> compose.runOnUiThread { news.inUse.onAvailable(n) }; pass(200); compose.runOnUiThread { news.vpns.onAvailable(n) } }
        until { streams() == 2 }; pass(3_000); assertEquals("told twice, taken up once", 2, streams())
        local.latestRun().finish(output = "Plenty of space."); until { has("Plenty of space.") }
        assertEquals(emptyList<String>(), calls.filter { " GET " !in it }); assertEquals(1, local.runs.size)
    }

    // ---- not there yet: looked at again ----

    @Test fun anAgentThatStaysOffIsLookedAtThreeTimesMore() {
        cloud.refuseAll = 401; start(); newChat(); until { has("Local is ready") }; pass(500)
        local.reachable = false; local.dropAllConnections(); calls.clear(); changed(); long(90_000)
        assertEquals("one check, three looks", 4, checks("Local").first); assertEquals("a rejected key isn't looked at again", 1, checks("Cloud").first); assertTrue(has("Can't reach Local."))
    }

    /** Tailscale takes some seconds: found by itself, the words and Try again staying until then. */
    @Test fun thereOnlyAtTheSecondLookItIsFoundByItself() {
        start("Local" to local); newChat(); until { has("Local is ready") }; pass(500)
        val fails = AtomicInteger(2); hook = { if (it == "Local GET /health" && fails.getAndDecrement() > 0) throw IOException("not up yet") }
        calls.clear(); changed(); until { has("Can't reach Local.") }
        var n = 0; while (!has("Local is ready")) { assertTrue("no flicker", has("Can't reach Local.") && hasTag("reachFix")); pass(100); assertTrue("in time", n++ < 150) }
        assertEquals(3, checks("Local").first); long(60_000); assertEquals("no third look", 3, checks("Local").first)
        assertEquals(listOf("Local is available again."), back.values.toList())
    }

    /** By Open Tailscale: it is turned on with the app away, and isn't up yet on coming back. Away nothing is looked at. */
    @Test fun backFromTailscaleItIsLookedAtAgain() {
        start("Local" to local); newChat(); until { has("Local is ready") }; tailscale(on = false); until { has("Tailscale is off, so Local can't be reached.") }; pass(300); calls.clear()
        compose.runOnUiThread { h.graph.foreground.value = false }; long(30_000); assertEquals("away", emptyList<String>(), calls.toList())
        val fails = AtomicInteger(1); hook = { if (it == "Local GET /health" && fails.getAndDecrement() > 0) throw IOException("not up yet") }
        tailscale(on = true); compose.runOnUiThread { h.graph.foreground.value = true }; until { has("Local is ready") && back.isNotEmpty() }
        assertEquals(2, checks("Local").first)
    }

    @Test fun aNewerChangeStartsTheLooksAfresh() {
        start("Local" to local); newChat(); until { has("Local is ready") }; pass(500); local.reachable = false; local.dropAllConnections(); calls.clear()
        changed(); long(6_000); assertEquals("a check and one look", 2, checks("Local").first); changed(); long(60_000); assertEquals("and four more", 6, checks("Local").first)
    }

    /** One a little after the other, found by the same look: one message. */
    @Test fun twoFoundByTheSameLookAreOneMessage() {
        start(); newChat(); until { has("Local is ready") }; for (f in listOf(local, cloud)) { f.reachable = false; f.dropAllConnections() }
        changed(); until { has("Can't reach Local.") && reach(1) == Reach.Unreachable }; pass(300)
        for (f in listOf(local, cloud)) f.reachable = true; cloud.healthDelayMs = 100
        until { back.isNotEmpty() }; pass(4_000); assertEquals(listOf("Local and Cloud are available again."), back.values.toList())
    }

    // ---- what couldn't be read ----

    @Test fun theListIsReadAgainOnceWhenItsAgentsAreBack() {
        chat(); for (f in listOf(local, cloud)) f.reachable = false; start(vpn = false); until { has("Tailscale is off, so Local, Cloud can't be reached") }; pass(500); calls.clear()
        tailscale(on = true); until { has("Web server") && !has("can't be reached") }; pass(4_000)
        for (who in listOf("Local", "Cloud")) assertEquals(who, 1, calls.count { it == "$who GET /api/sessions" })
        assertEquals(emptyList<String>(), calls.filter { " GET " !in it })
    }

    /** Its list still can't be read, though it answers a check: asked once, not round and round. */
    @Test fun aListThatKeepsFailingIsAskedForOnce() {
        hook = { if (it == "Local GET /api/sessions") throw IOException("no") }; local.reachable = false; start("Local" to local); until { has("Local is unreachable") }; pass(500); calls.clear()
        local.reachable = true; changed(); until { reach(0) == Reach.Online }; long(40_000)
        assertEquals(1, calls.count { it == "Local GET /api/sessions" })
    }

    @Test fun aChatThatCouldntBeLoadedIsReadOnceItsAgentIsBack() {
        val s = chat(); local.reachable = false; start("Local" to local, vpn = false)
        compose.runOnUiThread { nav.push(Screen.Chat("agent-0", app.talaria.api.SessionDto(s))) }; until { hasTag("openTailscale") && has("Tailscale is off, so Local can't be reached.") }; pass(500); calls.clear()
        tailscale(on = true); until { has("Hello there.") && !has("can't be reached") }; pass(4_000)
        assertEquals(1, calls.count { it == "Local GET /api/sessions/$s" }); assertEquals(emptyList<String>(), calls.filter { " GET " !in it })
    }

    // ---- late answers ----

    @Test fun anOldFailureDoesntUndoAnAnswerSince() {
        start(); hook = { if (it == "Local GET /health") { gate.await(20, TimeUnit.SECONDS); throw IOException("too late") } }
        val n = checks("Local").first; h.scope.launch { h.graph.health.refresh(listOf("agent-0")) }; until { checks("Local").first > n }
        val w = Thread { runBlocking { h.graph.client("agent-0")!!.listSessions(0, 1) } }.apply { start() }; until { !w.isAlive }; pass(200)
        gate.countDown(); pass(1_500)
        assertEquals(Reach.Online, reach(0))
    }

    @Test fun anOldCheckDoesntOverwriteANewerOne() {
        start(); var first = true
        hook = { if (it == "Local GET /health" && first) { first = false; gate.await(20, TimeUnit.SECONDS); throw IOException("too late") } }
        val n = checks("Local").first; h.scope.launch { h.graph.health.refresh(listOf("agent-0")) }; until { checks("Local").first > n }
        changed(); pass(2_500); assertEquals("asked anew, not waited for", n + 2, checks("Local").first); gate.countDown(); pass(1_500)
        assertEquals(Reach.Online, reach(0))
    }

    /** The agent answers what is asked with its key: it is there, though its check says nothing. */
    @Test fun aGoodAnswerIsProofEnough() {
        chat(); hook = { if (it == "Local GET /health") throw IOException("no") }; start(wait = false)
        until { has("Web server") }; pass(1_000); assertEquals(Reach.Online, reach(0))
    }

    // ---- 5: "available again" ----

    @Test fun neverSeenAsUnreachableNothingIsSaid() {
        start(); newChat(); until { has("Local is ready") }
        // Off and on again with the app away: it was never on screen.
        compose.runOnUiThread { h.graph.foreground.value = false }; tailscale(on = false); pass(2_000); tailscale(on = true)
        compose.runOnUiThread { h.graph.foreground.value = true }; until { has("Local is ready") }; pass(4_000)
        assertEquals(emptyMap<Long, String>(), back)
    }

    /** With Find open the chat doesn't say it, so there is nothing to take back. */
    @Test fun notShownItWasntSeen() {
        val s = chat(); start("Local" to local); openChat(s)
        compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Find in chat") }; compose.onNodeWithText("Find in chat").performClick(); until { hasTag("findText") }
        tailscale(on = false); until { reach(0) == Reach.Unreachable }; pass(500); assertFalse(hasTag("reachStrip"))
        tailscale(on = true); until { reach(0) == Reach.Online }; pass(3_000); assertEquals(emptyMap<Long, String>(), back)
    }

    @Test fun behindTheLockItWaitsAndIsSaidOnce() {
        start("Local" to local); newChat(); tailscale(on = false); until { has("Tailscale is off, so Local can't be reached.") }; pass(300)
        compose.runOnUiThread { h.graph.locked.value = true }; tailscale(on = true); until { reach(0) == Reach.Online }; pass(4_000)
        assertEquals("behind the lock", emptyMap<Long, String>(), back)
        compose.runOnUiThread { h.graph.locked.value = false }; until { back.isNotEmpty() }; pass(6_000)
        assertEquals(listOf("Local is available again."), back.values.toList())
    }

    /** As the owner does it: to Tailscale and back. */
    @Test fun turnedOnInTailscaleItIsSaidOnComingBack() {
        start("Local" to local); newChat(); tailscale(on = false); until { has("Tailscale is off, so Local can't be reached.") }; pass(300)
        compose.runOnUiThread { h.graph.foreground.value = false }; tailscale(on = true); pass(3_000); assertEquals("away", emptyMap<Long, String>(), back)
        compose.runOnUiThread { h.graph.foreground.value = true }; until { back.isNotEmpty() && has("Local is ready") }; pass(6_000)
        assertEquals(listOf("Local is available again."), back.values.toList())
    }

    // ---- nothing is sent by itself ----

    @Test fun backOnlineNothingIsSent() {
        val s = chat(); start(); openChat(s); tailscale(on = false); until(20_000) { reach(0) == Reach.Unreachable }
        compose.onNodeWithTag("composer").performTextInput("not sent"); compose.onNodeWithTag("send").performClick(); until(20_000) { hasTag("errorCard") }
        compose.onNodeWithTag("composer").performTextInput("a draft"); pass(500); calls.clear()
        tailscale(on = true); until { reach(0) == Reach.Online }; pass(6_000)
        assertEquals(emptyList<String>(), calls.filter { " GET " !in it }); assertTrue(local.runs.isEmpty()); assertTrue(has("a draft")); assertTrue(has("not sent"))
    }
}
