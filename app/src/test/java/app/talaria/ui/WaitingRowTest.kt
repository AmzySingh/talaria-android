package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.asksOwner
import app.talaria.run.Conn
import app.talaria.run.rowWords
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** What a task waits for, on its row in the chat list; and the word Draft, which an approval never hides. */
class WaitingRowTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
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

    private val run = RunUi("l", "agent-0", "s", userText = "x", phase = RunPhase.Running)
    private val prompt = app.talaria.api.Prompt(app.talaria.api.Prompt.Kind.Approval, "p1", 1, "ls")
    @Test fun rowWordsSayWhatItWaitsFor() {
        assertEquals("Working · 0 steps", rowWords(run, "Local"))
        val ask = run.copy(phase = RunPhase.WaitingApproval, prompts = listOf(prompt))
        assertEquals("Needs your approval · Local", rowWords(ask, "Local")); assertTrue(asksOwner(ask))
        assertEquals("Has a question · Local", rowWords(ask.copy(phase = RunPhase.WaitingAnswer), "Local"))
        // the connection lost: it may be answered already, but it isn't working (DEC-12)
        ask.copy(conn = Conn.Reconnecting).let { assertEquals("Needed your approval when last seen", rowWords(it, "Local")); assertEquals("Had a question when last seen", rowWords(it.copy(phase = RunPhase.WaitingAnswer), "Local")); assertFalse(asksOwner(it)) }
        // not confirmed: no prompt held, being stopped
        for (s in listOf(ask.copy(prompts = emptyList()), ask.copy(stopping = true), run.copy(prompts = listOf(prompt)))) { assertEquals("Working · 0 steps", rowWords(s, "Local")); assertFalse(asksOwner(s)) }
        assertTrue(asksOwner(ask.copy(conn = Conn.CaughtUp(2))))
    }
    /** Two tasks in one chat: the one that waits for the owner is never hidden by the other. */
    @Test fun aWaitingTaskIsNeverHiddenByAnotherOne() {
        val ask = run.copy(localId = "a", phase = RunPhase.WaitingApproval, prompts = listOf(prompt)); val done = run.copy(localId = "d", phase = RunPhase.Done)
        for (o in listOf(run, done)) { assertEquals(ask, app.talaria.run.rowTask(listOf(ask, o))); assertEquals(ask, app.talaria.run.rowTask(listOf(o, ask))) }
        assertEquals(run, app.talaria.run.rowTask(listOf(run, done))); assertNull(app.talaria.run.rowTask(emptyList()))
        val over = ask.copy(phase = RunPhase.Done); assertEquals("over: nothing waits", run, app.talaria.run.rowTask(listOf(over, run)))
    }
    @Test fun theRowSaysItAndGoesBackToWorking() {
        val s = chat("Web server", "Hi" to "Hello"); list(); open(s); val r = ask("go"); r.approval("a1", "ls", "List"); until { hasTag("approvalCard") }; back()
        until { has("Needs your approval · List") }; assertFalse(has("Working ·"))
        r.let { local.dropAllConnections() }; local.reachable = false; until { has("Needed your approval when last seen") }; assertFalse(has("Needs your approval")); assertFalse(has("Working ·"))
        local.reachable = true; until(20_000) { has("Needs your approval · List") }
    }
    @Test fun aQuestionToo() {
        val s = chat("Web server", "Hi" to "Hello"); list(); open(s); ask("go").clarify("c1", "Which?", listOf("A", "B")); until { hasTag("questionCard") || has("Which?") }; back()
        until { has("Has a question · Which?") }
    }

    @Test fun aRowSaysDraftAndApprovalWins() {
        val s = chat("Web server", "Hi" to "Hello"); val o = chat("Other", "Hi" to "Hello"); list(); until { hasTag("row-${s.id}") }; assertFalse(has("Draft"))
        h.graph.drafts.setText(chatKey("agent-0", s.id), "half a thought"); until { hasTag("draft-${s.id}") }; assertFalse(hasTag("draft-${o.id}")); assertFalse("no excerpt", has("half a thought"))
        h.graph.drafts.setText(chatKey("agent-0", s.id), "  "); until { !hasTag("draft-${s.id}") }
        // an answer kept for a question isn't ordinary typing
        h.graph.drafts.update(chatKey("agent-0", o.id)) { it.copy(answers = listOf(app.talaria.data.SavedAnswer("c", 1, "mine"))) }; idle(); assertFalse(hasTag("draft-${o.id}"))
        open(s); val r = ask("go"); compose.onNodeWithTag("composer").performTextInput("later"); r.approval("a1", "ls", "List"); until { hasTag("approvalCard") }; back()
        until { has("Needs your approval") }; assertFalse(hasTag("draft-${s.id}"))
        r.finish(output = "Done."); until(15_000) { hasTag("draft-${s.id}") }
    }
}
