package app.talaria.ui

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithTag
import app.talaria.home.Shortcuts
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.12.0 (#159): "New chat with {agent}" on the app's icon opens that new chat, only once unlocked, and sends nothing. */
class NewChatShortcutTest : UiTest() {
    private val nav = Navigator(Screen.List)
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
