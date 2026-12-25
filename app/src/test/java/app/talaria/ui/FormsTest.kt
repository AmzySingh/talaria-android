package app.talaria.ui

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.talaria.api.HermesClient
import app.talaria.data.KeystoreCipher
import app.talaria.fake.FakeHermes
import app.talaria.ui.agents.AgentEditScreen
import app.talaria.ui.agents.FirstRunScreen
import app.talaria.ui.agents.TestResult
import app.talaria.ui.agents.testConnection
import app.talaria.ui.agents.tidyAddress
import app.talaria.ui.agents.tidyKey
import app.talaria.ui.common.Field
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.SelectChip
import app.talaria.ui.common.Toaster
import app.talaria.ui.settings.LockScreen
import app.talaria.ui.settings.SettingsScreen
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.security.ProviderException

/** Adding and editing an agent, the first screen, the lock screen and the switches: what is typed, tested, saved and read out. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1600dp-night-xhdpi", application = TestApp::class)
class FormsTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val other = FakeHermes()
    private lateinit var h: UiHarness
    private val toaster = Toaster()
    private var done = false
    private var formShown by androidx.compose.runtime.mutableStateOf(true)
    @After fun close() { local.close(); other.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    private fun config(t: String) = compose.onNodeWithTag(t).fetchSemanticsNode().config
    private fun settle(ms: Long) { val end = System.currentTimeMillis() + ms; until(ms + 5_000) { System.currentTimeMillis() >= end }; compose.waitForIdle() }
    private fun field(tag: String) = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(tag)))
    private fun fill(name: String, address: String, key: String) {
        field("fieldName").performTextReplacement(name); field("fieldUrl").performTextReplacement(address); field("fieldKey").performTextReplacement(key)
        compose.waitForIdle()
    }
    private fun save() { compose.onNodeWithTag("saveAgent").performClick() }
    private fun form(vararg agents: Pair<String, FakeHermes>, edit: String? = null, wrap: (androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>) -> androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> = { it }, wrapCipher: (app.talaria.data.SecretCipher) -> app.talaria.data.SecretCipher = { it }) {
        h = UiHarness(*agents, wrap = wrap, wrapCipher = wrapCipher)
        until { h.graph.agents.value.size == agents.size }
        compose.setContent { CompositionLocalProvider(LocalToaster provides toaster) { TalariaTheme { if (formShown) AgentEditScreen(h.graph, edit, firstRun = false, onDone = { done = true }, onBack = {}) } } }
        until { hasTag("saveAgent") }; compose.waitForIdle()
    }

    // ---- SCR-3: what is pasted ----

    @Test fun aPastedAddressIsTidied() {
        fun host(raw: String) = HermesClient.parseBaseUrl(tidyAddress(raw), false)?.toString()
        for (raw in listOf("https://https://machine.tail.ts.net:8443", "https:// https://machine.tail.ts.net:8443 ", "HTTPS://https://machine.tail.ts.net:8443/", "machine.tail.ts.net:8443",
            "https://machine.tail.ts.net:8443https://", "https://machine.tail.ts.net:8443?x=1", "https://machine.tail.ts.net:8443/#top"))
            assertEquals(raw, "https://machine.tail.ts.net:8443/", host(raw))
        assertEquals("a profile's path stays", "https://m.ts.net/p/work", host("https://https://m.ts.net/p/work"))
        assertNull("plain http is still refused", host("https://http://m.ts.net:8642"))
        assertEquals("", tidyAddress("")); assertEquals("https://", tidyAddress("https://"))
    }

    @Test fun aPastedKeyIsTidied() {
        for (raw in listOf("abc-123", " abc-123\n", "API_SERVER_KEY=abc-123", "API_SERVER_KEY=\"abc-123\"", "'abc-123'", "\"abc-123\"", "Bearer abc-123", "\"API_SERVER_KEY=abc-123\"")) assertEquals(raw, "abc-123", tidyKey(raw))
        assertEquals("a quote on one side only is the key's own", "\"abc", tidyKey("\"abc"))
    }

    @Test fun anAddressPastedAfterThePrefixIsSavedAsItself() {
        form()
        fill("Homelab", "https://" + local.baseUrl, "API_SERVER_KEY=" + local.apiKey)
        save()
        until(20_000) { h.graph.agents.value.isNotEmpty() }
        val saved = h.graph.agents.value.single()
        assertEquals(local.baseUrl, saved.baseUrl)
        assertEquals(local.apiKey, runBlocking { h.graph.store.apiKeyFor(saved.id, saved.baseUrl) })
        until { done }
    }

    // ---- SCR-5: the test names the reason, and Save uses it ----

    private fun networks(vpn: Boolean) {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val shadow = Shadows.shadowOf(app.getSystemService(ConnectivityManager::class.java)); shadow.clearAllNetworks()
        fun add(id: Int, transport: Int) { val n = ShadowNetwork.newInstance(id); shadow.addNetwork(n, null); shadow.setNetworkCapabilities(n, ShadowNetworkCapabilities.newInstance().also { Shadows.shadowOf(it).addTransportType(transport) }) }
        add(0, NetworkCapabilities.TRANSPORT_WIFI); if (vpn) add(102, NetworkCapabilities.TRANSPORT_VPN)
        shadow.setDefaultNetworkActive(true)
    }
    private fun said(address: String, key: String = "a-key-0123456789"): TestResult.Done = runBlocking { testConnection(h.graph, address, key, null) }
    private fun answered(r: MockResponse): String = MockWebServer().use { s -> s.enqueue(r); s.start(); said("http://127.0.0.1:${s.port}").also { assertFalse(it.ok) }.text }

    @Test fun eachKindOfFailureHasItsOwnWords() {
        h = UiHarness()
        val stopped = answered(MockResponse().setResponseCode(502).setBody("<html>Bad gateway</html>"))
        val missing = answered(MockResponse().setResponseCode(404).setBody("not found"))
        val page = answered(MockResponse().setBody("<html><body>Welcome to the router</body></html>").setHeader("Content-Type", "text/html"))
        val refused = MockWebServer().let { s -> s.start(); val port = s.port; s.shutdown(); said("http://127.0.0.1:$port").text }
        val unknown = said("https://agent.invalid").text
        assertTrue(stopped, "Hermes isn't running" in stopped); assertTrue(refused, "Hermes isn't running" in refused)
        assertTrue(missing, "isn't Hermes" in missing); assertTrue(page, "isn't Hermes" in page)
        assertTrue(unknown, "find this address" in unknown)
        for (s in listOf(stopped, missing, page, refused)) assertFalse("nothing about Tailscale when something answered: $s", "Tailscale" in s)
        networks(vpn = false)
        val off = said("https://agent.invalid").text
        assertTrue(off, "Tailscale is off" in off)
    }

    @Test fun tailscaleOffIsSaidWithItsButton() {
        networks(vpn = false)
        form(); fill("Homelab", "https://agent.invalid", "a-key-0123456789")
        compose.onNodeWithTag("testConnection").performClick()
        until(20_000) { has("Tailscale is off") }
        compose.onNodeWithTag("openTailscale").assertHeightIsAtLeast(48.dp)
    }

    @Test fun aRejectedKeyStaysOnTheFormAndCanBeSavedAnyway() {
        form(); fill("Homelab", local.baseUrl, "a-wrong-key-0123456789")
        save()
        until { has("rejected the key") }; settle(300)
        assertTrue("nothing is saved yet", h.graph.agents.value.isEmpty() && !done)
        compose.onNodeWithTag("saveAgent").assertTextEquals("Save anyway")
        save()
        until { h.graph.agents.value.size == 1 && done }
    }

    /** What can't be sent at all can't be saved anyway either. */
    @Test fun anAddressThatIsNoneCannotBeSavedAnyway() {
        form(); fill("Homelab", "http://machine.ts.net:8642", "a-key-0123456789")
        save(); until { has("Plain http is not allowed") }
        assertFalse(has("Save anyway"))
        save(); settle(300)
        assertTrue(h.graph.agents.value.isEmpty())
    }

    @Test fun aNewNameIsSavedWithoutATest() {
        form("Local" to local, edit = "agent-0")
        val n = local.requests.count { it.path == "/v1/capabilities" }
        local.reachable = false
        field("fieldName").performTextReplacement("Homelab"); save()
        until(5_000) { done }
        assertEquals("Homelab", h.graph.agents.value.single().name)
        assertEquals(n, local.requests.count { it.path == "/v1/capabilities" })
    }

    /** Saving says that it is looking; a change meanwhile stops it, and nothing is saved from what was typed before. */
    @Test fun aChangedAddressStopsTheTest() {
        local.healthDelayMs = 700
        form(); fill("Homelab", local.baseUrl, local.apiKey)
        compose.onNodeWithTag("testConnection").performClick(); compose.waitForIdle()
        field("fieldUrl").performTextReplacement("https://somewhere.else.ts.net"); settle(1_500)
        assertFalse("no result for an address that wasn't tested", hasTag("testResult"))
        field("fieldUrl").performTextReplacement(local.baseUrl); save()
        until { has("Checking…") }
        field("fieldUrl").performTextReplacement("https://somewhere.else.ts.net"); settle(1_500)
        assertTrue("not saved", h.graph.agents.value.isEmpty() && !done)
        compose.onNodeWithTag("saveAgent").assertIsEnabled().assertTextEquals("Save")
    }

    @Test fun anAddressAnotherAgentHasIsSaid() {
        form("Local" to local)
        fill("Second", other.baseUrl, "x"); until { has(other.baseUrl) }; compose.waitForIdle(); assertFalse(has("already uses this address"))
        fill("Second", local.baseUrl + "/", "x"); until { has("Local already uses this address") }
    }

    /** DATA-6: the phone's key store refuses: said, not a crash, and the full storage isn't blamed. */
    @Test fun aRefusingKeyStoreIsSaid() {
        var refuse = true
        val soft = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        form(wrapCipher = { KeystoreCipher("test") { if (refuse) throw ProviderException("Keystore refused") else soft } })
        fill("Homelab", local.baseUrl, local.apiKey); save()
        until(20_000) { toaster.plain != null }
        assertEquals("Couldn't save it. Try again.", toaster.plain!!.text)
        assertTrue(h.graph.agents.value.isEmpty() && !done)
        refuse = false; save()
        until(20_000) { done && h.graph.agents.value.size == 1 }
    }

    // ---- SCR-14: what goes with an agent ----

    @Test fun removingAnAgentSaysWhatElseGoes() {
        form("Local" to local, edit = "agent-0")
        val remove = compose.onNodeWithText("Remove this agent").performScrollTo()
        assertEquals(Role.Button, remove.fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.Role) { null })
        remove.performClick(); compose.waitForIdle()
        for (w in listOf("saved answers", "saved questions", "unsent messages", "projects", "use Save instead")) assertTrue(w, has(w))
    }

    // ---- UX-3, UX-11, UX-14, UX-15: names, headings, switches, roles ----

    private fun named(label: String) = compose.onAllNodes(hasSetTextAction() and hasContentDescription(label)).fetchSemanticsNodes().size == 1
    private fun heading(words: String) = compose.onAllNodes(hasText(words) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).fetchSemanticsNodes().isNotEmpty()

    @Test fun theBoxesAreNamedAndTheTitlesAreHeadings() {
        form("Local" to local, edit = "agent-0")
        for (l in listOf("Name", "Address", "API key", "Approval time estimate (minutes)")) assertTrue(l, named(l))
        assertTrue(heading("Edit Local")); assertTrue(heading("COLOUR"))
        assertFalse("a box's label is no heading", heading("ADDRESS"))
        assertFalse("the faint words are part of the box", has("Saved. Type a new key"))
        fun hint() = field("fieldKey").fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.StateDescription) { null }
        until { hint() == "Saved. Type a new key to replace it." } // read out with it, once it is known that a key is saved
        field("fieldKey").performTextReplacement("x"); until { hint() == null } // not over what is typed
    }
    @Test fun renameNamesItsBox() {
        // The box as the dialog has it: a dialog's own text cursor never comes to rest in these tests.
        compose.setContent { TalariaTheme { Field("", "Old", {}, name = "Rename chat") } }
        assertTrue(named("Rename chat"))
    }
    /** 0.0.2 (EYES-15): what is needed comes first; what can wait is only in Edit. */
    @Test fun aNewAgentIsAskedOnlyWhatIsNeeded() {
        form(); fun top(t: String) = compose.onNodeWithTag(t).fetchSemanticsNode().boundsInRoot.top
        assertEquals(listOf("fieldUrl", "fieldKey", "fieldName", "testConnection", "saveAgent"), listOf("testConnection", "saveAgent", "fieldName", "fieldUrl", "fieldKey").sortedBy(::top))
        assertFalse(has("COLOUR")); assertFalse(hasTag("undoSendSwitch"))
        // Where they are is said on a tap.
        assertFalse(has("API_SERVER_KEY")); compose.onNodeWithText("Where do I find these?").performClick(); compose.waitForIdle()
        assertTrue(has("API_SERVER_KEY in the agent"))
        assertTrue(has("tailscale serve"))
    }
    /** It isn't asked any more, so it mustn't be another agent's: with the first of two removed, the second keeps its own. */
    @Test fun aNewAgentHasAColourNoOtherHas() {
        val palette = app.talaria.ui.theme.T.agentPalette
        fun agent(i: Int, c: Long) = app.talaria.data.AgentConfig("a$i", "A$i", "http://10.0.0.$i:8642", c)
        assertEquals("the first is gone, the second is there", palette[0], app.talaria.ui.agents.AgentForm(null, listOf(agent(2, palette[1]))).color)
        assertEquals(palette[1], app.talaria.ui.agents.AgentForm(null, listOf(agent(1, palette[0]), agent(3, palette[2]))).color)
        assertEquals("all taken: in turn", palette[0], app.talaria.ui.agents.AgentForm(null, palette.mapIndexed { i, c -> agent(i, c) }).color)
    }
    /** The same through the app: add two, remove the first, add another. */
    @Test fun anAgentAddedAfterOneWasRemovedLooksLikeNoOther() {
        form("Local" to local, "Cloud" to other); val palette = app.talaria.ui.theme.T.agentPalette; val third = FakeHermes()
        try {
            var gone = false; h.scope.launch { h.graph.store.removeAgent("agent-0"); gone = true }; until { gone && h.graph.agents.value.size == 1 }
            formShown = false; compose.waitForIdle(); formShown = true; until { hasTag("saveAgent") }; compose.waitForIdle()
            fill("Third", third.baseUrl, third.apiKey); save(); until { done && h.graph.agents.value.size == 2 }
            val colours = h.graph.agents.value.map { it.color }; assertEquals("$colours", 2, colours.toSet().size); assertTrue(colours.all { it in palette })
        } finally { third.close() }
    }
    @Test fun editKeepsColourAndUndoSend() { form("Local" to local, edit = "agent-0"); assertTrue(has("COLOUR") && hasTag("undoSendSwitch") && has("Where do I find these?")) }
    @Test fun undoSendIsOneNamedSwitch() {
        form("Local" to local, edit = "agent-0")
        compose.onNodeWithText("Undo send").performClick(); compose.waitForIdle()
        val c = config("undoSendSwitch")
        assertEquals(ToggleableState.On, c[SemanticsProperties.ToggleableState]); assertEquals(Role.Switch, c[SemanticsProperties.Role])
        assertTrue(c.getOrElseNullable(SemanticsProperties.Text) { null }.orEmpty().any { it.text == "Undo send" })
    }
    @Test fun lockTheAppIsOneNamedSwitch() {
        h = UiHarness("Local" to local)
        h.write { updateSettings { it.copy(appLock = true) } }; h.graph.lock.unlocked()
        var asked = 0
        compose.setContent { TalariaTheme { SettingsScreen(h.graph, onBack = {}, onConfirm = { asked++ }) } }
        until { hasTag("lockAfter-300") }
        compose.onNodeWithText("Lock the app").performClick(); compose.waitForIdle()
        assertEquals("the words work too, and still ask first", 1, asked)
        val c = config("appLockSwitch")
        assertEquals(ToggleableState.On, c[SemanticsProperties.ToggleableState]); assertEquals(Role.Switch, c[SemanticsProperties.Role])
        assertTrue(runBlocking { h.graph.store.settings.first().appLock })
        assertTrue(heading("App settings")); assertTrue(heading("PRIVACY"))
        assertFalse("nothing that only sends the owner elsewhere", has("from the Agents screen"))
    }
    @Test fun aChoiceIsNoTab() {
        compose.setContent { TalariaTheme { SelectChip("5 minutes", true, {}) } }
        assertEquals(Role.RadioButton, compose.onNodeWithText("5 minutes").fetchSemanticsNode().config[SemanticsProperties.Role])
    }
    @Test fun theTestsResultIsReadOut() {
        form("Local" to local, edit = "agent-0")
        compose.onNodeWithTag("testConnection").performClick(); until { has("Connected.") }
        assertEquals(LiveRegionMode.Polite, config("testResult").getOrElseNullable(SemanticsProperties.LiveRegion) { null })
    }

    // ---- SCR-21: short screens ----

    private fun reachable(tag: String) {
        repeat(4) { compose.onRoot().performTouchInput { swipeUp() }; compose.waitForIdle() }
        val b = compose.onNodeWithTag(tag).fetchSemanticsNode(); val root = compose.onRoot().fetchSemanticsNode().size.height
        assertTrue("$tag is whole: ${b.boundsInRoot} of ${b.size} in $root", b.size.height >= 48 && b.boundsInRoot.height >= 48f && b.boundsInRoot.bottom <= root)
    }
    @Test @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun unlockCanBeReachedOnAPhoneOnItsSide() {
        compose.setContent { TalariaTheme { LockScreen({}, problem = true) } }
        reachable("unlock")
    }
    @Test @Config(qualifiers = "w320dp-h560dp-mdpi")
    fun theFirstButtonCanBeReachedWithLargeText() {
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) { TalariaTheme { FirstRunScreen {} } } }
        reachable("firstRunStart")
        assertTrue("what the phone keeps is said as it is", has("keeps recent ones"))
    }
    @Test @Config(qualifiers = "w320dp-h480dp-mdpi")
    fun unlockCanBeReachedWithLargeText() {
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) { TalariaTheme { LockScreen({}, problem = true) } } }
        reachable("unlock")
    }

    // ---- review round 1 ----

    /** 5.6 #2: a Save still checking ends with Remove: the agent doesn't come back, and Save stays off meanwhile. */
    @Test fun aRemovedAgentDoesNotComeBackWithASaveStillChecking() {
        form("Local" to local, edit = "agent-0"); local.healthDelayMs = 1_500
        field("fieldKey").performTextReplacement(local.apiKey); compose.waitForIdle(); save(); until { has("Checking…") }
        compose.onNodeWithText("Remove this agent").performScrollTo().performClick(); compose.waitForIdle()
        compose.onNodeWithText("Remove").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("saveAgent").assertIsNotEnabled()
        until { done }; settle(2_500)
        assertTrue("it stays removed", h.graph.agents.value.isEmpty()); assertTrue(runBlocking { h.rawStore.agentsNow() }.isEmpty())
        assertFalse("nothing was saved", toaster.plain?.text == "Saved")
    }

    /** What is typed once it is being saved would be lost with the form: it isn't taken. */
    @Test fun whatIsTypedWhileItIsSavedIsNotTaken() {
        lateinit var store: HeldStore; val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        form("Local" to local, edit = "agent-0", wrap = { HeldStore(it).also { s -> store = s } })
        field("fieldName").performTextReplacement("Homelab"); compose.waitForIdle(); store.gate = gate; save()
        until { store.held > 0 }
        field("fieldName").performTextReplacement("Something else")
        until(3_000) { !has("Something else") } // the box shows what is saved
        assertFalse("still being saved", done); gate.complete(Unit)
        until { done }; assertEquals("Homelab", h.graph.agents.value.single().name)
    }

    /** 5.6 #6: a key the phone can't read is said as that, and nothing goes out without one; it works again by itself. */
    @Test fun aKeyThePhoneCannotReadIsSaidAndNothingIsAsked() {
        val refuse = java.util.concurrent.atomic.AtomicBoolean(true)
        h = UiHarness("Local" to local, wrapCipher = { c -> object : app.talaria.data.SecretCipher by c { override fun decrypt(blob: String): String? = if (refuse.get()) null else c.decrypt(blob) } })
        until { h.graph.agents.value.size == 1 }
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("newChat") }; compose.fromListMenu("Agents")
        until { has("Couldn't read the key on this phone") }
        compose.onNodeWithTag("jobs-agent-0").performClick(); until { has("Couldn't read Local's key on this phone. Try again.") }
        assertFalse("nothing sends the owner to replace a good key", hasTag("editAgent-agent-0")); assertFalse(has("rejected"))
        compose.onNodeWithContentDescription("Back").performClick(); compose.waitForIdle(); compose.onNodeWithContentDescription("Back").performClick(); until { hasTag("newChat") }
        compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; compose.waitForIdle()
        config("picker").let { assertEquals(Role.Button, it.getOrElseNullable(SemanticsProperties.Role) { null }); assertEquals("Change agent or model", it[androidx.compose.ui.semantics.SemanticsActions.OnClick].label) }
        compose.onNodeWithTag("composer").performTextInput("Hello"); compose.onNodeWithTag("send").performClick()
        until(25_000) { has("Couldn't read Local's key on this phone.") && has("Your message is kept here.") }
        assertFalse(has("rejected")); assertFalse("it was never on its way", has("May have arrived"))
        assertEquals("nothing but the open health check was asked", emptyList<String>(), local.requests.map { it.path }.filter { it != "/health" })
        refuse.set(false); compose.onNodeWithTag("fix").performClick()
        until(20_000) { local.runs.size == 1 }
    }

    @Test fun theColoursTitleIsAHeading() {
        h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { app.talaria.ui.settings.ColoursScreen(h.graph, onBack = {}) } }
        assertTrue(heading("Colours"))
    }
}
