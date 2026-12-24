package app.talaria.ui

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import app.talaria.fake.FakeHermes
import app.talaria.home.Shortcuts
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** 1.12.0 (#159): "New chat with {agent}" on the app's icon opens that new chat, only once unlocked, and sends nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class NewChatShortcutTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes(); private val cloud = FakeHermes()
    private lateinit var h: UiHarness
    private val nav = Navigator(Screen.List)
    @After fun tearDown() { local.close(); cloud.close() }
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    override fun until(ms: Long, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); cond() }
    private fun settle(ms: Long) { val end = System.currentTimeMillis() + ms; until(ms + 5000) { System.currentTimeMillis() >= end } }
    private fun start() {
        h = UiHarness("Local" to local, "Cloud" to cloud)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, nav) } }
        until { hasTag("newChat") }
    }
    private fun tap(agentId: String?) = compose.runOnUiThread { h.graph.newChatRequest.value = Shortcuts.NewChat(agentId) }

    @Test fun thatAgentsNewChatOpensOnlyOnceUnlocked() {
        start()
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; settle(300)
        tap("agent-1"); settle(1000)
        assertFalse("nothing opened behind the lock", hasTag("composer")); assertNotNull(h.graph.newChatRequest.value)
        compose.runOnUiThread { h.graph.lock.unlocked() }
        until { hasTag("composer") }; settle(300)
        compose.onNodeWithTag("choose-agent-1").assertIsSelected()
        assertNull(h.graph.newChatRequest.value)
        assertTrue(local.runs.isEmpty() && cloud.runs.isEmpty())
    }

    @Test fun ofARemovedAgentItSaysSoAndOpensNothingElse() {
        start(); tap("agent-gone")
        until { has("That agent isn't on this phone any more.") }
        assertEquals(Screen.List, nav.current); assertFalse(hasTag("composer")); assertNull(h.graph.newChatRequest.value)
    }

    @Test fun withoutAnAgentItIsTheOneUsedLast() {
        start(); tap(null)
        until { hasTag("composer") }; settle(300)
        compose.onNodeWithTag("choose-agent-0").assertIsSelected()
    }
}
