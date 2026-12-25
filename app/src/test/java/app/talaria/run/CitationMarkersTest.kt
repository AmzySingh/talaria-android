package app.talaria.run

import app.talaria.api.MessageDto
import app.talaria.api.RunEvent
import app.talaria.chat.KeptPlacement
import app.talaria.data.KeptReply
import app.talaria.history.StreamedText
import app.talaria.history.Transcript
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #185: the model's citation markers never reach the owner, saved or live, and the stream still matches what was saved. */
class CitationMarkersTest {
    private var n = 0
    private fun row(role: String, text: String, calls: Boolean = false, kind: String? = null) = MessageDto(id = JsonPrimitive(++n), role = role, content = JsonPrimitive(text),
        tool_calls = if (calls) Json.parseToJsonElement("""[{"id":"c$n","function":{"name":"terminal","arguments":"{}"}}]""") as JsonArray else null, display_kind = kind, timestamp = 1.8e9 + n)
    private fun marked(s: String) = s.any { it in '\uE200'..'\uE206' } || "cite" in s || "turn60" in s

    private val saved = "Paris is big \uE200cite\uE202turn606867view4\uE201 and old \uE200cite\uE202turn606867view2\uE202turn606867view0\uE201."
    private val clean = "Paris is big and old."

    @Test fun savedReplyAndCommentary() {
        val asked = "What about \uE200cite\uE202mine\uE201 Paris?"
        val t = Transcript.turns(listOf(row("user", asked), row("assistant", "Looking \uE200cite\uE202turn60\uE201.", calls = true), row("tool", "x"), row("assistant", saved))).single()
        assertEquals(clean, t.answer)
        assertEquals("Looking.", (t.log.first() as LogItem.Note).text)
        assertEquals("the owner's own words are never changed", asked, t.userText)
        assertEquals("a reply that was only a marker is no reply", "", Transcript.turns(listOf(row("user", "q"), row("assistant", "\uE200cite\uE202turn60\uE201"))).single().answer)
    }

    private fun streamed(vararg pieces: String): Pair<RunUi, List<String>> {
        var s = RunUi("l", "a", "s", userText = "go", startedAtMs = 1_800_000_000_000)
        val shown = mutableListOf<String>()
        pieces.forEachIndexed { i, p -> s = RunReducer.apply(s, i, RunEvent.Delta(p), 0); shown += s.answer }
        return s to shown
    }

    @Test fun liveReply_aMarkerSplitBetweenPieces() {
        val (s, shown) = streamed("Paris is big \uE200ci", "te\uE202turn606867view4\uE201 and old \uE200cite\uE202turn6068", "67view2\uE202turn606867view0\uE201", ".")
        shown.forEach { assertFalse("never flashes a marker: $it", marked(it)) }
        assertEquals(clean, s.answer)
        assertEquals(clean, RunReducer.apply(s, 9, RunEvent.Terminal("completed", null, null, null, null, null, null), 0).finalText)
    }

    @Test fun theStatusOutputToo() {
        val done = RunReducer.apply(streamed().first, 9, RunEvent.Terminal("completed", saved, null, null, null, null, null), 0)
        assertEquals(clean, done.output)
        assertEquals(clean, done.finalText)
    }

    @Test fun commentaryAndWhatFollowsIt() {
        val (s, _) = streamed("Checking \uE200cite\uE202turn60\uE201.")
        val step = RunReducer.apply(s, 5, RunEvent.ToolStarted("terminal", "ls", "c1"), 0)
        assertEquals("Checking.", step.commentary)
        assertEquals("the next words start afresh", "Done.", RunReducer.apply(step, 6, RunEvent.Delta("Done."), 0).answer)
        val said = RunReducer.apply(s, 5, RunEvent.Interim("Now \uE200cite\uE202turn60\uE201 this", alreadyStreamed = false), 0)
        assertEquals("Now this", said.commentary)
        assertEquals("Now this", (said.log.last() as LogItem.Note).text)
    }

    @Test fun answerCheck_streamedMatchesSaved() {
        val (live, _) = streamed("Paris is big \uE200ci", "te\uE202turn606867view4\uE201 and old \uE200cite\uE202turn606867view2\uE202turn606867view0\uE201.")
        val s = RunReducer.apply(live, 9, RunEvent.Terminal("completed", null, null, null, null, null, null), 0)
        val rows = listOf(row("user", "go", kind = "internal_notification"), row("assistant", saved))
        assertEquals(AnswerCheck.Result.There, AnswerCheck.inRows(rows, s))
        assertNull("nothing to keep: the agent has it", AnswerCheck.unsaved(rows, s, emptySet()))
    }

    /** A reply the phone kept before #185 still has the markers: it is the saved one all the same, and shown without them. */
    @Test fun keptBeforeTheFix_isTheSavedReply() {
        val turns = Transcript.turns(listOf(row("user", "go"), row("assistant", saved)))
        assertEquals(AnswerCheck.Result.There, AnswerCheck.of(turns, listOf(saved)))
    }

    @Test fun keptBeforeTheFix_shownWithout() {
        val turns = Transcript.turns(listOf(row("user", "go"), row("assistant", saved)))
        val k = KeptReply("other", 1_800_000_000_000, saved)
        val placed = KeptPlacement.withKept(turns, mapOf("t" to k), emptySet(), hasOlder = false) { _, _ -> emptySet() }
        assertEquals(clean, placed.single { it.key == "kept-t" }.answer)
    }

    @Test fun quietStates_notMovedByTheRawText() {
        val a = RunUi("l", "a", "s", userText = "go", answer = "Paris")
        assertEquals(a.copy(streamed = StreamedText("Paris \uE200ci")).quiet(), a.copy(streamed = StreamedText("Paris \uE200cite\uE202tu")).quiet())
    }

    // ------------------------------------------------------------ review round 1

    /** B1: only a marker before a step: nothing to read, but the next words must not be taken into it. */
    @Test fun aMarkerBeforeAStepDoesNotSwallowTheReply() {
        var s = RunUi("l", "a", "s", userText = "go")
        s = RunReducer.apply(s, 1, RunEvent.Delta("\uE200cite\uE202turn1"), 0)
        assertEquals("", s.answer)
        s = RunReducer.apply(s, 2, RunEvent.ToolStarted("terminal", "ls", "c1"), 0)
        s = RunReducer.apply(s, 3, RunEvent.ToolCompleted("terminal", "c1", false, 0.1, ""), 0)
        s = RunReducer.apply(s, 4, RunEvent.Delta("Done."), 0)
        assertEquals("Done.", s.answer)
        assertEquals("Done.", RunReducer.apply(s, 5, RunEvent.Terminal("completed", "Done.", null, null, null, null, null), 0).finalText)
        val closed = RunReducer.apply(RunReducer.apply(RunUi("l", "a", "s", userText = "go"), 1, RunEvent.Delta("\uE200cite\uE202turn1\uE201"), 0), 2, RunEvent.ToolStarted("terminal", "ls", "c1"), 0)
        assertEquals("a closed one too", "Done.", RunReducer.apply(closed, 3, RunEvent.Delta("Done."), 0).answer)
    }

    /** S2: a helper's result is an agent's reply that Hermes saves as a user row; the owner's own words stay, also where they quote one. (A row that is nothing but a report
     *  is a report, marked or not: Hermes drops the mark when it shortens a chat, 1.12.5.) */
    @Test fun aHelpersResultIsCleanedTheOwnersWordsAreNot() {
        val text = "[ASYNC DELEGATION BATCH COMPLETE — deleg_0a1b2c3d]\n--- TASK 1/1: research (status=completed) ---\nParis \uE200cite\uE202turn1\uE201."
        val helper = Transcript.turns(listOf(row("user", "go"), row("assistant", "Sent."), row("user", text, kind = "async_delegation_complete"))).last()
        assertEquals("Paris.", helper.result)
        assertEquals("Paris.", app.talaria.chat.WholeChat.messages(listOf(helper), emptyList(), "Homelab").single().substringAfterLast('\n'))
        val quoted = "What does this mean: $text"; assertEquals(quoted, Transcript.turns(listOf(row("user", quoted))).single().userText)
    }

    /** S7: a long reply streamed in small pieces is cleaned in parts, not again from its start with every piece. */
    @Test fun aLongReplyStaysQuick() {
        var s = RunUi("l", "a", "s", userText = "go")
        s = RunReducer.apply(s, 0, RunEvent.Delta("\uE200cite\uE202turn1\uE201"), 0)
        val start = System.nanoTime()
        repeat(128_000 / 16) { s = RunReducer.apply(s, it + 1, RunEvent.Delta("0123456789abcdef"), 0) }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals(128_000, s.answer.length)
        assertTrue("only the last part is left to clean: ${s.streamed.raw.length - s.streamed.at}", s.streamed.raw.length - s.streamed.at <= 4096)
        assertTrue("took $ms ms (about 0.4 s here, 4.5 s before)", ms < 2000)
    }
}
