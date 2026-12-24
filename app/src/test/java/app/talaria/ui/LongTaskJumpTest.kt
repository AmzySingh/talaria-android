package app.talaria.ui

import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.talaria.fake.FakeHermes
import app.talaria.run.RunPhase
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h900dp-mdpi", application = TestApp::class)
class LongTaskJumpTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val fake = FakeHermes()
    private lateinit var harness: UiHarness
    @After fun close() = fake.close()
    private fun tag(t: String) = compose.onAllNodesWithTag(t, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun open(still: Boolean = false) {
        Settings.Global.putFloat(ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, if (still) 0f else 1f)
        val s = fake.newSession("Backups")
        with(fake) { repeat(10) { i ->
            s.addMessage(msg("user", "Backup question $i"))
            s.addMessage(msg("assistant", "Backup answer $i. " + "More words for a long conversation. ".repeat(10)))
        } }
        val h = UiHarness("Local" to fake)
        harness = h
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { has("Backups") }; idle()
        compose.onNodeWithText("Backups").performClick()
        until { tag("composer") && has("Backup answer 9.") }; idle()
    }
    private fun start(): FakeHermes.Run {
        compose.onNodeWithTag("composer").performTextInput("Check again")
        compose.onNodeWithTag("send").performClick()
        until { fake.runs.isNotEmpty() && tag("liveLine") }
        // The fake has the run before the app has its answer: what comes next goes to a run the app follows.
        until { harness.graph.runs.trackers.value.lastOrNull()?.state?.value?.let { it.runId != null && it.phase == RunPhase.Running } == true }; idle()
        return fake.latestRun()
    }
    private fun away() {
        compose.onNodeWithTag("conversation").performScrollToIndex(3); idle()
    }
    private fun jumpWords(words: String) = compose.onNode(hasTestTag("jumpLatest") and hasText(words))
    @Test fun workingStatusOnlyWhenScrolledUpAndJumpStillWorksAtTwiceText() {
        open(); start()
        compose.onNodeWithTag("jumpLatest").assertDoesNotExist()
        away()
        jumpWords("Working…").assertExists().assertHeightIsAtLeast(48.dp)
        for (words in listOf("Working…", "Jump to latest")) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNode(hasText(words) and hasAnyAncestor(hasTestTag("jumpLatest")), useUnmergedTree = true)
                .assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertFalse("$words fits at 320 dp and twice text: size=${layouts.single().size}, paragraph=${layouts.single().multiParagraph.width}, width overflow=${layouts.single().didOverflowWidth}, height overflow=${layouts.single().didOverflowHeight}", layouts.single().hasVisualOverflow)
        }
        compose.onNodeWithTag("jumpLatest").performClick(); idle()
        compose.onNodeWithTag("jumpLatest").assertDoesNotExist()
    }
    @Test fun approvalAndQuestionHavePriorityOverJump() {
        open(); val run = start(); away()
        run.approval("a1", "backup", "Check it", timeoutS = 300)
        until { tag("approvalCard") }; idle()
        compose.onNodeWithTag("jumpLatest").assertDoesNotExist()
        run.settle("a1"); until { !tag("approvalCard") }; idle()
        jumpWords("Working…").assertExists()
        run.clarify("q1", "Which disk?", listOf("Blue", "Red"))
        until { tag("questionCard") }; idle()
        compose.onNodeWithTag("jumpLatest").assertDoesNotExist()
    }
    @Test fun findHasPriorityOverJump() {
        open(); start(); away()
        compose.onNodeWithContentDescription("Chat options").performClick(); idle()
        compose.onNodeWithText("Find in chat").performClick(); until { tag("findText") }; idle()
        compose.onNodeWithTag("jumpLatest").assertDoesNotExist()
        compose.onNodeWithTag("findClose").performClick(); idle()
        jumpWords("Working…").assertExists()
    }
    @Test fun reconnectingMovesIntoJumpSoThereIsOnlyOneConnectionNotice() {
        open(); start(); away()
        fake.close()
        until { has("Reconnecting…") }; idle()
        compose.onNodeWithTag("connPill", useUnmergedTree = true).assertDoesNotExist()
        jumpWords("Reconnecting…").assertExists()
    }
    @Test fun jumpWorksWithoutAnimations() {
        open(still = true); start(); away()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("jumpLatest").performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(64)
        compose.onNodeWithTag("jumpLatest").assertDoesNotExist()
        compose.mainClock.autoAdvance = true
    }
    @Test fun aFailedTaskStaysMarkedAfterItsLiveTurnMergesIntoHistory() {
        open(); val run = start()
        val tracker = harness.graph.runs.trackers.value.last()
        run.finish(status = "failed", error = "Invalid input", output = "A partial result.")
        until { tracker.state.value.synced }; idle()
        compose.onNodeWithContentDescription("Chat options").performClick(); idle()
        compose.onNodeWithText("Outline").performClick(); until { tag("outline") }; idle()
        compose.onNode(hasTestTag("outlineQuestion") and hasText("Check again") and hasText("Failure")).assertExists()
    }
    @Test fun finishedChatHasOnlyTheJumpLabel() {
        open(); away()
        compose.onNodeWithTag("jumpLatest").assertExists().assertTextContains("Jump to latest")
        compose.onNodeWithTag("jumpLatest").assertTextEquals("Jump to latest")
    }
}
