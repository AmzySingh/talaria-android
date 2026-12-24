package app.talaria.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** #192: which of the four cases a prompt is. The real payloads, with the words on screen: `ApprovalStepsTest`. */
class ApprovalKindTest {
    private fun of(command: String, description: String) = ApprovalKind.of(command, description)

    @Test fun theFirstThatFitsCounts() {
        assertEquals("a script, whatever its sentence says", ApprovalKind.Script, of("execute_code <<'PY'\nx\nPY", "recursive delete; b. c"))
        assertEquals("not one that only mentions it", ApprovalKind.One, of("echo execute_code <<'PY'", "script execution via heredoc"))
        assertEquals("not a plain command", ApprovalKind.Other, of("<write to a; b>", "a; b"))
        assertEquals("a sentence, also with reasons beside it", ApprovalKind.Other, of("x", "recursive delete; Write to shell startup file(s): /a. They run."))
        assertEquals("over 110 characters", ApprovalKind.Other, of("x", "a".repeat(111))); assertEquals(ApprovalKind.One, of("x", "a".repeat(110)))
        assertEquals("long because it is several", ApprovalKind.Several, of("x", "a".repeat(80) + "; " + "b".repeat(80)))
        for (blank in listOf("", " ", "\n")) assertEquals(ApprovalKind.Other, of("rm -rf a", blank))
    }
    /** Hermes lets through whatever else is in the line, so no wording may promise a limit. */
    @Test fun nothingPromisesALimit() {
        for (k in ApprovalKind.entries) for (t in listOf(k.flagged, k.allows("Local"), k.always("Local"))) for (w in listOf("only", "just", "this folder", "never")) assertFalse("$k: $t", Regex("\\b$w\\b").containsMatchIn(t))
    }
}
