package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertFalse
import org.junit.Test

class ModelSearchTest : UiTest() {
    /** The models' search box (many models) empties with one tap. */
    @Test fun theModelSearchClearsWithOneTap() {
        local.modelLists = listOf((1..20).map { "openrouter/model-$it" })
        local.newSession("Disk space on ci-1"); h = UiHarness("Local" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { has("Disk space on ci-1") }
        compose.onNodeWithText("Disk space on ci-1").performClick(); until { canReach("picker") }
        compose.onNodeWithTag("picker").performClick(); until { canReach("modelSearch") }
        assertFalse(canReach("clearModelSearch"))
        compose.onNodeWithTag("modelSearch").performTextInput("model-7"); until { canReach("clearModelSearch") && !has("model-12") }
        compose.onNodeWithTag("clearModelSearch").performSemanticsAction(SemanticsActions.OnClick)
        until { !canReach("clearModelSearch") && has("model-12") }
    }
}
