package app.talaria.ui

import androidx.compose.ui.test.*
import app.talaria.data.Drafts
import app.talaria.run.send
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Drafts: kept when the chat is left or the app killed, per agent for a new chat, dropped with the chat, hidden by the app lock. */
class ChatDraftsTest : UiTest() {
    private fun show(harness: UiHarness = UiHarness("Local" to local)) {
        h = harness
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
    }
    private fun openChat(title: String = "Web server") { waitFor(title); compose.onNodeWithText(title).performClick(); waitTag("composer") }
    private fun type(t: String) = compose.onNodeWithTag("composer").performTextInput(t)
    private fun back() = compose.onNodeWithContentDescription("Back to chats").performClick()
    private fun box(t: String) = compose.onNodeWithTag("composer").assertTextEquals(t)

    @Test fun aDraftSurvivesLeavingTheChatAndTheAppBeingKilled() {
        val s = local.newSession("Web server"); local.newSession("Other chat")
        show()
        openChat(); type("half a thought"); back()
        openChat("Other chat"); box(""); type("another"); back()
        openChat(); box("half a thought")
        val key = "agent-0/${s.id}"
        until { kotlinx.coroutines.runBlocking { h.graph.store.drafts()[key]?.text == "half a thought" } }
        val reopened = UiHarness("Local" to local, restartOf = h)
        until { reopened.graph.drafts[key].text == "half a thought" }
    }

    @Test fun aNewChatDraftComesBackOnTheRightAgentAndClearsOnSend() {
        show(UiHarness("Local" to local, "Cloud" to cloud))
        compose.onNodeWithTag("newChat").performClick()
        waitFor("Local is ready")
        type("for the cloud")
        compose.onNodeWithTag("picker").performClick()
        waitTag("agent-agent-1"); idle(600) // the sheet has stopped sliding: a tap on a moving row can miss it
        compose.onNodeWithTag("agent-agent-1").performClick()
        waitFor("Cloud is ready")
        box("for the cloud")
        compose.onNodeWithText("Done").performClick()
        idle(600)
        back()
        compose.onNodeWithTag("newChat").performClick()
        waitFor("Cloud is ready") // not silently moved to the agent used last
        box("for the cloud")
        compose.onNodeWithTag("send").performClick()
        until { cloud.runs.isNotEmpty() }
        assertEquals("for the cloud", cloud.runs.values.single().input)
        box("")
        assertTrue(local.runs.isEmpty())
        until { h.graph.drafts[Drafts.newChat("agent-1")].isEmpty }
    }

    @Test fun deletingTheChatDropsItsDraft() {
        val s = local.newSession("Web server")
        show()
        openChat(); type("secret plan")
        val agent = h.graph.agents.value.single()
        kotlinx.coroutines.runBlocking { assertTrue(ChatActions(h.graph, app.talaria.ui.common.Toaster()).delete(agent, app.talaria.api.SessionDto(s.id))) }
        until { kotlinx.coroutines.runBlocking { h.graph.store.drafts().isEmpty() } }
        assertTrue(h.graph.drafts["agent-0/${s.id}"].isEmpty)
    }

    @Test fun aLockedAppDoesNotShowTheDraft() {
        local.newSession("Web server")
        show()
        openChat(); type("secret plan")
        h.graph.locked.value = true
        waitFor("Talaria is locked")
        assertTrue(!has("secret plan"))
        h.graph.locked.value = false
        waitFor("secret plan")
    }

    @Test fun anAskOtherPrefillDoesNotSwallowAnEarlierDraft() {
        local.newSession("Web server").also { s -> with(local) { s.addMessage(msg("user", "Original question")); s.addMessage(msg("assistant", "Original answer")) } }
        show(UiHarness("Local" to local, "Cloud" to cloud))
        until { true }
        h.graph.drafts.setText(Drafts.newChat("agent-1"), "older cloud draft")
        openChat(); waitFor("Original answer")
        compose.onNodeWithTag("picker").performClick()
        waitFor("Ask Cloud instead")
        compose.onNodeWithText("Ask Cloud instead").performClick()
        waitFor("Put it in the box"); compose.onNodeWithText("Put it in the box").performClick()
        waitFor("Cloud is ready")
        box("Original question")
        compose.onNodeWithTag("send").performClick()
        until { cloud.runs.isNotEmpty() }
        assertEquals("Original question", cloud.runs.values.single().input)
        assertEquals("older cloud draft", h.graph.drafts[Drafts.newChat("agent-1")].text)
    }
}
