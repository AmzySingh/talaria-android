package app.talaria.ui

import androidx.compose.ui.test.*
import app.talaria.api.Prompt
import app.talaria.api.RunEvent
import app.talaria.api.RunStatus
import app.talaria.fake.FakeHermes
import app.talaria.run.Conn
import app.talaria.run.RunPhase
import app.talaria.run.RunReducer
import app.talaria.run.RunUi
import app.talaria.ui.chat.lastUpdateText
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.*
import org.junit.Test

/** When "Last update" is said: only after a real quiet spell, never against the agent's clock (1.10.0, #106). */
class LastUpdateRulesTest : UiTest() {
    /** Opens "Web server" on the fake, sends [text], and returns once its run has started. */
    private fun startRun(text: String = "Check the disks"): FakeHermes.Run {
        val s = local.newSession("Web server"); h = UiHarness("Local" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() && hasTag("liveLine") }; return local.runs.values.single().also { check(it.sessionId == s.id) }
    }

    private val running = RunUi("l", "a", "s", runId = "r", userText = "hi", phase = RunPhase.Running, startedAtMs = 0, polling = true)

    @Test fun progressAtIsKeptAndOnlyAMoveIsNews() {
        val a = RunReducer.applyStatus(running, RunStatus(status = "running", tool = "terminal", progress_at = 1_700_000_000.0), 10_000)
        assertEquals(1_700_000_000.0, a.progressAt!!, 0.0); assertTrue(a.statusProgress); assertEquals(10_000L, a.lastSignMs)
        val same = RunReducer.applyStatus(a, RunStatus(status = "running", tool = "terminal", progress_at = 1_700_000_000.0), 52_000)
        assertEquals("read again, nothing new", 10_000L, same.lastSignMs)
        assertNull("the poll names a tool: a step runs (READ-10)", lastUpdateText(same, 52_000)); assertEquals("Last update 42s ago", lastUpdateText(same.copy(statusTool = null), 52_000))
        val moved = RunReducer.applyStatus(same, RunStatus(status = "running", progress_at = 1_700_000_003.0), 60_000)
        assertEquals(60_000L, moved.lastSignMs); assertNull(lastUpdateText(moved, 61_000))
        // An event is news too.
        val event = RunReducer.apply(same, 4, RunEvent.ToolStarted("terminal", "ls", "x"), 70_000)
        assertEquals(70_000L, event.lastSignMs)
    }

    /** The agent's clock is never set against the phone's: an agent hours ahead or behind changes nothing. */
    @Test fun aClockThatIsOffChangesNothing() {
        for (at in listOf(1.0, 9_999_999_999.0)) {
            val a = RunReducer.applyStatus(running, RunStatus(status = "running", progress_at = at), 5_000)
            assertNull(lastUpdateText(a, 6_000)); assertEquals("Last update 20s ago", lastUpdateText(a, 25_000))
        }
    }

    @Test fun itIsNeverSaidWhileWaitingStoppingOrReconnectingNorCalledStuck() {
        val quiet = running.copy(lastSignMs = 0)
        assertEquals("Last update 1h 2m ago", lastUpdateText(quiet, 3_720_000))
        assertNull("no sign yet", lastUpdateText(running, 100_000))
        assertNull(lastUpdateText(quiet.copy(phase = RunPhase.WaitingApproval, prompts = listOf(Prompt(Prompt.Kind.Approval, "p", 1))), 100_000))
        assertNull(lastUpdateText(quiet.copy(conn = Conn.Reconnecting), 100_000))
        assertNull(lastUpdateText(quiet.copy(stopping = true), 100_000))
        assertNull(lastUpdateText(quiet.copy(outcome = RunPhase.Done), 100_000))
    }

    /** Review: polled without `progress_at`, the live line still changes with the tool the poll names, and that is news too. */
    @Test fun anotherToolFromAPollIsNews() {
        val a = RunReducer.applyStatus(running, RunStatus(status = "running", tool = "terminal"), 10_000)
        assertEquals("the same tool again: nothing new", 10_000L, RunReducer.applyStatus(a, RunStatus(status = "running", tool = "terminal"), 40_000).lastSignMs)
        val other = RunReducer.applyStatus(a, RunStatus(status = "running", tool = "read_file"), 50_000)
        assertEquals(50_000L, other.lastSignMs); assertNull(lastUpdateText(other, 55_000))
        assertEquals("a tool and then none is news too", 60_000L, RunReducer.applyStatus(other, RunStatus(status = "running"), 60_000).lastSignMs)
    }

    /** Review: once answered the task works again from then. The wait for the owner isn't counted as a quiet spell. */
    @Test fun afterAnAnswerItCountsFromTheAnswer() {
        val asking = running.copy(lastSignMs = 0, phase = RunPhase.WaitingApproval, prompts = listOf(Prompt(Prompt.Kind.Approval, "p", 1)))
        val back = RunReducer.removePrompt(asking, "p", 120_000)
        assertEquals(RunPhase.Running, back.phase); assertNull(lastUpdateText(back, 125_000))
        assertEquals("Last update 15s ago", lastUpdateText(back, 135_000))
    }

    /** In a chat: a task that is quiet between its steps says when the last update came, in neutral words. A step has its own clock instead (READ-10). */
    @Test fun aQuietTaskSaysWhenItLastMoved() {
        val run = startRun()
        run.toolStart("c1", "terminal", "make world")
        until { has("Running make world") }
        run.toolDone("c1", "terminal"); until { !has("Running make world") }
        assertFalse(hasTag("lastUpdate"))
        until(25_000) { has("Last update 1") }
        assertFalse("never called stuck", has("stuck"))
        run.delta("Built.")
        until { !hasTag("lastUpdate") }
    }
}
