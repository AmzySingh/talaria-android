package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.toPixelMap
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
import app.talaria.ui.theme.T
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
    private var size by mutableStateOf(Writing.Closed)
    private var busy by mutableStateOf(false)
    private var task by mutableStateOf<String?>(null)
    @After fun close() = fake.close()

    private fun until(test: () -> Boolean) = compose.waitUntil(8_000) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); test() }
    private fun setup(undo: Boolean = false) {
        h = UiHarness("Local" to fake)
        if (undo) h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }
        until { h.graph.agents.value.firstOrNull()?.undoSend == undo }
        model = ChatModel(h.graph, h.scope, Toaster(), "agent-0", null)
    }
    private fun show(scale: Float = 2f, busy: Boolean = false, desk: Writing = Writing.Closed, room: Dp = Dp.Infinity) {
        this.busy = busy; size = desk; task = if (busy) "t1" else null
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, scale)) { TalariaTheme {
            // The real chat has conversation above the composer, where the grip's touch target reaches.
            Box(Modifier.heightIn(max = room).padding(top = 40.dp)) {
            Composer(model, "Local", this@ComposerControlsTest.busy, false, remember { FocusRequester() }, onStop = { stopped = true }, onAttach = { attached = true },
                onMic = { p -> micTarget = p; micCalls++; model.addSpoken(p, "and spoken words") }, onCommand = { error("Answers must not run commands") },
                writing = size, onWriting = { writing = it }, taskId = task)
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
        assertEquals("Bar is just inside the top border", surface.top + 5f, bar.top, 0.5f)
        assertEquals("Bar stays centered", surface.center.x, bar.center.x, 1f)
        assertEquals(4f, bar.height, 1f)
        // Nothing runs through it or touches it: neither the edge's light above it nor the words below.
        val drawn = compose.onRoot().captureToImage().toPixelMap(); val top = bar.top.toInt(); val end = bar.bottom.toInt()
        for (x in bar.left.toInt() + 3 until bar.right.toInt() - 3) {
            for (y in top + 1 until end - 1) assertEquals("the bar at $x, $y", T.lineStrong, drawn[x, y])
            for (y in listOf(top - 1, end)) assertEquals("the box's own ground at $x, $y", T.surface2, drawn[x, y])
        }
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

    @Test fun theGripIsClearOfTwoRowsAtTwiceTheText() { setup(); model.draft = "ÅÉ words " + "ÅÉ words ".repeat(12); show(scale = 2f); anchoredGrip() }
    @Test fun theGripIsClearOfTwoRows() { setup(); model.draft = "ÅÉ words " + "ÅÉ words ".repeat(12); show(scale = 1f); anchoredGrip() }
    /** The title over the large box needs two lines there. */
    @Test fun theGripIsClearOfTheTitleAtTwiceTheText() { setup(); model.draft = "Some words"; show(scale = 2f, desk = Writing.Half); anchoredGrip(open = true) }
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
        safeControls(listOf("Stop task", "Voice input", "Send")); compose.onNodeWithContentDescription("Attach").assertDoesNotExist() // WRITE-1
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
        safeControls(listOf("Stop task", "Send"))
        compose.onNodeWithTag("stop").performClick()
        assertTrue(stopped)
        compose.onNodeWithTag("composer").performTextInput("A follow-up")
        safeControls(listOf("Send", "Voice input", "Stop task"))
    }

    // ---- WRITE-1: Send and voice at the right in every state; Stop and + take turns at the left ----

    private fun places() = compose.waitForIdle().let { box(if (tagged("writingDesk")) "writingDesk" else "composerSurface").let { s -> listOf("Send", "Voice input").map { n -> compose.onNodeWithContentDescription(n).fetchSemanticsNode().boundsInRoot.let { b -> listOf(n, s.right - b.left, s.bottom - b.top, b.width, b.height) } } } }
    private fun sendAndVoiceNeverMove(scale: Float) {
        setup(); show(scale); val here = places(); val left = compose.onNodeWithContentDescription("Attach").fetchSemanticsNode().boundsInRoot.left - box("composerSurface").left
        compose.onNodeWithTag("send").assertIsNotEnabled()
        fun same(what: String, busy: Boolean) { assertEquals(what, here, places()); assertEquals(what, left, (if (busy) box("stop") else compose.onNodeWithContentDescription("Attach").fetchSemanticsNode().boundsInRoot).left - box("composerSurface").left, 0f) }
        val field = compose.onNodeWithTag("composer")
        field.performTextInput("ok"); same("a word", false); compose.onNodeWithTag("send").assertIsEnabled()
        field.performTextInput(", and then restart the web server and the other one"); same("two lines", false)
        busy = true; task = "t1"; same("a task, two lines", true); field.performTextReplacement("ok"); same("a task, a word", true)
        field.performTextClearance(); same("a task, nothing typed", true); compose.onNodeWithTag("send").assertIsNotEnabled()
        safeControls(listOf("Send", "Voice input", "Stop task")); busy = false; task = null; same("over", false)
    }
    @Test @Config(qualifiers = "w390dp-h844dp-mdpi") fun sendAndVoiceNeverMoveOnAnOrdinaryPhone() = sendAndVoiceNeverMove(1f)
    @Test @Config(qualifiers = "w360dp-h640dp-mdpi") fun norOnANarrowOne() = sendAndVoiceNeverMove(1f)
    @Test fun norWithHugeText() = sendAndVoiceNeverMove(2f)

    /** A finger on its way to Stop as the task ends opens no sheet, one on its way to + as a task starts stops nothing, and Stop never means the task after the one it was for. */
    @Test @Config(qualifiers = "w390dp-h844dp-mdpi") fun stopAndPlusTakeTurnsWithAPauseBetweenThem() {
        setup(); show(scale = 1f, busy = true); val spot = box("stop").center; compose.mainClock.autoAdvance = false
        fun drawn() { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame(); compose.mainClock.advanceTimeByFrame() }
        fun tap() { tapAt(spot); compose.mainClock.advanceTimeByFrame() }
        busy = false; task = null; drawn(); assertTrue("+ is there", compose.onNodeWithContentDescription("Attach").fetchSemanticsNode().boundsInRoot.contains(spot)); tap(); assertFalse("meant for Stop", attached)
        compose.mainClock.advanceTimeBy(900); tap(); assertTrue(attached); assertFalse(stopped)
        busy = true; task = "t2"; drawn(); tap(); assertFalse("meant for +", stopped); compose.mainClock.advanceTimeBy(900)
        task = "t3"; drawn(); tap(); assertFalse("meant for the task before", stopped)
        compose.mainClock.advanceTimeBy(900); tap(); assertTrue(stopped)
    }
    /** Stop while a message waits for Undo: that was for the task as it ran, so it stays in the box. */
    @Test fun stopTakesAWaitingMessageBack() {
        setup(undo = true); show(scale = 1f, busy = true); compose.onNodeWithTag("composer").performTextInput("Also check"); compose.onNodeWithTag("send").performClick(); until { tagged("undoSend") }
        compose.mainClock.advanceTimeBy(1_000); compose.onNodeWithTag("stop").performClick(); assertTrue(stopped); assertNull(model.holding); assertEquals("Also check", model.draft)
    }

    // ---- #191: just after Send; the row at the first letter ----

    private fun tapAt(p: androidx.compose.ui.geometry.Offset) = compose.onRoot().performTouchInput { click(p) }
    private fun frames(done: () -> Boolean) = until { compose.mainClock.advanceTimeByFrame(); done() }
    private fun box(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
    private fun tagged(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /** A second tap on Send lands on Send again, with nothing in the box. And just after a Send, Stop isn't what was meant; a moment later it works. */
    @Test @Config(qualifiers = "w390dp-h844dp-mdpi") fun theSecondHalfOfADoubleTapOnSendStopsNothing() {
        setup(); show(scale = 1f, busy = true); compose.onNodeWithTag("composer").performTextInput("Also check"); compose.waitForIdle()
        val spot = box("send").center; compose.mainClock.autoAdvance = false
        tapAt(spot); frames { model.draft.isEmpty() }; val stop = box("stop").center; assertTrue("Send is still there", box("send").contains(spot))
        for (i in 1..3) { tapAt(spot); tapAt(stop); assertFalse("tap $i", stopped); compose.mainClock.advanceTimeBy(200) }
        compose.mainClock.advanceTimeBy(300); tapAt(stop); compose.mainClock.advanceTimeByFrame(); assertTrue("after a moment it stops", stopped)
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
        model.ownWords.answerInOwnWords(question)
        model.ownWords.setAnswer(question, "/retry")
        show()
        safeControls(listOf("Send", "Voice input"))
        compose.onNodeWithContentDescription("Voice input").performClick()
        assertEquals(question, micTarget)
        assertEquals("/retry and spoken words", model.ownWords.answerText(question))
        // The question has closed before Send: sendAnswer must keep this answer and send nothing.
        compose.runOnUiThread { model.ownWords.setAnswer(question, "/retry") }
        compose.onNodeWithTag("send").performClick()
        assertTrue(fake.runs.isEmpty())
        assertTrue(fake.answers.isEmpty())
        assertEquals("ordinary draft", model.draft)
        assertEquals(listOf("/retry"), model.ownWords.closedAnswers(emptyList()).map { it.text })
        // A recognition result already in flight still belongs to that closed question.
        compose.runOnUiThread { model.addSpoken(micTarget, "late words") }
        assertEquals("/retry late words", model.ownWords.answerText(question))
        assertEquals("ordinary draft", model.draft)
    }

    /** WRITE-6: the large box has the same buttons, at the places they have in the ordinary one, with the arrow where it was drawn from; also on a small phone with huge text. */
    private fun theLargeBoxHasTheSameButtons(scale: Float, room: Dp) {
        setup(); model.draft = "typed words"; show(scale, busy = true, room = room); val here = places()
        fun words() = compose.onNodeWithTag("composerTextContent", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val line = words().height
        size = Writing.Half; assertEquals(here, places()); safeControls(listOf("Send", "Voice input", "Stop task", "Smaller writing space")); compose.onNodeWithTag("writingClosed").performClick(); assertEquals(Writing.Closed, writing)
        size = Writing.Full; assertEquals(here, places()); safeControls(listOf("Send", "Voice input", "Stop task", "Smaller writing space")); compose.onNodeWithTag("writingHalf").performClick(); assertEquals(Writing.Half, writing)
        busy = false; task = null; compose.waitForIdle(); safeControls(listOf("Send", "Voice input", "Attach"))
        assertTrue("a line of the words shows: ${words()} of $line", line > 0 && words().height >= line)
    }
    @Test fun theLargeBoxOnASmallPhoneWithHugeText() = theLargeBoxHasTheSameButtons(2f, 500.dp)
    @Test @Config(qualifiers = "w640dp-h360dp-mdpi") fun theLargeBoxSidewaysOverTheKeyboard() = theLargeBoxHasTheSameButtons(1f, 190.dp)
}
