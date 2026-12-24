package app.talaria.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RunEventTest {
    @Test fun parsesSeqFromPayload() {
        val (seq, e) = RunEvent.parse("""{"event":"message.delta","run_id":"r","timestamp":1.5,"delta":"x","seq":7}""")
        assertEquals(7, seq); assertEquals(RunEvent.Delta("x"), e)
    }

    @Test fun malformedAndUnknownAreIgnored() {
        assertTrue(RunEvent.parse("not json").second is RunEvent.Ignored)
        assertTrue(RunEvent.parse("""{"event":"todo.updated","items":[1]}""").second is RunEvent.Ignored)
        assertTrue(RunEvent.parse("""{"no":"name"}""").second is RunEvent.Ignored)
        assertTrue(RunEvent.parse("""{"event":"tool.completed","duration":"weird"}""").second is RunEvent.ToolCompleted)
    }

    @Test fun approvalPromptShapes() {
        val authority = RunEvent.parse("""{"event":"approval.request","kind":"approval","prompt_id":"p","execution_generation":2,"command":"c","description":"d","choices":["once","deny"],"edit":{"x":1},"timeout_s":30}""").second as RunEvent.PromptRequest
        assertEquals("p", authority.prompt.id); assertEquals(2, authority.prompt.generation); assertEquals(30.0, authority.prompt.timeoutS!!, 0.0)
        val legacy = RunEvent.parse("""{"event":"approval.request","run_id":"r","request_id":"req1","command":"c","choices":["once","session","always","deny"]}""").second as RunEvent.PromptRequest
        assertEquals("req1", legacy.prompt.id); assertEquals(null, legacy.prompt.generation)
    }

    @Test fun replayTruncated() {
        val (seq, e) = RunEvent.parse("""{"event":"replay.truncated","run_id":"r","timestamp":1,"oldest_retained_seq":40,"requested_seq":3}""")
        assertEquals(null, seq); assertEquals(RunEvent.ReplayTruncated(40, 3), e)
    }

    @Test fun pendingSteerAsStringOrList() {
        val a = RunEvent.parse("""{"event":"run.completed","pending_steer":"x"}""").second as RunEvent.Terminal
        val b = RunEvent.parse("""{"event":"run.completed","pending_steer":["x","y"]}""").second as RunEvent.Terminal
        assertEquals("x", a.pendingSteer); assertEquals("x\ny", b.pendingSteer)
    }

    @Test fun requestBodiesHaveExactlyTheKeysHermesAccepts() {
        val p = Prompt(Prompt.Kind.Approval, "p1", 4)
        assertEquals(setOf("request_id", "execution_generation", "choice"), HermesClient.approvalBody(p, "once").keys)
        assertEquals(setOf("request_id", "execution_generation", "answer"), HermesClient.clarifyBody(p, "yes").keys)
        assertEquals(setOf("request_id", "choice"), HermesClient.approvalBody(p.copy(generation = null), "once").keys)
    }
}
