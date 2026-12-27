package app.talaria.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.talaria.chat.ChatModel
import app.talaria.fake.FakeHermes
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import app.talaria.ui.chat.*
import app.talaria.ui.common.Toaster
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
@Config(sdk = [34], qualifiers = "w320dp-h568dp-mdpi", application = TestApp::class)
class FindControlsTest {
    @get:Rule val compose = createComposeRule()
    private val fake = FakeHermes()
    @After fun close() = fake.close()

    private fun target(tag: String) {
        val n = compose.onNodeWithTag(tag).fetchSemanticsNode()
        assertTrue("$tag width", n.size.width >= 48)
        assertTrue("$tag height", n.size.height >= 48)
        assertEquals("$tag role", Role.Button, n.config[SemanticsProperties.Role])
        assertTrue("$tag label", n.config[SemanticsProperties.ContentDescription].first().isNotBlank())
        assertEquals("$tag not clipped", n.size.width.toFloat(), n.boundsInRoot.width, 1f)
    }

    private fun find(scale: Float) {
        val h = UiHarness("Local" to fake)
        val model = ChatModel(h.graph, h.scope, Toaster(), "agent-0", null)
        val find = FindState().also { it.open = true }
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, scale)) { TalariaTheme {
                val list = rememberLazyListState()
                Column {
                    FindBar(find, if (find.text.isBlank()) emptyList() else listOf(FindSpot("new", 0, 0f), FindSpot("old", 1, 0f)), list, model, 4)
                    LazyColumn(state = list) { items(2) { Text("Matching turn $it") } }
                }
            } }
        }
        compose.onNodeWithTag("clearFind").assertDoesNotExist()
        compose.onNodeWithTag("findText").performTextInput("turn")
        compose.waitForIdle()
        for (tag in listOf("findNext", "findPrevious", "findClose", "clearFind")) target(tag)
        compose.onNode(hasTestTag("chevronUp") and hasAnyAncestor(hasTestTag("findNext")), useUnmergedTree = true).assertExists()
        compose.onNode(hasTestTag("chevronDown") and hasAnyAncestor(hasTestTag("findPrevious")), useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("findWords").assertTextEquals("1 of 2 in all 4 messages.")
        compose.onNodeWithTag("findNext").performClick()
        compose.onNodeWithTag("findWords").assertTextEquals("2 of 2 in all 4 messages.")
        compose.onNodeWithTag("findPrevious").performClick()
        compose.onNodeWithTag("findWords").assertTextEquals("1 of 2 in all 4 messages.")
        compose.onNodeWithTag("clearFind").performClick()
        compose.onNodeWithTag("findText").assertTextEquals("")
        compose.onNodeWithTag("clearFind").assertDoesNotExist()
        compose.onNodeWithTag("findWords").assertDoesNotExist()
        assertTrue("Clearing leaves Find open", find.open)
    }

    @Test fun findClearsAndNavigatesAtOneAndAHalfText() = find(1.5f)
    @Test fun findClearsAndNavigatesAtTwiceText() = find(2f)

    /** Find's bar over these matches, newest first. */
    private fun matching(vararg first: String): androidx.compose.runtime.snapshots.SnapshotStateList<String> {
        val h = UiHarness("Local" to fake); val model = ChatModel(h.graph, h.scope, Toaster(), "agent-0", null)
        val find = FindState().also { it.open = true; it.text = "turn" }; val keys = androidx.compose.runtime.mutableStateListOf(*first)
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f)) { TalariaTheme {
            val list = rememberLazyListState()
            Column { FindBar(find, keys.mapIndexed { i, k -> FindSpot(k, i, 0f) }, list, model, 6); LazyColumn(state = list) { items(4) { Text("Matching turn $it") } } }
        } } }
        return keys
    }
    private fun says(words: String) = compose.onNodeWithTag("findWords").assertTextEquals("$words in all 6 messages.")
    private fun next() = compose.onNodeWithTag("findNext").performClick()

    /** What was shown doesn't match any more: no other match was gone to, so none is skipped. */
    @Test fun aMatchThatIsGoneDoesNotMakeNextSkipOne() {
        val keys = matching("turn-c", "turn-b", "turn-a"); says("1 of 3")
        compose.runOnUiThread { keys.removeAt(0) }; compose.waitForIdle(); next(); says("1 of 2")
        next(); says("2 of 2")
    }
    /** A new task's words are not the turn that got another name, though they stand where that stood. */
    @Test fun aNewTaskIsNotTheMatchThatWasShown() {
        val keys = matching("live-task", "turn-a"); says("1 of 2")
        compose.runOnUiThread { keys[0] = "turn-task"; keys.add(0, "live-new") }; compose.waitForIdle(); next(); says("1 of 3")
        next(); says("2 of 3")
    }

    /** A turn half loaded is named after its oldest row until its question is there, a live one after its task: under its new name it is still the match shown. */
    @Test fun theMatchShownStaysItWhenItsTurnGetsAnotherName() {
        val keys = matching("live-task", "turn-a-row")
        says("1 of 2"); compose.onNodeWithTag("findNext").performClick(); says("2 of 2")
        compose.runOnUiThread { keys[1] = "turn-question"; keys += "turn-older" }; compose.waitForIdle()
        says("2 of 3"); compose.onNodeWithTag("findNext").performClick(); says("3 of 3")
        compose.onNodeWithTag("findPrevious").performClick(); compose.onNodeWithTag("findPrevious").performClick(); says("1 of 3")
        compose.runOnUiThread { keys[0] = "turn-task" }; compose.waitForIdle()
        says("1 of 3"); compose.onNodeWithTag("findNext").performClick(); says("2 of 3")
    }

    // ---- the second jump to the chosen match, once the keyboard has gone (the clock is held) ----

    private val rows = androidx.compose.runtime.mutableStateListOf("newest", "chosen", "older", "oldest")
    private lateinit var list: androidx.compose.foundation.lazy.LazyListState
    private lateinit var model: ChatModel
    private var placed = 0
    private fun keyboard(bottom: Int) {
        val view = (compose.onRoot().fetchSemanticsNode().root as androidx.compose.ui.platform.ViewRootForTest).view
        compose.runOnUiThread { androidx.core.view.ViewCompat.dispatchApplyWindowInsets(view, androidx.core.view.WindowInsetsCompat.Builder().setInsets(androidx.core.view.WindowInsetsCompat.Type.ime(), androidx.core.graphics.Insets.of(0, 0, 0, bottom))
            .setVisible(androidx.core.view.WindowInsetsCompat.Type.ime(), bottom > 0).build()) }
        frames(3)
    }
    private fun frames(n: Int) = repeat(n) { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); org.robolectric.shadows.ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame() }
    private fun atTheChosenOne() {
        val h = UiHarness("Local" to fake); model = ChatModel(h.graph, h.scope, Toaster(), "agent-0", null); val find = FindState()
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f)) { TalariaTheme {
            list = rememberLazyListState(); androidx.compose.foundation.layout.WindowInsets.ime // from the first frame, as the chat does
            Column {
                if (find.open) FindBar(find, rows.mapIndexedNotNull { i, r -> if (r == "chosen" || r == "oldest") FindSpot(r, i, 0f) else null }, list, model, 4) { placed++ }
                LazyColumn(state = list, reverseLayout = true) { items(rows.size, key = { rows[it] }) { Text(rows[it], androidx.compose.ui.Modifier.height(700.dp)) } }
            }
        } } }
        compose.waitForIdle(); compose.mainClock.autoAdvance = false; keyboard(250)
        compose.runOnUiThread { find.show("turn", "chosen") }; frames(8); assertEquals("chosen", shown()); assertEquals("once, while the keyboard is there", 1, placed)
    }
    private fun shown() = rows[list.firstVisibleItemIndex]
    @Test fun onceMoreWhenTheKeyboardHasGone() { atTheChosenOne(); keyboard(0); frames(8); assertEquals(2, placed); assertEquals("chosen", shown()) }
    @Test fun aRowThatCameMeanwhileIsCounted() { atTheChosenOne(); compose.runOnUiThread { rows.add(0, "just came") }; frames(4); keyboard(0); frames(8); assertEquals(2, placed); assertEquals("chosen", shown()) }
    @Test fun aChosenOneThatHasGoneIsNotJumpedTo() { atTheChosenOne(); compose.runOnUiThread { rows.remove("chosen") }; frames(4); keyboard(0); frames(8); assertEquals(1, placed) }
    @Test fun notIfTheReaderHasMovedOn() { atTheChosenOne(); compose.runOnUiThread { model.readerMoved(); list.requestScrollToItem(2) }; frames(4); keyboard(0); frames(8); assertEquals(1, placed); assertEquals("older", shown()) }

    private fun output(scale: Float) {
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, scale)) { TalariaTheme {
                StepOutputSheet(LogItem.Tool("1", "terminal", "ls", StepStatus.Ok), "needle and needle", 900_000, "Local", {}, {})
            } }
        }
        compose.onNodeWithTag("clearOutputFind").assertDoesNotExist()
        compose.onNodeWithTag("outputFind").performTextInput("needle")
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("outputWords").fetchSemanticsNodes().isNotEmpty() }
        for (tag in listOf("outputNext", "outputPrevious", "clearOutputFind")) target(tag)
        compose.onNode(hasTestTag("chevronDown") and hasAnyAncestor(hasTestTag("outputNext")), useUnmergedTree = true).assertExists()
        compose.onNode(hasTestTag("chevronUp") and hasAnyAncestor(hasTestTag("outputPrevious")), useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("shortened").assertTextContains("Shortened", substring = true)
        compose.onNodeWithTag("outputWords").assertTextEquals("1 of 2 in the part that's shown.")
        compose.onNodeWithTag("outputNext").performClick()
        compose.onNodeWithTag("outputWords").assertTextEquals("2 of 2 in the part that's shown.")
        compose.onNodeWithTag("outputPrevious").performClick()
        compose.onNodeWithTag("outputWords").assertTextEquals("1 of 2 in the part that's shown.")
        compose.onNodeWithTag("clearOutputFind").performClick()
        compose.onNodeWithTag("outputFind").assertTextEquals("")
        compose.onNodeWithTag("clearOutputFind").assertDoesNotExist()
        compose.onNodeWithTag("outputWords").assertDoesNotExist()
    }

    @Test fun outputClearsAndNavigatesAtOneAndAHalfText() = output(1.5f)
    @Test fun outputClearsAndNavigatesAtTwiceText() = output(2f)
}
