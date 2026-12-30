package app.talaria.ui

import app.talaria.run.send
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.*
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.RunTracker
import app.talaria.ui.theme.TalariaTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** §7.10: archiving or deleting a chat whose task is running. */
class ArchiveTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private lateinit var s: FakeHermes.Session
    private lateinit var t: RunTracker

    private fun key() = "agent-0/${s.id}"
    private fun posts(end: String) = local.requests.count { it.method == "POST" && it.path.endsWith(end) }
    private fun run(): FakeHermes.Run = local.runs.values.minByOrNull { it.id }!!

    /** The chat list with one chat whose task is running. */
    private fun start(running: Boolean = true) {
        s = local.newSession("Web server")
        h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { canReach("row-${s.id}") && h.graph.health.status.value["agent-0"].let { it?.reach == app.talaria.ui.agents.Reach.Online && it.version != null } } // its check is done
        idle()
        if (running) {
            t = h.graph.runs.send(h.graph.agents.value.single(), s.id, "long job", ModelChoice(null, null, null))
            until { t.state.value.runId != null }
        }
    }

    private fun longPress(item: String) { compose.onNodeWithTag("row-${s.id}").performTouchInput { longClick() }; waitFor("Rename"); compose.onNodeWithText(item).performClick(); idle(300) }
    private fun swipe(tag: String) { compose.onNodeWithTag("row-${s.id}").performTouchInput { swipeLeft(durationMillis = 300) }; idle(); compose.onNodeWithTag(tag).performClick(); idle(300) }
    private fun screenReader(i: Int) { val a = compose.onNodeWithTag("row-${s.id}").fetchSemanticsNode().config[SemanticsActions.CustomActions]; compose.runOnUiThread { a[i].action() }; idle(300) }
    private fun fromChat(item: String) { compose.onNodeWithTag("row-${s.id}").performClick(); until { canReach("composer") }; compose.onNodeWithContentDescription("Chat options").performClick(); waitFor("Rename"); compose.onNodeWithText(item).performClick(); idle(300) }
    private fun asked() = canReach("stopAndArchive") && canReach("archiveAnyway") && canReach("archiveCancel") && has("This task is still running")

    /** Its task ended while it was archived, and it is restored on another device: as with Undo, that is still to be read. */
    @Test fun restoredElsewhereWhatEndedMeanwhileIsUnread() {
        start(); longPress("Archive"); until { asked() }; compose.onNodeWithTag("archiveAnyway").performClick(); until { s.archived && !canReach("row-${s.id}") }
        run().finish(output = "Done."); until { h.graph.runs.running("agent-0", s.id) == null }; compose.quiet(500); assertFalse(key() in h.graph.news.value.unread)
        s.archived = false; compose.runOnUiThread { h.graph.returns.value += 1 }
        until { canReach("row-${s.id}") && key() in h.graph.news.value.unread }
    }

    /** #193: it can't be opened to be read any more, so nothing of how it ended stays. */
    @Test fun deletedElsewhereItsWordsGoToo() {
        start(running = false)
        // From another thread: a store write waited for on the main thread can hang the test.
        val write = Thread { kotlinx.coroutines.runBlocking { h.graph.store.setEnded(key(), app.talaria.data.Ending(app.talaria.data.Ending.How.Finished, System.currentTimeMillis(), "Done.")) } }.apply { start() }; until { !write.isAlive }
        until { key() in h.graph.news.value.endings }; local.sessions.remove(s.id); longPress("Archive"); until { h.graph.news.value.let { key() !in it.endings && key() !in it.unread } }
    }

    @Test fun everyWayToArchiveAsksWhileATaskRuns() {
        start()
        val ways: List<() -> Unit> = listOf({ swipe("swipeArchive") }, { longPress("Archive") }, { screenReader(0) }, { fromChat("Archive") })
        for (w in ways.dropLast(1)) { w(); assertTrue(asked()); assertFalse(s.archived); compose.onNodeWithTag("archiveCancel").performClick(); idle() }
        ways.last()(); assertTrue(asked()); assertFalse(s.archived)
    }

    @Test fun withoutATaskNothingIsAsked() {
        start(running = false); longPress("Archive")
        until { s.archived }
        assertFalse(asked())
    }

    @Test fun everyKindOfRunningCounts() {
        start()
        val running = { h.graph.runs.running("agent-0", s.id) }
        assertEquals(t, running())
        run().approval("a", "ls", "x"); until { t.state.value.prompts.isNotEmpty() }; assertEquals(t, running())
        run().settle("a"); run().clarify("q", "?", listOf("a")); until { t.state.value.question != null }; assertEquals(t, running())
        local.reachable = false; local.dropAllConnections()
        until { t.state.value.conn == app.talaria.run.Conn.Reconnecting }; assertEquals(t, running())
        local.reachable = true; t.kick(); until { t.state.value.conn != app.talaria.run.Conn.Reconnecting }
        run().finish(output = "ok"); until { running() == null }
    }

    @Test fun sendingCountsAndAFailedSendDoesNot() {
        s = local.newSession("Web server"); local.runPostDelayMs = 1500
        h = UiHarness("Local" to local)
        t = h.graph.runs.send(h.graph.agents.value.single(), s.id, "x", ModelChoice(null, null, null))
        assertEquals(t, h.graph.runs.running("agent-0", s.id))
        until { t.state.value.runId != null }
        t.markFailed()
        assertEquals(null, h.graph.runs.running("agent-0", s.id))
    }

    @Test fun cancelChangesNothing() {
        start(); longPress("Archive"); compose.onNodeWithTag("archiveCancel").performClick(); idle()
        assertFalse(asked()); assertFalse(s.archived)
        assertEquals(0, posts("/stop")); assertEquals(null, t.state.value.outcome); assertTrue(canReach("row-${s.id}"))
    }

    @Test fun archiveAnywayLeavesTheTaskRunningAndCanBeUndone() {
        start(); longPress("Archive"); compose.onNodeWithTag("archiveAnyway").performClick()
        until { s.archived }
        assertEquals(0, posts("/stop")); assertEquals(null, t.state.value.outcome)
        waitFor("Undo"); compose.onNodeWithText("Undo").performClick()
        until { !s.archived }
        assertEquals(1, local.runs.size)
    }

    private fun undo() = compose.onNodeWithTag("toastButton").performClick()
    private val still = "Still archived. Can't reach Local."
    /** An Undo that couldn't reach the agent is offered again, for a minute after each try, and brings the chat back once. */
    @Test fun anUndoThatFailedIsOfferedAgain() {
        start(running = false); longPress("Archive"); until { s.archived && canReach("toastAction") }; until { !canReach("row-${s.id}") }
        local.reachable = false; undo()
        until { has(still) }; idle(50_000); assertTrue("almost a minute later", has(still)); assertTrue(s.archived)
        undo(); until { has(still) }; idle(50_000); assertTrue("a minute again", has(still))
        local.reachable = true; undo(); until { !s.archived }; until { canReach("row-${s.id}") }; idle(2_000)
        assertFalse(canReach("toastAction")); assertEquals("once in the list", 1, compose.onAllNodesWithTag("row-${s.id}").fetchSemanticsNodes().size)
    }
    @Test fun afterAMinuteItIsOver() {
        start(running = false); longPress("Archive"); until { s.archived && canReach("toastAction") }
        local.reachable = false; undo(); until { has(still) }; idle(62_000); assertFalse(canReach("toastAction")); assertTrue(s.archived)
    }
    /** Anything else that went wrong is said in its own words, beside the Undo. A chat that is gone has none. */
    @Test fun anotherErrorIsSaidBesideTheUndoAndAGoneChatHasNone() {
        start(running = false); longPress("Archive"); until { s.archived && canReach("toastAction") }
        local.refuseAll = 503; undo(); until { has("Local is restarting. Try again soon.") }; local.refuseAll = null; assertTrue(has("Chat archived") && canReach("toastButton")); assertTrue(s.archived)
        idle(20_000); local.sessions.remove(s.id); undo(); until { has("That chat is no longer on Local.") }; idle(200); assertFalse(canReach("toastAction"))
    }

    @Test fun stopAndArchiveWaitsForTheAgentsWord() {
        start(); longPress("Archive"); compose.onNodeWithTag("stopAndArchive").performClick()
        until { s.archived }
        assertTrue(run().terminal)
        val order = local.requests.filter { it.path.endsWith("/stop") || it.method == "PATCH" }.map { it.method + it.path.substringAfterLast('/') }
        assertEquals("POSTstop", order.first()); assertTrue(order.last().startsWith("PATCH"))
        waitFor("Undo"); compose.onNodeWithText("Undo").performClick(); until { !s.archived }
        idle(1500); assertEquals(1, local.runs.size) // Undo brings the chat back, not the task
    }

    @Test fun undoAfterArchivingFromInsideTheChatBringsTheRowBackEvenAfterARefresh() {
        start(running = false); local.listDelayMs = 2000; fromChat("Archive")
        until { s.archived }; until { canReach("newChat") }
        until { local.requests.count { it.path == "/api/sessions" && it.method == "GET" } >= 2 } // the list is asked again: its answer, without the chat, is on its way
        assertFalse(canReach("row-${s.id}"))
        compose.onNodeWithText("Undo").performClick()
        until { !s.archived }
        until { canReach("row-${s.id}") }
        local.listDelayMs = 0
        val end = System.currentTimeMillis() + 3000; until(6000) { System.currentTimeMillis() > end } // the list asked before Undo lands
        assertTrue("the late list took the row away", canReach("row-${s.id}"))
    }

    @Test fun fromInsideTheChatItGoesBackOnlyOnceArchived() {
        start(); fromChat("Archive"); compose.onNodeWithTag("stopAndArchive").performClick()
        until { s.archived }
        until { canReach("newChat") }
    }

    @Test fun ifTheStopCannotBeSentNothingIsArchivedAndItSaysWhy() {
        start(); longPress("Archive")
        local.reachable = false; local.dropAllConnections()
        compose.onNodeWithTag("stopAndArchive").performClick()
        until(20_000) { has("Can't reach Local, so the task may still be running. The chat wasn't archived.") }
        assertFalse(s.archived); assertTrue(local.requests.none { it.method == "PATCH" })
        assertTrue(canReach("row-${s.id}"))
    }

    @Test fun ifTheAgentNeverConfirmsNothingIsArchived() {
        start(); local.ignoreStop = true
        val r = apart { t.stopAndConfirm(1500) }
        assertEquals(RunTracker.Ended.NotYet, r)
        assertFalse(s.archived)
    }

    @Test fun losingTheAgentWhileWaitingIsNotAConfirmation() {
        start(); local.ignoreStop = true
        val done = java.util.concurrent.atomic.AtomicReference<RunTracker.Ended>()
        Thread { done.set(kotlinx.coroutines.runBlocking { t.stopAndConfirm(4000) }) }.start()
        until { posts("/stop") == 1 }
        local.reachable = false; local.dropAllConnections()
        until(15_000) { done.get() != null }
        assertEquals(RunTracker.Ended.Unreachable, done.get())
    }

    @Test fun aTaskTheAgentNoLongerKnowsIsNotAConfirmation() {
        start(); local.ignoreStop = true; run().streamGone = true; run().statusGone = true; local.dropAllConnections()
        val r = apart { t.stopAndConfirm(20_000) }
        assertEquals(RunTracker.Ended.Unknown, r)
    }

    /** What may write to storage never blocks the main thread: a write of the app's may be waiting for it, and both would wait for ever. */
    private fun <T> apart(block: suspend () -> T): T { val r = java.util.concurrent.atomic.AtomicReference<Result<T>>(); Thread { r.set(runCatching { kotlinx.coroutines.runBlocking { block() } }) }.start(); until(30_000) { r.get() != null }; return r.get().getOrThrow() }

    @Test fun aRestartedAgentIsNotAConfirmation() {
        start(); run().status = "unknown"; run().streamGone = true; local.dropAllConnections()
        assertEquals(RunTracker.Ended.Unknown, apart { t.stopAndConfirm(10_000) })
    }

    @Test fun aQueuedMessageIsNeverSentAndBecomesTheDraft() {
        start(); assertTrue(h.queue(t, "and then this"))
        h.graph.drafts.setText(key(), "half typed")
        longPress("Archive")
        assertTrue(has("Your queued message will still be sent if you archive anyway."))
        compose.onRoot(); shot()
        compose.onNodeWithTag("stopAndArchive").performClick()
        until { s.archived }
        idle(2000)
        assertEquals(1, local.runs.size)
        assertEquals("half typed\n\nand then this", h.graph.drafts[key()].text)
        until { kotlinx.coroutines.runBlocking { h.graph.store.drafts()[key()]?.text?.contains("and then this") == true && h.graph.store.activeRuns().none { it.queued != null } } }
    }
    private fun shot() { compose.onNodeWithTag("stopAndArchive"); compose.onNode(androidx.compose.ui.test.isDialog()).captureRoboImage("../docs/screenshots/29-archive-running.png") }

    @Test fun aQueuedMessageStaysUnsentWhenTheStopFails() {
        start(); h.queue(t, "and then this"); longPress("Archive")
        local.reachable = false; local.dropAllConnections()
        compose.onNodeWithTag("stopAndArchive").performClick()
        until(20_000) { has("Your queued message is in the message box.") }
        assertEquals("and then this", h.graph.drafts[key()].text)
        assertEquals(null, t.state.value.queued)
    }

    @Test fun archiveAnywayStillSendsTheQueuedMessage() {
        start(); h.queue(t, "and then this"); longPress("Archive"); compose.onNodeWithTag("archiveAnyway").performClick()
        until { s.archived }
        run().finish(output = "ok")
        until { local.runs.size == 2 }
        assertTrue(h.graph.drafts[key()].isEmpty)
    }

    @Test fun aTaskThatFinishesWhileTheQuestionIsOpenIsJustArchived() {
        start(); longPress("Archive")
        run().finish(output = "ok"); until { t.state.value.synced }
        compose.onNodeWithTag("stopAndArchive").performClick()
        until { s.archived }
        assertEquals(0, posts("/stop"))
    }

    @Test fun aNewerTaskIsNeverStopped() {
        start(); h.queue(t, "and then this"); longPress("Archive")
        run().finish(output = "ok") // the queued message goes out as a new task while the question is open
        until { local.runs.size == 2 }
        until { h.graph.runs.running("agent-0", s.id)?.localId.let { it != null && it != t.localId } }
        compose.onNodeWithTag("stopAndArchive").performClick()
        waitFor("A newer task has started in this chat")
        assertFalse(s.archived); assertEquals(0, posts("/stop"))
        assertTrue(local.runs.values.any { !it.terminal })
    }

    // ---- delete ----

    @Test fun deleteIsNotEvenSentWhileATaskRuns() {
        start()
        val ways: List<() -> Unit> = listOf({ swipe("swipeDelete") }, { longPress("Delete…") }, { screenReader(1) }, { fromChat("Delete…") })
        for (w in ways.dropLast(1)) { // #193: on the list it says what to do; nothing was stopped or deleted by it
            w(); until { busy() }; assertFalse(has("Delete this chat?")); assertFalse(has("Stop the task first")); compose.onNodeWithTag("busyCancel").performClick(); idle(); assertFalse(busy()); assertTrue(canReach("row-${s.id}"))
        }
        ways.last()(); waitFor("Stop the task first"); assertFalse(busy()); assertFalse(has("Delete this chat?")); compose.mainClock.advanceTimeBy(6000); idle() // in the chat Stop is there
        assertEquals(0, posts("/stop"))
        apart { assertFalse(ChatActions(h.graph, app.talaria.ui.common.Toaster()).delete(h.graph.agents.value.single(), app.talaria.api.SessionDto(s.id))) }
        assertTrue(local.requests.none { it.method == "DELETE" })
    }

    private fun busy() = has("This task is still running") && has("A chat can be deleted once its task has ended. Open it to stop the task, or wait until it is done.") && canReach("busyOpen")

    @Test fun fromThatBoxTheChatOpensWithItsStop() {
        start(); longPress("Delete…"); until { busy() }; compose.onNodeWithTag("busyOpen").performClick()
        until { canReach("composer") && canReach("stop") }; assertFalse(busy()); assertEquals(null, t.state.value.outcome)
    }

    /** The task ends while the box is open: nothing is deleted by it, and it still opens the chat. */
    @Test fun aTaskThatEndsUnderThatBoxDoesNoHarm() {
        start(); longPress("Delete…"); until { busy() }
        run().finish(output = "ok"); until { h.graph.runs.running("agent-0", s.id) == null }; idle(); assertTrue(busy()); assertFalse(has("Delete this chat?"))
        compose.onNodeWithTag("busyOpen").performClick(); until { canReach("composer") }; assertTrue(local.requests.none { it.method == "DELETE" })
    }

    /** ... and one that begins while "Delete this chat?" is open. */
    @Test fun aTaskThatBeganMeanwhileIsSaidThereToo() {
        start(running = false); longPress("Delete…"); waitFor("Delete this chat?")
        t = h.graph.runs.send(h.graph.agents.value.single(), s.id, "long job", ModelChoice(null, null, null)); until { t.state.value.runId != null }
        compose.onNodeWithText("Delete").performClick(); until { busy() }; assertTrue(local.requests.none { it.method == "DELETE" })
    }

    @Test fun ifHermesSaysNothingWasDeletedTheChatAndItsDraftStay() {
        start(running = false); local.deleteNothing = true
        h.graph.drafts.setText(key(), "keep me")
        longPress("Delete…"); compose.onNodeWithText("Delete").performClick()
        waitFor("Local says nothing was deleted.")
        idle()
        assertTrue(canReach("row-${s.id}")); assertFalse(has("Chat deleted")); assertEquals("keep me", h.graph.drafts[key()].text)
        assertTrue(local.sessions.containsKey(s.id))
    }

    @Test fun aChatThatIsAlreadyGoneCountsAsDeleted() {
        start(running = false); h.graph.drafts.setText(key(), "x")
        local.sessions.remove(s.id)
        longPress("Delete…"); compose.onNodeWithText("Delete").performClick()
        waitFor("Chat deleted")
        until { !canReach("row-${s.id}") }
        assertTrue(h.graph.drafts[key()].isEmpty)
    }

    @Test fun aConfirmedDeleteDropsBoth() {
        start(running = false); h.graph.drafts.setText(key(), "x")
        longPress("Delete…"); compose.onNodeWithText("Delete").performClick()
        waitFor("Chat deleted")
        until { !canReach("row-${s.id}") }
        assertTrue(h.graph.drafts[key()].isEmpty); assertFalse(local.sessions.containsKey(s.id))
    }
}
