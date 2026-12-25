package app.talaria.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.talaria.history.FileChange
import app.talaria.links.CitedReply
import app.talaria.links.Source
import app.talaria.links.WebAddress
import app.talaria.ui.chat.AnswerFooter
import app.talaria.ui.chat.LocalPin
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** #150: the same controls stay readable on a small phone with the largest text. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h900dp-night-xhdpi", application = TestApp::class, shadows = [NoMagnifier::class])
class ConversationReadabilityTest {
    @get:Rule val compose = mainThreadComposeRule()
    private fun hasTag(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun evidenceComesBeforeDirectActionsAndMorePreservesEverySecondaryAction() {
        var covered = false
        var copied = false; var edited = false; var pinned: String? = null; var reusable = false; var opinion = false; var changed = false
        val cited = CitedReply("Answer", listOf(Source(WebAddress.parse("https://example.com/a")!!, "Example")), emptyList())
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, 2f), LocalPin provides { pinned = it }, app.talaria.ui.common.LocalCovering provides { covered = it }) {
                TalariaTheme { Column(Modifier.fillMaxWidth()) {
                    AnswerFooter("Answer", { copied = true }, { edited = true }, cited = cited,
                        changes = listOf(FileChange("a.kt", FileChange.Kind.Edited, 1, 0, "diff", null)), onChanges = { changed = true },
                        onReusable = { reusable = true }, onSecondOpinion = { opinion = true })
                } }
            }
        }
        for (tag in listOf("sources", "changes")) compose.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
        for (words in listOf("1 file", "+1 −0")) {
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            compose.onNodeWithText(words, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val l = layouts.single() // READ-2: side by side a text may be offered more width than it takes: what counts is that no line passes its box
            assertFalse("$words fits at 2× text: size=${l.size}", l.didOverflowHeight || (0 until l.lineCount).any { l.getLineRight(it) > l.size.width + 1f })
        }
        val evidenceBottom = listOf("sources", "changes").maxOf { compose.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot.bottom }
        for (tag in listOf("copyAnswer", "edit", "answerMore")) {
            val button = compose.onNodeWithTag(tag)
            button.assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            assertTrue("evidence has its own row", button.fetchSemanticsNode().boundsInRoot.top >= evidenceBottom)
        }
        compose.onNodeWithTag("copyAnswer").assertTextContains("Copy").performClick(); assertTrue(copied)
        compose.onNodeWithTag("edit").assertTextContains("Ask again").performClick(); assertTrue(edited)
        compose.onNodeWithTag("changes").performClick(); assertTrue(changed)
        assertFalse(hasTag("share")); assertFalse(hasTag("pin")); assertFalse(hasTag("makeReusable")); assertFalse(hasTag("secondOpinion"))
        fun more() { compose.onNodeWithTag("answerMore").assertTextContains("More").performClick(); compose.mainClock.advanceTimeBy(800) }
        more(); assertTrue("More covers the chat and its Undo", covered)
        for ((tag, label) in listOf("share" to "Share answer", "pin" to "Save answer", "makeReusable" to "Save this question", "secondOpinion" to "Get a second opinion")) {
            compose.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
                .assertContentDescriptionEquals(label).assertTextContains(label)
        }
        compose.onNodeWithTag("pin").performClick(); assertEquals("Answer", pinned); compose.waitForIdle(); assertFalse(covered)
        more(); compose.onNodeWithTag("makeReusable").performClick(); assertTrue(reusable)
        more(); compose.onNodeWithTag("secondOpinion").performClick(); assertTrue(opinion)
        compose.waitForIdle(); assertFalse(covered)
        more(); compose.waitForIdle(); assertTrue(covered)
        compose.runOnUiThread {
            val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog
            assertTrue("the sheet has a Back handler", dialog.onBackPressedDispatcher.hasEnabledCallbacks())
            dialog.onBackPressedDispatcher.onBackPressed()
        }
        // Predictive Back starts on the test dispatcher before its closing animation can advance.
        compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle()
        assertFalse("Back releases the chat and its Undo", covered)
        assertFalse(hasTag("pin"))
    }

    private fun openMore() { compose.onNodeWithTag("answerMore").performClick(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }

    @Test fun moreOpensThisReplysDetails() {
        var opened = 0
        compose.setContent { TalariaTheme { AnswerFooter("Answer", {}, null, onDetails = { opened++ }) } }
        compose.onNodeWithText("Reply details").assertDoesNotExist(); openMore()
        assertEquals("one details target", 1, compose.onAllNodes(hasContentDescription("Reply details", substring = true)).fetchSemanticsNodes().size)
        compose.onNodeWithTag("openDetails").assertHasClickAction().assertHeightIsAtLeast(48.dp).assertContentDescriptionEquals("Reply details").performClick()
        assertEquals(1, opened); compose.waitForIdle(); assertFalse(hasTag("openDetails"))
    }

    @Test fun chatTotalsAreNotShownIfReplyDetailsAreAvailable() {
        compose.setContent { TalariaTheme { AnswerFooter("Answer", {}, null, chatLine = "Chat: Sonnet · 8k tokens in all", onDetails = {}) } }
        openMore()
        compose.onNodeWithText("Chat: Sonnet · 8k tokens in all").assertDoesNotExist()
        compose.onNodeWithContentDescription("Reply details", substring = true).assertHasClickAction()
    }

    @Test fun reopenedChatTotalsWithoutReplyDetailsNeverBecomeAButton() {
        compose.setContent { TalariaTheme { AnswerFooter("Answer", {}, null, chatLine = "Chat: Sonnet · 8k tokens in all") } }
        openMore()
        compose.onNodeWithTag("chatTotals").assertTextEquals("Chat: Sonnet · 8k tokens in all").assertHasNoClickAction()
        compose.onNodeWithContentDescription("Reply details", substring = true).assertDoesNotExist()
    }
}
