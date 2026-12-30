package app.talaria.chat

import app.talaria.api.HermesJson
import app.talaria.api.MessageDto
import app.talaria.history.Transcript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

/** The turns of a chat are made once for the same rows, and only for the very same. */
class BuiltTurnsTest {
    private fun row(json: String) = HermesJson.decodeFromString(MessageDto.serializer(), json)
    private val rows = (0 until 40).flatMap { n -> listOf(
        row("""{"id": ${n * 10 + 1}, "role": "user", "content": "Question $n", "timestamp": ${1000 + n * 60}}"""),
        row("""{"id": ${n * 10 + 2}, "role": "assistant", "content": "Looking", "timestamp": ${1001 + n * 60}, "tool_calls": [{"id": "c$n", "function": {"name": "terminal", "arguments": "{\"command\": \"ls $n\"}"}}]}"""),
        row("""{"id": ${n * 10 + 3}, "role": "tool", "tool_call_id": "c$n", "tool_name": "terminal", "content": "{\"output\": \"file $n\", \"exit_code\": ${n % 2}}", "timestamp": ${1002 + n * 60}}"""),
        row("""{"id": ${n * 10 + 4}, "role": "assistant", "content": "Answer $n", "timestamp": ${1003 + n * 60}}"""),
    ) }

    @Test fun theSameRowsAreReadOnce() {
        val built = BuiltTurns()
        val first = built.of(rows)
        assertEquals(Transcript.turns(rows), first)
        assertSame(first, built.of(rows))
        assertSame("another list of them", first, built.of(rows.toList()))
        assertSame("what is above a task that isn't there", first, built.of(rows.subList(0, rows.size)))
    }

    @Test fun anythingElseIsReadAgain() {
        val built = BuiltTurns()
        val first = built.of(rows)
        val same = rows.dropLast(1) + rows.last().copy()
        assertNotSame("equal, but another row", first, built.of(same))
        assertEquals(first, built.of(same))
        val changed = rows.dropLast(1) + row("""{"id": 394, "role": "assistant", "content": "Another answer", "timestamp": 3343}""")
        assertEquals("Another answer", built.of(changed).last().answer)
        for (n in listOf(0, 1, 7, 160)) assertEquals(Transcript.turns(rows.take(n)), built.of(rows.take(n)))
        assertEquals(Transcript.turns(rows.drop(4)), built.of(rows.drop(4)))
    }
}
