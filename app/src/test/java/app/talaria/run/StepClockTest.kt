package app.talaria.run

import app.talaria.api.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.12.2 (#194) READ-9, READ-10: when a step began and how long it took, by the agent's clock and by this phone's. */
class StepClockTest {
    private val base = RunUi("l", "a", "s", runId = "r", userText = "hi", phase = RunPhase.Running, startedAtMs = 0)
    private fun RunUi.ev(e: RunEvent, sentMs: Long?, aheadMs: Long?, now: Long) = StepClock.timed(RunReducer.apply(this, null, e, now), e, sentMs, aheadMs, now)
    private fun start(id: String?, tool: String = "terminal") = RunEvent.ToolStarted(tool, "make", id)
    private fun end(id: String?, s: Double? = null, tool: String = "terminal") = RunEvent.ToolCompleted(tool, id, false, s, "")
    private fun RunUi.tool(i: Int = 0) = log[i] as LogItem.Tool

    @Test fun aStepTakesTheTimeBetweenItsTwoEvents() {
        // The agent's clock is two hours ahead: that changes nothing in a difference.
        val h = 7_200_000L
        val on = base.ev(start("c1"), h + 1_000, h, 1_100)
        assertEquals(1_100L, on.tool().startedMs); assertNull(on.tool().durationS)
        assertEquals(5.5, on.ev(end("c1"), h + 6_500, h, 6_600).tool().durationS!!, 1e-9)
        assertEquals("Hermes's own, when it gives one", 4.0, on.ev(end("c1", 4.0), h + 6_500, h, 6_600).tool().durationS!!, 1e-9)
    }

    /** Read a minute later, all at once: how long it took still holds, and a step still at it began when it did. */
    @Test fun readAgainLaterTheTimesHold() {
        val s = base.ev(start("c1"), 10_000, 0, 70_000).ev(end("c1"), 13_000, 0, 70_001).ev(start("c2"), 13_500, 0, 70_002)
        assertEquals(3.0, s.tool().durationS!!, 1e-9); assertEquals(13_500L, s.tool(1).startedMs)
    }

    @Test fun whatIsntKnownIsntGuessed() {
        assertNull("how far the agent's clock is off isn't known", base.ev(start("c1"), 10_000, null, 70_000).tool().startedMs)
        assertNull("no time on the event", base.ev(start("c1"), null, 0, 70_000).tool().startedMs)
        assertNull("a clock set back", base.ev(start("c1"), 10_000, 0, 10_000).ev(end("c1"), 9_000, 0, 11_000).tool().durationS)
        // Closed by the end of the task, not by an end of its own.
        val cut = RunReducer.terminal(base.ev(start("c1"), 10_000, 0, 10_000), "cancelled", null, null, null, 20_000)
        assertNull(cut.tool().durationS)
    }

    /**
     * As Hermes v1.0.0 sends steps that run at once (agent/tool_executor.py): each start when it begins, every end only when the last
     * one is done. How long each took isn't in that, so none has a time, none is saved, and nothing is worked out from them.
     */
    @Test fun stepsThatRanAtOnceHaveNoTime() {
        val batch = base.ev(start("c1", "read_file"), 100_000, 0, 100_000).ev(start("c2", "web_extract"), 100_010, 0, 100_010)
            .ev(end("c1", tool = "read_file"), 140_020, 0, 140_020).ev(end("c2", tool = "web_extract"), 140_030, 0, 140_030)
        assertEquals(listOf(null, null), listOf(batch.tool().durationS, batch.tool(1).durationS))
        // One that runs alone after them has its own.
        val s = batch.ev(start("c3"), 141_000, 0, 141_000).ev(end("c3"), 143_500, 0, 143_500)
        assertEquals(2.5, s.tool(2).durationS!!, 1e-9)
        fun details(s: RunUi) = app.talaria.chat.ReplyDetails.of(RunReducer.terminal(s, "completed", "Done.", null, null, 190_000).copy(usage = app.talaria.api.Usage(output_tokens = 500)), app.talaria.chat.Footer("m", false, 500, null))!!
        assertEquals(mapOf("c3" to 2_500L), details(s).stepMs)
        fun labels(s: RunUi) = details(s).sections().flatMap { it.rows }.map { it.label }.filter { "time" in it.lowercase() || "speed" in it }
        assertEquals(emptyList<String>(), labels(s))
        assertEquals("a task whose steps ran one by one has them", listOf("Estimated output speed", "Tool time", "Model time"), labels(base.ev(start("c1"), 1_000, 0, 1_000).ev(end("c1"), 3_000, 0, 3_000)))
    }

    /** A part of the stream was lost: what ran beside a step that was open then isn't known. */
    @Test fun aStepOpenAcrossAGapHasNoTime() {
        val s = base.ev(start("c1"), 1_000, 0, 1_000).ev(RunEvent.ReplayTruncated(9, 2), null, 0, 5_000).ev(end("c1"), 9_000, 0, 9_000)
        assertNull(s.tool().durationS)
        assertEquals(1.0, s.ev(start("c2"), 10_000, 0, 10_000).ev(end("c2"), 11_000, 0, 11_000).tool(1).durationS!!, 1e-9)
    }

    @Test fun stepsWithoutAnIdKeepTheirOwnTimes() {
        val nameless = base.ev(start(null), 1_000, 0, 1_000).ev(end(null), 2_000, 0, 2_000).ev(start(null), 3_000, 0, 3_000).ev(end(null), 7_000, 0, 7_000)
        assertEquals(listOf(1.0, 4.0), listOf(nameless.tool().durationS, nameless.tool(1).durationS))
    }

    /** The clock in the box: for the step the line is about, and only while it is. */
    @Test fun theClockIsTheStepsOwn() {
        val s = base.ev(start("c1"), 5_000, 0, 5_000)
        assertEquals("0:03", app.talaria.ui.chat.stepClock(s, 8_000))
        assertNull("polled: the log is out of date", app.talaria.ui.chat.stepClock(s.copy(polling = true), 8_000))
        assertNull("the line says something else", app.talaria.ui.chat.stepClock(s.copy(conn = Conn.Reconnecting), 8_000))
        assertNull(app.talaria.ui.chat.stepClock(base, 8_000)); assertNull(app.talaria.ui.chat.stepClock(base.ev(start("c1"), 5_000, null, 5_000), 8_000))
    }
}
