package app.talaria.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #115: an approval's optional explanation, as Hermes's patch sends it, and everything else it might be. */
class ExplanationTest {
    private fun asked(explanation: String?): Prompt {
        val extra = explanation?.let { ""","explanation":$it""" } ?: ""
        val e = RunEvent.parse("""{"event":"approval.request","prompt_id":"p","execution_generation":1,"command":"sudo apt upgrade -y","description":"d"$extra,"seq":0}""", now = 1000).second
        return (e as RunEvent.PromptRequest).prompt
    }

    @Test fun anObjectGivesItsThreeParts() {
        val p = asked("""{"summary":" Updates packages. ","risk":"May restart services.","why":"You asked for it."}""")
        assertEquals(Explanation("Updates packages.", "May restart services.", "You asked for it."), p.explanation)
        assertEquals("the command is untouched", "sudo apt upgrade -y", p.command)
    }

    @Test fun anyPartMayBeMissing() {
        assertEquals(Explanation(risk = "Deletes files."), asked("""{"risk":"Deletes files."}""").explanation)
        assertEquals("a part that isn't text is left out", Explanation(summary = "Lists files."), asked("""{"summary":"Lists files.","risk":7,"why":{"x":1}}""").explanation)
    }

    @Test fun aPlainStringIsTheSummary() {
        assertEquals(Explanation(summary = "Shows how full each disk is."), asked("\"Shows how full each disk is.\"").explanation)
    }

    /** A stock Hermes, a helper that timed out, or something odd: no explanation, and the prompt itself as always. */
    @Test fun missingNullMalformedOrBlankIsNone() {
        val plain = asked(null)
        for (odd in listOf("null", "[]", "[\"a\"]", "5", "true", "{}", """{"summary":"   ","risk":"","why":null}""", "\"  \"", "\"\\u202E\\u200B\"")) {
            val p = asked(odd)
            assertNull(odd, p.explanation)
            assertEquals(odd, plain, p)
        }
    }

    /** Untrusted text: one plain line per part, no control, invisible or direction characters, and bounded. */
    @Test fun eachPartIsOnePlainBoundedLine() {
        val p = asked("""{"summary":"Safe‮txt.exe\u0007 really\nsafe\t[link](https://evil.example)","why":"${"x".repeat(5000)}"}""")
        assertEquals("Safetxt.exe really safe [link](https://evil.example)", p.explanation!!.summary)
        val why = p.explanation!!.why
        assertTrue(why.length.toString(), why.length <= Explanation.MAX && why.endsWith("…"))
    }

    @Test fun aQuestionNeverHasOne() {
        val e = RunEvent.parse("""{"event":"clarify.request","prompt_id":"q","question":"Which?","explanation":"x","seq":0}""").second as RunEvent.PromptRequest
        assertNull(e.prompt.explanation)
    }
}
