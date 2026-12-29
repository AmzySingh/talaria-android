package app.talaria.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** #192: which case a prompt is. The real payloads, with the words on screen: `ApprovalStepsTest`. */
class ApprovalKindTest {
    private fun of(command: String, description: String) = ApprovalKind.of(command, description)

    @Test fun theFirstThatFitsCounts() {
        assertEquals("a script, whatever its sentence says", ApprovalKind.Script, of("execute_code <<'PY'\nx\nPY", "recursive delete; b. c"))
        assertEquals("not one that only mentions it", ApprovalKind.One, of("echo execute_code <<'PY'", "script execution via heredoc"))
        // One of its own from Hermes v1.0.8 on. Only its exact start counts: anything else is as mild or as strong as it was.
        val browser = "browser_exec script execution. The script runs as Python on this host."
        assertEquals("a browser script", ApprovalKind.BrowserScript, of("browser_exec <<'PY'\nx\nPY", browser))
        // A terminal command that starts with the same text: Hermes gives it another reason, and a wider answer covers that instead.
        for ((why, kind) in listOf("recursive delete" to ApprovalKind.One, "recursive delete; b" to ApprovalKind.Several, "recursive delete; b. c" to ApprovalKind.Other, "" to ApprovalKind.Other, "recursive delete; $browser" to ApprovalKind.Other)) {
            assertEquals("a command: $why", kind, of("browser_exec <<'PY'\nx\nPY\nrm -rf a", why))
        }
        for (near in listOf(" browser_exec <<'PY'\nx\nPY", "Browser_exec <<'PY'\nx\nPY", "browser_exec <<PY\nx\nPY", "browser_exec <<'PY' x", "browser_exec x", "browser_execute <<'PY'\nx\nPY", "cd a && browser_exec <<'PY'\nx\nPY")) {
            assertEquals(near, ApprovalKind.Other, of(near, browser)); assertEquals(near, ApprovalKind.One, of(near, "recursive delete"))
        }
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
