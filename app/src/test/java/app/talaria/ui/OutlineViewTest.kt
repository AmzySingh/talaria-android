package app.talaria.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeDown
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

/** 1.11.0 (#117): Bird's-eye view. A pinch in, or Outline in the menu, folds the chat into its questions and headings; nothing is sent or changed. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class OutlineViewTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var backs: androidx.activity.OnBackPressedDispatcher
    @After fun tearDown() { local.close() }
    override fun has(text: String) = compose.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    /** In the tree a screen reader and uiautomator see (what is cleared behind the outline isn't). */
    private fun seen(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun inOutline(text: String) = compose.onAllNodes(hasText(text) and hasAnyAncestor(hasTestTag("outline")), useUnmergedTree = true)
    private fun inChat(text: String) = compose.onAllNodes(hasText(text, substring = true) and hasAnyAncestor(hasTestTag("conversation")), useUnmergedTree = true)
    private fun box() = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().joinToString { it.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty() }
    private fun para(n: Int) = (1..n).joinToString("\n\n") { "Paragraph $it of a long answer, long enough to take a few lines on a phone screen." }

    /** A chat of three questions, the first with a long answer under two headings and three steps. */
    private fun open() {
        val s = local.newSession("Backups")
        with(local) {
            listOf(
                msg("user", "How do I set up the backup?"),
                toolCallMsg("c1", "read_file", """{"path": "/etc/a"}"""), toolResultMsg("c1", "read_file", "a"),
                toolCallMsg("c2", "read_file", """{"path": "/etc/b"}"""), toolResultMsg("c2", "read_file", "b"),
                toolCallMsg("c3", "terminal", """{"command": "ls"}"""), toolResultMsg("c3", "terminal", """{"output": "x", "exit_code": 0}"""),
                msg("assistant", "Here's how.\n\n## Install the tool\n\n${para(8)}\n\n## Schedule it nightly\n\n${para(8)}"),
                msg("user", "And how do I restore?"),
                msg("assistant", "# Restoring\n\n${para(6)}\n\n```\n# not a heading\n```"),
                msg("user", "Thanks"),
                msg("assistant", "You're welcome."),
            ).forEach { s.addMessage(it) }
        }
        val h = UiHarness("Homelab" to local)
        compose.setContent { backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher; TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Backups") }; idle(); compose.onNodeWithText("Backups").performClick(); until { has("You're welcome.") }; idle()
    }
    private fun menuItem() = compose.onAllNodes(hasText("Outline") and !hasTestTag("jumpOutline")) // HAND-6: scrolled up, the button over the chat says it too
    private fun outlineFromMenu() { compose.onNodeWithContentDescription("Chat options").performClick(); until { menuItem().fetchSemanticsNodes().isNotEmpty() }; menuItem()[0].performClick(); idle(); until { hasTag("outline") } }
    private fun pinchIn(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).performTouchInput {
        pinch(Offset(centerX, centerY - 300f), Offset(centerX, centerY - 40f), Offset(centerX, centerY + 300f), Offset(centerX, centerY + 40f), 300)
    }
    private fun pinchOut(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).performTouchInput {
        pinch(Offset(centerX, centerY - 40f), Offset(centerX, centerY - 300f), Offset(centerX, centerY + 40f), Offset(centerX, centerY + 300f), 300)
    }
    private fun top(text: String) = inChat(text).fetchSemanticsNodes().first().boundsInRoot.top

    @Test fun outlineInTheMenuShowsTheQuestionsTheHeadingsAsWrittenAndTheSteps() {
        open(); outlineFromMenu()
        for (t in listOf("How do I set up the backup?", "Install the tool", "Schedule it nightly", "And how do I restore?", "Restoring", "Thanks"))
            assertTrue(t, inOutline(t).fetchSemanticsNodes().isNotEmpty())
        assertTrue(inOutline("3 steps").fetchSemanticsNodes().isNotEmpty())
        assertFalse("a code comment isn't a heading", inOutline("not a heading").fetchSemanticsNodes().isNotEmpty())
        // The chat steps aside: its conversation, top bar and box can't be reached behind the outline (by a screen reader either).
        assertFalse(seen("conversation")); assertFalse(seen("composer")); assertFalse(seen("picker"))
        // The questions are headings, for a screen reader's heading by heading.
        assertTrue(compose.onAllNodes(hasText("And how do I restore?") and hasAnyAncestor(hasTestTag("outline"))).fetchSemanticsNodes().any { SemanticsProperties.Heading in it.config })
    }

    @Test fun aPinchInOpensItAndAPinchOutLeavesItWithTheChatExactlyWhereItWas() {
        open()
        compose.onNodeWithTag("conversation").performTouchInput { swipeDown() }; idle() // up into the history
        val before = top("Paragraph 3 of")
        pinchIn("conversation"); idle(); until { hasTag("outline") }
        pinchOut("outline"); idle(); until { !hasTag("outline") }
        assertTrue(hasTag("picker"))
        assertEquals(before, top("Paragraph 3 of"))
    }

    @Test fun backLeavesTheOutlineNotTheChatAndTheChatIsWhereItWas() {
        open()
        compose.onNodeWithTag("conversation").performTouchInput { swipeDown() }; idle()
        val before = top("Paragraph 3 of")
        outlineFromMenu()
        compose.runOnUiThread { backs.onBackPressed() }; idle()
        assertFalse(hasTag("outline")); assertTrue("still in the chat", hasTag("picker"))
        assertEquals(before, top("Paragraph 3 of"))
        // Its own back arrow does the same.
        outlineFromMenu(); compose.onNodeWithTag("outlineBack", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); idle()
        assertFalse(hasTag("outline")); assertEquals(before, top("Paragraph 3 of"))
    }

    @Test fun aHeadingGoesBackToTheChatAtThatPassage() {
        open() // at the bottom: the first answer's headings are far above
        assertTrue(inChat("Schedule it nightly").fetchSemanticsNodes().none { it.boundsInRoot.bottom > 0 && it.boundsInRoot.top < rootHeight() })
        // One in the middle of a long reply, and one near its start (far above the reply's end).
        for (h in listOf("Schedule it nightly", "Install the tool")) {
            outlineFromMenu()
            inOutline(h)[0].performSemanticsAction(SemanticsActions.OnClick); idle()
            assertFalse(hasTag("outline"))
            val at = inChat(h).fetchSemanticsNodes().first().boundsInRoot
            val conv = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot
            assertTrue("$h: $at in $conv", at.top >= conv.top && at.bottom <= conv.bottom)
            assertTrue("$h near the top: $at in $conv", at.top < conv.top + conv.height / 3)
        }
    }

    @Test fun aQuestionGoesBackToTheChatAtThatQuestion() {
        open()
        compose.onNodeWithTag("conversation").performTouchInput { swipeDown() }; idle(); compose.onNodeWithTag("conversation").performTouchInput { swipeDown() }; idle()
        outlineFromMenu()
        inOutline("Thanks")[0].performClick(); idle()
        val at = inChat("Thanks").fetchSemanticsNodes().first().boundsInRoot
        val conv = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot
        assertTrue("$at in $conv", at.top >= conv.top && at.bottom <= conv.bottom)
    }

    @Test fun nothingIsSentAndTheBoxIsLeftAlone() {
        open()
        compose.onNodeWithTag("composer").performTextInput("half a thought"); idle()
        val before = local.requests.size
        outlineFromMenu()
        inOutline("Restoring")[0].performSemanticsAction(SemanticsActions.OnClick); idle()
        pinchIn("conversation"); idle(); until { hasTag("outline") }
        pinchOut("outline"); idle(); until { !hasTag("outline") }
        assertTrue(local.requests.drop(before).none { it.method != "GET" })
        assertTrue(local.runs.isEmpty())
        assertEquals("half a thought", box())
    }

    private fun rootHeight() = compose.onAllNodes(androidx.compose.ui.test.isRoot())[0].fetchSemanticsNode().size.height

    // ---- review r1: what needs the owner comes before the outline ----

    /** Sends a message from the box; the task it starts stays open on the fake. */
    private fun startTask(): FakeHermes.Run {
        compose.onNodeWithTag("composer").performTextInput("Deploy it"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }; idle(); return local.runs.values.last()
    }
    /** Frames one by one (the clock held), until [cond]: the moment it holds is what a quick tap meets. */
    private fun framesUntil(cond: () -> Boolean) = until { compose.mainClock.advanceTimeByFrame(); cond() }
    /** A tap by its action, at once (no time passes). */
    private fun press(node: androidx.compose.ui.test.SemanticsNodeInteraction) { val n = node.fetchSemanticsNode(); compose.runOnUiThread { n.config[SemanticsActions.OnClick].action!!() } }
    /** Some real time for an answer to have reached the fake, the clock still held. */
    private fun aMoment() { compose.mainClock.advanceTimeBy(100); org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(300); org.robolectric.shadows.ShadowLooper.idleMainLooper() }

    @Test fun anApprovalThatComesClosesTheOutlineAndItsButtonsWaitAMoment() {
        open(); val run = startTask(); outlineFromMenu()
        compose.mainClock.autoAdvance = false
        run.approval("a1", "rm -rf /srv/old", "Clean up.", timeoutS = 300)
        framesUntil { !hasTag("outline") && seen("approvalCard") }
        press(compose.onNodeWithTag("choice-once", useUnmergedTree = true)); aMoment()
        assertTrue("a tap that met the card as the outline went isn't an answer", local.answers.isEmpty())
        compose.mainClock.autoAdvance = true; idle()
        compose.onNodeWithTag("choice-once", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        until { local.answers.any { it.third == "once" } }
    }

    @Test fun aQuestionThatComesClosesTheOutlineAndItsChoicesWaitAMoment() {
        open(); val run = startTask(); outlineFromMenu()
        compose.mainClock.autoAdvance = false
        run.clarify("q1", "Which disk?", listOf("sda", "sdb"))
        framesUntil { !hasTag("outline") && seen("questionCard") }
        val choice = compose.onNode(hasText("sda") and androidx.compose.ui.test.hasClickAction())
        press(choice); aMoment()
        assertTrue("a tap that met the card as the outline went isn't an answer", local.answers.isEmpty())
        compose.mainClock.autoAdvance = true; idle()
        choice.performSemanticsAction(SemanticsActions.OnClick)
        until { local.answers.any { it.third == "sda" } }
    }

    @Test fun anApprovalAlreadyWaitingLetsTheOutlineOpenAndWaitsAMomentAfterIt() {
        open(); val run = startTask()
        run.approval("a1", "rm -rf /srv/old", "Clean up.", timeoutS = 300); until { seen("approvalCard") }; idle()
        outlineFromMenu(); idle()
        assertTrue("one already waiting doesn't keep it shut", hasTag("outline"))
        compose.mainClock.autoAdvance = false
        inOutline("Thanks")[0].performClick() // near the bottom of the screen: where the card's buttons come back
        framesUntil { !hasTag("outline") && seen("approvalCard") }
        press(compose.onNodeWithTag("choice-once", useUnmergedTree = true)); aMoment()
        assertTrue("a tap that met the card as the outline went isn't an answer", local.answers.isEmpty())
        compose.mainClock.autoAdvance = true; idle()
        compose.onNodeWithTag("choice-once", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        until { local.answers.any { it.third == "once" } }
    }

    @Test fun backFromTheOutlineLeavesTheWritingDeskAtHalfWithItsText() {
        open()
        compose.onNodeWithTag("composer").performTextInput("Draft words"); idle()
        compose.onNodeWithTag("deskGrip", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); idle()
        until { hasTag("writingDesk") && hasTag("conversation") }
        outlineFromMenu()
        assertFalse(seen("writingDesk"))
        compose.runOnUiThread { backs.onBackPressed() }; idle()
        assertFalse(hasTag("outline"))
        assertTrue("the desk still at half", seen("writingDesk") && seen("conversation") && seen("picker"))
        assertEquals("Draft words", box())
    }
}
