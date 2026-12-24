package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextClearance
import kotlinx.coroutines.launch
import androidx.compose.ui.test.printToString
import app.talaria.fake.FakeHermes
import app.talaria.run.LogItem
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.run.StepStatus
import app.talaria.chat.ChatModel
import app.talaria.data.chatKey
import app.talaria.run.RunError
import app.talaria.ui.chat.Fix
import app.talaria.ui.chat.doneSoFar
import app.talaria.ui.chat.fixFor
import app.talaria.ui.chat.unfinishedWhy
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.unit.dp
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 1.10.1 (#108, #113): calm progress, a follow-up only if the task succeeds, and Continue from here. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class OneTenOneTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun texts() = compose.onAllNodes(androidx.compose.ui.test.isRoot(), useUnmergedTree = true).printToString(maxDepth = 60).lines().filter { "Text = " in it }.joinToString(" | ") { it.trim() }
    override fun until(ms: Long, cond: () -> Boolean) = try { super.until(ms, cond) } catch (e: androidx.compose.ui.test.ComposeTimeoutException) { throw AssertionError("SCREEN " + texts(), e) }
    private fun press(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle() }

    /** Opens "Web server" on the fake, sends [text], and returns once its run has started. */
    private fun startRun(text: String = "Update the server", undoMs: Long? = null, gaps: List<Long>? = null): FakeHermes.Run {
        val s = local.newSession("Web server")
        h = UiHarness("Local" to local, timing = app.talaria.run.Timing(undoMs = undoMs ?: 1500).let { t -> gaps?.let { t.copy(answerGapsMs = it) } ?: t })
        if (undoMs != null) { apart { h.graph.store.updateAgent("agent-0") { it.copy(undoSend = true) } }; until { h.graph.agents.value.single().undoSend } }
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }
        compose.onNodeWithText("Web server").performClick()
        until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput(text)
        compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() && hasTag("liveLine") }
        return local.runs.values.single().also { check(it.sessionId == s.id) }
    }

    // ---- #113: calm progress ----

    private fun tool(id: String, status: StepStatus = StepStatus.Ok) = LogItem.Tool(id, "terminal", "step $id", status)
    private val working = RunUi("l", "a", "s", runId = "r", userText = "hi", phase = RunPhase.Running)

    @Test fun doneSoFarNeedsThreeFinishedStepsAClosedLogAndNothingSaid() {
        val three = working.copy(log = listOf(tool("1"), tool("2", StepStatus.Fail), tool("3"), tool("4", StepStatus.Running)))
        assertEquals(listOf("1", "2", "3"), doneSoFar(three, logOpen = false).map { it.id })
        assertEquals("the newest three", listOf("2", "3", "5"), doneSoFar(three.copy(log = three.log + tool("5")), false).map { it.id })
        assertTrue("two aren't enough", doneSoFar(working.copy(log = listOf(tool("1"), tool("2"), tool("3", StepStatus.Running))), false).isEmpty())
        assertTrue("the log is open", doneSoFar(three, logOpen = true).isEmpty())
        assertTrue("it said something", doneSoFar(three.copy(commentary = "Halfway there."), false).isEmpty())
        assertTrue("the answer is coming", doneSoFar(three.copy(answer = "All done"), false).isEmpty())
        assertTrue("it ended", doneSoFar(three.copy(outcome = RunPhase.Done), false).isEmpty())
    }

    /** A model that says nothing while it works: the last few steps show under the live line, until it speaks. Never opens the log. */
    @Test fun aSilentTaskShowsWhatItHasDoneUntilItSaysSomething() {
        val run = startRun()
        run.toolStart("c1", "terminal", "docker ps"); run.toolDone("c1", "terminal")
        run.toolStart("c2", "terminal", "apt update"); run.toolDone("c2", "terminal")
        until { has(" · 2 steps") }
        assertFalse("two steps aren't enough", hasTag("doneSoFar"))
        run.toolStart("c3", "terminal", "df -h"); run.toolDone("c3", "terminal")
        run.toolStart("c4", "terminal", "apt upgrade -y")
        until { hasTag("doneSoFar") }
        val trail = compose.onNodeWithTag("doneSoFar", useUnmergedTree = true).fetchSemanticsNode()
        val said = trail.config[SemanticsProperties.ContentDescription].single()
        assertTrue(said, said.startsWith("Done so far:") && "docker ps" in said && "df -h" in said)
        assertEquals("the log stays closed", "Collapsed", compose.onNodeWithTag("logHeader").fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        assertEquals("no live announcement", null, trail.config.getOrElseNullable(SemanticsProperties.LiveRegion) { null })
        // Its own words take the trail's place.
        run.emit("message.interim", buildJsonObject { put("text", "Containers are fine; upgrading packages next.") })
        until { hasTag("commentary") }
        assertFalse(hasTag("doneSoFar"))
        assertEquals(1, local.runs.size)
        press("logHeader") // the work log still has every step and the note
        until { has("Containers are fine") && has("docker ps") }
    }

    // ---- #108 item 12: Continue from here ----

    @Test fun unfinishedSaysWhyInPlainWordsAndNeverShowsHermessLabel() {
        assertEquals("It reached its limit of 90 rounds of work before it could finish.", unfinishedWhy(RunError.Unfinished("max_iterations_reached(90/90)")))
        assertEquals("It used up its budget for this task before it could finish.", unfinishedWhy(RunError.Unfinished("budget_exhausted")))
        assertEquals("A safety check on the agent stopped it partway.", unfinishedWhy(RunError.Unfinished("guardrail_halt")))
        val odd = unfinishedWhy(RunError.Unfinished("local_processing_error(/home/me/.hermes key=sk-123)"))
        assertEquals("It stopped before it could finish.", odd)
        assertEquals(Fix.Continue, fixFor(RunError.Unfinished("budget_exhausted")))
    }

    /** The budget ran out: the card says so, the reply so far stays, and Continue only words a follow-up. Nothing is sent. */
    @Test fun anUnfinishedTaskOffersToContinueWithoutSendingAnything() {
        val run = startRun("Check all five disks")
        run.toolStart("c1", "terminal", "smartctl -a /dev/sda"); run.toolDone("c1", "terminal")
        run.finish("failed", output = "Checked 3 of 5 disks so far.", exitReason = "max_iterations_reached(90/90)")
        until { has("Unfinished") }
        assertTrue(texts(), has("limit of 90 rounds") && has("Checked 3 of 5 disks so far."))
        assertFalse("not an error", has("couldn't finish"))
        compose.onNodeWithTag("fix").assertHeightIsAtLeast(48.dp).assertTextEquals("Continue from here")
        compose.onNodeWithTag("composer").performTextInput("Also the NAS.")
        press("fix")
        until { compose.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsProperties.EditableText].text.contains("finish the rest") }
        val box = compose.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertTrue("after what was typed", box.startsWith("Also the NAS.") && box.endsWith(ChatModel.CONTINUE))
        press("fix") // a second tap doesn't add it twice
        assertEquals(box, compose.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        Thread.sleep(300); assertEquals("nothing sent", 1, local.runs.size)
        // Still there once the finished turn is the history's.
        until(15_000) { h.graph.runs.trackers.value.isEmpty() }; compose.waitForIdle()
        assertTrue(has("Unfinished") && has("Checked 3 of 5 disks so far."))
    }

    // ---- #108 item 9: only if successful ----

    private fun <T> apart(f: suspend () -> T): T { var out: Result<T>? = null; val t = Thread { out = runCatching { kotlinx.coroutines.runBlocking { f() } } }.apply { start() }; until(15_000) { !t.isAlive }; return out!!.getOrThrow() }
    private fun box() = compose.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun held(run: FakeHermes.Run) = apart { h.rawStore.held(chatKey("agent-0", run.sessionId)) }

    private fun queue(text: String, onlyIfOk: Boolean) {
        compose.onNodeWithTag("composer").performTextInput(text)
        until { has("Send after it finishes") }
        compose.onNodeWithText("Send after it finishes").performClick(); compose.waitForIdle()
        until { hasTag("queueWhen") }
        chosen(compose.onNodeWithText("After this finishes"), true) // as before, unless chosen
        if (onlyIfOk) { compose.onNodeWithText("Only if successful").performClick(); compose.waitForIdle(); chosen(compose.onNodeWithText("Only if successful"), true) }
        compose.onNodeWithTag("send").performClick()
        until { hasTag("queuedChip") }
    }

    @Test fun onlyIfSuccessfulKeepsTheFollowUpWhenTheTaskFailsAndSendsItWhenAsked() {
        val run = startRun()
        queue("Then restart nginx", onlyIfOk = true)
        assertTrue(texts(), has("Sends if it succeeds: Then restart nginx"))
        until { apart { h.rawStore.activeRuns() }.singleOrNull()?.queuedIfOk == true } // saved with it: a restart keeps the condition
        run.finish("failed", error = "HTTP 500: upstream exploded")
        until { hasTag("heldCard") }
        assertTrue(has("Not sent: the task didn't finish cleanly") && has("Then restart nginx"))
        Thread.sleep(500); assertEquals("not sent by itself", 1, local.runs.size)
        assertEquals("kept on the phone", "Then restart nginx", held(run))
        for (b in listOf("heldSend", "heldEdit", "heldDismiss", "heldOpen")) compose.onNodeWithTag(b, useUnmergedTree = true).assertHeightIsAtLeast(48.dp)
        press("heldSend")
        until { local.runs.size == 2 }
        assertEquals("Then restart nginx", local.latestRun().input)
        until { !hasTag("heldCard") }; assertEquals(null, held(run))
    }

    @Test fun onlyIfSuccessfulGoesAfterACleanFinish() {
        val run = startRun()
        queue("Then restart nginx", onlyIfOk = true)
        run.finish(output = "Updated.")
        until { local.runs.size == 2 }
        assertEquals("Then restart nginx", local.latestRun().input)
        assertFalse(hasTag("heldCard"))
        // The choice was for that message: the next one queued starts from "After this finishes" again.
        compose.onNodeWithTag("composer").performTextInput("and then?")
        until { has("Send after it finishes") }; compose.onNodeWithText("Send after it finishes").performClick(); compose.waitForIdle()
        until { hasTag("queueWhen") }; chosen(compose.onNodeWithText("After this finishes"), true)
    }

    /** As before: "After this finishes" goes whatever the end. */
    @Test fun afterThisFinishesGoesEvenWhenTheTaskFails() {
        val run = startRun()
        queue("Then restart nginx", onlyIfOk = false)
        assertTrue(has("Sends when done: Then restart nginx"))
        run.finish("failed", error = "HTTP 500: upstream exploded")
        until { local.runs.size == 2 }
        assertFalse(hasTag("heldCard"))
    }

    /** An unfinished task isn't a clean finish either. The follow-up is read in full, and Edit moves it into the box in one write. */
    @Test fun anUnfinishedTaskHoldsItAndEditPutsItInTheBox() {
        val run = startRun()
        queue("Then restart nginx", onlyIfOk = true)
        run.finish("failed", output = "Half done.", exitReason = "budget_exhausted")
        until { hasTag("heldCard") && has("Unfinished") }
        compose.onNodeWithTag("composer").performTextInput("First:")
        press("heldOpen")
        until { hasTag("queuedText") }
        assertTrue(has("Not sent: the task didn't finish cleanly") && has("Edit in the message box"))
        press("queuedTakeBack")
        until { box().contains("Then restart nginx") }
        assertTrue(box(), box().startsWith("First:"))
        until { !hasTag("heldCard") }; assertEquals(null, held(run))
        Thread.sleep(300); assertEquals(1, local.runs.size)
    }

    // ---- review round 1 ----

    /** A Stop, an interruption and an empty reply aren't clean finishes either (an expired one: RunReducerTest). */
    private fun keptBackWhen(end: (FakeHermes.Run) -> Unit) {
        val run = startRun()
        queue("Then restart nginx", onlyIfOk = true)
        end(run)
        until { hasTag("heldCard") }
        Thread.sleep(300); assertEquals(1, local.runs.size)
        assertEquals("Then restart nginx", held(run))
    }
    @Test fun aStoppedTaskKeepsItBack() = keptBackWhen { it.finish("cancelled", output = "", usage = null, transcript = emptyList()) }
    @Test fun anInterruptedTaskKeepsItBack() = keptBackWhen { it.finish("interrupted", output = "", usage = null, error = "Gateway shutdown interrupted the run.", transcript = emptyList()) }
    @Test fun anEmptyReplyKeepsItBack() = keptBackWhen { it.finish(output = "", transcript = emptyList()) }

    /** The task failed during the undo wait: no task is running at the end of it, and the message is still only for a clean finish. */
    @Test fun aTaskThatFailsDuringTheUndoWaitKeepsItBack() {
        val run = startRun(undoMs = 1500)
        compose.onNodeWithTag("composer").performTextInput("Then restart nginx")
        until { has("Send after it finishes") }; compose.onNodeWithText("Send after it finishes").performClick(); compose.waitForIdle()
        until { hasTag("queueWhen") }; compose.onNodeWithText("Only if successful").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("send").performClick(); compose.waitForIdle()
        run.finish("failed", error = "HTTP 500: upstream exploded")
        until(15_000) { hasTag("heldCard") }
        Thread.sleep(500); assertEquals("not sent", 1, local.runs.size)
        assertEquals("Then restart nginx", held(run)); assertEquals("", box())
    }

    // ---- review round 3 ----

    /** Tapped "Only if successful" and Send, with undo send on: the message waits [undoMs] before it goes. */
    private fun sendIfOkWithUndo(text: String = "Then restart nginx") {
        compose.onNodeWithTag("composer").performTextInput(text)
        until { has("Send after it finishes") }; compose.onNodeWithText("Send after it finishes").performClick(); compose.waitForIdle()
        until { hasTag("queueWhen") }; compose.onNodeWithText("Only if successful").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("send").performClick(); compose.waitForIdle()
    }

    /** The task's own send failed during the undo wait: it never ran, so it didn't succeed. */
    @Test fun aTaskWhoseSendFailsDuringTheUndoWaitKeepsItBack() {
        local.runRepliesHeld = true // admitted, the answer not back yet: the task has no run id
        val run = startRun(undoMs = 1500)
        sendIfOkWithUndo()
        local.answerAfterAdmit.set(401); local.runRepliesHeld = false
        until { h.graph.runs.trackers.value.any { it.state.value.sendFailed } }
        until(15_000) { hasTag("heldCard") }
        Thread.sleep(500); assertEquals("not sent", 1, local.runs.size)
        assertEquals("Then restart nginx", held(run)); assertEquals("", box())
    }

    /** Ended during the undo wait, its reply still being looked for: it is judged once that's known (here: an empty reply). */
    @Test fun aTaskStillCheckingItsReplyIsJudgedWhenItKnows() {
        val run = startRun(undoMs = 1500, gaps = listOf(6_000))
        sendIfOkWithUndo()
        run.finish(output = "", transcript = emptyList())
        // Ended, and still looking for its reply (6 s) when the undo wait is over: it went with the task, judged at its end.
        until(15_000) { hasTag("heldCard") }
        Thread.sleep(500); assertEquals("not sent", 1, local.runs.size)
        assertEquals("Then restart nginx", held(run))
    }

    /** With something attached the box stays as it is, and says why (not "the box changed"). */
    @Test fun keptBackWithAnAttachmentStaysInTheBox() {
        val run = startRun(undoMs = 3000)
        val f = h.graph.attached.put("n.txt", app.talaria.attach.Attached.Kind.Text, "text".toByteArray())
        compose.runOnUiThread { h.graph.drafts.update(chatKey("agent-0", run.sessionId)) { it.copy(files = listOf(f)) } }
        sendIfOkWithUndo()
        run.finish("failed", error = "boom")
        until { h.graph.runs.trackers.value.all { it.state.value.synced } } // over before the wait is: not "still running"
        until(15_000) { has("What you attached can be sent when the task has finished") }
        assertFalse(has("the box changed"))
        assertEquals("Then restart nginx", box()); assertEquals(null, held(run)); assertEquals(1, local.runs.size)
    }

    /** It went (the task finished cleanly during the undo wait): the choice was for that message. */
    @Test fun aConditionalSendThatGoesAtOnceResetsTheChoice() {
        val run = startRun(undoMs = 1500)
        sendIfOkWithUndo()
        run.finish(output = "Updated.")
        until(15_000) { local.runs.size == 2 }
        assertEquals("Then restart nginx", local.latestRun().input)
        until { hasTag("liveLine") }
        compose.onNodeWithTag("composer").performTextInput("and then?")
        until { has("Send after it finishes") }; compose.onNodeWithText("Send after it finishes").performClick(); compose.waitForIdle()
        until { hasTag("queueWhen") }; chosen(compose.onNodeWithText("After this finishes"), true)
    }

    /** What is queued next goes with what is queued (one message): it takes the first's choice, and says so. */
    @Test fun aSecondQueuedMessageGoesWithTheFirstsChoice() {
        val run = startRun()
        queue("Then restart nginx", onlyIfOk = true)
        compose.onNodeWithTag("composer").performTextInput("and check the logs")
        until { has("Send after it finishes") }; compose.onNodeWithText("Send after it finishes").performClick(); compose.waitForIdle()
        until { has("Everything queued waits for a clean finish") }
        assertFalse("no choice to make", has("Only if successful"))
        compose.onNodeWithTag("send").performClick()
        until { has("Sends if it succeeds: Then restart nginx · and check the logs") }
        run.finish("failed", error = "boom")
        until { hasTag("heldCard") }
        assertEquals("Then restart nginx\n\nand check the logs", held(run))
    }

    /** Send now goes after a task that is running by then, as a message of its own: never added into it. */
    @Test fun sendNowWhileAnotherTaskRunsQueuesIt() {
        val run = startRun()
        queue("Then restart nginx", onlyIfOk = true)
        run.finish("failed", error = "boom"); until { hasTag("heldCard") }
        compose.onNodeWithTag("composer").performTextInput("Try again"); compose.onNodeWithTag("send").performClick()
        until { local.runs.size == 2 && hasTag("liveLine") }
        until { h.graph.runs.trackers.value.any { it.state.value.runId != null && it.state.value.outcome == null } } // it could take added words
        compose.onNodeWithTag("composer").performTextInput("x"); until { has("Add to current task") }
        compose.onNodeWithText("Add to current task").performClick(); compose.onNodeWithTag("composer").performTextClearance(); compose.waitForIdle()
        press("heldSend")
        until { has("Sends when done: Then restart nginx") }
        assertEquals(2, local.runs.size)
        assertTrue("not added to the running task", local.requests.none { it.path.endsWith("/steer") })
    }

    /** More kept back since the card was read: Send now takes nothing (nothing lost), and the card shows it all. Dismiss lets it go. */
    @Test fun aFollowUpKeptBackMeanwhileIsNeverLost() {
        val run = startRun()
        queue("Then restart nginx", onlyIfOk = true)
        run.finish("failed", error = "boom"); until { hasTag("heldCard") }
        val key = chatKey("agent-0", run.sessionId)
        apart { h.rawStore.removeRun("nothing", held = key to "and then reboot") } // another task's, kept back after the card was read
        press("heldSend")
        until { has("and then reboot") }
        Thread.sleep(300); assertEquals("nothing sent", 1, local.runs.size)
        assertEquals("Then restart nginx\n\nand then reboot", held(run))
        press("heldDismiss")
        until { !hasTag("heldCard") }; until { held(run) == null }; assertEquals(1, local.runs.size)
    }

    /** Taken back after it was kept back: the owner is told where it is, under the title the sheet opened with. */
    @Test fun takeBackAfterItWasKeptBackSaysWhereItIs() {
        val run = startRun()
        queue("Then restart nginx", onlyIfOk = true)
        press("queuedOpen"); until { hasTag("queuedText") }
        assertTrue(has("Everything queued waits for a clean finish"))
        run.finish("failed", error = "boom"); until { hasTag("heldCard") }
        assertTrue(has("Everything queued waits for a clean finish"))
        press("queuedTakeBack")
        until { has("Not sent, kept below: the task didn't end cleanly.") }
        assertEquals("", box()); assertEquals("Then restart nginx", held(run))
    }

    /** Kept back under its own key: no chat's key can be taken for one, and it goes with its chat and with its agent. */
    @Test fun deletingTheChatOrTheAgentDropsWhatWasKeptBack() {
        val run = startRun()
        queue("Then restart nginx", onlyIfOk = true)
        run.finish("failed", error = "boom"); until { hasTag("heldCard") }
        apart { h.rawStore.setUndelivered(chatKey("agent-0", "x#held"), "another chat's") }
        assertEquals(null, apart { h.rawStore.held(chatKey("agent-0", "x")) })
        var done = false
        h.scope.launch { done = app.talaria.ui.ChatActions(h.graph, app.talaria.ui.common.Toaster()).delete(h.graph.agents.value.single(), app.talaria.api.SessionDto(run.sessionId)) }
        until { done }
        until { held(run) == null }
        val key = chatKey("agent-0", run.sessionId)
        apart { h.rawStore.removeRun("nothing", held = key to "again") }
        assertTrue(apart { h.graph.removeAgent("agent-0") })
        assertEquals(null, held(run))
    }
}
