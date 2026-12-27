package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import app.talaria.fake.FakeHermes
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

/** #110 (15): Find can look in what a compaction summarised, in the whole-chat sheet, a page at a time when asked. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class SummarisedFindTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    /** In the whole-chat sheet, not in the chat behind it. */
    private fun inWhole(text: String) = compose.onAllNodes(androidx.compose.ui.test.hasText(text, substring = true) and androidx.compose.ui.test.hasAnyAncestor(hasTestTag("wholeChat")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun counted() = compose.onNodeWithTag("wholeFindWords", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
    private fun wholePages() = local.requests.count { it.query["include_compacted"] != null && it.query["limit"] == "30" }

    private fun openChat(title: String, last: String) {
        val h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has(title) }
        compose.onNodeWithText(title).performClick(); until { has(last) }
    }
    private fun find(words: String) {
        compose.typeInFind(words)
    }

    @Test fun findOpensTheSummarisedPartWithTheWordsMarked() {
        val s = local.newSession("Long chat")
        with(local) {
            s.addMessage(msg("user", "The very first question")); s.addMessage(msg("assistant", "The very first answer"))
            s.addMessage(msg("user", "And now?")); s.addMessage(msg("assistant", "Now this."))
            repeat(2) { s.compacted.add(s.messages.removeAt(0)) }
        }
        openChat("Long chat", "Now this."); until { hasTag("showCompacted") }
        find("first"); until { hasTag("foundSummarised") }
        assertTrue(has("No match"))
        compose.onNodeWithTag("foundSummarised").performClick()
        until { hasTag("wholeChat") && inWhole("The very first answer") }
        compose.onNodeWithTag("wholeFindText").assertTextEquals("first")
        assertFalse("only what matches", inWhole("Now this."))
        assertTrue(counted(), counted().startsWith("2 matches"))
        val marked = compose.onAllNodes(hasTestTag("wholeChat"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() &&
            compose.onAllNodes(androidx.compose.ui.test.hasText("very first", substring = true), useUnmergedTree = true).fetchSemanticsNodes().any { n ->
                n.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.spanStyles.any { it.item.background != androidx.compose.ui.graphics.Color.Unspecified && t.text.substring(it.start, it.end).equals("first", ignoreCase = true) } } == true
            }
        assertTrue("the words are marked", marked)
    }

    @Test fun olderSummarisedMessagesAreSearchedOnlyWhenAsked() {
        val s = local.newSession("Very long chat")
        with(local) {
            (1..40).forEach { s.addMessage(msg(if (it % 2 == 1) "user" else "assistant", if (it == 1) "the needle is here" else "old message $it")) }
            s.addMessage(msg("user", "Latest question")); s.addMessage(msg("assistant", "Latest answer."))
            repeat(40) { s.compacted.add(s.messages.removeAt(0)) }
        }
        openChat("Very long chat", "Latest answer."); until { hasTag("showCompacted") }
        find("needle"); until { hasTag("foundSummarised") }
        compose.onNodeWithTag("foundSummarised").performClick()
        until { hasTag("wholeFindOlder") }
        Thread.sleep(300); until { true }
        assertEquals("one page, no more until asked", 1, wholePages())
        assertTrue(counted(), counted().startsWith("No match"))
        compose.onNodeWithTag("wholeFindOlder").performClick()
        until { inWhole("the needle is here") }
        assertEquals(2, wholePages())
        assertFalse("the start was reached", hasTag("wholeFindOlder"))
    }

    @Test fun nothingSummarisedOffersNothing() {
        val s = local.newSession("Short chat")
        with(local) { s.addMessage(msg("user", "Hi")); s.addMessage(msg("assistant", "Hello.")) }
        openChat("Short chat", "Hello.")
        Thread.sleep(500); until { true }
        find("zebra"); Thread.sleep(300); until { true }
        assertFalse(hasTag("foundSummarised"))
    }

    private fun longChat(): FakeHermes.Session = local.newSession("Very long chat").also { s ->
        with(local) {
            (1..40).forEach { s.addMessage(msg(if (it % 2 == 1) "user" else "assistant", if (it == 1) "the needle is here" else "old message $it")) }
            s.addMessage(msg("user", "Latest question")); s.addMessage(msg("assistant", "Latest answer."))
            repeat(40) { s.compacted.add(s.messages.removeAt(0)) }
        }
    }

    /** Review: the first page couldn't be read: that is said, not "no match in 0 messages". */
    @Test fun aPageThatCouldntBeReadIsSaid() {
        longChat()
        openChat("Very long chat", "Latest answer."); until { hasTag("showCompacted") }
        find("needle"); until { hasTag("foundSummarised") }
        local.messagesFail = true
        compose.onNodeWithTag("foundSummarised").performClick()
        until { has("Couldn't load these messages") }
        assertEquals("the retry line is read out as a button", androidx.compose.ui.semantics.Role.Button, compose.onNodeWithText("Couldn't load these messages", substring = true).fetchSemanticsNode().config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Role) { null })
        assertFalse(hasTag("wholeFindWords"))
    }

    /** Review: the search emptied, older pages still wait to be asked for. */
    @Test fun anEmptiedSearchFetchesNothingByItself() {
        longChat()
        openChat("Very long chat", "Latest answer."); until { hasTag("showCompacted") }
        find("needle"); until { hasTag("foundSummarised") }
        compose.onNodeWithTag("foundSummarised").performClick(); until { hasTag("wholeFindOlder") }
        compose.onNodeWithTag("wholeFindText").performTextClearance()
        Thread.sleep(500); until { true }
        assertEquals(1, wholePages())
        assertTrue(hasTag("wholeFindOlder"))
    }

    /** As in Find itself. */
    @Test fun theSearchHasItsCross() {
        longChat()
        openChat("Very long chat", "Latest answer."); until { hasTag("showCompacted") }
        find("needle"); until { hasTag("foundSummarised") }
        compose.onNodeWithTag("foundSummarised").performClick(); until { hasTag("wholeFindOlder") }
        compose.onNodeWithTag("clearWholeFind").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.waitForIdle()
        compose.onNodeWithTag("wholeFindText").assertTextEquals(""); assertFalse(hasTag("clearWholeFind"))
    }
}
