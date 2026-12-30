package app.talaria.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.send
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** A command sent from the box: /title renames the chat, a command is a command in any case, other words after it are a message (SEND-11). */
class CommandSendTest : UiTest() {
    private fun settle(ms: Long = 400) { Quiet.pass(ms) }
    private fun harness() { h = UiHarness("Homelab" to local, timing = timing); until { h.graph.agents.value.size == 1 }; flushed() }
    private fun flushed() { var ok = false; until { if (!ok) h.scope.launch { ok = h.graph.drafts.flush() }; ok } }
    private fun shown(): FakeHermes.Session {
        val s = local.newSession("Web server"); harness(); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("row-${s.id}") }; compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }; compose.waitForIdle(); return s
    }
    private fun asked() = until { local.requests.any { it.method == "PATCH" } }
    private fun type(text: String) { compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick() }
    @get:Rule override val compose = createComposeRule()

    @Test fun titleWithANameRenamesTheChat() {
        val s = shown(); type("/Title  Holiday plans"); until { s.title == "Holiday plans" && has("Holiday plans") }
        until { h.graph.drafts[chatKey("agent-0", s.id)].text.isEmpty() }; settle(); assertTrue("nothing goes to the agent as a message", local.runs.isEmpty())
    }
    @Test fun aTitleTheAgentRefusesIsBackInTheBox() {
        local.newSession("Taken"); val s = shown(); type("/title Taken"); until { local.requests.any { it.method == "PATCH" } }
        until { h.graph.drafts[chatKey("agent-0", s.id)].text == "/title Taken" }; assertEquals("Web server", s.title); assertTrue(local.runs.isEmpty())
    }
    // The words are in the box, or the chat is renamed, whatever the owner does before the answer.
    @Test fun aRefusedTitleIsBackInTheBoxOfAChatThatWasLeft() {
        local.newSession("Taken"); val s = shown(); local.patchDelayMs = 700; type("/title Taken"); asked(); compose.onNodeWithContentDescription("Back to chats").performClick(); until { !hasTag("composer") }
        until { h.graph.drafts[chatKey("agent-0", s.id)].text == "/title Taken" }
    }
    @Test fun aRefusedTitleGoesBelowWhatWasTypedMeanwhile() {
        local.newSession("Taken"); val s = shown(); local.patchDelayMs = 700; type("/title Taken"); asked(); compose.onNodeWithTag("composer").performTextInput("more")
        until { h.graph.drafts[chatKey("agent-0", s.id)].text == "more\n\n/title Taken" }
    }
    @Test fun aTitleGivenOnTheWayOutIsInTheList() {
        val s = shown(); local.patchDelayMs = 700; type("/title Holiday plans"); asked(); compose.onNodeWithContentDescription("Back to chats").performClick(); until { !hasTag("composer") }
        until { s.title == "Holiday plans" && has("Holiday plans") }; assertEquals("", h.graph.drafts[chatKey("agent-0", s.id)].text)
    }
    @Test fun aCommandWithACapitalIsACommand() { shown(); type("/New"); until { has("Homelab is ready") }; settle(); assertTrue(local.runs.isEmpty()) }
    @Test fun otherWordsAfterACommandAreStillAMessage() { shown(); type("/titles of books I own"); until { local.runs.size == 1 }; assertFalse(has("Rename chat")); assertEquals("/titles of books I own", local.latestRun().input) }
}
