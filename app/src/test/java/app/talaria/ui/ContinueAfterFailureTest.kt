package app.talaria.ui

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import app.talaria.chat.ChatModel
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import androidx.compose.ui.unit.dp
import app.talaria.run.RunError
import app.talaria.ui.chat.Fix
import app.talaria.ui.chat.fixFor
import app.talaria.ui.chat.unfinishedWhy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** #192, DEC-4: a task that failed after steps that are done says how many, and is continued, not sent a second time. */
class ContinueAfterFailureTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val shown = mutableStateOf<UiHarness?>(null)
    override val timing = QUICK.copy(unknownPollMs = 200, pollMs = 50)

    private fun settle(ms: Long = 700) { val end = System.currentTimeMillis() + ms; until(ms + 5_000) { System.currentTimeMillis() >= end }; idle() }
    private fun button(t: String) = nodes(hasText(t) and hasAnyAncestor(hasTestTag("errorCard"))).isNotEmpty()
    private fun fix() { compose.onNodeWithTag("fix", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); idle() }
    private fun box() = compose.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun openChat() { until { drawn("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }; idle() }
    private fun working(before: Boolean = true, opened: Boolean = true, words: String = "Move the photos"): FakeHermes.Run {
        if (before) local.newSession("Web server"); h = UiHarness("Homelab" to local, timing = timing); shown.value = h
        compose.setContent { shown.value?.let { now -> key(now) { TalariaTheme { TalariaRoot(now.graph) } } } }; openChat(); if (!before) until { drawn("Good morning") }
        // The chat's opening read is over: one still on its way could bring the question along before the task has failed.
        if (opened) until { h.graph.looking.keys.let { l -> l.isNotEmpty() && l.none { (it as ChatModel).refreshing } } } else until { local.requests.any { it.path.endsWith("/messages") } }
        compose.onNodeWithTag("composer").performTextInput(words); compose.onNodeWithTag("send").performClick(); until { h.graph.runs.trackers.value.any { it.state.value.runId != null } }
        return local.latestRun()
    }
    private fun FakeHermes.Run.steps(ok: Int, failed: Int = 0, open: Int = 0) {
        for (n in 1..ok) { toolStart("ok$n", "terminal", "step $n"); toolDone("ok$n", "terminal") }
        for (n in 1..failed) { toolStart("no$n", "terminal", "bad $n"); toolDone("no$n", "terminal", error = true, preview = "exit 1") }
        for (n in 1..open) toolStart("at$n", "terminal", "still $n")
        until { h.graph.runs.trackers.value.single().state.value.let { it.toolCount == ok + failed + open && it.failedCount == failed } }
    }
    private fun FakeHermes.Run.fails(why: String = "HTTP 503: Service unavailable.") { finish("failed", output = "", usage = null, error = why, transcript = emptyList()); until { hasTag("errorCard") }; settle() }
    private fun sent() = local.runs.values.map { it.input }

    /** Two done, one that failed and one still at work: two. The button fills the box, after what is in it, and sends nothing. */
    @Test fun twoDoneAreSaidAndContinued() {
        val run = working(); run.steps(ok = 2, failed = 1, open = 1); run.fails()
        assertTrue(drawn("The model isn't answering.")); assertTrue(drawn("2 steps were finished before this. They aren't undone."))
        assertTrue(button("Continue from here")); assertFalse("the whole request isn't offered again", button("Send again")); assertEquals("one thing to do", 1, nodes(hasTestTag("fix")).size)
        compose.onNodeWithTag("composer").performTextInput("Skip the videos."); fix()
        assertEquals("Skip the videos.\n\n" + ChatModel.CONTINUE, box()); settle(); assertEquals(listOf("Move the photos"), sent()); assertEquals(0, local.steers.size)
    }
    @Test fun oneIsSaidAsOne() { val run = working(); run.steps(1); run.fails("RuntimeError: boom"); assertTrue(drawn("1 step was finished before this. It isn't undone.")); assertTrue(button("Continue from here")) }
    /** Nothing was done: as before, the request goes again. */
    @Test fun noneDoneIsSentAgain() {
        val run = working(); run.steps(ok = 0, failed = 1, open = 1); run.fails(); assertFalse(drawn("finished before this")); assertTrue(button("Send again")); assertFalse(button("Continue from here"))
        fix(); until { local.runs.size == 2 }; assertEquals(listOf("Move the photos", "Move the photos"), sent())
    }
    @Test fun anotherModelGoesOnToo() {
        val run = working(); run.steps(2); run.fails("HTTP 404: The model `x` does not exist or you do not have access to it.")
        assertTrue(drawn("2 steps were finished before this.")); assertTrue(button("Choose another model")); assertFalse(button("Continue from here")); fix(); until { drawn("claude-haiku-5-5") }; assertEquals(listOf("Move the photos"), sent())
        assertEquals("the sentence, not the request", ChatModel.CONTINUE, h.graph.drafts[app.talaria.data.chatKey("agent-0", run.sessionId)].text)
    }
    /** A limit that should be over by now: on from there, whichever model was asked for. */
    @Test fun afterTheResetTimeItGoesOn() {
        val run = working(); run.steps(2); run.fails("Codex provider quota exhausted (429); retry after 0s.")
        assertTrue(drawn("ChatGPT's allowance was used up.")); assertTrue(drawn("It should have reset today ")); assertTrue(drawn("2 steps were finished before this."))
        assertTrue(button("Continue from here")); assertFalse(button("Send again")); fix(); assertEquals(ChatModel.CONTINUE, box()); assertEquals(listOf("Move the photos"), sent())
    }
    /** "Send it again" would be the whole request. */
    @Test fun itsWordsDontSaySendAgain() { val run = working(); run.steps(2); run.fails("HTTP 429: Rate limit reached for requests per min (RPM): Limit 3, Used 3."); assertTrue(drawn("Wait a minute, then continue.")); assertFalse(drawn("send it again")) }
    @Test fun aRefusedRequestStaysAsItWas() { val run = working(); run.steps(2); run.fails("content_policy_blocked: HTTP 400: flagged"); assertTrue(button("Change the text")); assertFalse(drawn("finished before this")) }
    @Test fun aChatThatIsTooLongStaysAsItWas() { val run = working(); run.steps(2); run.fails("This conversation has grown too long for gpt-5.5."); assertTrue(button("New chat with this")); assertFalse(drawn("finished before this")) }
    /** The agent never saved the question: it knows nothing to go on with. */
    @Test fun aQuestionTheAgentDoesntHaveIsSentAgain() { local.persistRunUserMessage = { false }; val run = working(); run.steps(2); run.fails(); assertTrue(button("Send again")); assertFalse(drawn("finished before this")) }
    /** Until its history is in nobody knows which it is: no button that could send all of it again, or change under a finger. */
    @Test fun noButtonUntilTheHistoryIsIn() {
        val run = working(); run.steps(2); local.messagesDelayMs = 2_500; run.finish("failed", output = "", usage = null, error = "HTTP 503: Service unavailable.", transcript = emptyList()); until { hasTag("errorCard") }
        assertFalse(button("Send again")); assertFalse("not known yet", button("Continue from here")); assertTrue(drawn("2 steps were finished before this.")); until { button("Continue from here") }
    }
    /** The history can't be read: nobody knows yet whether the agent has the question, so all of it isn't offered again. */
    @Test fun aHistoryThatCannotBeReadKeepsTheCount() {
        val run = working(); run.steps(2); local.messagesFail = true; run.fails(); until { h.graph.runs.trackers.value.single().state.value.synced }; settle()
        assertTrue(drawn("2 steps were finished before this.")); assertEquals("nothing to tap", 0, nodes(hasTestTag("fix")).size)
        local.messagesFail = false; compose.runOnUiThread { h.graph.returns.value += 1 }; until { button("Continue from here") }; assertTrue(drawn("2 steps were finished before this."))
    }
    /** The chat's opening read is slow and brings the question along while the task works: the failed task's card moves to that turn, with its count and its button, though nothing can be read any more. */
    @Test fun aHistoryReadDuringTheTaskIsEnough() {
        local.messagesDelayMs = 5_000; val run = working(opened = false); local.messagesFail = true; run.steps(2); run.fails(); until { h.graph.runs.trackers.value.isEmpty() }; settle()
        assertTrue(drawn("2 steps were finished before this.")); assertEquals(1, nodes(hasTestTag("errorCard")).size); assertTrue(button("Continue from here")); assertFalse(button("Send again"))
        fix(); assertEquals(ChatModel.CONTINUE, box()); settle(); assertEquals(listOf("Move the photos"), sent())
    }
    /** Not at hand at the end, and further back than the newest rows: the chat finds it by itself, without being left. */
    @Test fun aLongTaskIsFoundAgainByItself() {
        val run = working(); run.steps(20); with(local) { sessions[run.sessionId]!!.let { s -> for (n in 1..20) { s.addMessage(toolCallMsg("ok$n", "terminal", "{\"command\": \"step $n\"}")); s.addMessage(toolResultMsg("ok$n", "terminal", "{\"output\": \"fine\", \"exit_code\": 0}")) } } }
        local.messagesFail = true; run.fails(); until { h.graph.runs.trackers.value.single().state.value.synced }; settle(); assertTrue(drawn("20 steps were finished before this.")); assertEquals(0, nodes(hasTestTag("fix")).size)
        local.messagesFail = false; until(60_000) { button("Continue from here") }; assertTrue(drawn("20 steps were finished before this.")); assertFalse(button("Send again"))
    }
    /** Older rows alone don't tell: the newest that are loaded are from before the task. */
    @Test fun olderRowsAloneDontSayTheAgentHasntGotIt() {
        val sid = with(local) { newSession("Web server").also { s -> repeat(40) { s.addMessage(msg("user", "q$it")); s.addMessage(msg("assistant", "a$it")) } }.id }; h = UiHarness("Homelab" to local, timing = timing)
        until { h.graph.agents.value.isNotEmpty() }; val m = ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(sid)); until { !m.refreshing && m.hasOlder }
        compose.runOnUiThread { m.draft = "Move the photos"; m.send() }; until { h.graph.runs.trackers.value.any { it.state.value.runId != null } }; val run = local.latestRun(); run.steps(2)
        local.messagesFail = true; run.finish("failed", output = "", usage = null, error = "HTTP 503: Service unavailable.", transcript = emptyList()); until { m.liveKept.isNotEmpty() }
        local.messagesFail = false; compose.runOnUiThread { m.loadOlder(userAsked = true) }; until { !m.loadingOlder && m.history.size > 30 }; assertEquals(emptyMap<String, Boolean>(), m.agentHas.toMap())
    }
    /** Hermes shortens a chat in place: every row that stays is a new one, with its old time. */
    private fun shortened(words: String, keep: Boolean) {
        with(local) { sessions.values.single().addMessage(msg("user", "Good morning")) }
        val run = working(before = false); run.steps(2)
        with(local) { sessions[run.sessionId]!!.let { s ->
            val old = s.messages.toList(); s.messages.clear(); s.compacted += old; s.addMessage(msg("user", "[CONTEXT COMPACTION] Summary of what came before."))
            if (keep) old.filter { "Move the photos" in it.toString() }.forEach { s.addMessage(kotlinx.serialization.json.JsonObject(it - "id")) }
        } }
        run.fails(); assertTrue(words, drawn("2 steps were finished before this.")); assertFalse(button("Send again")); assertTrue(button("Continue from here")); fix(); assertEquals(ChatModel.CONTINUE, box()); assertEquals(listOf("Move the photos"), sent())
    }
    /** Re-check r3: a page of the shortened chat read after mergeRun put the old history back (the screen's own page-back, landing late): then the chat is read again. */
    @Test fun aLatePageAfterTheSwapBackKeepsTheButton() {
        with(local) { newSession("Web server").addMessage(msg("user", "Good morning")) }
        val run = working(before = false); run.steps(2)
        with(local) { sessions[run.sessionId]!!.let { s ->
            val old = s.messages.toList(); s.messages.clear(); s.compacted += old; s.addMessage(msg("user", "[CONTEXT COMPACTION] Summary of what came before."))
            repeat(6) { s.addMessage(msg("assistant", "kept row $it")) }
        } }
        run.fails(); assertTrue(button("Continue from here"))
        val m = h.graph.looking.keys.first() as ChatModel
        kotlinx.coroutines.runBlocking { m.loadOlderNow(ChatModel.TRANSCRIPT_WINDOW) }
        fun reads() = local.requests.count { it.path.endsWith("/messages") }
        val before = reads()
        compose.runOnUiThread { h.graph.returns.value += 1 }; until { reads() > before }; settle(1_500)
        assertEquals(mapOf(h.graph.runs.trackers.value.single().localId to true), m.agentHas.toMap())
        assertTrue(drawn("2 steps were finished before this.")); assertTrue(button("Continue from here")); assertFalse(button("Send again"))
    }
    @Test fun aChatShortenedMeanwhileStillHasTheQuestion() { local.newSession("Web server"); shortened("the question stayed", keep = true) }
    @Test fun aChatShortenedMeanwhileHasItInItsSummary() { local.newSession("Web server"); shortened("the question is only in the summary", keep = false) }
    /** The same words twice, and the first ones only in the summary: the first task keeps its card, the second one's turn isn't its own. */
    @Test fun continuedTwiceAfterAShorteningTheFirstCardStays() {
        with(local) { newSession("Web server").addMessage(msg("user", "Good morning")) }; val run = working(before = false, words = ChatModel.CONTINUE); run.steps(2)
        with(local) { sessions[run.sessionId]!!.let { s -> s.compacted += s.messages.toList(); s.messages.clear(); s.addMessage(msg("user", "[CONTEXT COMPACTION] Summary of what came before.")) } }
        run.fails(); assertTrue(button("Continue from here")); fix(); compose.onNodeWithTag("send").performClick(); until { local.runs.size == 2 }; local.latestRun().finish(output = "All moved."); until { drawn("All moved.") }; settle()
        assertEquals(listOf(ChatModel.CONTINUE, ChatModel.CONTINUE), sent()); assertTrue(drawn("2 steps were finished before this.")); assertEquals(1, nodes(hasTestTag("errorCard")).size)
        assertEquals("its own card, not one on the second one's turn", listOf(run.id), h.graph.runs.trackers.value.map { it.state.value.runId })
    }
    /** A part of the stream was lost while a step was open: nobody saw how it ended. */
    @Test fun aStepWhoseEndWasLostIsntCounted() {
        fun ev(s: app.talaria.run.RunUi, e: app.talaria.api.RunEvent) = app.talaria.run.RunReducer.apply(s, null, e, 1_000)
        val open = ev(ev(app.talaria.run.RunUi("l", "a", null, userText = "go", startedAtMs = 0), app.talaria.api.RunEvent.ToolStarted("terminal", "ls", "c1")), app.talaria.api.RunEvent.ReplayTruncated(9, 2))
        assertEquals(0, open.finishedSteps); assertEquals(1, ev(open, app.talaria.api.RunEvent.ToolCompleted("terminal", "c1", false, null, "")).finishedSteps)
    }
    /** Hermes tells of a helper twice: as the step that sends it, and as its start. */
    @Test fun aHelperIsOneStep() {
        val run = working(); run.toolStart("h1", "delegate_task", "count the files"); run.emit("subagent.start", buildJsonObject { put("preview", "count the files") }); run.emit("subagent.complete", buildJsonObject { put("status", "completed") }); run.toolDone("h1", "delegate_task")
        until { h.graph.runs.trackers.value.single().state.value.toolCount == 2 }; idle(); run.fails(); assertTrue(drawn("1 step was finished before this."))
    }
    @Test fun aStepWhoseEndNobodyKnowsIsntCounted() {
        fun step(id: String, unsure: Boolean) = app.talaria.run.LogItem.Tool(id, "terminal", id, app.talaria.run.StepStatus.Ok, unsure = unsure)
        assertEquals(1, app.talaria.run.finishedSteps(listOf(step("a", false), step("b", true))))
    }
    @Test fun theSameAfterTheAppWasKilled() {
        val run = working(); run.steps(2); until { kotlinx.coroutines.runBlocking { h.rawStore.activeRuns() }.any { it.runId != null } }
        h.graph.runs.trackers.value.forEach { h.graph.runs.release(it) }; h = UiHarness("Homelab" to local, restartOf = h, timing = timing); shown.value = h; compose.waitForIdle()
        until { drawn("Web server") || hasTag("composer") }; if (!hasTag("composer")) openChat(); until { h.graph.runs.trackers.value.singleOrNull()?.state?.value?.toolCount == 2 }
        run.fails(); assertTrue(drawn("2 steps were finished before this.")); assertTrue(button("Continue from here")); fix(); assertEquals(ChatModel.CONTINUE, box()); assertEquals(listOf("Move the photos"), sent())
    }
    /** The card in the chat's history, once its task is let go of and the chat is opened again. */
    @Test fun theSameInTheChatsHistory() {
        val run = working(); run.steps(2); run.fails(); until { h.graph.runs.trackers.value.isEmpty() }; idle()
        assertTrue(drawn("2 steps were finished before this.")); fix(); assertEquals(ChatModel.CONTINUE, box()); settle(); assertEquals(listOf("Move the photos"), sent())
    }
    /** Words added on the way start a turn of their own in the history: the steps after them count too. */
    @Test fun stepsAroundAnAdditionCount() {
        val run = working(); run.steps(2); with(local) { sessions[run.sessionId]!!.let { s -> for (n in 1..2) { s.addMessage(toolCallMsg("ok$n", "terminal", "{\"command\": \"step $n\"}")); s.addMessage(toolResultMsg("ok$n", "terminal", "{\"output\": \"fine\", \"exit_code\": 0}")); if (n == 1) s.addMessage(msg("user", "and the videos")) } } }
        run.fails(); assertTrue(drawn("2 steps were finished before this.")); assertTrue(button("Continue from here"))
    }

    @Test fun unfinishedSaysWhyInPlainWordsAndNeverShowsHermessLabel() {
        assertEquals("It reached its limit of 90 rounds of work before it could finish.", unfinishedWhy(RunError.Unfinished("max_iterations_reached(90/90)")))
        assertEquals("It used up its budget for this task before it could finish.", unfinishedWhy(RunError.Unfinished("budget_exhausted")))
        assertEquals("A safety check on the agent stopped it partway.", unfinishedWhy(RunError.Unfinished("guardrail_halt")))
        assertEquals("It stopped before it could finish.", unfinishedWhy(RunError.Unfinished("local_processing_error(/home/me/.hermes key=sk-123)")))
        assertEquals(Fix.Continue, fixFor(RunError.Unfinished("budget_exhausted")))
    }

    /** The budget ran out: the card says so, the reply so far stays, and Continue only words a follow-up. Nothing is sent. */
    @Test fun anUnfinishedTaskOffersToContinueWithoutSendingAnything() {
        val run = working(words = "Check all five disks")
        run.toolStart("c1", "terminal", "smartctl -a /dev/sda"); run.toolDone("c1", "terminal")
        run.finish("failed", output = "Checked 3 of 5 disks so far.", exitReason = "max_iterations_reached(90/90)")
        until { has("Unfinished") }
        assertTrue(texts(), has("limit of 90 rounds") && has("Checked 3 of 5 disks so far."))
        assertFalse("not an error", has("couldn't finish"))
        compose.onNodeWithTag("fix").assertHeightIsAtLeast(48.dp).assertTextEquals("Continue from here")
        compose.onNodeWithTag("composer").performTextInput("Also the NAS.")
        fix(); until { box().contains("finish the rest") }
        val typed = box(); assertTrue("after what was typed", typed.startsWith("Also the NAS.") && typed.endsWith(ChatModel.CONTINUE))
        fix(); assertEquals("a second tap doesn't add it twice", typed, box())
        settle(300); assertEquals("nothing sent", 1, local.runs.size)
        // Still there once the finished turn is the history's.
        until(15_000) { h.graph.runs.trackers.value.isEmpty() }; compose.waitForIdle()
        assertTrue(has("Unfinished") && has("Checked 3 of 5 disks so far."))
    }
}
