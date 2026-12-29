package app.talaria.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import app.talaria.fake.FakeHermes
import app.talaria.jobs.Job
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test

/** Taking a queued message back: read in full, asked first with words in the box (1.10.0, #106). */
class TakeBackQueuedTest : UiTest() {
    /** In a sheet Robolectric doesn't deliver a touch; what the touch would do is asked for directly. */
    private fun press(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle() }

    private fun <T> apart(f: suspend () -> T): T { var out: Result<T>? = null; val t = Thread { out = runCatching { kotlinx.coroutines.runBlocking { f() } } }.apply { start() }; until(15_000) { !t.isAlive }; return out!!.getOrThrow() }

    /** Opens "Web server" on the fake, sends [text], and returns once its run has started. */
    private fun startRun(text: String = "Check the disks"): FakeHermes.Run {
        val s = local.newSession("Web server"); h = UiHarness("Local" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() && hasTag("liveLine") }; return local.runs.values.single().also { check(it.sessionId == s.id) }
    }

    private fun queue(run: FakeHermes.Run, text: String) {
        run.toolStart("c1", "terminal", "df -h"); until { has("Running df -h") }
        compose.onNodeWithTag("composer").performTextInput(text)
        until { has("When it's done") }
        compose.onNodeWithText("When it's done").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("send").performClick()
        until { hasTag("queuedChip") }
    }

    @Test fun theQueuedMessageIsReadInFullAndTakenBack() {
        val run = startRun()
        val words = "then summarise it all in a table, with the free space per disk and what to delete first"
        queue(run, words)
        compose.onNodeWithTag("queuedOpen", useUnmergedTree = true).performClick()
        until { hasTag("queuedText") }; assertTrue(has(words))
        press("queuedTakeBack")
        until { !hasTag("queuedChip") }
        compose.onNodeWithTag("composer").assertTextEquals(words)
        val tracker = h.graph.runs.trackers.value.single()
        assertNull(tracker.state.value.queued)
        assertTrue("saved too", apart { h.rawStore.activeRuns().none { it.queued != null } })
        run.finish(output = "Disks ok."); until { has("Disks ok.") }; Thread.sleep(800)
        assertEquals("nothing sent by itself", 1, local.runs.size)
    }

    @Test fun withTextInTheBoxItAsksFirst() {
        val run = startRun()
        queue(run, "then summarise")
        compose.onNodeWithTag("composer").performTextInput("and also")
        compose.onNodeWithTag("queuedOpen", useUnmergedTree = true).performClick(); until { hasTag("queuedText") }
        press("queuedTakeBack")
        until { has("Add it to your message?") }
        assertTrue("not yet", hasTag("queuedChip"))
        compose.onNodeWithText("Add it").performClick()
        until { !hasTag("queuedChip") }
        compose.onNodeWithTag("composer").assertTextEquals("and also\n\nthen summarise")
    }

    @Test fun ifItAlreadyLeftItSaysSo() {
        val run = startRun()
        queue(run, "then summarise")
        compose.onNodeWithTag("queuedOpen", useUnmergedTree = true).performClick(); until { hasTag("queuedText") }
        run.finish(output = "Disks ok.")
        until { local.runs.size == 2 }
        press("queuedTakeBack")
        until { has("It had already been sent.") }
        compose.onNodeWithTag("composer").assertTextEquals("")
        assertEquals("then summarise", local.runs.values.maxByOrNull { it.id }!!.input)
    }

    /** Review: the screen that asked may go while it is written. Once the words are in the box they leave the queue all the same, or they would be sent too. */
    @Test fun aTakeBackCutShortStillLeavesTheQueue() {
        val run = startRun(); queue(run, "then summarise")
        val t = h.graph.runs.trackers.value.single(); val key = app.talaria.data.chatKey(t.state.value.agentId, run.sessionId)
        lateinit var job: kotlinx.coroutines.Job
        job = h.scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            // Written, and then the screen's scope ends before the queue is cleared.
            t.withdrawQueue { w -> val ok = h.graph.drafts.move(key) { it.copy(text = w) } == app.talaria.data.Drafts.Moved.Yes; job.cancel(); kotlinx.coroutines.yield(); ok }
        }
        job.start(); until { job.isCompleted }
        assertEquals("then summarise", h.graph.drafts[key].text); assertNull("not sent as well", t.state.value.queued)
    }

    /** Review: a new chat's box moves to the chat once it has its id. The words go to the box of the task's own chat, not to the box the screen named before. */
    @Test fun itGoesToTheBoxOfTheTasksOwnChat() {
        val run = startRun(); queue(run, "then summarise")
        val t = h.graph.runs.trackers.value.single()
        val stale = app.talaria.chat.ChatModel(h.graph, h.scope, Toaster(), t.state.value.agentId, null) // still names the new chat's box
        assertEquals(app.talaria.chat.ChatModel.TakenBack.Yes, apart { stale.takeQueuedBack(t) })
        assertEquals("then summarise", h.graph.drafts[app.talaria.data.chatKey(t.state.value.agentId, run.sessionId)].text)
        assertEquals("", h.graph.drafts[app.talaria.data.Drafts.newChat(t.state.value.agentId, false)].text)
    }
}
