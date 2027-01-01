package app.talaria.helpers

import app.talaria.api.MessageDto
import app.talaria.history.SentOff
import app.talaria.history.Transcript
import app.talaria.history.Turn
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/** #222: reports Hermes never put in the chat, in the place they would have come. */
class LateReportsTest {
    private val step = SentOff("deleg_1", goals = listOf("disks", "updates"), calledAt = 100.0, sentAt = 101.0)
    private fun helper(n: Int, state: HelperState, endMs: Long? = 200_000, last: Long = 200_000) = Helper("h$n", "deleg_1", n, step.goals[n], 100_000, endMs, last, 4, state)
    private fun turn(key: String, at: Double, sent: Boolean = false, added: Boolean = false) = Turn(key, key, "words", log = emptyList(), answer = "", startedAt = at, endedAt = at, helperIds = if (sent) listOf("deleg_1") else emptyList(), added = added)
    private fun row(words: String, end: String? = "stop") = MessageDto(content = JsonPrimitive(words), role = "assistant", finish_reason = end)
    private val turns = listOf(turn("a", 100.0, sent = true), turn("b", 150.0), turn("b2", 260.0, added = true), turn("c", 300.0))
    private fun into(vararg h: Helper, at: Long = 600_000, t: List<Turn> = turns, last: (String) -> MessageDto? = { row("Words of $it.") }) = LateReports.into(t, listOf(step), Helpers(h.toList(), at), last = last)

    @Test fun itStandsWhereItWouldHaveCome() {
        val all = into(helper(0, HelperState.Finished), helper(1, HelperState.Finished, endMs = 210_000))
        assertEquals("by its time, and not between the parts of one task", listOf("a", "b", "b2", "helper-deleg_1", "c"), all.map { it.key })
        val r = all[3]; assertTrue(r.machine && r.startsTask && r.fetched); assertEquals(null, r.userText); assertEquals("", r.answer); assertEquals(210.0, r.startedAt!!, 0.0); assertEquals("deleg_1", r.report)
        assertEquals("1 of 2 · disks\n\nWords of h0.\n\n2 of 2 · updates\n\nWords of h1.", r.result)
    }

    @Test fun notBeforeItIsLateNorWhileOneIsOpenOrMissing() {
        assertSame(turns, into(helper(0, HelperState.Finished), helper(1, HelperState.Finished), at = 200_000 + Helpers.LATE_MS - 1))
        assertSame(turns, into(helper(0, HelperState.Finished), helper(1, HelperState.Working, endMs = null)))
        assertSame("one of the two wasn't found", turns, into(helper(0, HelperState.Finished)))
    }

    /** #222 r1: Hermes shortened the chat, and the step's own row went with that. By its time then; while older rows aren't loaded only if Hermes's own report would be among those that are. */
    @Test fun withoutTheRowOfItsStepItStandsByItsTime() {
        fun into(t: List<Turn>, whole: Boolean) = LateReports.into(t, listOf(step), Helpers(listOf(helper(0, HelperState.Finished), helper(1, HelperState.Finished)), 600_000), whole) { row("Words of $it.") }
        val since = turns.drop(1); assertEquals(listOf("b", "b2", "helper-deleg_1", "c"), into(since, whole = true).map { it.key }); assertEquals("loaded back to before its end", 4, into(since, whole = false).size)
        val last = turns.takeLast(1); assertSame("its own may be further up", last, into(last, whole = false)); assertEquals(listOf("helper-deleg_1", "c"), into(last, whole = true).map { it.key })
        assertTrue(LateReports.own(into(last, whole = true)[0])); assertEquals("deleg_1", LateReports.step(into(last, whole = true)[0])); assertFalse(LateReports.own(last[0]))
    }

    /** Hermes shortens the chat while it is open: until the older rows were asked for, only what stood there already stays. */
    @Test fun oneThatStoodThereStaysWhileOlderRowsAreAskedFor() {
        val ended = Helpers(listOf(helper(0, HelperState.Finished), helper(1, HelperState.Finished)), 600_000)
        val last = turns.takeLast(1)
        fun into(open: List<SentOff>, shown: Set<String>) = LateReports.into(last, open, ended, whole = false, shown = shown) { row("Words of $it.") }.map { it.key }
        assertEquals(listOf("helper-deleg_1", "c"), into(listOf(step), setOf("deleg_1")))
        assertEquals("another one's", listOf("c"), into(listOf(step), setOf("deleg_2")))
        val added = listOf(turn("w", 290.0, added = true)) + last
        val above = LateReports.into(added, listOf(step), ended, whole = false, shown = setOf("deleg_1")) { row("Words of $it.") }
        assertEquals("above later words added to a task", listOf("helper-deleg_1", "w", "c"), above.map { it.key })
        assertEquals("Hermes's own has come", listOf("c"), into(emptyList(), setOf("deleg_1")))
    }

    @Test fun whatEachLeftIsSaidOnce() {
        val r = into(helper(0, HelperState.Restarted, endMs = null), helper(1, HelperState.Unfinished)) { if (it == "h1") row("This turn did not complete.", null) else null }.first { it.report != null }
        assertFalse(r.lost); assertEquals("1 of 2 · disks · Didn't finish\n\n${Transcript.NO_REPORT}\n\n2 of 2 · updates · Didn't finish\n\nThis turn did not complete.", r.result)
        val lost = into(helper(0, HelperState.Restarted, endMs = null), helper(1, HelperState.Restarted, endMs = null)).first { it.report != null }
        assertTrue(lost.lost); assertFalse(lost.fetched); assertEquals(Transcript.NO_REPORT, lost.result)
    }
}
