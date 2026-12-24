package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.talaria.chat.TurnMeta
import app.talaria.history.FileChange
import app.talaria.history.Plan
import app.talaria.history.Turn
import app.talaria.run.*
import app.talaria.ui.chat.Outline
import app.talaria.ui.chat.OutlineView
import app.talaria.ui.theme.TalariaTheme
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
class LongTaskOutlineTest {
    @get:Rule val compose = createComposeRule()
    private fun turn() = Turn("1", "u1", "Fix the backup", log = emptyList(), answer = "Fixed", startedAt = null, endedAt = null)
    private fun tool(status: StepStatus) = LogItem.Tool("t", "terminal", "test", status, output = "error handling documentation")
    private fun show(turns: List<Turn> = emptyList(), live: List<RunUi> = emptyList(), metadata: Map<String, TurnMeta> = emptyMap(), go: (String, Float) -> Unit = { _, _ -> }) {
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) { TalariaTheme {
            OutlineView(Outline.of(turns, live, metadata), null, false, {}, go)
        } } }
    }
    @Test fun recordedChangesPlanAndFailureAreReadableAndBelongToTheirTurn() {
        var went = ""
        show(listOf(turn().copy(
            changes = listOf(FileChange("a.kt", FileChange.Kind.Edited, 1, 0, "diff", null)),
            plan = Plan(listOf(Plan.Item("Test", "pending", false)), 0, 1),
            log = listOf(tool(StepStatus.Fail)),
        ))) { key, _ -> went = key }
        for (words in listOf("Recorded changes", "Plan", "Failed step")) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(words, useUnmergedTree = true).assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertFalse("$words fits at 320 dp and twice text: size=${layouts.single().size}, paragraph=${layouts.single().multiParagraph.width}, width overflow=${layouts.single().didOverflowWidth}, height overflow=${layouts.single().didOverflowHeight}", layouts.single().hasVisualOverflow)
            // Text is present in the merged question button, so TalkBack reads the indicator with its turn.
            compose.onNode(hasTestTag("outlineQuestion") and hasText(words)).assertHasClickAction().assertHeightIsAtLeast(48.dp)
        }
        compose.onNodeWithTag("outlineQuestion").performClick()
        assertEquals("turn-1", went)
    }
    @Test fun plainErrorWordsAndSuccessfulStepsDoNotClaimFailure() {
        show(listOf(turn().copy(answer = "Plan: recorded changes can prevent an error", log = listOf(tool(StepStatus.Ok)))))
        for (words in listOf("Failure", "Failed step", "Plan", "Recorded changes")) compose.onNodeWithText(words, substring = false).assertDoesNotExist()
    }
    @Test fun aSavedFailedTaskNoticeCountsWithoutScanningTheAnswer() {
        show(listOf(turn().copy(notice = "The task could not finish.", log = listOf(tool(StepStatus.Fail)))))
        compose.onNodeWithText("Failure", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Failed step", useUnmergedTree = true).assertDoesNotExist()
    }
    @Test fun aLiveFailedStepHasItsOwnSpokenLabel() {
        show(live = listOf(RunUi("r", "a", "s", userText = "Test", phase = RunPhase.Running, log = listOf(tool(StepStatus.Fail)))))
        compose.onNodeWithText("Failed step", useUnmergedTree = true).assertIsDisplayed()
        compose.onNode(hasTestTag("outlineQuestion") and hasText("Failed step")).assertHasClickAction()
        compose.onNodeWithText("Failure", useUnmergedTree = true).assertDoesNotExist()
    }
    @Test fun missingResultsAndStoppedOrUnfinishedOutcomesDoNotClaimFailure() {
        show(listOf(turn().copy(log = listOf(tool(StepStatus.Fail).copy(noResult = true)), cut = true)),
            listOf(RunUi("cancelled", "a", "s", userText = "Stop", outcome = RunPhase.Cancelled),
                RunUi("unfinished", "a", "s", userText = "Continue", outcome = RunPhase.Failed, error = RunError.Unfinished("max_turns"))))
        noFailureLabels()
    }
    @Test fun aLiveFailedTaskKeepsFailureAsItsSpokenLabel() {
        val failed = RunUi("r", "a", "s", userText = "Before any step", outcome = RunPhase.Failed, error = RunError.Failed("Limit"))
        show(live = listOf(failed, failed.copy(localId = "after", userText = "After a step", log = listOf(tool(StepStatus.Fail)))))
        for (question in listOf("Before any step", "After a step"))
            compose.onNode(hasTestTag("outlineQuestion") and hasText(question) and hasText("Failure")).assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText("Failed step", useUnmergedTree = true).assertDoesNotExist()
    }

    private fun ended(status: String, exitReason: String? = null) = RunReducer.terminal(
        RunUi("r", "a", "s", userText = "Test", phase = RunPhase.Running, log = listOf(tool(StepStatus.Running).copy(output = ""))),
        status, null, null, null, now = 5, exitReason = exitReason,
    )
    private fun noFailureLabels() {
        for (words in listOf("Failure", "Failed step")) compose.onNodeWithText(words, useUnmergedTree = true).assertDoesNotExist()
    }
    @Test fun stopClosingARunningStepIsNotAFailureLiveOrInTheSavedLocalLog() {
        val stopped = ended("cancelled")
        assertEquals(StepStatus.Fail, (stopped.log.single() as LogItem.Tool).status)
        assertEquals("Stopped by you.", (stopped.log.single() as LogItem.Tool).output)
        show(listOf(turn()), listOf(stopped), mapOf("1" to TurnMeta(stopped = true, liveLog = stopped.log)))
        noFailureLabels()
    }
    @Test fun roundLimitClosingARunningStepIsNotAFailureLiveOrInTheSavedLocalLog() {
        val unfinished = ended("failed", "max_iterations_reached(90/90)")
        assertTrue(unfinished.error is RunError.Unfinished)
        assertEquals(StepStatus.Fail, (unfinished.log.single() as LogItem.Tool).status)
        show(listOf(turn()), listOf(unfinished), mapOf("1" to TurnMeta(error = unfinished.error, liveLog = unfinished.log)))
        noFailureLabels()
    }
    @Test fun aRecoveredStepSaysFailedStepAfterSuccessLiveAndInSavedHistory() {
        val done = RunReducer.terminal(RunUi("r", "a", "s", userText = "Test", log = listOf(tool(StepStatus.Fail), tool(StepStatus.Ok).copy(id = "ok"))),
            "completed", "Done", null, null, now = 5)
        show(listOf(turn().copy(log = done.log, endsWithAnswer = true)), listOf(done))
        compose.onNodeWithText("Failure", useUnmergedTree = true).assertDoesNotExist()
        for (question in listOf("Fix the backup", "Test"))
            compose.onNode(hasTestTag("outlineQuestion") and hasText(question) and hasText("Failed step")).assertHasClickAction()
    }
    @Test fun aRecoveredStepSaysFailedStepInTheSavedLocalLog() {
        show(listOf(turn()), metadata = mapOf("1" to TurnMeta(liveLog = listOf(tool(StepStatus.Fail)))))
        compose.onNodeWithText("Failure", useUnmergedTree = true).assertDoesNotExist()
        compose.onNode(hasTestTag("outlineQuestion") and hasText("Failed step")).assertHasClickAction()
    }
    @Test fun aMissingMessageNoticeAloneDoesNotClaimFailure() {
        show(listOf(turn().copy(notice = "The agent didn't keep this message.")))
        noFailureLabels()
    }
    @Test fun aSavedFailedTurnNoteOnAStoppedOrUnfinishedTurnIsNotAFailure() {
        // Hermes saves a "failed turn" note when you stop after the model started (recorded from a real Hermes).
        val note = "The task could not finish."
        show(listOf(turn().copy(notice = note)), metadata = mapOf("1" to TurnMeta(stopped = true)))
        noFailureLabels()
    }
    @Test fun aSavedFailedTurnNoteOnARoundLimitTurnIsNotAFailure() {
        show(listOf(turn().copy(notice = "The task could not finish.")),
            metadata = mapOf("1" to TurnMeta(error = ended("failed", "max_iterations_reached(90/90)").error)))
        noFailureLabels()
    }
}
