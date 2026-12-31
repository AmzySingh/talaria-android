package app.talaria.run

import app.talaria.api.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is said to have happened this moment, and what is not. */
class MomentTest {
    private val now = 1_000_000L
    private fun step(id: String, status: StepStatus = StepStatus.Running) = LogItem.Tool(id, "terminal", "df -h", status)
    private val works = RunUi("t", "a", "s", runId = "r", userText = "x", phase = RunPhase.Running, startedAtMs = now - 60_000,
        log = listOf(step("old", StepStatus.Ok), step("c1"), step("c2")))
    private fun done(e: RunEvent, s: RunUi = works) = stepDone(e, s.log) { RunReducer.apply(s, null, e, now).log }
    private fun completed(id: String, error: Boolean = false, preview: String = "") = RunEvent.parse(
        """{"event":"tool.completed","tool":"terminal","tool_call_id":"$id","duration":1.0,"error":$error,"preview":"$preview"}""", now).second

    @Test fun aStepIsDoneWhenTheAgentSaysSo() {
        assertEquals("c1", done(completed("c1")))
        assertEquals("c2", done(completed("c2")))
        assertNull("it was over already", done(completed("old")))
        assertNull("nobody knows that step", done(completed("other")))
        assertNull("it failed", done(completed("c1", error = true)))
        assertNull("a part of the stream is lost: how it ended isn't known", done(RunEvent.ReplayTruncated(null, null)))
        assertNull("the task is over, its open steps with it", done(RunEvent.parse("""{"event":"run.completed","output":"Done."}""", now).second))
    }

    @Test fun anAnswerIsNewsOnlyAsItComes() {
        val s = works.copy(phase = RunPhase.Finishing, outcome = RunPhase.Done, output = "All fine.", endedAtMs = now - 500)
        assertTrue(answeredNow(s, now))
        assertFalse("found out later", answeredNow(s.copy(endedAtMs = now - 60_000), now))
        assertFalse("not followed as it happened", answeredNow(s.copy(unseen = true), now))
        assertFalse("nobody saw it end", answeredNow(s.copy(expired = true), now))
        assertFalse("nothing to read", answeredNow(s.copy(output = null), now))
        assertFalse(answeredNow(s.copy(outcome = RunPhase.Failed), now))
        assertFalse(answeredNow(s.copy(outcome = RunPhase.Cancelled), now))
        assertFalse("at work", answeredNow(works, now))
    }
}
