package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextRange
import app.talaria.attach.Attached
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.Timing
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

/** #117, the writing desk: the box pulled up into half the screen with the chat still above, then the whole screen. One draft, one
 *  cursor. Sending from it: [WriteLargeTest]. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class WritingDeskTest {
    @get:Rule val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var sid: String
    private lateinit var backs: androidx.activity.OnBackPressedDispatcher
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(400, 600, 800))
    @After fun tearDown() { local.close() }
    private fun has(t: String) = compose.onAllNodes(hasText(t, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun until(ms: Long = 10_000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun tap(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); idle() }
    private fun rootHeight() = compose.onAllNodes(androidx.compose.ui.test.isRoot())[0].fetchSemanticsNode().size.height
    private fun top(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
    private fun bottom(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.bottom
    private fun box() = h.graph.drafts[chatKey("agent-0", sid)].text
    /** A slide on the grip by [dy] pixels (negative is up). */
    private fun pull(dy: Float) { compose.onNodeWithTag("deskGrip", useUnmergedTree = true).performTouchInput { if (dy < 0) swipeUp(centerY, centerY + dy) else swipeDown(centerY, centerY + dy) }; idle() }

    /** A chat with a long history (so the conversation can scroll), opened, its box ready. */
    private fun open(files: Boolean = false, fontScale: Float? = null) {
        sid = with(local) { newSession("Web server").also { s -> for (n in 1..20) { s.addMessage(msg("user", "Question $n")); s.addMessage(msg("assistant", "Answer number $n, with a few words.")) } } }.id
        h = UiHarness("Local" to local, timing = timing)
        if (files) { val f = h.graph.attached.put("notes.txt", Attached.Kind.Text, "text".toByteArray()); compose.runOnUiThread { h.graph.drafts.update(chatKey("agent-0", sid)) { it.copy(files = listOf(f)) } } }
        compose.setContent {
            backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            val d = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, fontScale ?: d.fontScale)) { TalariaTheme { TalariaRoot(h.graph) } }
        }
        until { has("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { has("Answer number 20") && hasTag("composer") }; idle()
    }

    /** A tap by its action, the clock held: what happens within the next frames is what a quick second tap meets. */
    private fun press(tag: String) { val n = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode(); compose.runOnUiThread { n.config[SemanticsActions.OnClick].action!!(); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() } }
    private fun frames(n: Int) = repeat(n) { compose.mainClock.advanceTimeByFrame(); ShadowLooper.idleMainLooper() }
    private fun wall(ms: Long) { val end = System.currentTimeMillis() + ms; until { System.currentTimeMillis() > end } }
    /** Sends [text] from the box and returns the task it started on the fake. */
    private fun ask(text: String): FakeHermes.Run {
        compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }; idle(); return local.runs.values.last()
    }

    @Test fun pullingTheBoxUpLeavesTheChatAboveAndKeepsTheCursor() {
        open()
        compose.onNodeWithTag("composer").performTextInput("Hello world"); idle()
        compose.onNodeWithTag("composer").performTextInputSelection(TextRange(5)); idle()
        pull(-160f) // 80 dp at this density: one step
        until { hasTag("writingDesk") }
        // Half: the top bar and the conversation are still there, above the desk; the desk has about half the room.
        assertTrue(hasTag("picker") && hasTag("conversation"))
        val height = rootHeight()
        assertTrue("desk at about half: ${top("writingDesk")} of $height", top("writingDesk") > height * 0.3f && top("writingDesk") < height * 0.65f)
        assertTrue("conversation above it", bottom("conversation") <= top("writingDesk"))
        // The conversation scrolls on its own, the desk staying open.
        assertFalse(hasTag("jumpLatest"))
        compose.onNodeWithTag("conversation").performTouchInput { swipeDown(top + 20f, bottom - 20f) }; idle()
        until { hasTag("jumpLatest") }; assertTrue(hasTag("writingDesk"))
        // The same text and the same cursor: typing goes where the cursor was, not at the end.
        compose.onNodeWithTag("composer").performTextInput(","); idle()
        assertEquals("Hello, world", box())
    }

    @Test fun pullingFurtherGivesTheWholeScreenAndDownStepsBack() {
        open()
        compose.onNodeWithTag("composer").performTextInput("A long reply"); idle()
        pull(-700f) // 350 dp: two steps
        until { hasTag("writingDesk") && !hasTag("conversation") }
        assertFalse("no top bar", hasTag("picker")); assertTrue(hasTag("writingHalf"))
        assertTrue("the desk has the screen", top("writingDesk") < rootHeight() * 0.1f)
        pull(160f) // down one step: half, the chat back above
        until { hasTag("conversation") }; assertTrue(hasTag("writingDesk") && hasTag("picker"))
        pull(160f) // and down again: the ordinary box
        until { !hasTag("writingDesk") }; assertTrue(hasTag("send"))
        // From the ordinary box, the other way does nothing; nothing was sent or changed.
        pull(160f); assertFalse(hasTag("writingDesk"))
        assertEquals("A long reply", box()); assertTrue(local.runs.isEmpty())
    }

    /** WRITE-6: the arrow steps back, and nothing goes by itself. */
    @Test fun theArrowGivesTheBoxBack() {
        open()
        compose.onNodeWithTag("composer").performTextInput("restart nginx"); idle()
        tap("deskGrip") // a plain tap for a screen reader: half, and once more the whole screen
        until { hasTag("writingDesk") }
        tap("deskGrip"); until { !hasTag("conversation") }
        tap("writingHalf"); until { hasTag("conversation") && hasTag("writingDesk") }
        tap("writingClosed"); until { !hasTag("writingDesk") && hasTag("send") }
        wall(600); assertTrue("nothing sent", local.runs.isEmpty()); assertEquals("restart nginx", box())
        compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
    }

    @Test fun backClosesTheDeskNotTheChat() {
        open()
        tap("deskGrip"); until { hasTag("writingDesk") }
        tap("deskGrip"); until { !hasTag("picker") }
        compose.runOnUiThread { backs.onBackPressed() }; idle()
        until { !hasTag("writingDesk") }; assertTrue("still in the chat", hasTag("picker") && hasTag("composer") && hasTag("conversation"))
    }

    @Test fun anAttachmentStaysWithTheDraft() {
        open(files = true)
        until { hasTag("attached") }
        pull(-700f); until { hasTag("writingDesk") && !hasTag("conversation") }
        assertTrue("its chip still shows", hasTag("attached"))
        tap("writingHalf"); tap("writingClosed"); until { !hasTag("writingDesk") }
        assertEquals(1, h.graph.drafts[chatKey("agent-0", sid)].files.size); assertTrue(hasTag("attached"))
    }

    @Test fun aQuestionThatClosesClosesTheDesk() {
        open()
        compose.onNodeWithTag("composer").performTextInput("Check the hosts"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        val run = local.runs.values.last()
        run.clarify("q1", "Which port?", listOf("22", "443")); until { hasTag("questionCard") }; idle()
        until { has("Or type your own answer…") }; idle()
        tap("deskGrip"); until { hasTag("writingDesk") && has("Your answer") }
        run.settle("q1"); until { !hasTag("questionCard") }; idle()
        assertFalse("the answer's desk went with its question", hasTag("writingDesk")); assertTrue(local.answers.isEmpty())
    }

    // ---- review r1 ----

    /** The second half of a double tap on the arrow is not a send (Undo send is off: it would go at once). */
    @Test fun sendRightAfterDoneSendsNothing() {
        open()
        compose.onNodeWithTag("composer").performTextInput("restart nginx"); idle()
        tap("deskGrip"); until { hasTag("writingDesk") }
        compose.mainClock.autoAdvance = false
        press("writingClosed"); frames(3) // about 50 ms: the box is back
        assertFalse(hasTag("writingDesk")); press("send"); frames(3)
        compose.mainClock.autoAdvance = true; wall(600)
        assertTrue("nothing sent", local.runs.isEmpty()); assertEquals("restart nginx", box())
        idle(); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() } // a moment later it sends as ever
    }

    /** Re-check: Send tapped in the very frame that brings it back after Done, before anything else is drawn: still nothing sent. */
    private fun sendInTheFrameAfterDone() {
        compose.mainClock.autoAdvance = false
        press("writingClosed")
        var n = 0; while (hasTag("writingDesk")) { frames(1); assertTrue("the box back", ++n < 10) }
        press("send"); frames(3)
        compose.mainClock.autoAdvance = true; wall(600)
    }
    @Test fun sendInTheFrameAfterDoneSendsNothing() {
        open()
        compose.onNodeWithTag("composer").performTextInput("restart nginx"); idle()
        tap("deskGrip"); until { hasTag("writingDesk") }
        sendInTheFrameAfterDone()
        assertTrue("nothing sent", local.runs.isEmpty()); assertEquals("restart nginx", box())
    }
    @Test fun answerInTheFrameAfterDoneSendsNothing() {
        open()
        val run = ask("Check the hosts")
        run.clarify("q1", "Which port?", listOf("22", "443")); until { hasTag("questionCard") }; idle()
        until { has("Or type your own answer…") }; idle()
        compose.onNodeWithTag("composer").performTextInput("8443 please"); idle()
        tap("deskGrip"); until { hasTag("writingDesk") }
        sendInTheFrameAfterDone()
        assertTrue("no answer sent", local.answers.isEmpty())
    }

    /** The same for a question's answer, which would go at once too. */
    @Test fun answerRightAfterDoneSendsNothing() {
        open()
        val run = ask("Check the hosts")
        run.clarify("q1", "Which port?", listOf("22", "443")); until { hasTag("questionCard") }; idle()
        until { has("Or type your own answer…") }; idle()
        compose.onNodeWithTag("composer").performTextInput("8443 please"); idle()
        tap("deskGrip"); until { hasTag("writingDesk") }
        compose.mainClock.autoAdvance = false
        press("writingClosed"); frames(3)
        assertFalse(hasTag("writingDesk")); press("send"); frames(3)
        compose.mainClock.autoAdvance = true; wall(600)
        assertTrue("no answer sent", local.answers.isEmpty())
        idle(); compose.onNodeWithTag("send").performClick(); until { local.answers.isNotEmpty() }
        assertEquals("8443 please", local.answers.single().third)
    }

    /** The slash menu (/retry sends at once) isn't offered over the open desk; the ordinary box offers it as before. */
    @Test fun theSlashMenuIsNotOverTheDesk() {
        open()
        tap("deskGrip"); until { hasTag("writingDesk") }
        compose.onNodeWithTag("composer").performTextInput("/"); idle()
        assertFalse(hasTag("slashMenu"))
        tap("deskGrip"); until { !hasTag("conversation") }; assertFalse(hasTag("slashMenu"))
        tap("writingHalf"); tap("writingClosed"); until { !hasTag("writingDesk") }
        until { hasTag("slashMenu") }
    }

    /** At full an approval is out of sight: the desk says so, one tap gives half with the card, and its buttons wait a moment. */
    @Test fun anApprovalAtFullIsSaidAndItsButtonsWaitAfterTheStep() {
        open()
        val run = ask("Deploy it")
        tap("deskGrip"); until { hasTag("writingDesk") }
        tap("deskGrip"); until { !hasTag("conversation") }
        assertFalse(hasTag("deskWaiting"))
        run.approval("a1", "sudo systemctl restart nginx", "Restart the web server.", timeoutS = 300); until { hasTag("deskWaiting") }; idle()
        compose.mainClock.autoAdvance = false
        press("deskWaiting"); frames(3) // half: the card comes up under the finger
        assertTrue(hasTag("conversation")); press("choice-once"); frames(3)
        compose.mainClock.autoAdvance = true; wall(600)
        assertTrue("a tap that came with the step is not an answer", local.answers.isEmpty())
        idle(); tap("choice-once"); until { local.answers.isNotEmpty() }; assertEquals("once", local.answers.single().third)
        until { !hasTag("deskWaiting") }; assertTrue(hasTag("writingDesk"))
    }

    /** Half on a small phone at twice the font: the approval above the desk still lets Deny be reached (it scrolls). */
    @Test @Config(qualifiers = "w320dp-h568dp-night-mdpi") fun atHalfOnASmallPhoneAtTwiceTheFontDenyCanBeReached() {
        open(fontScale = 2f)
        val run = ask("Deploy it")
        run.approval("a1", (1..20).joinToString("\n") { "line $it of the script" }, "Deploy the site.", timeoutS = 300,
            explanation = FakeHermes.explanation(why = (1..8).joinToString(" ") { "Reason number $it for running it." })); until { hasTag("approvalCard") }; idle()
        tap("deskGrip"); until { hasTag("writingDesk") }; idle()
        compose.onNodeWithTag("choice-deny", useUnmergedTree = true).performScrollTo(); idle()
        val deny = compose.onNodeWithTag("choice-deny", useUnmergedTree = true).fetchSemanticsNode()
        assertEquals("Deny wholly in view", deny.size.height.toFloat(), deny.boundsInRoot.height, 1f)
        assertTrue("above the desk", deny.boundsInRoot.bottom <= top("writingDesk"))
    }

    // ---- second review: pauses that overlap ----

    private fun prompts() = h.graph.runs.trackers.value.single().state.value.prompts
    /** Waits for [cond] in real time, the screen's clock held (nothing is drawn meanwhile). */
    private fun meanwhile(cond: () -> Boolean) { val end = System.currentTimeMillis() + 10_000; while (!cond()) { ShadowLooper.idleMainLooper(); Thread.sleep(10); assertTrue("timed out", System.currentTimeMillis() < end) } }
    /** The screen's clock moved on to [ms] after [from]. */
    private fun at(from: Long, ms: Long) { val d = from + ms - compose.mainClock.currentTime; if (d > 0) { compose.mainClock.advanceTimeBy(d, ignoreFrameDuration = true); ShadowLooper.idleMainLooper() } }
    /** An approval at half: A replaced by B, the desk closed, in either order 550 ms apart; Allow at 650 ms is too early for both. */
    private fun overlap(deskFirst: Boolean) {
        open()
        val run = ask("Deploy it")
        run.approval("a1", "sudo systemctl restart nginx", "Restart the web server.", timeoutS = 300); until { hasTag("approvalCard") }; idle()
        tap("deskGrip"); until { hasTag("writingDesk") }; idle()
        compose.mainClock.autoAdvance = false
        val t0 = compose.mainClock.currentTime
        fun close() { press("writingClosed"); frames(1) }
        fun replace() { run.settle("a1"); run.approval("a2", "sudo reboot", "Restart the machine.", timeoutS = 300); meanwhile { prompts().map { it.id } == listOf("a2") }; frames(1); assertTrue(has("sudo reboot")) }
        if (deskFirst) close() else replace()
        at(t0, 550)
        if (deskFirst) replace() else close()
        at(t0, 650)
        press("choice-once"); frames(3)
        compose.mainClock.autoAdvance = true; wall(600)
        assertTrue("B's Allow 100 ms after the newer pause began is not an answer", local.answers.isEmpty())
        idle(); tap("choice-once"); until { local.answers.isNotEmpty() }; assertEquals("a2", local.answers.single().second)
    }
    @Test fun anOlderDeskPauseDoesNotEndANewerPromptsPause() = overlap(deskFirst = true)
    @Test fun anOlderPromptPauseDoesNotEndANewerDeskPause() = overlap(deskFirst = false)

    /** A question settled elsewhere gives the draft back (Send waits 0.8 s); the desk opened and Done tapped meanwhile: Send
     *  waits 0.8 s from Done, the question's older wait doesn't end it. Undo send is off: it would go at once. */
    @Test fun anOlderQuestionWaitDoesNotEndTheWaitAfterDone() {
        open()
        val run = ask("Check the hosts")
        compose.onNodeWithTag("composer").performTextInput("restart nginx"); idle()
        run.clarify("q1", "Which port?", listOf("22", "443")); until { hasTag("questionCard") }; idle()
        compose.onNodeWithTag("ownWords").performClick(); until { has("Or type your own answer…") }; idle()
        compose.mainClock.autoAdvance = false
        run.settle("q1"); meanwhile { prompts().isEmpty() }
        fun shown() = compose.onNodeWithTag("composer").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
        var n = 0; while (shown() != "restart nginx") { frames(1); Thread.sleep(10); assertTrue("the draft is back", ++n < 100) }
        val t0 = compose.mainClock.currentTime
        at(t0, 600); press("deskGrip"); frames(1); assertTrue(hasTag("writingDesk"))
        at(t0, 750); press("writingClosed"); frames(1); assertFalse(hasTag("writingDesk"))
        at(t0, 850); press("send"); frames(3)
        compose.mainClock.autoAdvance = true; wall(600)
        assertEquals("nothing sent 100 ms after Done", "restart nginx", box()); assertEquals(1, local.runs.size)
    }

    // ---- 0.0.6: at full, the grip and what the phone keeps for itself at the top ----

    /** What the phone says: its status bar, the height at the top where a pull down is its own, and the keyboard, in pixels. */
    private fun phone(bar: Int, own: Int, keyboard: Int = 0) {
        val view = (compose.onAllNodes(androidx.compose.ui.test.isRoot())[0].fetchSemanticsNode().root as androidx.compose.ui.platform.ViewRootForTest).view
        val t = androidx.core.view.WindowInsetsCompat.Type.ime(); val i = { v: Int -> androidx.core.graphics.Insets.of(0, v, 0, 0) }
        compose.runOnUiThread { androidx.core.view.ViewCompat.dispatchApplyWindowInsets(view, androidx.core.view.WindowInsetsCompat.Builder()
            .setInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars(), i(bar)).setInsets(androidx.core.view.WindowInsetsCompat.Type.mandatorySystemGestures(), i(own))
            .setInsets(t, androidx.core.graphics.Insets.of(0, 0, 0, keyboard)).setVisible(t, keyboard > 0).build()) }; idle()
    }
    private fun pullTitle(dy: Float) { compose.onNodeWithTag("deskTitle", useUnmergedTree = true).performTouchInput { swipeDown(centerY, centerY + dy) }; idle() }

    @Test fun atFullTheBoxStartsUnderThePhonesOwnPart() {
        open(); phone(bar = 88, own = 132); compose.onNodeWithTag("composer").performTextInput("A long reply"); idle()
        pull(-160f); until { hasTag("writingDesk") }; val half = top("writingDesk"); phone(bar = 88, own = 88); assertEquals("half stays as it was", half, top("writingDesk"), 0f); phone(bar = 88, own = 132)
        pull(-160f); until { !hasTag("conversation") }
        assertEquals(132f + 16f, top("writingDesk"), 1f); assertTrue(top("deskGripHandle") > 132f)
        // A phone that names no more than its bar, or less: never under the bar.
        phone(bar = 88, own = 0); assertEquals(88f + 16f, top("writingDesk"), 1f); phone(bar = 48, own = 48); assertEquals(48f + 16f, top("writingDesk"), 1f); phone(bar = 88, own = 132)
        pullTitle(160f); until { hasTag("conversation") }; assertTrue("one step: half", hasTag("writingDesk")); assertEquals("A long reply", box())
    }

    /** Sideways with the keyboard up the words keep the room they had; the title, down among the buttons, pulls the box smaller. */
    @Test @Config(qualifiers = "w844dp-h390dp-land-night-xhdpi") fun sidewaysWithTheKeyboardNoLineIsLost() {
        open(); compose.onNodeWithTag("composer").performTextInput("A long reply"); idle(); tap("deskGrip"); tap("deskGrip"); until { !hasTag("conversation") }
        fun lines() = bottom("composer") - top("composer")
        phone(bar = 48, own = 48, keyboard = 400); val before = lines(); phone(bar = 48, own = 96, keyboard = 400); assertEquals("the words' room", before, lines(), 0f)
        phone(bar = 48, own = 96); assertEquals(96f + 16f, top("writingDesk"), 1f)
        phone(bar = 48, own = 96, keyboard = 400); pullTitle(160f); until { hasTag("conversation") }
    }
}
