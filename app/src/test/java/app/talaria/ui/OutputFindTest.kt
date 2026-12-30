package app.talaria.ui

import androidx.compose.ui.test.*
import app.talaria.chat.FindInOutput
import app.talaria.history.StepOutput
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import app.talaria.ui.chat.StepOutputSheet
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Find in a step's output (its box, buttons and look: FindControlsTest): where each match is, in the pieces the output is laid out in. */
class OutputFindTest : UiTest() {
    @Test fun everyMatchIsFoundWhereItIs() {
        val text = (1..400).joinToString("\n") { "line $it error ${"x".repeat(30)}" }; val chunks = StepOutput.pieces(text).map { it.second }; val starts = StepOutput.pieces(text).map { it.first }.toIntArray(); chunks.forEachIndexed { n, c -> assertEquals(c, text.substring(starts[n], starts[n] + c.length)) }
        val spots = FindInOutput.spots(text, starts, "ERROR"); assertEquals(400, spots.size); spots.forEach { assertTrue(it.start >= starts[it.chunk] && (it.chunk == chunks.lastIndex || it.start < starts[it.chunk + 1])) }
        val long = "y".repeat(5000) + "needle" + "y".repeat(3000); val hit = FindInOutput.spots(long, StepOutput.pieces(long).map { it.first }.toIntArray(), "needle").single(); assertEquals(5000, hit.start); assertEquals(0, FindInOutput.spots(text, starts, "  ").size)
        assertEquals(FindInOutput.MAX, FindInOutput.spots("a".repeat(5000), intArrayOf(0), "a").size)
        // A line exactly as long as a piece, and the line break after it.
        val t = "a".repeat(2000) + "\nhello"; val p = StepOutput.pieces(t); p.forEach { (i, c) -> assertEquals(c, t.substring(i, i + c.length)) }; val s = FindInOutput.spots(t, p.map { it.first }.toIntArray(), "hello").single(); assertEquals("hello", t.substring(s.start, s.start + 5)); assertTrue("hello" in p[s.chunk].second)
        assertEquals("No match.", FindInOutput.words(0, 0, false)); assertEquals("2 of 3 in the part that's shown.", FindInOutput.words(3, 1, true)); assertEquals("1 of 999 or more.", FindInOutput.words(999, 0, false))
    }

    @Test fun theSheetJumpsToAMatchFarDown() {
        val text = (1..300).joinToString("\n") { if (it == 250) "the NEEDLE" else "line $it " + "z".repeat(40) }
        compose.setContent { TalariaTheme { StepOutputSheet(LogItem.Tool("1", "terminal", "ls", StepStatus.Ok), text, 900_000, "Homelab", {}, {}) } }; idle(); compose.onNodeWithTag("outputFind").performTextInput("needle"); idle()
        // The sheet finds off the main thread (there can be 200,000 characters): the count comes when that is done.
        until(5_000) { has("1 of 1 in the part that's shown.") }; compose.onNodeWithText("NEEDLE", substring = true).assertExists()
    }
}
