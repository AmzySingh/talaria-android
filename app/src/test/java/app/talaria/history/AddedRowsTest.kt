package app.talaria.history

import app.talaria.api.HermesJson
import app.talaria.api.MessageDto
import app.talaria.history.AddedWords.State
import app.talaria.run.LiveParts
import app.talaria.run.LogItem
import app.talaria.run.RunPhase
import app.talaria.run.RunReducer
import app.talaria.run.RunUi
import app.talaria.run.StepStatus
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #223: what the chat's rows say about messages added to a task (as staged: proof-added.md). */
class AddedRowsTest {
    private var id = 100L
    private fun row(role: String, text: String, kind: String? = null, call: String? = null, at: Double = 1_000.0) =
        """{"id":${id++},"role":"$role","content":${JsonPrimitive(text)},"timestamp":$at${kind?.let { ""","display_kind":"$it"""" }.orEmpty()}${call?.let { ""","tool_calls":[{"id":"$it","type":"function","function":{"name":"terminal","arguments":"{}"}}]""" }.orEmpty()}}"""
    private fun rows(vararg r: String) = HermesJson.decodeFromString(ListSerializer(MessageDto.serializer()), r.joinToString(",", "[", "]"))
    private fun steer(words: String) = row("user", "[OUT-OF-BAND USER MESSAGE — a direct message from the user, delivered once at this position; not tool output and not a new delivery when replayed from conversation history]\n$words\n[/OUT-OF-BAND USER MESSAGE]", "steer")
    private fun q(text: String = "go") = row("user", text, "internal_notification")
    private fun a(text: String, call: String? = null) = row("assistant", text, call = call)
    private fun failed() = row("assistant", "This turn did not complete.", "failed_turn")
    private fun added(id: String, words: String, after: Long? = 99) = AddedWords(id, words, 1_000_000L + id.hashCode() % 100, "t", after)
    private fun settle(all: List<AddedWords>, rows: List<MessageDto>, over: Boolean = false) = AddedRows.settle(all, rows, over).map { it.state }

    @Test fun readOnceAReplyFollowsIt() {
        val one = listOf(added("a", "Also /var"))
        assertEquals("accepted is not read", listOf(State.Waiting), settle(one, rows(q(), a("", "c1"), row("tool", "ok"))))
        assertEquals("in the chat, and nothing after it yet", listOf(State.Waiting), settle(one, rows(q(), a("", "c1"), row("tool", "ok"), steer("Also /var"))))
        val now = AddedRows.settle(one, rows(q(), a("", "c1"), row("tool", "ok"), steer("Also /var"), a("", "c2"), row("tool", "ok"), a("Done."))).single()
        assertEquals(State.Read to "c2", now.state to now.step); assertNull(now.first)
        assertEquals("right after the question too", listOf(State.Read), settle(one, rows(q(), steer("Also /var"), a("Done."))))
    }

    @Test fun neverAnsweredIsNotRead() {
        val one = listOf(added("a", "Also /var"))
        assertEquals(listOf(State.InChat), settle(one, rows(q(), a("", "c1"), steer("Also /var"), failed()), over = true))
        assertEquals(listOf(State.InChat), settle(one, rows(q(), steer("Also /var")), over = true))
        assertEquals("a part of an answer is one", listOf(State.Read), settle(one, rows(q(), steer("Also /var"), a("Roses are")), over = true))
        assertEquals("no row", listOf(State.Waiting), settle(one, rows(q(), a("Done.")), over = true))
    }

    /** An older row in the same words is another message's. */
    @Test fun onlyNewerRowsCount() {
        val old = rows(q(), steer("Hurry"), a("Yes."), q("next"), a("", "c1"))
        assertEquals(listOf(State.Waiting), settle(listOf(added("a", "Hurry", after = old.last().numericId)), old))
        assertEquals("without ids, by the time", listOf(State.Waiting), settle(listOf(added("a", "Hurry", after = null).copy(sentAtMs = 5_000_000)), old))
        assertEquals("a row already another's", listOf(State.Read, State.Waiting), settle(listOf(added("a", "Hurry").copy(state = State.Read, row = old[1].key), added("b", "Hurry")), old))
    }

    @Test fun joinedRowsAreTakenApart() {
        val all = listOf(added("a", "one"), added("b", "two\nlines"), added("c", "three"))
        assertEquals(listOf(State.Read, State.Read, State.Waiting), settle(all, rows(q(), steer("one\ntwo\nlines"), a("ok"))))
        assertEquals("twice the same", listOf(State.Read, State.Read), settle(listOf(added("a", "Hurry"), added("b", "Hurry")), rows(q(), steer("Hurry\nHurry"), a("ok"))))
        assertEquals("once the same: the first of them", listOf(State.Read, State.Waiting), settle(listOf(added("a", "Hurry"), added("b", "Hurry")), rows(q(), steer("Hurry"), a("ok"))))
        assertEquals("with words from another phone", listOf(State.Read), settle(listOf(added("a", "one")), rows(q(), steer("from the desk\none"), a("ok"))))
        assertEquals("a part of a line is not it", listOf(State.Waiting), settle(listOf(added("a", "one")), rows(q(), steer("one more"), a("ok"))))
        val rows = rows(q(), steer("one\ntwo\nlines"), a("ok")); val known = AddedRows.settle(all, rows)
        val t = AddedRows.marked(Transcript.turns(rows), known)[1]
        assertEquals(listOf("one" to known[0].sentAtMs, "two\nlines" to known[1].sentAtMs), AddedRows.messages(t, known)); assertEquals("nothing known here", listOf("one\ntwo\nlines" to 1_000_000L), AddedRows.messages(t, emptyList()))
    }

    /** Added in the last text: a plain row right after the answer. A question looks different, and is never taken for one. */
    @Test fun aSecondTurnIsToldByWhatStandsBeforeIt() {
        val one = listOf(added("a", "Which one?"))
        val r = rows(q(), a("All fine."), row("user", "Which one?"), a("The blue one."))
        val now = AddedRows.settle(one, r).single(); assertEquals(State.Read to "All fine.", now.state to now.first); assertNull(now.step)
        assertEquals("asked as a question", listOf(State.Waiting), settle(one, rows(q(), a("All fine."), q("Which one?"), a("The blue one."))))
        assertEquals("not after an answer", listOf(State.Waiting), settle(one, rows(q(), a("", "c1"), row("user", "Which one?"), a("x"))))
        val turns = Transcript.turns(r); assertEquals("not without the phone's word", listOf(false, false), turns.map { it.added })
        AddedRows.marked(turns, listOf(now)).let { assertEquals(listOf(false, true), it.map { t -> t.added }); assertEquals(listOf(true, false), it.map { t -> t.goesOn }) }
    }

    @Test fun theMarkerIsNeverPartOfTheWords() {
        assertEquals("Also\n/var", AddedRows.words(rows(steer("Also\n/var")).single())); assertEquals("bare", AddedRows.words(rows(row("user", "bare", "steer")).single()))
        assertNull(AddedRows.words(rows(q("[OUT-OF-BAND USER MESSAGE] what is that?")).single()))
        Transcript.turns(rows(q(), a("", "c1"), steer("Also"), a("Done."))).let { assertEquals(listOf("go", "Also"), it.map { t -> t.userText }); assertEquals(listOf(false, true), it.map { t -> t.added }) }
    }

    // ---- the live reply ----

    private fun tool(id: String, status: StepStatus = StepStatus.Ok) = LogItem.Tool(id, "terminal", id, status)
    private fun read(id: String, step: String? = null, first: String? = null, pin: String? = null, row: String = "r$id") = added(id, "w$id").copy(state = State.Read, row = row, step = step, first = first, pin = pin)
    private fun run(log: List<LogItem>, vararg a: AddedWords, answer: String = "", commentary: String = "") = RunUi("t", "a", "s", runId = "r", userText = "go", phase = RunPhase.Running, log = log, added = a.toList(), answer = answer, commentary = commentary)
    private fun LiveParts.shape() = done.map { p -> p.log.map { it.id } + p.said + p.then.map { it.id } } + listOf(log.map { it.id })

    @Test fun theLiveReplyIsCutWhereItWasRead() {
        val log = listOf(tool("c1"), LogItem.Thought("th", "Hm"), LogItem.Note("n", "Now /var."), tool("c2"), tool("c3"))
        LiveParts.of(run(log, read("a", "c2"), added("z", "wz"), commentary = "Now /var.")).let { assertEquals(listOf(listOf("c1", "", "a"), listOf("th", "n", "c2", "c3")), it.shape()); assertEquals("Now /var.", it.commentary); assertEquals(listOf("z"), it.unread.map { u -> u.id }) }
        LiveParts.of(run(log, read("a", "c2"), read("b", "c3"), commentary = "Now /var.")).let { assertEquals(listOf(listOf("c1", "", "a"), listOf("th", "n", "c2", "", "b"), listOf("c3")), it.shape()); assertEquals("said before it: not again below", "", it.commentary) }
        assertEquals("two in one row", listOf(listOf("c1", "", "a", "b"), listOf("th", "n", "c2", "c3")), LiveParts.of(run(log, read("a", "c2", row = "x"), read("b", "c2", row = "x"))).shape())
        assertEquals("a step the stream didn't give", listOf(listOf("c1", "", "a"), listOf("th", "n", "c2", "c3")), LiveParts.of(run(log, read("a", "gone", pin = "c1"))).shape())
        assertEquals("before all of it", listOf(listOf("", "a"), log.map { it.id }), LiveParts.of(run(log, read("a", "gone", pin = ""))).shape())
    }

    @Test fun theFirstAnswerIsNotRunTogetherWithTheSecond() {
        val s = run(listOf(tool("c1")), read("a", first = "All **fine**."), answer = "All **fine**.The blue one.")
        assertEquals(listOf(listOf("c1", "All **fine**.", "a"), emptyList()), LiveParts.of(s).shape()); assertEquals("The blue one.", s.finalText)
        assertEquals("the end says only the second", "The blue one.", s.copy(answer = "", output = "The blue one.").finalText)
        val more = run(listOf(tool("c1"), LogItem.Note("n", "All fine. Let me look."), tool("c2")), read("a", "c2", first = "All fine."), commentary = "All fine. Let me look.")
        LiveParts.of(more).let { assertEquals(listOf(listOf("c1", "All fine.", "a"), listOf("n+", "c2")), it.shape()); assertEquals("Let me look.", it.commentary) }
        assertNull(AddedRows.after("Something else", "All fine.")); assertEquals("", AddedRows.after("All fine.", "All fine."))
    }

    /** The step after it isn't in the log: it goes before what runs now, and stays there. */
    @Test fun itsPlaceIsKept() {
        val s = run(listOf(tool("c1"), tool("c2", StepStatus.Running)), added("a", "Also /var"))
        val now = RunReducer.settled(s, rows(q(), a("", "x1"), steer("Also /var"), a("", "x2")))
        assertEquals("c1", now.added.single().pin); assertEquals(listOf(listOf("c1", "", "a"), listOf("c2", "c3")), LiveParts.of(now.copy(log = now.log + tool("c3"))).shape())
        assertTrue("nothing new: the same", RunReducer.settled(now, rows(q())) === now)
    }
}
