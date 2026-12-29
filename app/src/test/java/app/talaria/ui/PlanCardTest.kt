package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.talaria.history.Plan
import app.talaria.ui.chat.PlanCard
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.robolectric.annotation.Config

/** The plan card: its summary fits at twice the text, and its chevron and TalkBack state follow it opening and closing. */
@Config(qualifiers = "w320dp-h900dp-mdpi")
class PlanCardTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    @Test fun chevronAndTalkBackStateFollowThePlanAtTwiceText() {
        val plan = Plan(listOf(Plan.Item("Read the logs", "completed", false), Plan.Item("Check the backup again", "pending", false)), 1, 2)
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) { TalariaTheme { PlanCard(plan, stopped = true) } } }
        val card = compose.onNodeWithTag("plan")
        card.assertHeightIsAtLeast(48.dp).assertHasClickAction()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        val words = "Plan · 1 of 2 done when it stopped"
        card.assertTextContains(words)
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(words, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertFalse("the summary wraps at 320 dp and twice text", layouts.single().hasVisualOverflow)
        compose.onNodeWithTag("planChevronDown", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("planChevronUp", useUnmergedTree = true).assertDoesNotExist()
        assertEquals("Show the plan", card.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        card.performClick()
        card.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        compose.onNodeWithTag("planChevronUp", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("planChevronDown", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Check the backup again", useUnmergedTree = true).assertIsDisplayed()
        assertEquals("Hide the plan", card.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        card.performClick()
        card.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        compose.onNodeWithTag("planChevronDown", useUnmergedTree = true).assertIsDisplayed()
    }
}
