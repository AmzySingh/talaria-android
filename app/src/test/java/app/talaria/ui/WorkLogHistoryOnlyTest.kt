package app.talaria.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 1.11.0 (#117), owner's decision: steps fold only in a chat's saved history, where each step has its file's whole path.
 * The live log stays exactly as it was: real Hermes names a live read by its file name alone, so it can't fold reliably.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class WorkLogHistoryOnlyTest : UiTest() {
    @get:Rule override val compose = createAndroidComposeRule<ComponentActivity>()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    private fun step(label: String) = compose.onAllNodes(hasContentDescription("Read $label, done", substring = true)).fetchSemanticsNodes().size

    private fun open(title: String) {
        val h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has(title) }; compose.onNodeWithText(title).performClick(); until { hasTag("composer") }
    }

    /** Even when every live step carries a whole path in one folder, the live log shows each one, as before. */
    @Test fun aLiveRunsReadsInOneFolderDoNotFold() {
        local.newSession("Live reads")
        var run: FakeHermes.Run? = null
        local.onRunStarted = { run = it }
        open("Live reads")
        compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick()
        until { run != null && hasTag("logHeader") }
        (1..4).forEach { run!!.toolStart("c$it", "read_file", "/srv/a/$it.kt"); run!!.toolDone("c$it", "read_file", duration = 0.3) }
        until { has("4 steps") }
        compose.onNodeWithTag("logHeader").performClick(); until { step("/srv/a/1.kt") == 1 }
        assertFalse("no fold while it works", hasTag("foldHeader"))
        assertEquals(listOf(1, 1, 1, 1), (1..4).map { step("/srv/a/$it.kt") })
    }

    /** The same steps in a chat opened again (its saved history) fold under their folder. */
    @Test fun theSameReadsInAReopenedChatFold() {
        with(local) {
            val s = newSession("Saved reads")
            s.addMessage(msg("user", "read them"))
            (1..4).forEach { s.addMessage(toolCallMsg("c$it", "read_file", "{\"path\": \"/srv/a/$it.kt\"}")); s.addMessage(toolResultMsg("c$it", "read_file", "fun f$it() {}")) }
            s.addMessage(msg("assistant", "Read them."))
        }
        open("Saved reads")
        until { hasTag("logHeader") }
        compose.onNodeWithTag("logHeader").performClick(); until { hasTag("foldHeader") }
        assertEquals("folded away", 0, step("/srv/a/1.kt"))
        compose.onNodeWithTag("foldHeader").performClick(); until { step("/srv/a/1.kt") == 1 }
    }
}
