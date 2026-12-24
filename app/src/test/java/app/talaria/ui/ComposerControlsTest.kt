package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.talaria.api.Prompt
import app.talaria.chat.ChatModel
import app.talaria.fake.FakeHermes
import app.talaria.history.ReplyQuote
import app.talaria.ui.chat.Composer
import app.talaria.ui.chat.Writing
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h568dp-mdpi", application = TestApp::class)
class ComposerControlsTest {
    @get:Rule val compose = createComposeRule()
    private val fake = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var model: ChatModel
    private var micTarget: Prompt? = null
    private var micCalls = 0
    private var stopped = false
    private var attached = false
    private var writing: Writing? = null
    @After fun close() = fake.close()

    private fun until(test: () -> Boolean) = compose.waitUntil(8_000) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); test() }
    private fun setup(undo: Boolean = false) {
        h = UiHarness("Local" to fake)
        if (undo) h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }
        until { h.graph.agents.value.firstOrNull()?.undoSend == undo }
        model = ChatModel(h.graph, h.scope, Toaster(), "agent-0", null)
    }
    private fun show(scale: Float = 2f, busy: Boolean = false, desk: Writing = Writing.Closed, room: Dp = Dp.Infinity) {
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, scale)) { TalariaTheme {
            // The real chat has conversation above the composer, where the grip's touch target reaches.
            Box(Modifier.heightIn(max = room).padding(top = 40.dp)) {
            Composer(model, "Local", busy, false, remember { FocusRequester() }, onStop = { stopped = true }, onAttach = { attached = true },
                onMic = { p -> micTarget = p; micCalls++; model.addSpoken(p, "and spoken words") }, onCommand = { error("Answers must not run commands") },
                writing = desk, onWriting = { writing = it })
            }
        } } }
    }
    private fun safeControls(labels: List<String>) {
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val nodes = labels.map { compose.onNodeWithContentDescription(it).assertIsDisplayed().fetchSemanticsNode() }
        nodes.forEach { n ->
            assertEquals(Role.Button, n.config[SemanticsProperties.Role])
            assertTrue("48 dp width", n.size.width >= 48)
            assertTrue("48 dp height", n.size.height >= 48)
            assertEquals("No horizontal clipping", n.size.width.toFloat(), n.boundsInRoot.width, 1f)
            assertEquals("No vertical clipping", n.size.height.toFloat(), n.boundsInRoot.height, 1f)
            assertTrue("Inside screen", n.boundsInRoot.left >= root.left && n.boundsInRoot.right <= root.right)
        }
        nodes.forEachIndexed { i, n -> nodes.drop(i + 1).forEach { assertFalse("Controls do not overlap", n.boundsInRoot.overlaps(it.boundsInRoot)) } }
        val field = compose.onNodeWithTag("composer").fetchSemanticsNode().boundsInRoot
        nodes.filter { it.config[SemanticsProperties.ContentDescription] != listOf("Pull up for more room to write") }
            .forEach { assertFalse("Controls leave the draft readable", field.overlaps(it.boundsInRoot)) }
    }
    private fun typed(scale: Float) {
        setup()
        model.draft = "Some typed words " + "more words ".repeat(9)
        show(scale)
        safeControls(listOf("Send", "Voice input", "Attach", "Larger writing space", "Pull up for more room to write"))
        compose.onNodeWithContentDescription("Voice input").performClick()
        compose.onNodeWithTag("composer").assertTextEquals("Some typed words " + "more words ".repeat(9).trimEnd() + " and spoken words")
        assertEquals(1, micCalls)
        assertNull(micTarget)
        assertTrue("Dictation does not send", fake.runs.isEmpty())
        compose.onNodeWithContentDescription("Attach").performClick()
        assertTrue(attached)
        compose.onNodeWithTag("expand").performClick()
        assertEquals(Writing.Half, writing)
    }
    @Test fun micAndSendStayReachableAtOneAndAHalfText() = typed(1.5f)
    @Test fun micAndSendStayReachableAtTwiceText() = typed(2f)
    @Test @Config(qualifiers = "w390dp-h844dp-mdpi") fun micAndSendStayReachableOnTheOrdinaryRow() = typed(1f)

    @Test fun emptyComposerStaysCompact() {
        setup(); show(scale = 1f)
        // 60 dp pill, 8 dp above and 22 dp below. A larger touch target must not add dead room.
        assertEquals(90f, compose.onNodeWithTag("composerContainer").fetchSemanticsNode().boundsInRoot.height, 1f)
        assertTrue(compose.onNodeWithTag("composer").fetchSemanticsNode().size.height >= 48)
        compose.onNodeWithTag("composer").assertTextEquals("")
    }

    @Test fun placeholderIsCenteredWithTheButtons() {
        setup(); show(scale = 1f)
        val placeholder = compose.onNodeWithTag("composerPlaceholder", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        for (label in listOf("Attach", "Voice input")) {
            val button = compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot
            assertEquals("Placeholder lines up with $label", button.center.y, placeholder.center.y, 1f)
        }
    }

    @Test @Config(qualifiers = "w390dp-h844dp-mdpi") fun shortDraftIsCenteredOnTheOrdinaryRow() {
        setup(); model.draft = "Short draft"; show(scale = 1f)
        val text = compose.onNodeWithTag("composerTextContent", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val field = compose.onNodeWithTag("composer").fetchSemanticsNode().boundsInRoot
        for (label in listOf("Attach", "Voice input", "Send")) {
            val button = compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot
            assertEquals("Text lines up with $label", button.center.y, text.center.y, 1f)
            assertEquals("Field lines up with $label", button.center.y, field.center.y, 1f)
        }
        assertEquals(60f, compose.onNodeWithTag("composerSurface").fetchSemanticsNode().boundsInRoot.height, 1f)
    }

    private fun anchoredGrip(open: Boolean = false) {
        val surface = compose.onNodeWithTag(if (open) "writingDesk" else "composerSurface").fetchSemanticsNode().boundsInRoot
        val bar = compose.onNodeWithTag("deskGripHandle", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals("Bar is anchored to the top border", surface.top, bar.top, 1f)
        assertEquals("Bar stays centered", surface.center.x, bar.center.x, 1f)
        assertEquals(4f, bar.height, 1f)
    }

    @Test fun gripIsAnchoredWithoutAddingHeightAndItsTouchTargetOpensTheDesk() {
        setup(); show(scale = 1f)
        anchoredGrip()
        safeControls(listOf("Attach", "Voice input", "Pull up for more room to write"))
        compose.onNodeWithTag("deskGrip").performTouchInput { click() }
        assertEquals(Writing.Half, writing)
        // The lower half of the grip's target is behind the editor: touching the first line still edits.
        writing = null
        compose.onNodeWithTag("composer").performTouchInput { click(androidx.compose.ui.geometry.Offset(centerX, 2f)) }
        compose.onNodeWithTag("composer").assertIsFocused()
        assertNull("The grip must not steal a tap in the draft", writing)
    }

    @Test fun fullDeskGripStaysOnTheTopBorder() {
        setup(); show(scale = 1f, desk = Writing.Full)
        anchoredGrip(open = true)
    }

    @Test @Config(qualifiers = "w390dp-h844dp-mdpi") fun multilineDraftGetsThePhoneWidthAndRoundedCornerInsets() {
        setup(); model.draft = "First line\nSecond line"; show(scale = 1f)
        val surface = compose.onNodeWithTag("composerSurface").fetchSemanticsNode().boundsInRoot
        val field = compose.onNodeWithTag("composer").fetchSemanticsNode().boundsInRoot
        assertTrue("Room for the draft on a 390 dp phone", field.width >= 320)
        assertTrue("Left rounded corner inset", field.left - surface.left >= 18)
        assertTrue("Right rounded corner inset", surface.right - field.right >= 18)
        for (label in listOf("Attach", "Larger writing space", "Voice input", "Send")) {
            assertTrue("$label is below the draft", compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot.top >= field.bottom)
        }
    }

    @Test fun controlsStayReachableWithLessRoomAboveTheKeyboard() {
        setup()
        model.draft = "A long draft with several lines. ".repeat(20)
        show(room = 220.dp)
        safeControls(listOf("Send", "Voice input", "Attach", "Larger writing space", "Pull up for more room to write"))
    }

    @Test fun dictationKeepsTheQuoteAndAppendsToTheOwnersWords() {
        setup()
        model.draft = ReplyQuote.withQuote("Please explain   ", "the quoted reply")
        show()
        compose.onNodeWithContentDescription("Voice input").performClick()
        assertEquals("the quoted reply" to "Please explain and spoken words", ReplyQuote.split(model.draft))
        assertTrue(fake.runs.isEmpty())
    }

    /** SEND-12: something can be said to a running task without typing a letter first. */
    @Test fun whileATaskRunsTheEmptyBoxHasVoiceAndStop() {
        setup(); show(busy = true)
        safeControls(listOf("Stop task", "Voice input", "Attach"))
        compose.onNodeWithContentDescription("Voice input").performClick()
        compose.onNodeWithTag("composer").assertTextEquals("and spoken words")
        assertFalse(stopped)
    }

    /** SEND-21: a line begun before speaking stays a line of its own; spaces typed at the end are still tidied. */
    @Test fun spokenWordsKeepTheLineBreakBeforeThem() {
        setup()
        for ((typed, whole) in listOf("one\n" to "one\ntwo", "one\n\n  " to "one\n\ntwo", "one  " to "one two", "one" to "one two", "\n" to "two")) {
            model.draft = typed; model.addSpoken(null, "two"); assertEquals(whole, model.draft)
        }
    }

    @Test fun stopRemainsReachableAndVoiceReturnsWithATypedDraft() {
        setup(); show(busy = true)
        safeControls(listOf("Stop task", "Attach"))
        compose.onNodeWithTag("stop").performClick()
        assertTrue(stopped)
        compose.onNodeWithTag("composer").performTextInput("A follow-up")
        safeControls(listOf("Send", "Voice input", "Attach"))
    }

    // ---- #191: Stop where Send was; the row at the first letter ----

    private fun tapAt(p: androidx.compose.ui.geometry.Offset) = compose.onRoot().performTouchInput { click(p) }
    private fun frames(done: () -> Boolean) = until { compose.mainClock.advanceTimeByFrame(); done() }
    private fun box(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
    private fun tagged(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /** A second tap on Send lands where Stop has come up: it stops nothing. A moment later Stop works, there and at once. */
    @Test @Config(qualifiers = "w390dp-h844dp-mdpi") fun theSecondHalfOfADoubleTapOnSendStopsNothing() {
        setup(); show(scale = 1f, busy = true); compose.onNodeWithTag("composer").performTextInput("Also check"); compose.waitForIdle()
        val spot = box("send").center; compose.mainClock.autoAdvance = false
        tapAt(spot); frames { tagged("stop") }; assertTrue("the same spot", box("stop").contains(spot))
        for (i in 1..3) { tapAt(spot); assertFalse("tap $i", stopped); compose.mainClock.advanceTimeBy(200) }
        assertFalse(stopped); compose.mainClock.advanceTimeBy(300); tapAt(spot); compose.mainClock.advanceTimeByFrame(); assertTrue("after a moment it stops", stopped)
    }
    /** With Undo send the words go later: Stop comes up under a finger on its way to Undo. */
    @Test fun stopWaitsToWhenAWaitingMessageGoes() {
        setup(undo = true); show(scale = 1f, busy = true); compose.onNodeWithTag("composer").performTextInput("Also check"); compose.waitForIdle()
        compose.mainClock.autoAdvance = false; compose.onNodeWithTag("send").performClick(); frames { tagged("undoSend") }
        val end = System.currentTimeMillis() + 9_000; while (!tagged("stop") && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); compose.mainClock.advanceTimeByFrame(); Thread.sleep(5) }
        compose.onNodeWithTag("stop").performClick(); assertFalse(stopped)
        compose.mainClock.advanceTimeBy(1_000); compose.onNodeWithTag("stop").performClick(); assertTrue(stopped)
    }
    /** Only a Send makes it wait: words taken out by hand leave a Stop that works at once. */
    @Test fun stopWorksAtOnceWhenNothingWasSent() {
        setup(); show(scale = 1f, busy = true); compose.onNodeWithTag("composer").performTextInput("Never mind"); compose.waitForIdle()
        compose.mainClock.autoAdvance = false; compose.onNodeWithTag("composer").performTextClearance(); frames { tagged("stop") }
        compose.onNodeWithTag("stop").performClick(); assertTrue(stopped)
    }

    /** On a narrow phone a short message is written on the row that was there; two rows come with the second line, and + stays put. */
    @Test @Config(qualifiers = "w360dp-h640dp-mdpi") fun aShortMessageDoesNotMoveTheBox() {
        setup(); show(scale = 1f); val row = box("composerSurface").height; fun plus() = compose.onNodeWithContentDescription("Attach").fetchSemanticsNode().boundsInRoot.left
        val left = plus(); val field = compose.onNodeWithTag("composer")
        field.performTextInput("ok"); compose.waitForIdle(); assertEquals("one row", row, box("composerSurface").height, 1f); assertEquals(left, plus(), 1f)
        field.performTextInput(", and then restart the web server"); compose.waitForIdle()
        assertTrue("two rows", box("composerSurface").height > row + 20); assertEquals("+ where it was", left, plus(), 1f)
        assertTrue("the rest on the right", box("send").right > box("composerSurface").right - 12); safeControls(listOf("Send", "Voice input", "Attach"))
        field.performTextReplacement("ok"); compose.waitForIdle(); assertTrue("no jumping back while deleting", box("send").top >= box("composer").bottom)
        field.performTextClearance(); compose.waitForIdle(); assertEquals("empty, one row", row, box("composerSurface").height, 1f)
    }

    @Test fun undoKeepsTheFiveSecondWindowAndGivesTheMicBack() {
        setup(undo = true)
        model.draft = "Please check the hosts"
        show()
        compose.onNodeWithTag("send").performClick()
        compose.onNodeWithTag("undoSend").assertExists()
        compose.onNodeWithTag("deskGrip").assertDoesNotExist()
        val frame = compose.onNodeWithTag("composerContainer").fetchSemanticsNode().boundsInRoot
        val surface = compose.onNodeWithTag("composerSurface").fetchSemanticsNode().boundsInRoot
        assertEquals("No extra space when the grip is absent", 8f, surface.top - frame.top, 1f)
        assertTrue("Five second window", model.holding!! in 1..5_000)
        compose.onNodeWithContentDescription("Voice input").assertDoesNotExist()
        safeControls(listOf("Attach", "Sending in a few seconds. Undo."))
        compose.onNodeWithTag("undoSend").performClick()
        safeControls(listOf("Send", "Voice input", "Attach"))
        compose.onNodeWithTag("composer").assertTextEquals("Please check the hosts")
        assertTrue(fake.runs.isEmpty())
    }

    @Test fun aLateVoiceResultStaysWithItsQuestionAndCannotSendAsACommand() {
        setup()
        val question = Prompt(Prompt.Kind.Clarify, "q", 1, question = "Which port?")
        model.draft = "ordinary draft"
        model.answerInOwnWords(question)
        model.setAnswer(question, "/retry")
        show()
        safeControls(listOf("Send", "Voice input"))
        compose.onNodeWithContentDescription("Voice input").performClick()
        assertEquals(question, micTarget)
        assertEquals("/retry and spoken words", model.answerText(question))
        // The question has closed before Send: sendAnswer must keep this answer and send nothing.
        compose.runOnUiThread { model.setAnswer(question, "/retry") }
        compose.onNodeWithTag("send").performClick()
        assertTrue(fake.runs.isEmpty())
        assertTrue(fake.answers.isEmpty())
        assertEquals("ordinary draft", model.draft)
        assertEquals(listOf("/retry"), model.closedAnswers(emptyList()).map { it.text })
        // A recognition result already in flight still belongs to that closed question.
        compose.runOnUiThread { model.addSpoken(micTarget, "late words") }
        assertEquals("/retry late words", model.answerText(question))
        assertEquals("ordinary draft", model.draft)
    }

    @Test fun theWritingDeskStillHasNoSendOrVoice() {
        setup(); model.draft = "typed words"; show(desk = Writing.Half)
        compose.onNodeWithTag("send").assertDoesNotExist()
        compose.onNodeWithContentDescription("Voice input").assertDoesNotExist()
        compose.onNodeWithContentDescription("Attach").assertDoesNotExist()
        compose.onNodeWithTag("writingDone").assertIsDisplayed()
    }
}
