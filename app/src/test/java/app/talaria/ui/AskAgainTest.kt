package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Ask again: your own question goes back into the box to change, and is offered only where it makes sense. */
class AskAgainTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private fun hasLabel(l: String) = compose.onAllNodes(hasContentDescription(l)).fetchSemanticsNodes().isNotEmpty()
    private fun tap(text: String) { compose.onNodeWithText(text).performClick(); idle() }
    private fun tapTag(tag: String) { compose.onNodeWithTag(tag).performClick(); idle() }
    private fun list(vararg agents: Pair<String, FakeHermes> = arrayOf("Local" to local), fontScale: Float = 1f) {
        h = UiHarness(*agents, timing = timing)
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { hasTag("newChat") && h.graph.health.status.value.size == agents.size }; idle()
    }
    private fun open(s: FakeHermes.Session) { until { hasTag("row-${s.id}") }; idle(); tapTag("row-${s.id}"); until { hasTag("composer") }; idle() }
    private fun back() { compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("newChat") }; idle() }
    private fun type(text: String) { compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick() }
    private fun ask(text: String): FakeHermes.Run { val n = local.runs.size; type(text); until { local.runs.size > n && hasTag("liveLine") }; return local.latestRun() }
    private fun chat(title: String, vararg turns: Pair<String, String>) = with(local) { newSession(title).also { s -> turns.forEach { (q, a) -> s.addMessage(msg("user", q)); s.addMessage(msg("assistant", a)) } } }
    private val label = "Ask again: puts your question back in the message box to change"
    @Test fun theExactTextGoesIntoTheEmptyBoxAndTheOwnerSends() {
        val q = "  Why is it slow?\n\n- one\n- two"; val s = chat("Web server", q to "Because."); list(); open(s); until { has("Because.") }; assertFalse(hasLabel("Send again")); val n = local.runs.size
        compose.onNodeWithContentDescription(label).performClick(); idle(); assertEquals(q, h.graph.drafts[chatKey("agent-0", s.id)].text); assertEquals(n, local.runs.size)
        compose.onNodeWithTag("send").performClick(); until { local.runs.size == n + 1 }
    }
    @Test fun withSomethingInTheBoxItAsksFirst() {
        val s = chat("Web server", "First" to "Because."); list(); open(s); until { has("Because.") }; compose.onNodeWithTag("composer").performTextInput("mine"); val key = chatKey("agent-0", s.id)
        compose.onNodeWithContentDescription(label).performClick(); until { has("Add it to the box?") }; assertEquals("mine", h.graph.drafts[key].text); tap("Cancel"); assertEquals("mine", h.graph.drafts[key].text)
        compose.onNodeWithContentDescription(label).performClick(); until { has("Add it to the box?") }; tap("Add it"); assertEquals("mine\n\nFirst", h.graph.drafts[key].text); assertTrue(local.runs.isEmpty())
    }
    @Test fun itIsHiddenWhileATaskOrAQuestionIsActive() {
        val s = chat("Web server", "First" to "Because."); list(); open(s); until { hasLabel(label) }; val r = ask("go"); until { !hasLabel(label) }
        r.clarify("c1", "Which?", listOf("A", "B")); until { has("Which?") }; assertFalse(hasLabel(label)); r.finish(output = "Done."); until(15_000) { hasLabel(label) && has("Done.") }
    }
    @Test fun imagesAreSaidToBeMissing() {
        val s = local.newSession("Pics"); with(local) { s.addMessage(kotlinx.serialization.json.buildJsonObject { put("role", kotlinx.serialization.json.JsonPrimitive("user")); put("content", kotlinx.serialization.json.buildJsonArray {
            add(kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("text")); put("text", kotlinx.serialization.json.JsonPrimitive("What is this?")) })
            add(kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("image_url")); put("image_url", kotlinx.serialization.json.JsonPrimitive("x")) }) }) }); s.addMessage(msg("assistant", "A cat.")) }
        list(); open(s); until { has("A cat.") }; compose.onNodeWithContentDescription(label).performClick(); until { has("What was attached isn't included.") }; assertEquals("What is this?", h.graph.drafts[chatKey("agent-0", s.id)].text)
    }
    @Test fun aFailureKeepsItsOwnRetryOnly() {
        val s = chat("Web server", "First" to "Because."); list(); open(s); val r = ask("go"); r.delta("Half."); until { has("Half.") }; r.finish("failed", output = "", usage = null, error = "boom", transcript = emptyList()); until(15_000) { hasTag("errorCard") }; idle()
        assertTrue(has("Send again")); assertEquals("only the earlier, answered one", 1, compose.onAllNodes(hasContentDescription(label)).fetchSemanticsNodes().size)
    }

    @Test fun neitherDoesAFailureThatIsInTheHistory() {
        val s = chat("Web server", "First" to "Because."); list(); open(s); val r = ask("go"); r.delta("Half."); until { has("Half.") }; r.finish("failed", output = "Half.", usage = null, error = "boom"); until(15_000) { hasTag("errorCard") && h.graph.runs.trackers.value.isEmpty() }; idle()
        assertTrue(has("Half.")); assertEquals(1, compose.onAllNodes(hasContentDescription(label)).fetchSemanticsNodes().size)
    }
    /** Reopened, a failed turn has only Hermes's own line about it left: still not an answered question. */
    @Test fun aReopenedFailedTurnHasNoEdit() {
        val s = local.newSession("Failed"); with(local) { s.addMessage(msg("user", "First")); s.addMessage(msg("assistant", "Because.")); s.addMessage(msg("user", "Second")); s.addMessage(msg("assistant", "Half of")); s.addMessage(msg("assistant", "It failed.", kotlinx.serialization.json.buildJsonObject { put("finish_reason", kotlinx.serialization.json.JsonPrimitive("error")); put("display_kind", kotlinx.serialization.json.JsonPrimitive("failed_turn")) })) }
        list(); open(s); until { has("Half of") && hasTag("notice") }; assertEquals(1, compose.onAllNodes(hasContentDescription(label)).fetchSemanticsNodes().size)
    }
    /** A helper's result is a user row in Hermes's records (proven, background-results-proof): never sent as the owner's words. */
    @Test fun aHelpersResultIsNeverTheOwnersMessage() {
        val s = local.newSession("Helper"); with(local) { s.addMessage(msg("user", "My question")); s.addMessage(msg("assistant", "On it.")); s.addMessage(msg("user", "[ASYNC DELEGATION BATCH COMPLETE] /srv/log", kotlinx.serialization.json.buildJsonObject { put("display_kind", kotlinx.serialization.json.JsonPrimitive("async_delegation_complete")) })); s.addMessage(msg("assistant", "The helper is done.")) }
        list(); open(s); until { has("The helper is done.") }; assertEquals("no edit under it", 1, compose.onAllNodes(hasContentDescription(label)).fetchSemanticsNodes().size)
        val m = app.talaria.chat.ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(s.id)); until { m.history.size == 4 }; assertEquals("My question", m.lastUserText())
        type("/retry"); until { local.runs.size == 1 }; assertEquals("My question", local.latestRun().input)
    }
}
