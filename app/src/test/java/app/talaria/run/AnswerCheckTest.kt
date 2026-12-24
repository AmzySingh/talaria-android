package app.talaria.run

import app.talaria.api.MessageDto
import app.talaria.run.AnswerCheck.Result
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** Row shapes as real Hermes v0.23.4 and v0.23.5 save them (measured). */
class AnswerCheckTest {
    private var n = 0
    private fun row(role: String, text: String?, calls: Boolean = false, kind: String? = null) = MessageDto(id = JsonPrimitive(++n), role = role, content = text?.let { JsonPrimitive(it) },
        tool_calls = if (calls) Json.parseToJsonElement("""[{"id":"c$n","function":{"name":"terminal","arguments":"{}"}}]""") as JsonArray else null, display_kind = kind, timestamp = 1.8e9 + n)
    private fun q(text: String = "go") = row("user", text, kind = "internal_notification")
    private fun run(answer: String = "", output: String? = null, text: String = "go", outcome: RunPhase = RunPhase.Done) =
        RunUi("l", "a", "s", userText = text, answer = answer, output = output, outcome = outcome, startedAtMs = 1_800_000_100_000)
    private fun check(s: RunUi, vararg rows: MessageDto) = AnswerCheck.inRows(rows.toList(), s)

    @Test fun there() {
        assertEquals(Result.There, check(run("The disk is fine."), q(), row("assistant", "The disk is fine.")))
        assertEquals(Result.There, check(run("\n\nTool finished: ok "), q(), row("assistant", "", true), row("tool", "x"), row("assistant", "Tool finished: ok"), row("session_meta", null)))
        assertEquals(Result.There, check(run("**Fine**, _really_.", "Fine, really."), q(), row("assistant", "Fine, really.")))
        assertEquals("rewritten, the event says how", Result.There, check(run("OK: x", "REWRITTEN: x"), q(), row("assistant", "REWRITTEN: x")))
        assertEquals("nothing to expect", Result.There, check(run(), q()))
        assertEquals("stopped before it said anything", Result.There, check(run(outcome = RunPhase.Cancelled), q()))
        assertEquals("only a picture or symbols", Result.There, check(run("🎉"), q(), row("assistant", "🎉")))
        assertEquals("steered: the reply is in the next turn", Result.There, check(run("tick0 tick1OK: also this", "OK: also this"), q(), row("assistant", "tick0 tick1"), row("user", "also this"), row("assistant", "OK: also this")))
        assertEquals("steered inside a tool", Result.There, check(run("OK: done"), q(), row("assistant", "", true), row("tool", "x"), row("user", "[OUT-OF-BAND…", kind = "steer"), row("assistant", "OK: done")))
        assertEquals("the question is further back than the page", Result.There, check(run("Done."), row("tool", "x"), row("assistant", "Done.")))
    }

    @Test fun missing() {
        assertEquals(Result.Missing, check(run("The disk is fine."), q()))
        assertEquals(Result.Missing, check(run("The disk is fine."), q(), row("assistant", "", true), row("tool", "x")))
        assertEquals("commentary isn't the reply", Result.Missing, check(run("The disk is fine."), q(), row("assistant", "Let me look.", true), row("tool", "x")))
        assertEquals("only the start of it", Result.Missing, check(run("First part. Second part."), q(), row("assistant", "First part.")))
        assertEquals("steered, the last row is late", Result.Missing, check(run("tick0OK: also this", "OK: also this"), q(), row("assistant", "tick0"), row("user", "also this")))
        assertEquals("an older reply to the same question", Result.Missing, check(run("New."), q(), row("assistant", "Old."), q()))
        assertEquals("the same reply to the same question, earlier", Result.Missing, check(run("New."), q(), row("assistant", "New."), q()))
        assertEquals("symbols only", Result.Missing, check(run("🎉"), q()))
        assertEquals("stopped, but it had said something", Result.Missing, check(run("Half of", outcome = RunPhase.Cancelled), q()))
    }

    /** Another task that began meanwhile: its turns are never taken for this one's. */
    @Test fun anotherTaskInBetween() {
        val rows = listOf(q("first"), q("second"), row("assistant", "Second reply."))
        val s = run("First reply.", text = "first")
        assertEquals(Result.Missing, AnswerCheck.inRows(rows, s, setOf("second")))
        assertEquals("1" to "First reply.", AnswerCheck.unsaved(rows, s, setOf("second"))!!.let { (k, t) -> rows.first { it.key == k }.id.toString() to t })
        // the same question again: the one nearest to when this task began is this one's
        val twice = listOf(q("go"), q("go"), row("assistant", "Second reply."))
        val a = RunUi("l", "a", "s", userText = "go", answer = "First reply.", outcome = RunPhase.Done, startedAtMs = (twice[0].timestamp!! * 1000).toLong())
        assertEquals(Result.Missing, AnswerCheck.inRows(twice, a)); assertEquals(twice[0].key, AnswerCheck.unsaved(twice, a, emptySet())!!.first)
        val b = a.copy(answer = "Second reply.", startedAtMs = (twice[1].timestamp!! * 1000).toLong())
        assertEquals(Result.There, AnswerCheck.inRows(twice, b))
    }

    /** The question is further back than the page: kept all the same, its place found later. */
    @Test fun aLongTask() {
        val rows = List(50) { row("tool", "x") } + row("assistant", "", true)
        assertEquals(null to "Done at last.", AnswerCheck.unsaved(rows, run("Done at last."), emptySet()))
        assertEquals(null, AnswerCheck.unsaved(rows + row("assistant", "Done at last."), run("Done at last."), emptySet()))
    }

    /** ChatGPT cut the reply off: Hermes saves only its own line about it. That isn't the reply in other words. */
    @Test fun hermesOwnLineIsNotTheReply() {
        val s = run("Half of a reply, then", outcome = RunPhase.Failed)
        val own = row("assistant", "Your request was not processed. Send it again if you still want me to carry it out.", kind = "failed_turn")
        assertEquals(Result.Missing, check(s, q(), own))
        assertEquals("Half of a reply, then", AnswerCheck.unsaved(listOf(q(), own), s, emptySet())!!.second)
        assertEquals(Result.There, check(run(outcome = RunPhase.Failed), q(), own))
        val t = app.talaria.history.Transcript.turns(listOf(q(), row("assistant", "Half"), own)).single()
        assertEquals("Half", t.answer); assertEquals(false, t.endsWithAnswer); assertEquals(own.text, t.notice)
    }

    /** Council: an earlier question in the same words, hours ago, isn't this task's; a failed task's other words are Hermes's. */
    @Test fun onlyThisTasksQuestionAndReply() {
        val old = listOf(q("continue"), row("assistant", "Earlier reply.")).map { it.copy(timestamp = it.timestamp!! - 7200) }
        assertEquals(-1, AnswerCheck.question(app.talaria.history.Transcript.turns(old), "continue", 1_800_000_100_000))
        val s = run("Half", text = "continue", outcome = RunPhase.Failed)
        assertEquals(null to "Half", AnswerCheck.unsaved(old, s, emptySet()))
        val line = listOf(q("continue"), row("assistant", "Hermes hit repeated errors and stopped this turn."))
        for (o in listOf(RunPhase.Failed, RunPhase.Cancelled)) assertEquals("Half", AnswerCheck.unsaved(line, s.copy(outcome = o), emptySet())!!.second)
        assertEquals("rewritten on the agent, and finished", null, AnswerCheck.unsaved(line, s.copy(outcome = RunPhase.Done), emptySet()))
    }

    @Test fun rewritten() {
        assertEquals(Result.Rewritten, check(run("The disk is at ninety percent."), q(), row("assistant", "I can't say that.")))
        assertEquals(Result.Missing, check(run("The disk is at ninety percent."), q(), row("assistant", "I can't say that."), row("user", "also this")))
        assertEquals("an empty row says nothing", Result.Rewritten, check(run("The disk is at ninety percent."), q(), row("assistant", "I can't say that."), row("assistant", "")))
        assertEquals(Result.Missing, check(run("The disk is at ninety percent."), q(), row("assistant", "I can't say that."), row("assistant", "", true)))
        assertEquals(Result.Missing, check(run("The disk is at ninety percent."), q(), row("assistant", "I can't say that."), row("assistant", "", true), row("tool", "x"), row("assistant", "")))
    }
}
