package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import app.talaria.chat.ChatModel
import app.talaria.fake.FakeHermes
import app.talaria.run.RunError
import app.talaria.ui.chat.ErrorCard
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** #192, DEC-8 and DEC-13: one card after a restart, and one for a message that didn't go out; each thing to do has one button. */
class RestartAndSendCardTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    override val timing = QUICK.copy(unknownPollMs = 200, pollMs = 50, undoMs = 4_000)

    private fun settle(ms: Long = 1_000) { val end = System.currentTimeMillis() + ms; until(ms + 5_000) { System.currentTimeMillis() >= end }; idle() }
    private fun press(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick) }
    private fun tap(tag: String) { press(tag); idle() }
    private fun type(text: String) { compose.onNodeWithTag("composer").performTextInput(text) }
    private fun box() = compose.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun open() {
        local.newSession("Web server"); h = UiHarness("Homelab" to local, timing = timing); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { drawn("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }; idle()
    }
    private fun send(text: String) { type(text); compose.onNodeWithTag("send").performClick() }

    // ---- DEC-8 ----

    /** Three steps done and a fourth at work when the agent restarts. */
    private fun restarted(): FakeHermes.Run {
        open(); send("Move the photos"); until { local.runs.isNotEmpty() }; val run = local.latestRun()
        for (n in 1..3) { run.toolStart("c$n", "terminal", "step $n"); run.toolDone("c$n", "terminal") }; run.toolStart("c4", "terminal", "step 4")
        until { h.graph.runs.states.value.single().toolCount == 4 }; idle()
        run.status = "unknown"; run.streamGone = true; local.dropAllConnections(); until { hasTag("restartNotice") }; idle(); return run
    }
    @Test fun oneCardSaysWhatARestartStopped() {
        restarted(); assertTrue(drawn("Homelab restarted, and this task stopped"))
        val said = nodes(hasAnyAncestor(hasTestTag("restartNotice")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).flatMap { n -> n.config[SemanticsProperties.Text].map { it.text } }.joinToString("\n")
        assertTrue(said, "It had finished 3 steps. They aren't undone." in said && "It won't go on by itself." in said)
        assertTrue("the card's number", drawn("Stopped by a restart · 3 steps")); assertFalse("nothing looks as if it worked on", drawn("Thinking") || drawn("Working ·") || drawn("Stopped by you"))
        assertEquals("no second card", 0, nodes(hasTestTag("errorCard")).size); settle(); assertEquals(1, local.runs.size)
    }
    /** DEC-4: the same count as a failed task's card: a step that failed isn't one that finished. */
    @Test fun aFailedStepIsntCountedAsFinished() {
        open(); send("Move the photos"); until { local.runs.isNotEmpty() }; val run = local.latestRun()
        run.toolStart("c1", "terminal", "step 1"); run.toolDone("c1", "terminal"); run.toolStart("c2", "terminal", "step 2"); run.toolDone("c2", "terminal", error = true, preview = "exit 1")
        until { h.graph.runs.states.value.single().failedCount == 1 }; idle(); run.status = "unknown"; run.streamGone = true; local.dropAllConnections(); until { hasTag("restartNotice") }; idle()
        assertTrue(drawn("It had finished 1 step. It isn't undone."))
    }
    /** READ-2: its line says only what stopped it; among its steps the failed one is in red, also once the chat's history has the task. */
    @Test fun itsFailedStepStaysRedInTheHistory() {
        open(); send("Move the photos"); until { local.runs.isNotEmpty() }; val run = local.latestRun()
        run.toolStart("c1", "terminal", "step 1"); run.toolDone("c1", "terminal", error = true, preview = "exit 1"); until { h.graph.runs.states.value.single().failedCount == 1 }
        with(local) { sessions.values.single().let { s -> s.addMessage(toolCallMsg("c1", "terminal", """{"command": "step 1"}""")); s.addMessage(toolResultMsg("c1", "terminal", """{"output": "", "exit_code": 1, "error": "No room"}""")) } }
        run.status = "unknown"; run.streamGone = true; local.resolvedAs = "interrupted"; local.dropAllConnections(); until { hasTag("restartNotice") }; idle()
        tap("continue"); until { h.graph.runs.trackers.value.isEmpty() }; idle(); assertTrue(drawn("Stopped by a restart · 0 steps")); press("logHeader"); until { hasTag("failedSteps") }; idle()
        val out = mutableListOf<androidx.compose.ui.text.TextLayoutResult>(); compose.onNodeWithTag("failedSteps", useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(out) }
        var fail = androidx.compose.ui.graphics.Color.Unspecified; compose.runOnUiThread { fail = app.talaria.ui.theme.T.fail }
        assertEquals(fail, out.single().layoutInput.style.color)
    }
    @Test fun continueOnlyFillsTheBoxAndTheCardGoes() {
        val run = restarted(); type("Skip the videos."); tap("continue"); until { run.id in local.resolved && !hasTag("restartNotice") && ChatModel.CONTINUE in box() }
        assertTrue(box(), box().startsWith("Skip the videos.")); settle(); assertEquals("nothing sent", 1, local.runs.size); assertEquals(0, local.steers.size)
        assertFalse(hasTag("errorCard")); assertTrue(drawn("Stopped by a restart · 3 steps")); assertFalse(drawn("Stopped by you"))
    }
    /** Closed as "interrupted" (how Hermes ends one that a restart cut off): no error card says it a second time. */
    @Test fun noSecondCardWhenTheAgentCallsItInterrupted() {
        restarted(); local.resolvedAs = "interrupted"; tap("continue"); until { !hasTag("restartNotice") && ChatModel.CONTINUE in box() }; settle(); assertFalse(hasTag("errorCard")); assertFalse(drawn("restarted before it finished"))
    }
    /** The agent had finished it after all: its answer shows, and there is nothing to continue. */
    @Test fun oneThatHadFinishedAfterAllPutsNothingInTheBox() {
        val run = restarted(); type("Skip the videos."); run.output = "All moved."; local.resolvedAs = "completed"; tap("continue"); until { !hasTag("restartNotice") }; settle()
        assertEquals("Skip the videos.", box()); assertFalse(drawn("Stopped by a restart")); assertTrue(drawn("All moved."))
    }
    @Test fun withoutTheAgentTheCardStaysAndTheBoxIsLeftAlone() {
        restarted(); local.reachable = false; local.dropAllConnections(); tap("continue"); until(25_000) { drawn("Couldn't reach Homelab. Try again.") }; assertTrue(hasTag("restartNotice")); assertEquals("", box())
    }
    /** It was reached: only the end isn't in yet, and that is what is said. */
    @Test fun aSlowEndIsNotCalledOutOfReach() {
        restarted(); local.resolvedAs = "unknown"; tap("continue"); until(25_000) { drawn("The task isn't closed yet. Try again.") }; assertFalse(drawn("Couldn't reach")); assertEquals("", box())
        local.resolvedAs = "cancelled"; tap("continue"); until { ChatModel.CONTINUE in box() }
    }
    /** Hermes doesn't know the task any more: nobody saw it finish, so there is something to continue. */
    @Test fun oneThatIsGoneFromTheAgentStillFillsTheBox() {
        val run = restarted(); run.statusGone = true; tap("continue"); until { !hasTag("restartNotice") }; until { ChatModel.CONTINUE in box() }; settle(); assertTrue(drawn("Stopped by a restart · 3 steps"))
    }
    private fun onlyIfItSucceeds() {
        type("Then delete the originals"); until { hasTag("queueWhen") }; compose.onNodeWithText("If it succeeds").performClick(); idle()
    }
    private fun keptBack() { until { drawn("the task didn't succeed") && drawn("Then delete the originals") }; settle(2_000); assertEquals("never sent", listOf("Move the photos"), local.runs.values.map { it.input }) }
    private fun working(): FakeHermes.Run { open(); send("Move the photos"); until { local.runs.isNotEmpty() && hasTag("liveLine") }; idle(); return local.latestRun() }
    private fun FakeHermes.Run.lost() { status = "unknown"; streamGone = true; local.dropAllConnections(); until { hasTag("restartNotice") } }
    /** #108: a task that a restart stopped didn't succeed. Chosen before the restart, sent after it. */
    @Test fun onlyIfItSucceedsIsKeptBackAfterARestart() { val run = working(); onlyIfItSucceeds(); run.lost(); idle(); compose.onNodeWithTag("send").performClick(); keptBack() }
    /** Or sent just before it, while Send could still be undone. */
    @Test fun onlyIfItSucceedsIsKeptBackWhenTheRestartComesInTheUndoWait() {
        val run = working(); h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }; until { h.graph.agents.value.single().undoSend }
        onlyIfItSucceeds(); compose.onNodeWithTag("send").performClick(); compose.waitForIdle(); assertEquals(1, local.runs.size); run.lost(); keptBack()
    }
    /** Out of reach when they were sent: they go, once, when the agent is back, with nothing to tap. */
    @Test fun wordsSentOutOfReachGoWhenTheAgentIsBack() {
        restarted(); local.reachable = false; local.dropAllConnections(); send("Leave it, thanks"); settle(2_000); assertEquals(1, local.runs.size); assertTrue("kept", drawn("Leave it, thanks"))
        local.reachable = true; until(20_000) { local.runs.size == 2 }; settle(); assertEquals("once", listOf("Leave it, thanks", "Move the photos"), local.runs.values.map { it.input }.sorted()); assertFalse(hasTag("restartNotice"))
    }
    /** Words sent instead are a message of their own, once, never added to a task that is over. */
    @Test fun wordsSentInsteadGoAfterIt() = instead("cancelled")
    @Test fun wordsSentInsteadGoAfterOneCalledInterrupted() = instead("interrupted")
    private fun instead(end: String) {
        restarted(); local.resolvedAs = end; send("Leave it, thanks"); until { local.runs.size == 2 }; assertEquals("Leave it, thanks", local.latestRun().input); settle(); assertEquals(2, local.runs.size); assertEquals(0, local.steers.size); assertFalse(hasTag("restartNotice"))
    }

    // ---- DEC-13 ----

    private fun once(tag: String) = assertEquals(tag, 1, nodes(hasTestTag(tag)).size)
    @Test fun aMessageThatWasNotSentHasOneCardAndOneTapSendsItOnce() {
        open(); local.runPost429.set(50); send("go"); until(25_000) { hasTag("errorCard") }; idle()
        assertTrue(drawn("Not sent")); assertTrue(drawn("Your message is kept here.")); assertFalse(drawn("Tap to")); assertFalse(drawn("Retry")); once("errorCard"); once("fix"); once("takeBack")
        assertEquals("only said, not a button", 0, nodes(hasText("Not sent") and hasClickAction()).size)
        local.runPost429.set(0); val fix = compose.onNodeWithTag("fix", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!; compose.runOnUiThread { fix(); fix() }
        until { local.runs.size == 1 }; settle(); assertEquals(1, local.runs.size); assertEquals("go", local.latestRun().input); assertFalse(hasTag("errorCard"))
    }
    /** It may have arrived: never called "not sent", and trying again is one message on the agent. */
    @Test fun oneThatMayHaveArrivedSaysSoAndIsNeverSentTwice() {
        open(); local.dropRunPostAfterAdmit.set(1); local.onRunStarted = { local.reachable = false }; send("go"); until(25_000) { hasTag("errorCard") }; idle()
        assertTrue(drawn("It may have arrived.")); assertTrue(drawn("Trying again can't send it twice.")); assertFalse(drawn("Not sent") || drawn("kept here")); once("fix"); once("takeBack")
        local.onRunStarted = {}; local.reachable = true; tap("fix"); until { !hasTag("errorCard") }; settle(); assertEquals(1, local.runs.size)
    }
    @Test fun aLimitSaysWhenItIsBest() {
        val at = System.currentTimeMillis() + 3_600_000; val clock = java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()))
        compose.setContent { TalariaTheme { ErrorCard(RunError.RateLimited(at), "Homelab", accepted = false, maybe = false) {} } }
        assertTrue(drawn("Best after $clock.")); assertTrue(drawn("Your message is kept here."))
    }
}
