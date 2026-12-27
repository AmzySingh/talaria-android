package app.talaria.history

import app.talaria.chat.Evidence
import app.talaria.run.Failure
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import app.talaria.ui.chat.howIsItGoing
import app.talaria.ui.chat.pinPreview
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Words cut to fit are never cut in the middle of an emoji: half of one shows, and is sent, as a broken character. */
class WholeEmojiTest {
    private val smile = "\uD83D\uDE00"
    /** Each of the two places a cut can fall in a row of emoji: one of them is in the middle of one. */
    private fun whole(what: String, cut: (String) -> String) = listOf("", "a").forEach { before ->
        val s = cut(before + smile.repeat(2_000))
        assertTrue("$what: it was cut", s.length in 1..3_000 && smile in s)
        assertFalse("$what: half an emoji", Regex("[\\uD800-\\uDBFF](?![\\uDC00-\\uDFFF])").containsMatchIn(s))
    }

    @Test fun aQuoteSentToTheAgent() = whole("quote") { ReplyQuote.withQuote("why?", it) }
    @Test fun aStepsLabel() = whole("label") { Transcript.preview("terminal", """{"command": ${JsonPrimitive(it)}}""") }
    @Test fun aLongLineOfADiff() = whole("diff") { RecordedChanges.of("""{"success": true, "diff": ${JsonPrimitive("--- a/x\n+++ b/x\n@@ -0,0 +1 @@\n+$it\n")}}""").single().diff }
    @Test fun aLineBesideAMatch() = whole("beside a match") { Evidence.find("needle", listOf(Evidence.Source(LogItem.Tool("c1", "terminal", "cat", StepStatus.Ok), "$it\nneedle", true))).hits.single().before.single() }
    @Test fun whatAProviderSaid() = whole("error") { Failure.plain("Something broke $it")!! }
    @Test fun aPinsFirstWords() = whole("pin") { pinPreview(it) }
    @Test fun askingAfterAHelper() = whole("helper") { howIsItGoing(SentOff("d1", goals = listOf(it))) }
}
