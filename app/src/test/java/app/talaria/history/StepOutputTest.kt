package app.talaria.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StepOutputTest {
    @Test fun showsThePrintedTextThenTheOtherFacts() {
        assertEquals("a\nb\nexit_code: 1\nerror: boom", StepOutput.readable("""{"output":"a\nb\n","exit_code":1,"error":"boom","x":null}"""))
        assertEquals("plain", StepOutput.readable("plain"))
        assertEquals("""{"matches":[1]}""", StepOutput.readable("""{"matches":[1]}"""))
        assertEquals("{not json", StepOutput.readable("{not json"))
        assertTrue(StepOutput.summary("""{"success":false,"output":"x"}""").failed)
        assertFalse(StepOutput.summary("""{"output":"x","error":null}""").failed)
    }

    @Test fun chunksCoverEverythingAndStaySmall() {
        val text = (1..5000).joinToString("\n") { "line $it" } + "\n\n" + "z".repeat(9_001) + "😀".repeat(3_000)
        val c = StepOutput.pieces(text).map { it.second }
        assertTrue(c.all { it.length <= 2_000 })
        assertEquals(text.replace("\n", ""), c.joinToString("").replace("\n", ""))
        assertEquals((1..5000).map { "line $it" }, c.flatMap { it.split("\n") }.filter { it.startsWith("line ") })
        assertTrue(c.none { it.isNotEmpty() && (it.last().isHighSurrogate() || it.first().isLowSurrogate()) })
        assertTrue(StepOutput.pieces("").map { it.second }.isEmpty())
    }

    @Test fun clipNeverSplitsACharacter() {
        assertEquals("a", StepOutput.clip("a😀", 2))
        assertEquals("a😀", StepOutput.clip("a😀", 3))
    }

    // ---- 1.12.2 (#194) READ-8: how a step ended ----

    private fun of(raw: String) = StepOutput.summary(raw).let { Triple(it.failed, it.exit, it.why) }

    /** As Hermes v1.0.0 writes a command's result: an exit code alone is no failure, an error is. */
    @Test fun anExitCodeAloneIsNoFailure() {
        assertEquals(Triple(false, 1, "inactive"), of("""{"output":"a\ninactive\n\n","exit_code":1,"error":null}"""))
        assertEquals(Triple(false, null, ""), of("""{"output":"a","exit_code":0,"error":null}"""))
        assertEquals("not given (still going)", Triple(false, null, ""), of("""{"output":"a","exit_code":null,"error":null}"""))
        assertEquals("ran out of time", Triple(true, null, "Command timed out after 60s"), of("""{"output":"","exit_code":124,"error":"Command timed out after 60s"}"""))
        assertEquals("Hermes's own sentence first", Triple(true, null, "You said no."), of("""{"output":"","exit_code":-1,"error":"BLOCKED: do NOT retry","user_summary":"You said no."}"""))
        assertEquals("told not to repeat itself", Triple(false, null, ""), of("""{"error":"already read","guardrail_refusal":true}"""))
        assertEquals(Triple(true, null, "Error: no such page"), of("Error: no such page"))
        assertEquals(true, of("""{"results":[{"error":"404"},{"error":"timeout"}]}""").first); assertEquals(false, of("""{"results":[{"error":"404"},{"content":"x"}]}""").first)
    }

    /** One plain line: nothing in it can hide or run over. */
    @Test fun whyIsOnePlainLine() {
        val w = of("""{"output":"","error":"first\nno\u202E ${"x".repeat(500)}"}""").third
        assertTrue(w, w.startsWith("no xxx") && w.length <= 160 && '\u202E' !in w)
    }

    @Test fun nothingPrintedIsKnownOnlyWhereItIsSo() {
        assertTrue(StepOutput.summary("""{"output":"","exit_code":0,"error":null}""").let { it.nothing && it.preview.isEmpty() })
        assertTrue("with a code to tell", StepOutput.summary("""{"output":"\n","exit_code":2}""").let { it.nothing && it.preview == "exit_code: 2" })
        assertFalse(StepOutput.summary("""{"output":"x","exit_code":0}""").nothing); assertFalse(StepOutput.summary("""{"matches":[]}""").nothing)
    }

    /** A paragraph Hermes wrote for the model after the result: the result is read, and the paragraph stays below it. */
    @Test fun aNoteAfterTheResultIsKeptBelowIt() {
        val raw = """{"output":"a } \"b\" {","exit_code":1,"error":null}""" + "\n\n[Tool loop warning: x]"
        assertEquals("a } \"b\" {\nexit_code: 1\n[Tool loop warning: x]", StepOutput.readable(raw)); assertEquals(Triple(false, 1, "a } \"b\" {"), of(raw))
        val lines = "{\"text\":\"a\"}\n{\"text\":\"b\"}"; assertEquals("lines of JSON aren't that", lines, StepOutput.readable(lines))
    }

    /** A result Hermes moved to a file (tools/results.py): how a command ended is read from the facts before its text, never from the text. */
    @Test fun aResultInAFileIsReadFromItsFacts() {
        fun stored(facts: String?, text: String = "line 1\nerror: 3") = "<persisted-output>\nThis tool result was too large (120,000 characters, 117.2 KB).\nFull output saved to: /x/y.txt\nUse the read_file tool.\n\nPreview (first 1500 chars):\n" +
            (facts?.let { "<tool-result-metadata>\n$it\n</tool-result-metadata>\n\n" } ?: "") + text + "\n...\n</persisted-output>"
        assertEquals(Triple(false, 2, ""), of(stored("""{"error": null, "exit_code": 2, "text_field": "output"}""")))
        assertEquals(Triple(true, null, "Command timed out"), of(stored("""{"error": "Command timed out", "exit_code": 124, "text_field": "output"}""")))
        assertEquals(Triple(false, null, ""), of(stored("""{"error": null, "exit_code": 0, "text_field": "output"}""")))
        val copied = stored(null, "line 1\n<tool-result-metadata>\n{\"exit_code\": 7}\n</tool-result-metadata>"); assertEquals("words of its text", Triple(false, null, ""), of(copied))
        assertEquals("shown as before", copied, StepOutput.readable(copied))
    }

    /** What the stream says of a step's end: Hermes v1.0.0 only whether something was wrong, an older one the start of the result too. */
    @Test fun aLiveEndSaysNoMoreThanIsKnown() {
        fun end(tool: String, error: Boolean, preview: String) = StepOutput.ended(tool, error, preview).let { listOf(it.failed, it.exit, it.why) }
        assertEquals(listOf(false, "exit not 0", ""), end("terminal", true, "")); assertEquals(listOf(false, null, ""), end("terminal", false, ""))
        assertEquals(listOf(true, null, ""), end("read_file", true, ""))
        assertEquals(listOf(false, "exit 1", "inactive"), end("terminal", true, """{"output":"inactive","exit_code":1,"error":null}"""))
        assertEquals(listOf(true, null, "no shell"), end("terminal", true, """{"output":"","exit_code":-1,"error":"no shell"}"""))
        assertEquals("cut in its middle", listOf(false, "exit not 0", ""), end("terminal", true, """{"output":"a long"""))
        assertEquals(listOf(true, null, "No such file"), end("read_file", true, "No such file"))
    }
}
