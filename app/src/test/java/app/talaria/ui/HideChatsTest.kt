package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.talaria.run.ModelChoice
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
import org.robolectric.shadows.ShadowLooper

/** #110 (16): on a tablet the list beside a chat can be hidden, and the chat stays exactly as it was. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w1100dp-h800dp-land-night-xhdpi", application = TestApp::class)
class HideChatsTest {
    @get:Rule val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    private fun has(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun until(ms: Long = 8000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private lateinit var h: UiHarness

    private fun show(): FakeHermes.Session {
        val web = with(local) { newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Hello from the web server.")) } }
        h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }
        compose.onNodeWithText("Web server").performClick(); until { has("Hello from the web server.") && hasTag("composer") }
        return web
    }

    @Test fun hidingTheListKeepsTheChatAsItWas() {
        show()
        val loads = local.requests.count { "/messages" in it.path }
        compose.onNodeWithTag("composer").performTextInput("half typed")
        val width = compose.onNodeWithTag("composer", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.width
        compose.onNodeWithContentDescription("Hide chats").performClick(); until { !hasTag("listPane") }
        compose.onNodeWithTag("composer").assertTextEquals("half typed")
        assertTrue("the chat has the room", compose.onNodeWithTag("composer", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.width > width)
        compose.onNodeWithContentDescription("Show chats").performClick(); until { hasTag("listPane") }
        compose.onNodeWithTag("composer").assertTextEquals("half typed")
        assertEquals("not loaded again", loads, local.requests.count { "/messages" in it.path })
    }

    @Test fun theButtonIsBigEnoughAndSaysWhatItDoes() {
        show()
        val b = compose.onNodeWithContentDescription("Hide chats").fetchSemanticsNode()
        assertTrue(b.boundsInRoot.height >= 48 * 2f && b.boundsInRoot.width >= 48 * 2f)
        assertTrue(SemanticsProperties.Role in b.config)
    }

    /** With the list hidden, a task in another chat is still in sight: the bar of tasks shows above the chat. */
    @Test fun aTaskElsewhereStaysInSight() {
        show()
        val other = local.newSession("Disk space")
        compose.runOnUiThread { h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[0], other.id, "check the disks", ModelChoice(null, null, null))) }
        until { hasTag("needsYouList") || has("Working") } // the bar, until its row is there (#193)
        assertFalse("the list shows it already", hasTag("needsYou"))
        compose.onNodeWithContentDescription("Hide chats").performClick(); until { !hasTag("listPane") }
        until { hasTag("needsYou") && has("1 working") }
    }

    /** Nothing open: the list shows, hidden or not. */
    @Test fun backToNothingShowsTheList() {
        show()
        compose.onNodeWithContentDescription("Hide chats").performClick(); until { !hasTag("listPane") }
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("listPane") && hasTag("chatPlaceholder") }
    }

    @Test @Config(qualifiers = "w390dp-h844dp-night-xhdpi") fun aPhoneHasNoSuchButton() {
        show()
        assertFalse(compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Hide chats")).fetchSemanticsNodes().isNotEmpty())
    }
}
