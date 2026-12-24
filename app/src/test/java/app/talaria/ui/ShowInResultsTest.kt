package app.talaria.ui

import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import app.talaria.fake.FakeHermes
import app.talaria.ui.common.AskItem
import app.talaria.ui.common.ResultsItem
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** #117 (7): select words in a reply, "Show in results", and the matching lines of that task's step results show, with their step. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class, shadows = [NoMagnifier::class])
class ShowInResultsTest {
    @get:Rule val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val menu = FakeTextMenu()
    @After fun tearDown() { local.close() }

    private fun has(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun until(ms: Long = 8000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun settle(ms: Long = 500) { compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
    private lateinit var h: UiHarness

    private val df = "Filesystem Size Used Avail Use% Mounted on\n/dev/sda1 100G 87G 13G 87% /\ntmpfs 2.0G 0 2.0G 0% /run"
    private fun out(s: String) = """{"output": ${kotlinx.serialization.json.JsonPrimitive(s)}, "exit_code": 0}"""

    /** An earlier task whose result also says 87%, then the task asked about: a `df -h` step and the reply [reply]. */
    private fun chat(reply: String, dfOutput: String? = df): FakeHermes.Session = with(local) {
        newSession("Web server").also { s ->
            s.addMessage(msg("user", "Yesterday?"))
            s.addMessage(toolCallMsg("c0", "terminal", """{"command":"cat old.log"}"""))
            s.addMessage(toolResultMsg("c0", "terminal", out("old disk was 87% too")))
            s.addMessage(msg("assistant", "It was fine."))
            s.addMessage(msg("user", "How full is the disk?"))
            s.addMessage(toolCallMsg("c1", "terminal", """{"command":"df -h"}"""))
            if (dfOutput != null) s.addMessage(toolResultMsg("c1", "terminal", out(dfOutput)))
            s.addMessage(msg("assistant", reply))
        }
    }

    private fun show() {
        h = UiHarness("Local" to local)
        compose.setContent { CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides menu) { TalariaTheme { TalariaRoot(h.graph) } } }
    }
    private fun openChat(reply: String) { until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { has(reply) }; settle() }

    private fun menu(): List<Any> { until { menu.shown != null }; return compose.runOnUiThread { menu.shown!!.data().components.filterIsInstance<TextContextMenuItem>().map { it.key } } }
    private fun choose(key: Any) { menu(); compose.runOnUiThread { menu.choose(key) }; settle() }
    /** The whole reply selected: a long press picks a word of it (here the reply is one word, and Select all isn't offered then). */
    private fun selectReply(reply: String) { compose.onNodeWithText(reply).performTouchInput { longClick() }; settle(); if (TextContextMenuKeys.SelectAllKey in menu()) choose(TextContextMenuKeys.SelectAllKey) }

    @Test fun theMenuAddsShowInResultsAfterAskWhenTheTaskRanSteps() {
        chat("87%"); show(); openChat("87%")
        compose.onNodeWithText("87%").performTouchInput { longClick() }; settle()
        // The items there were stay as they were, in front (Select all only when not all is selected already); this one is last.
        val items = menu()
        assertEquals(ResultsItem, items.last())
        assertEquals(listOf(TextContextMenuKeys.CopyKey, TextContextMenuKeys.SelectAllKey, AskItem, app.talaria.ui.chat.PinItem).filter { it in items }, items.dropLast(1))
        assertTrue(items.toString(), TextContextMenuKeys.CopyKey in items && AskItem in items)
        val label = compose.runOnUiThread { menu.shown!!.data().components.filterIsInstance<TextContextMenuItem>().single { it.key == ResultsItem }.label }
        assertEquals("Find in steps", label)
    }

    @Test fun showsThatTasksMatchingLinesWithTheirStepAndOpensTheStep() {
        chat("87%"); show(); openChat("87%")
        selectReply("87%"); choose(ResultsItem)
        until { has("Matching results") }
        assertTrue("the matching line", has("/dev/sda1 100G 87G 13G 87% /"))
        assertTrue("a line of context either side", has("Filesystem Size Used Avail") && has("tmpfs 2.0G"))
        assertTrue("the step that printed it", has("df -h"))
        assertFalse("never another task's results", has("old disk was 87% too"))
        assertFalse("nothing is called proof", has("proof") || has("Proof") || has("confirm"))
        assertEquals("the selection menu went, as after Copy", null, menu.shown)
        compose.onNodeWithText("df -h", substring = true).performClick(); settle()
        until { hasTag("stepOutput") }
    }

    /** READ-14: "Show all" keeps the words and stands on the line; closing it goes back to the matches. */
    @Test fun showAllStandsOnTheLineWithTheWords() {
        chat("87%", (1..3_000).joinToString("\n") { if (it == 2_900) "disk 87% full" else "line $it" }); show(); openChat("87%")
        selectReply("87%"); choose(ResultsItem); until { has("disk 87% full") && has("Line 2900") }
        compose.onNodeWithText("df -h", substring = true).performClick(); settle()
        until { hasTag("stepOutput") && has("disk 87% full") } // that line is on the screen, far from the start
        assertEquals("87%", compose.onNode(hasTestTag("outputFind")).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text)
        until { has("1 of 1.") }
        compose.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }; settle()
        until { has("Matching results") && !hasTag("stepOutput") }
    }

    @Test fun noMatchSaysSo() {
        chat("99%"); show(); openChat("99%")
        selectReply("99%"); choose(ResultsItem)
        until { has("Matching results") }
        assertTrue(has("No matching lines in this reply's steps."))
        assertFalse("its results are all here: no cut-short note", has("cut short"))
    }

    @Test fun aResultCutShortOnThePhoneIsSaid() {
        // Only the phone's copy (its first 2,000 characters) is there when the agent can't be read: the 87% line is past it.
        chat("87%", "w".repeat(9_000) + "\n" + df); show(); openChat("87%")
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { has("Web server") }
        local.messagesFail = true
        openChat("87%")
        selectReply("87%"); choose(ResultsItem)
        until { has("Matching results") }
        assertTrue(has("No matching lines in this reply's steps."))
        assertTrue(has("The result of this reply's step is cut short on this phone, so a matching line may be missing."))
    }

    /** Second review: the call is in the history but its result row isn't (stopped, or not written yet): not "no matching lines" alone. */
    @Test fun aCallWithNoResultIsSaid() {
        chat("87%", dfOutput = null); show(); openChat("87%")
        selectReply("87%"); choose(ResultsItem)
        until { has("Matching results") }
        assertTrue(has("No matching lines in this reply's steps."))
        assertTrue(has("The result of this reply's step isn't on this phone (the history has no result for it), so a matching line may be missing."))
    }

    /** Round 1: a paragraph of 300 characters chosen, inside a step line of 1,000: shown and marked, no crash. */
    @Test fun aLongSelectionInALongerLineShows() {
        val sel = (1..30).joinToString(" ") { "word$it" }.let { it + " " + "x".repeat(300 - it.length - 1) }
        chat(sel, "q".repeat(400) + sel + "z".repeat(300)); show(); openChat(sel.take(20))
        selectReply(sel); choose(ResultsItem)
        until { has("Matching results") }
        until { hasTag("matchLine") }
        assertTrue("the line's part with all the words, cut either side", has("…$sel…"))
    }

    /** Round 1: words over two paragraphs are never in one line: the panel asks for words from one line, not "no matching lines". */
    @Test fun wordsOverTwoLinesAskForOneLine() {
        chat("87%\n\nof the disk"); show(); openChat("of the disk")
        compose.onNodeWithText("87%").performTouchInput { longClick() }; settle()
        choose(TextContextMenuKeys.SelectAllKey); choose(ResultsItem)
        until { has("Matching results") }
        assertTrue(has("Choose words from one line to look for them."))
        assertFalse(has("No matching lines"))
    }
}
