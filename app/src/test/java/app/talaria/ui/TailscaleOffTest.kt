package app.talaria.ui

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import app.talaria.api.ApiException
import app.talaria.data.AgentConfig
import app.talaria.fake.FakeHermes
import app.talaria.Tailscale
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowNetworkCapabilities

/** When Tailscale is off the phone says so, in the list, in a failed send and in the jobs, and opens it. */
class TailscaleOffTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    @Before fun vpnOn() = setNetworks(ctx, wifi = true, vpn = true)
    private fun networks(wifi: Boolean, vpn: Boolean) = setNetworks(ctx, wifi, vpn)
    private fun tapTag(tag: String) { compose.onNodeWithTag(tag).performClick(); idle() }
    private fun list(vararg agents: Pair<String, FakeHermes> = arrayOf("Local" to local), fontScale: Float = 1f) {
        h = UiHarness(*agents, timing = timing)
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { hasTag("newChat") && h.graph.health.status.value.size == agents.size }; idle()
    }
    private fun open(s: FakeHermes.Session) { until { hasTag("row-${s.id}") }; idle(); tapTag("row-${s.id}"); until { hasTag("composer") }; idle() }
    private fun type(text: String) { compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick() }
    private fun chat(title: String, vararg turns: Pair<String, String>) = with(local) { newSession(title).also { s -> turns.forEach { (q, a) -> s.addMessage(msg("user", q)); s.addMessage(msg("assistant", a)) } } }
    @Test fun offOnlyWhenThereIsANetworkAndNoVpn() {
        networks(wifi = true, vpn = false); assertTrue(Tailscale.off(ctx))
        networks(wifi = true, vpn = true); assertFalse("some VPN is on", Tailscale.off(ctx))
        networks(wifi = false, vpn = false); assertFalse("no network: the phone can't tell", Tailscale.off(ctx))
        networks(wifi = true, vpn = false); Shadows.shadowOf(ctx.getSystemService(ConnectivityManager::class.java)).setDefaultNetworkActive(false); assertFalse("none in use", Tailscale.off(ctx))
        networks(wifi = true, vpn = false); Shadows.shadowOf(ctx.getSystemService(ConnectivityManager::class.java)).addNetwork(org.robolectric.shadows.ShadowNetwork.newInstance(103), null); assertFalse("one the phone says nothing about", Tailscale.off(ctx))
    }
    private val agent = AgentConfig("a", "Local", "http://x", 0xFF5EEAD4)
    private fun words(e: Throwable, off: Boolean) = ChatActions.errorText(agent, ApiException(ApiException.Kind.Network, cause = e), off)
    @Test fun onlyWhatAskedAboutTailscaleSaysItIsOff() {
        val asks = listOf(java.net.UnknownHostException("x"), java.net.SocketTimeoutException("x"))
        for (e in asks) { assertTrue("Is Tailscale on?" in words(e, false)); assertEquals("Tailscale is off, so Local can't be reached.", words(e, true)) }
        for (e in listOf(javax.net.ssl.SSLException("x"), java.net.ConnectException("Connection refused"))) assertEquals(words(e, false), words(e, true))
        assertEquals("Local rejected the key.", ChatActions.errorText(agent, ApiException(ApiException.Kind.Unauthorized), true))
    }
    private fun startedActivity() = Shadows.shadowOf(ctx as android.app.Application).nextStartedActivity
    @Test fun theListSaysItAndOpensTheStore() {
        chat("Server", "Hi" to "x"); networks(wifi = true, vpn = false); local.reachable = false; list(); until { has("Tailscale is off, so Local can't be reached, and no chats are saved on this phone.") }
        tapTag("openTailscale"); assertEquals("market://details?id=com.tailscale.ipn", startedActivity().dataString)
    }
    @Test fun withChatsSavedTheListSaysThatToo() {
        chat("Server", "Hi" to "x"); list(); until { has("Server") }
        networks(wifi = true, vpn = false); local.reachable = false; compose.runOnUiThread { h.graph.returns.value += 1 }
        until { has("Tailscale is off, so Local can't be reached. Showing saved chats.") }
    }
    @Test fun itOpensTailscaleItselfWhenInstalled() {
        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(Tailscale.PACKAGE)
        Shadows.shadowOf(ctx.packageManager).addActivityIfNotPresent(android.content.ComponentName(Tailscale.PACKAGE, "x.Main")); Shadows.shadowOf(ctx.packageManager).addIntentFilterForActivity(android.content.ComponentName(Tailscale.PACKAGE, "x.Main"), android.content.IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        assertTrue(launch.`package` != null && Tailscale.open(ctx)); assertEquals(Tailscale.PACKAGE, startedActivity().component?.packageName)
    }
    @Test fun withAVpnOnTheListStaysAsItWas() { local.reachable = false; list(); until { has("Local is unreachable, and no chats are saved on this phone.") }; assertFalse(hasTag("openTailscale")) }
    /** The chat's model is known, so the message goes out and may have arrived. */
    @Test fun aFailedSendSaysItTooAndRetryStays() {
        val s = chat("Web server", "Hi" to "Hello").also { it.model = "anthropic/claude-sonnet-5-5" }; list(); open(s); until { has("claude-sonnet-5-5") }
        failsWithoutTailscale(); assertTrue("no 'it keeps working' about a message that isn't confirmed", has("It may have arrived. Trying again can't send it twice."))
    }
    /** #204: the agent hasn't said the chat's model yet, so nothing has left: that is what it says. */
    @Test fun oneThatNeverLeftSaysThatAndRetryStays() {
        val s = chat("Web server", "Hi" to "Hello"); local.sessionDelayMs = 20_000; list(); open(s); assertTrue(has("This chat's model"))
        failsWithoutTailscale(); assertTrue(has("Your message is kept here.")); assertFalse(has("may have arrived")); assertTrue(local.requests.none { it.method == "POST" && it.path == "/v1/runs" })
    }
    private fun failsWithoutTailscale() {
        networks(wifi = true, vpn = false); local.reachable = false; local.dropAllConnections(); type("go"); until(15_000) { hasTag("errorCard") }
        until { has("Tailscale is off, so Local can't be reached.") }; assertTrue(hasTag("openTailscale")); assertTrue(has("Try again"))
    }
    @Test fun jobsSayItToo() {
        networks(wifi = true, vpn = false); local.reachable = false; h = UiHarness("Local" to local, timing = timing); compose.setContent { TalariaTheme { app.talaria.ui.jobs.JobsScreen(h.graph, "agent-0") {} } }
        until(15_000) { has("Tailscale is off, so Local can't be reached.") }; assertTrue(hasTag("openTailscale")); assertTrue(has("Try again"))
    }
    /** SCR-16: the same among all agents, with one button for them all. */
    @Test fun allAgentsJobsSayItTooWithOneButton() {
        networks(wifi = true, vpn = false); local.reachable = false; cloud.reachable = false; h = UiHarness("Local" to local, "Cloud" to cloud, timing = timing); compose.setContent { TalariaTheme { app.talaria.ui.jobs.JobsScreen(h.graph, null) {} } }
        until(15_000) { has("Local. Is Tailscale on?") || has("Local can't be reached") }; idle()
        until(15_000) { has("Tailscale is off, so Local can't be reached.") && has("Tailscale is off, so Cloud can't be reached.") }
        assertEquals(1, compose.onAllNodes(hasTestTag("openTailscale")).fetchSemanticsNodes().size)
    }
    @Test fun aToastNeverTakesAnUndoAway() {
        networks(wifi = true, vpn = false); val t = app.talaria.ui.common.Toaster(); val e = ApiException(ApiException.Kind.Network)
        ChatActions.showError(ctx, t, agent, e); assertEquals("Open Tailscale", t.pending?.action); t.dismiss(t.pending!!.id)
        t.show("Archived", "Undo") {}; ChatActions.showError(ctx, t, agent, e); assertEquals("Undo", t.pending?.action); assertEquals("Tailscale is off, so Local can't be reached.", t.plain?.text)
    }
}

/** What the phone's network looks like: Wi-Fi, with a VPN on or not. */
internal fun setNetworks(ctx: Context, wifi: Boolean, vpn: Boolean) {
    val shadow = Shadows.shadowOf(ctx.getSystemService(ConnectivityManager::class.java)); shadow.clearAllNetworks()
    fun add(id: Int, transport: Int) { val n = org.robolectric.shadows.ShadowNetwork.newInstance(id); shadow.addNetwork(n, null)
        shadow.setNetworkCapabilities(n, ShadowNetworkCapabilities.newInstance().also { Shadows.shadowOf(it).addTransportType(transport) }) }
    if (wifi) add(0, NetworkCapabilities.TRANSPORT_WIFI) // 0: the one Robolectric calls active
    if (vpn) add(102, NetworkCapabilities.TRANSPORT_VPN)
    shadow.setDefaultNetworkActive(wifi)
}
