package app.talaria.chat

import app.talaria.history.Turn
import app.talaria.data.KeptReply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plain lists: where kept replies go among the history's turns, and when they are settled (§5.3). */
class KeptPlacementTest {
    /** A question turn ([q] non-null, a task's start unless [startsTask] says not), or the rest of a turn whose question is further back. */
    private fun turn(key: String, q: String?, answer: String = "", at: Double? = null, startsTask: Boolean = q != null, endsWithAnswer: Boolean = answer.isNotBlank()) =
        Turn(key, q?.let { "u-$key" }, q, log = emptyList(), answer = answer, startedAt = at, endedAt = at, startsTask = startsTask, endsWithAnswer = endsWithAnswer)

    private val none: (Long, String) -> Set<String> = { _, _ -> emptySet() }

    // ------------------------------------------------------------ placeOf

    @Test fun placeUnknown_foundByQuestion() {
        val turns = listOf(turn("t1", "q1", at = 100.0), turn("t2", "q2", at = 200.0))
        assertEquals(1, KeptPlacement.placeOf(KeptReply("q2", 200_000, "a"), turns, hasOlder = false))
        assertEquals(-1, KeptPlacement.placeOf(KeptReply("q3", 200_000, "a"), turns, hasOlder = false))
    }

    @Test fun knownPlace_usedEvenIfTheQuestionDiffers() {
        val turns = listOf(turn("t1", "q1", at = 100.0), turn("t2", "q2", at = 200.0))
        assertEquals(0, KeptPlacement.placeOf(KeptReply("q2", 200_000, "a", turn = "t1"), turns, hasOlder = false))
    }

    @Test fun knownPlaceNotLoaded_furtherBackOrByQuestion() {
        val turns = listOf(turn("t1", "q1", at = 100.0), turn("t2", "q2", at = 200.0))
        val k = KeptReply("q2", 200_000, "a", turn = "gone")
        assertEquals(-1, KeptPlacement.placeOf(k, turns, hasOlder = true)) // further back than what is loaded
        assertEquals(1, KeptPlacement.placeOf(k, turns, hasOlder = false)) // all is loaded: the place is lost, the question decides
    }

    // ------------------------------------------------------------ covered / endOf

    private fun covered(k: KeptReply, turns: List<Turn>, hasOlder: Boolean = false, all: Map<String, KeptReply> = mapOf("task" to k), since: (Long, String) -> Set<String> = none) =
        KeptPlacement.covered("task", k, KeptPlacement.placeOf(k, turns, hasOlder), turns, all, hasOlder, since)

    @Test fun theHistoryHasIt() {
        val k = KeptReply("q1", 100_000, "The disk is at 72%.")
        assertTrue(covered(k, listOf(turn("t1", "q1", "The disk is at **72%**", at = 100.0))))
        assertFalse(covered(k, listOf(turn("t1", "q1", "", at = 100.0))))
    }

    @Test fun rewrittenReply_believedOnlyWithAKnownPlaceAndNotCut() {
        val turns = listOf(turn("t1", "q1", "Something else entirely", at = 100.0))
        assertFalse(covered(KeptReply("q1", 100_000, "The disk is at 72%."), turns))
        assertTrue(covered(KeptReply("q1", 100_000, "The disk is at 72%.", turn = "t1"), turns))
        assertFalse(covered(KeptReply("q1", 100_000, "The disk is at 72%.", turn = "t1", cut = true), turns))
    }

    @Test fun belowASteer_theWholeReplyCounts() {
        val steer = listOf(turn("t1", "q1", "", at = 100.0), turn("t2", "and more", "Final answer here", at = 110.0, startsTask = false))
        assertTrue(covered(KeptReply("q1", 100_000, "Final answer here"), steer))
        // Words that only occur in it are not the reply (under 40 letters).
        assertFalse(covered(KeptReply("q1", 100_000, "Final answer"), steer))
    }

    @Test fun anotherTasksReply_isNotIt() {
        val next = listOf(turn("t1", "q1", "", at = 100.0), turn("t2", "q2", "Final answer here", at = 110.0))
        assertFalse(covered(KeptReply("q1", 100_000, "Final answer here"), next)) // q2 starts a task
        // A row not marked as a task's start, but another task asked it: as far as that is known, it ends this one's part.
        val unmarked = listOf(turn("t1", "q1", "", at = 100.0), turn("t2", "q2", "Final answer here", at = 110.0, startsTask = false))
        assertTrue(covered(KeptReply("q1", 100_000, "Final answer here"), unmarked))
        assertFalse(covered(KeptReply("q1", 100_000, "Final answer here"), unmarked, since = { _, _ -> setOf("q2") }))
        // Another kept reply's question marks it too, if that task began later.
        val other = KeptReply("q2", 105_000, "x")
        assertFalse(covered(KeptReply("q1", 100_000, "Final answer here"), unmarked, all = mapOf("task" to KeptReply("q1", 100_000, "Final answer here"), "other" to other)))
    }

    @Test fun endOf_atTheKnownNextOrTheNextQuestion() {
        val turns = listOf(turn("t1", "q1", at = 100.0), turn("t2", "steer", at = 110.0, startsTask = false), turn("t3", "steer 2", at = 120.0, startsTask = false))
        val k = KeptReply("q1", 100_000, "a")
        assertEquals(3, KeptPlacement.endOf("task", k, 0, turns, mapOf("task" to k), none))
        assertEquals(2, KeptPlacement.endOf("task", k.copy(next = "t3"), 0, turns, mapOf("task" to k), none))
        assertEquals(1, KeptPlacement.endOf("task", k, 0, turns, mapOf("task" to k)) { at, except -> assertEquals(100_000L, at); assertEquals("task", except); setOf("steer") })
    }

    @Test fun placeNotLoaded_onlyTheRestOfATurnFurtherBackCanHoldIt() {
        val rest = listOf(turn("t0", null, "A long reply text", at = 100.0), turn("t1", "q9", "", at = 300.0))
        val k = KeptReply("old question", 100_000, "A long reply text")
        assertTrue(covered(k, rest, hasOlder = true))
        assertFalse(covered(k, rest, hasOlder = false)) // all is loaded: it isn't there
        assertFalse(covered(k.copy(turn = "gone"), rest, hasOlder = true)) // its place is known: not this
        assertFalse(covered(k.copy(text = ""), rest, hasOlder = true))
    }

    // ------------------------------------------------------------ withKept

    @Test fun keptReplyFillsItsTurn() {
        val turns = listOf(turn("t1", "q1", "", at = 100.0))
        val out = KeptPlacement.withKept(turns, mapOf("task" to KeptReply("q1", 100_000, "Hello there")), emptySet(), hasOlder = false, questionsSince = none)
        assertEquals(1, out.size)
        assertEquals("Hello there", out[0].answer)
        assertTrue(out[0].endsWithAnswer)
        assertFalse(out[0].cut)
        val cut = KeptPlacement.withKept(turns, mapOf("task" to KeptReply("q1", 100_000, "Hello there", cut = true)), emptySet(), hasOlder = false, questionsSince = none)
        assertTrue(cut[0].cut); assertFalse(cut[0].endsWithAnswer)
    }

    @Test fun questionNotThere_aTurnOfItsOwnByTime() {
        val turns = listOf(turn("t1", "q1", "a1", at = 100.0), turn("t2", "q2", "a2", at = 300.0))
        val out = KeptPlacement.withKept(turns, mapOf("task" to KeptReply("lost", 200_000, "Its reply")), emptySet(), hasOlder = false, questionsSince = none)
        assertEquals(listOf("t1", "kept-task", "t2"), out.map { it.key })
        assertEquals("lost", out[1].userText)
        assertEquals("Its reply", out[1].answer)
        assertEquals(200.0, out[1].startedAt!!, 0.0)
        assertEquals("", out[1].notice)
    }

    @Test fun nothingKept_saysSo() {
        val out = KeptPlacement.withKept(emptyList(), mapOf("task" to KeptReply("lost", 200_000, "")), emptySet(), hasOlder = false, questionsSince = none)
        assertEquals("The agent didn't keep this message.", out.single().notice)
    }

    @Test fun liveTasksHoldTheirOwn() {
        val turns = listOf(turn("t1", "q1", "", at = 100.0))
        assertSame(turns, KeptPlacement.withKept(turns, mapOf("task" to KeptReply("q1", 100_000, "Hello")), setOf("task"), hasOlder = false, questionsSince = none))
    }

    @Test fun coveredOrFurtherBack_notShown() {
        val turns = listOf(turn("t1", "q1", "Hello there", at = 100.0))
        assertEquals(turns, KeptPlacement.withKept(turns, mapOf("task" to KeptReply("q1", 100_000, "Hello there")), emptySet(), hasOlder = false, questionsSince = none))
        assertEquals(turns, KeptPlacement.withKept(turns, mapOf("task" to KeptReply("q0", 50_000, "Old", turn = "t0")), emptySet(), hasOlder = true, questionsSince = none))
    }

    @Test fun twoForOneTurn_theLaterIsATurnOfItsOwn() {
        val turns = listOf(turn("t1", "q1", "", at = 100.0))
        val kept = mapOf("b" to KeptReply("q1", 101_000, "Second"), "a" to KeptReply("q1", 100_000, "First"))
        val out = KeptPlacement.withKept(turns, kept, emptySet(), hasOlder = false, questionsSince = none)
        assertEquals(listOf("t1", "kept-b"), out.map { it.key })
        assertEquals("First", out[0].answer)
        assertEquals("Second", out[1].answer)
    }

    // ------------------------------------------------------------ settle

    @Test fun settle_letsGoOfCoveredAndWritesInThePlace() {
        val turns = listOf(turn("t1", "q1", "Hello there", at = 100.0), turn("t2", "q2", "", at = 200.0), turn("t3", "q3", "", at = 300.0))
        val kept = mapOf(
            "covered" to KeptReply("q1", 100_000, "Hello there"),
            "placed" to KeptReply("q2", 200_000, "Its reply"),
            "last" to KeptReply("q3", 300_000, "Last reply"),
            "nowhere" to KeptReply("lost", 250_000, "Lost reply"),
            "live" to KeptReply("q2", 200_000, "Live reply"),
        )
        val out = KeptPlacement.settle(kept, turns, setOf("live"), hasOlder = false, questionsSince = none).toMap()
        assertEquals(setOf("covered", "placed", "last"), out.keys)
        assertEquals(null, out["covered"])
        assertEquals(KeptReply("q2", 200_000, "Its reply", turn = "t2", next = "t3"), out["placed"])
        assertEquals(KeptReply("q3", 300_000, "Last reply", turn = "t3", next = null), out["last"])
    }

    /** One that is settled (covered, so let go) still marks where another ends: the kept map is read as it was before settling. */
    @Test fun settle_aCoveredOneStillEndsTheOneBefore() {
        val turns = listOf(turn("t0", "q0", "", at = 100.0), turn("t1", "q1", "A reply", at = 200.0, startsTask = false), turn("t2", "q2", "", at = 300.0))
        val kept = linkedMapOf("a" to KeptReply("q1", 200_000, "A reply"), "b" to KeptReply("q0", 100_000, "B reply"))
        val out = KeptPlacement.settle(kept, turns, emptySet(), hasOlder = false, questionsSince = none).toMap()
        assertEquals(null, out["a"]) // covered: let go
        assertEquals("t1", out["b"]?.next) // and still where b ends
    }

    @Test fun settle_keepsAKnownNext() {
        val turns = listOf(turn("t1", "q1", "", at = 100.0), turn("t2", "q2", "", at = 200.0))
        val out = KeptPlacement.settle(mapOf("x" to KeptReply("q1", 100_000, "r", next = "elsewhere")), turns, emptySet(), hasOlder = false, questionsSince = none)
        assertEquals(listOf("x" to KeptReply("q1", 100_000, "r", turn = "t1", next = "elsewhere")), out)
    }
}
