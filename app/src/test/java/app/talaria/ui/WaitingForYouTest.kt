package app.talaria.ui

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.talaria.fake.FakeHermes
import app.talaria.run.Conn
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

/** #191 (1.11.5): while an agent waits for the owner, nothing on screen says that it works, and the list says how long is left. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class WaitingForYouTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close() }

    private fun nodes(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size
    private fun started(): Pair<FakeHermes.Session, FakeHermes.Run> {
        val s = local.newSession("Web server"); h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { nodes("row-${s.id}") > 0 }; compose.onNodeWithTag("row-${s.id}").performClick(); until { nodes("composer") > 0 }
        compose.onNodeWithTag("composer").performTextInput("restart nginx"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() && nodes("liveLine") > 0 }
        return s to local.latestRun()
    }
    private fun header() = compose.onNodeWithTag("logHeader").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("") { it.text }
    private fun saysOnlyThatItWaits(whenever: String) {
        assertEquals(whenever, "Waiting for you · 1 step", header()) // no second clock beside the card's
        assertEquals("$whenever: the wings are folded", 0 to 1, nodes("wings") to nodes("wingsFolded"))
        assertEquals("$whenever: once, not in a line of its own too", 0, nodes("liveLine"))
        for (w in listOf("Working", "still working", "keeps working")) assertFalse("$whenever: $w", has(w))
    }

    /** DEC-12, VIS-4 */
    @Test fun aChatThatWaitsNeverSaysItWorksAlsoWithoutAConnection() {
        val (_, run) = started(); run.toolStart("c1", "terminal", "systemctl restart nginx"); until { has("Working · 1 step") }
        run.approval("a1", "systemctl restart nginx", "Restart it.", timeoutS = 300); until { nodes("approvalCard") > 0 && !has("Working ·") }
        saysOnlyThatItWaits("asked")
        local.reachable = false; local.dropAllConnections()
        until { h.graph.runs.states.value.single().conn == Conn.Reconnecting }; until { has("Local was waiting for your answer") }
        saysOnlyThatItWaits("no connection")
        local.reachable = true; until(20_000) { h.graph.runs.states.value.single().conn != Conn.Reconnecting }
        run.settle("a1"); until { has("Working · 1 step") && nodes("wings") > 0 }
        assertEquals("working again", 0, nodes("wingsFolded"))
    }

    /** HOME-5: the row and the sheet say how long is left, as the card counts it; a question has no limit. */
    @Test fun theListAndTheSheetSayHowLongIsLeft() {
        val (s, run) = started(); run.approval("a1", "systemctl restart nginx", "Restart it.", timeoutS = 300); until { nodes("approvalCard") > 0 }
        compose.onNodeWithTag("needsYou").assertDoesNotExist()
        compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Back to chats"))[0].performClick()
        until { nodes("row-${s.id}") > 0 && has("4 min left") }; assertTrue(has("Needs your approval · Restart it."))
        compose.runOnUiThread { h.graph.tasksOpen.value = true }; until { nodes("tasksTitle") > 0 }
        until { compose.onAllNodes(androidx.compose.ui.test.hasText("4 min left")).fetchSemanticsNodes().size == 2 }
        run.settle("a1"); until { !has("min left") }
        run.clarify("q1", "Which one?", listOf("web-1", "web-2")); until { has("Has a question · Which one?") }
        assertFalse(has("min left")); assertFalse(has("up to"))
    }
}
