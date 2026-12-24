package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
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

/** #117, the decision desk: an approval pulled up over the chat. It changes only the view; every answer is a tap, as on the card. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class DeskTest {
    @get:Rule val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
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

    /** A chat waiting on an approval of [command], on a phone of the test's size; [big] is a font twice the size. */
    private fun waiting(command: String, big: Boolean = false, explained: Boolean = false): FakeHermes.Run {
        val s = local.newSession("Web server"); h = UiHarness("Homelab" to local, timing = timing)
        compose.setContent {
            backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, if (big) 2f else d.fontScale)) { TalariaTheme { TalariaRoot(h.graph) } }
        }
        until { has("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }; idle()
        compose.onNodeWithTag("composer").performTextInput("Deploy it"); compose.onNodeWithTag("send").performClick()
        until { local.runs.values.any { it.sessionId == s.id } }
        val run = local.runs.values.last { it.sessionId == s.id }
        run.approval("a1", command, "Deploy the site.", timeoutS = 300, explanation = if (explained) FakeHermes.explanation(why = longWhy) else null)
        until { hasTag("approvalCard") }; idle()
        return run
    }
    // Under the 300 letters an explanation keeps, and far more than three lines on a small phone.
    private val longWhy = (1..8).joinToString(" ") { n -> "Reason number $n for running it." }
    private val long = (1..60).joinToString("\n") { n -> "line $n of a rather long script" }

    @Test fun aTapOnTheButtonOpensTheDeskOverTheChatAndBackClosesIt() {
        waiting(long)
        tap("deskOpen"); until { hasTag("approvalDesk") }
        // The chat steps aside: no top bar, conversation or message box; nothing was answered by opening it.
        assertFalse(hasTag("approvalCard")); assertFalse(hasTag("conversation")); assertFalse(hasTag("composer")); assertFalse(hasTag("picker"))
        compose.onNodeWithTag("approvalAgent", useUnmergedTree = true).assertIsDisplayed()
        assertTrue("the whole command is there", has("line 60 of a rather long script"))
        // A screen reader says it opened.
        assertEquals("Review approval", compose.onNodeWithTag("approvalDesk", useUnmergedTree = true).fetchSemanticsNode().config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.PaneTitle) { null })
        compose.runOnUiThread { backs.onBackPressed() }; idle()
        until { hasTag("approvalCard") && hasTag("composer") }; assertFalse(hasTag("approvalDesk"))
        assertTrue("Back closed the desk, not the chat", hasTag("conversation"))
        assertTrue("nothing answered", local.answers.isEmpty())
    }

    @Test fun pullingTheCardUpOpensItAndPullingDownClosesIt() {
        waiting("sudo systemctl restart nginx")
        compose.onNodeWithTag("approvalAgent", useUnmergedTree = true).performTouchInput { swipeUp(startY = centerY, endY = centerY - 300f) }; idle()
        until { hasTag("approvalDesk") }
        compose.onNodeWithTag("deskTop", useUnmergedTree = true).performTouchInput { swipeDown(startY = centerY, endY = centerY + 300f) }; idle()
        until { hasTag("approvalCard") && hasTag("composer") }
        // The other way on the card does nothing; and a gesture never answers.
        compose.onNodeWithTag("approvalAgent", useUnmergedTree = true).performTouchInput { swipeDown(startY = centerY, endY = centerY + 300f) }; idle()
        assertFalse(hasTag("approvalDesk")); assertTrue(local.answers.isEmpty())
    }

    private fun tall(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().size.height / 2 // dp at xhdpi

    /** Review r1: the line that says there is more never takes the command's own room, and is whole at twice the font. */
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun theCommandKeepsItsRoomOnASmallPhone() {
        waiting(long, big = true, explained = true); tap("deskOpen"); until { hasTag("approvalDesk") }
        assertTrue("${tall("deskMiddle")} dp", tall("deskMiddle") >= 100)
        compose.onNodeWithTag("choice-once", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("choice-deny", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        // The wider choices leave no room to pin both ends: it is one column, with the whole command in it.
        tap("stopAsking"); assertTrue("one column", compose.onNodeWithTag("deskMiddle", useUnmergedTree = true).fetchSemanticsNode().size.height > rootHeight())
        compose.onNodeWithTag("choice-session", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("choice-deny", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        assertTrue(local.answers.isEmpty()); compose.onNodeWithTag("choice-deny", useUnmergedTree = true).performClick(); until { local.answers.any { it.third == "deny" } }
    }
    @Test @Config(qualifiers = "w320dp-h720dp-night-xhdpi") fun theLineThatSaysThereIsMoreIsWholeAtTwiceTheFont() {
        waiting(long, big = true); tap("deskOpen"); until { hasTag("approvalDesk") }
        compose.onNodeWithTag("deskMore", useUnmergedTree = true).assertIsDisplayed()
        val laid = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        compose.onNodeWithTag("deskMore", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(laid)
        assertFalse("cut short", laid[0].hasVisualOverflow || laid[0].isLineEllipsized(laid[0].lineCount - 1))
        assertTrue("${tall("deskMiddle")} dp", tall("deskMiddle") >= 100)
    }

    /** The council's small phone and large font (a little taller since the "more below" line has its own room): the name pinned above, the buttons below, wherever the command is scrolled. */
    @Test @Config(qualifiers = "w320dp-h720dp-night-xhdpi") fun theNameAndTheButtonsStayInPlaceWhileALongCommandScrolls() {
        waiting(long, big = true, explained = true)
        tap("deskOpen"); until { hasTag("approvalDesk") }
        val height = rootHeight()
        fun inPlace() {
            compose.onNodeWithTag("approvalAgent", useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithTag("choice-deny", useUnmergedTree = true).assertIsDisplayed()
            assertTrue("name near the top", top("approvalAgent") < height / 3)
            assertTrue("buttons at the bottom, in thumb reach", bottom("deskButtons") > height * 0.8f && top("choice-once") > height / 2)
        }
        inPlace()
        repeat(4) { compose.onNodeWithTag("deskMiddle", useUnmergedTree = true).performTouchInput { swipeUp() }; idle() }
        inPlace()
        // The explanation is whole on the desk, never cut to three lines.
        val why = compose.onNode(hasText(longWhy), useUnmergedTree = true).fetchSemanticsNode()
        val laid = mutableListOf<androidx.compose.ui.text.TextLayoutResult>(); why.config[SemanticsActions.GetTextLayoutResult].action!!(laid)
        assertTrue("all of it, more than three lines: ${laid[0].lineCount} ${laid[0].hasVisualOverflow}", laid[0].lineCount > 3 && !laid[0].hasVisualOverflow)
        tap("choice-deny"); until { local.answers.any { it.second == "a1" && it.third == "deny" } }
    }

    /** Opening it moves every button: a tap that comes with it is not an answer (only Deny works at once, as for a new prompt). */
    @Test fun aTapThatCameWithOpeningIsNotAnAnswer() {
        waiting("sudo systemctl restart nginx")
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("deskOpen", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeByFrame(); compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("choice-once", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(100); ShadowLooper.idleMainLooper(); Thread.sleep(300); ShadowLooper.idleMainLooper()
        assertTrue("not allowed by the second half of a double tap", local.answers.isEmpty())
        compose.mainClock.autoAdvance = true; idle()
        tap("choice-once"); until { local.answers.any { it.third == "once" } }
    }

    @Test fun alwaysAllowStillAsksAgainOnTheDesk() {
        waiting("sudo apt upgrade -y")
        tap("deskOpen"); until { hasTag("approvalDesk") }
        tap("stopAsking"); tap("choice-always"); until { hasTag("confirmAlways") }; Thread.sleep(200); idle()
        assertTrue("one tap never allows always", local.answers.isEmpty())
        tap("confirmAlways"); until { local.answers.any { it.third == "always" } }
        until { !hasTag("approvalDesk") && hasTag("composer") }
    }

    /** Answered elsewhere or timed out: the desk goes with it, and the next approval comes as a card, not on the desk. */
    @Test fun anApprovalThatIsSettledClosesTheDesk() {
        val run = waiting("sudo systemctl restart nginx")
        tap("deskOpen"); until { hasTag("approvalDesk") }
        run.settle("a1"); until { !hasTag("approvalDesk") && hasTag("composer") && hasTag("conversation") }
        run.approval("a2", "sudo reboot", "Reboot."); until { has("sudo reboot") }; idle()
        assertTrue(hasTag("approvalCard")); assertFalse(hasTag("approvalDesk")); assertTrue(local.answers.isEmpty())
    }

    /** Deny from the desk: the chat is back with the follow-ups, and "Write it myself" puts the cursor in the box. */
    @Test fun denyFromTheDeskThenWriteItMyself() {
        waiting("sudo systemctl restart nginx")
        tap("deskOpen"); until { hasTag("approvalDesk") }
        tap("choice-deny"); until { local.answers.any { it.third == "deny" } }
        until { !hasTag("approvalDesk") && hasTag("composer") && hasTag("denyFollowUps") }; tap("denyFollowUpWrite"); idle()
        val focused = compose.onNodeWithTag("composer").fetchSemanticsNode().config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Focused) { null }
        assertEquals(true, focused)
    }
    /** Sideways (or any short screen): too little room to pin both ends, so it all scrolls as one, the command whole in it. */
    private fun shortScreen(confirmRow: Boolean) {
        waiting(long)
        tap("deskOpen"); until { hasTag("approvalDesk") }
        // #192: its buttons are below the edge: "Go to the end", and then they work.
        if (confirmRow) { tap("stripEnd"); tap("stopAsking"); tap("choice-always"); until { hasTag("confirmAlways") } }
        val px = compose.onNodeWithTag("deskMiddle", useUnmergedTree = true).fetchSemanticsNode().size.height
        assertTrue("the command has room: $px px of ${rootHeight()}", px >= 150 * 2) // 150 dp at xhdpi
        compose.onNodeWithTag("command", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("approvalAgent", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("choice-deny", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        assertTrue("Deny whole on screen", bottom("choice-deny") <= rootHeight())
        assertTrue("nothing answered", local.answers.isEmpty())
        compose.onNodeWithTag("choice-deny", useUnmergedTree = true).performClick(); until { local.answers.any { it.third == "deny" } }
    }
    @Test @Config(qualifiers = "w640dp-h320dp-night-xhdpi") fun sidewaysTheCommandAndEveryButtonCanBeReached() = shortScreen(confirmRow = false)
    @Test @Config(qualifiers = "w640dp-h320dp-night-xhdpi") fun sidewaysWithAlwaysAllowOpenToo() = shortScreen(confirmRow = true)

    /** The approval is replaced (same id, a new generation) while on the desk: the desk closes, and the new one is a card
     *  whose buttons wait a moment, as for any new prompt (only Deny works at once). */
    @Test fun aReplacedApprovalClosesTheDeskAndComesAsACardThatWaits() {
        val run = waiting("sudo systemctl restart nginx")
        tap("deskOpen"); until { hasTag("approvalDesk") }
        compose.mainClock.autoAdvance = false
        run.generation = 2; run.approval("a1", "sudo reboot", "Reboot.")
        until { compose.mainClock.advanceTimeByFrame(); has("sudo reboot") }
        assertFalse(hasTag("approvalDesk")); assertTrue(hasTag("approvalCard")); assertTrue(hasTag("composer"))
        compose.onNodeWithTag("choice-once", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(100); ShadowLooper.idleMainLooper(); Thread.sleep(300); ShadowLooper.idleMainLooper()
        assertTrue("not allowed at once", local.answers.isEmpty())
        compose.mainClock.autoAdvance = true; idle()
        tap("choice-once"); until { local.answers.any { it.third == "once" } }
    }
    /** Review r2: on a tall phone at twice the font, the wider choices opening and closing switches the desk between one
     *  column and pinned, which moves every button: a tap that comes with "Back" is not an Allow once. */
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun aLayoutSwitchMovesTheButtonsSoTheyWaitToo() {
        waiting("sudo systemctl restart nginx", big = true)
        tap("deskOpen"); until { hasTag("approvalDesk") }
        tap("stopAsking"); until { hasTag("widerSays") }; idle()
        compose.mainClock.autoAdvance = false
        compose.onNode(hasText("Back") and androidx.compose.ui.test.hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        until { compose.mainClock.advanceTimeByFrame(); !hasTag("widerSays") } // drawn and laid out again, pinned: a frame, no more
        compose.onNodeWithTag("choice-once", useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeBy(100); ShadowLooper.idleMainLooper(); Thread.sleep(300); ShadowLooper.idleMainLooper()
        assertTrue("not allowed by a tap that came with Back", local.answers.isEmpty())
        compose.mainClock.autoAdvance = true; idle()
        tap("choice-once"); until { local.answers.any { it.third == "once" } }
    }
}
