package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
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

/** 1.12.3 (EYES-2): "Get more from Talaria", from App settings. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class GetMoreTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes(); private val cloud = FakeHermes()
    @After fun tearDown() { local.close(); cloud.close() }
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun fromSettings(vararg agents: Pair<String, FakeHermes>) {
        val h = UiHarness(*agents); compose.setContent { TalariaTheme { TalariaRoot(h.graph, nav = Navigator(Screen.List).also { it.push(Screen.Settings) }) } }
        until { hasTag("getMore") }; compose.onNodeWithTag("getMore").performScrollTo().assertHeightIsAtLeast(48.dp).performClick(); until { hasTag("getMorePage") }
    }
    @Test fun oneRowInSettingsOpensThePage() {
        fromSettings("Local" to local, "Cloud" to cloud)
        for (w in listOf("ON YOUR PHONE", "IN A CHAT", "IN THE LIST", "Home-screen widget", "Tile: tasks that need you", "Tile: quick note", "Pinch the conversation to see its outline",
            "Hold some words in a reply to ask about them, save them or see where they came from", "Swipe a chat left to archive or delete it", "Hold a chat to rename, pin or mark it unread", "Slide up from New chat to pick the agent")) assertTrue(w, has(w))
        for (t in listOf("addWidget", "addTile-Tasks", "addTile-Note")) compose.onNodeWithTag(t).assertHeightIsAtLeast(48.dp).fetchSemanticsNode().let { assertTrue("says which", it.config[SemanticsProperties.ContentDescription].single().startsWith("Add ")) }
        compose.onNodeWithContentDescription("Back").performClick(); until { hasTag("getMore") }
    }
    @Test fun withOneAgentThereIsNoneToPick() { fromSettings("Local" to local); assertFalse(has("Slide up from New chat")) }
}
