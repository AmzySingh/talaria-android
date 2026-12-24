package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import app.talaria.fake.FakeHermes
import app.talaria.run.Timing
import app.talaria.ui.chat.DENY_FOLLOW_UPS
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** #153: after Hermes confirms a Deny, a few local follow-ups; a tap only puts one in the box. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class DenyFollowUpTest {
    @get:Rule val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(400, 600, 800), undoMs = 20_000) // Undo send is off unless a test turns it on
    @After fun tearDown() { local.close() }
    private fun has(t: String) = compose.onAllNodes(hasText(t, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun texts() = compose.onAllNodes(androidx.compose.ui.test.isRoot(), useUnmergedTree = true).printToString(maxDepth = 60).lines().filter { "Text = " in it }.joinToString(" | ") { it.trim() }
    private fun until(ms: Long = 10_000, cond: () -> Boolean) = try { compose.waitUntil(ms) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); cond() } } catch (e: androidx.compose.ui.test.ComposeTimeoutException) { throw AssertionError("SCREEN " + texts() + " REQ " + local.requests.takeLast(12).map { it.method + " " + it.path }, e) }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun settle() { idle(); Thread.sleep(300); idle() }
    private fun tap(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); idle() }
    private fun box(): String = compose.onNodeWithTag("composer").fetchSemanticsNode().config.getOrElse(SemanticsProperties.EditableText) { androidx.compose.ui.text.AnnotatedString("") }.text
    private fun posts() = local.requests.count { it.method == "POST" }

    private var keyboardShown = 0; private lateinit var inFocus: androidx.compose.ui.focus.FocusManager
    private val keyboard = object : androidx.compose.ui.platform.SoftwareKeyboardController { override fun show() { keyboardShown++ }; override fun hide() {} }
    /** The app with a keyboard that is counted. */
    private fun content() = compose.setContent { androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalSoftwareKeyboardController provides keyboard) {
        inFocus = androidx.compose.ui.platform.LocalFocusManager.current; TalariaTheme { TalariaRoot(h.graph) } } }
    private fun leaveTheBox() { compose.runOnIdle { inFocus.clearFocus(force = true) }; idle(); assertFalse("the cursor has left the box", focused()) }
    private fun focused() = compose.onNodeWithTag("composer").fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.Focused) { null } == true

    private fun show() {
        h = UiHarness("Homelab" to local, timing = timing)
        content(); until { hasTag("newChat") }; idle() }
    private fun open(title: String) { until { has(title) }; compose.onNodeWithText(title).performClick(); until { hasTag("composer") }; idle() }
    private fun asked(): FakeHermes.Run {
        val s = local.newSession("Web server"); show(); open(s.title!!)
        compose.onNodeWithTag("composer").performTextInput("Restart nginx"); compose.onNodeWithTag("send").performClick()
        until { local.runs.values.any { it.sessionId == s.id } }
        val run = local.runs.values.last { it.sessionId == s.id }
        run.approval("a1", "sudo systemctl restart nginx", "Restart it."); until { hasTag("approvalCard") }; settle()
        return run
    }

    /** Hermes took the Deny: the suggestions come. A tap puts one in the box and sends nothing. */
    @Test fun aConfirmedDenyOffersFollowUpsThatOnlyFillTheBox() {
        asked()
        tap("choice-deny"); until { local.answers.any { it.third == "deny" } }; until { hasTag("denyFollowUps") }
        assertTrue(has(DENY_FOLLOW_UPS[0]))
        val before = posts(); val steers = local.steers.size
        tap("denyFollowUp-0"); settle()
        assertEquals(DENY_FOLLOW_UPS[0], box())
        assertEquals("nothing sent to Hermes", before, posts()); assertEquals(steers, local.steers.size); assertEquals("no new task", 1, local.runs.size)
        assertFalse("used once, then gone", hasTag("denyFollowUps"))
    }
    /** #192: "Write it myself" is the same offer without words of its own: what is typed stays, the cursor is in the box. */
    @Test fun writeItMyselfKeepsWhatIsTypedAndSendsNothing() {
        asked()
        compose.onNodeWithTag("composer").performTextInput("Check the logs"); idle()
        tap("choice-deny"); until { hasTag("denyFollowUps") }; val before = posts()
        tap("denyFollowUpWrite"); settle()
        assertEquals("Check the logs", box()); assertEquals(before, posts()); assertFalse(hasTag("denyFollowUps"))
        assertTrue(focused())
    }
    /** The cursor may have left the box, or still be in it with the keyboard closed: either way it is there after, and the keyboard is asked for. */
    @Test fun writeItMyselfBringsTheCursorAndTheKeyboard() {
        val run = asked(); tap("choice-deny"); until { hasTag("denyFollowUps") }; leaveTheBox(); var shown = keyboardShown
        tap("denyFollowUpWrite"); until { focused() && keyboardShown > shown }
        run.approval("a2", "sudo reboot", "Reboot."); until { hasTag("approvalCard") }; settle()
        tap("choice-deny"); until { hasTag("denyFollowUps") }; assertTrue("still in the box", focused()); shown = keyboardShown
        tap("denyFollowUpWrite"); until { focused() && keyboardShown > shown }
    }
    /** What is typed already stays: the suggestion goes after it, and nothing is sent. */
    @Test fun anExistingDraftIsKeptAndTheSuggestionGoesAfterIt() {
        asked()
        compose.onNodeWithTag("composer").performTextInput("Check the logs"); idle()
        tap("choice-deny"); until { hasTag("denyFollowUps") }
        val before = posts()
        tap("denyFollowUp-1"); settle()
        assertEquals("Check the logs\n\n" + DENY_FOLLOW_UPS[1], box()); assertEquals(before, posts())
    }
    /** Review r1: the owner has said what to do next, whichever way it went: Send from the box. */
    @Test fun sendingFromTheBoxTakesThemAway() {
        asked()
        tap("choice-deny"); until { hasTag("denyFollowUps") }
        compose.onNodeWithTag("composer").performTextInput("Show me the logs"); compose.onNodeWithTag("send").performClick()
        until { local.steers.isNotEmpty() || local.runs.size > 1 }; settle()
        assertFalse(hasTag("denyFollowUps"))
    }
    /** Review r1: with Undo send, Send then Undo keeps the words in the box and asks nothing of Hermes. */
    @Test fun sendThenUndoKeepsTheBoxAndSendsNothing() {
        asked()
        h.scope.launch { h.graph.store.updateAgent("agent-0") { it.copy(undoSend = true) } }; until { h.graph.agents.value.single().undoSend }
        tap("choice-deny"); until { hasTag("denyFollowUps") }
        tap("denyFollowUp-2"); val before = posts(); val steers = local.steers.size
        compose.onNodeWithTag("send").performClick(); until { hasTag("undoSend") }
        compose.onNodeWithTag("undoSend").performClick(); settle()
        assertEquals(DENY_FOLLOW_UPS[2], box()); assertEquals(before, posts()); assertEquals(steers, local.steers.size); assertEquals(1, local.runs.size)
    }
    /** Review r1: /retry goes past the box's Send (straight to sending): it takes them away too. */
    @Test fun retryTakesThemAway() {
        val run = asked()
        tap("choice-deny"); until { hasTag("denyFollowUps") }
        run.finish(output = "Left it."); until { has("Left it.") }; settle()
        assertTrue("still offered after the task ended", hasTag("denyFollowUps"))
        compose.onNodeWithTag("composer").performTextInput("/retry"); compose.onNodeWithTag("send").performClick()
        until { local.runs.size == 2 }; settle()
        assertTrue("sent again", "Restart nginx" in local.runs.values.last().input)
        assertFalse(hasTag("denyFollowUps"))
    }
    @Test fun dismissTakesThemAwayAndChangesNothing() {
        asked()
        tap("choice-deny"); until { hasTag("denyFollowUps") }
        val before = posts(); tap("denyFollowUpDismiss"); settle()
        assertFalse(hasTag("denyFollowUps")); assertEquals("", box()); assertEquals(before, posts())
    }

    // ---- nothing unless Hermes confirmed the Deny ----

    @Test fun aFailedDenyOffersNothing() {
        val run = asked(); local.failResponds.set(20)
        tap("choice-deny"); until { has("Couldn't reach Homelab") }; settle()
        assertFalse(hasTag("denyFollowUps")); assertTrue("the card stays", hasTag("approvalCard")); assertTrue(run.pending.isNotEmpty())
        // Settled on the agent afterwards (timed out there): this phone's Deny never took, so still nothing.
        run.settle("a1"); until { !hasTag("approvalCard") }; settle()
        assertFalse(hasTag("denyFollowUps"))
    }
    /** Hermes no longer had it (timed out there, or settled elsewhere): nothing was denied here. */
    @Test fun aTimedOutDenyOffersNothing() {
        val run = asked(); run.pending.clear()
        tap("choice-deny"); until { has("already answered") }; settle()
        assertFalse(hasTag("denyFollowUps"))
    }
    @Test fun anAlreadyResolvedDenyOffersNothing() {
        asked(); local.alreadyResolved.set(true)
        tap("choice-deny"); until { has("already answered") }; settle()
        assertFalse(hasTag("denyFollowUps"))
    }
    @Test fun allowOffersNothing() {
        asked()
        tap("choice-once"); until { local.answers.any { it.third == "once" } }; settle()
        assertFalse(hasTag("denyFollowUps"))
    }
    /** 320 dp at twice the text: each suggestion is whole, a 48 dp button with a spoken action, and Dismiss is reachable. */
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun fitsANarrowScreenAtTwiceTheText() {
        val s = local.newSession("Web server"); h = UiHarness("Homelab" to local, timing = timing)
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, 2.0f)) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { hasTag("newChat") }; idle(); open(s.title!!)
        compose.onNodeWithTag("composer").performTextInput("Restart nginx"); compose.onNodeWithTag("send").performClick()
        until { local.runs.values.any { it.sessionId == s.id } }
        local.runs.values.last { it.sessionId == s.id }.approval("a1", "sudo systemctl restart nginx", "Restart it."); until { hasTag("approvalCard") }; settle()
        compose.onNodeWithTag("choice-deny", useUnmergedTree = true).performScrollTo(); tap("choice-deny"); until { hasTag("denyFollowUps") }
        val width = compose.onRoot().getBoundsInRoot().right
        (DENY_FOLLOW_UPS.indices.map { "denyFollowUp-$it" } + listOf("denyFollowUpWrite", "denyFollowUpDismiss")).forEach { tag ->
            val node = compose.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo()
            val b = node.getBoundsInRoot(); val c = node.fetchSemanticsNode().config
            assertTrue("$tag is 48 dp: $b", (b.bottom - b.top).value >= 47.5f)
            assertTrue("$tag fits: $b in $width", b.left.value >= 0f && b.right <= width)
            assertEquals(tag, androidx.compose.ui.semantics.Role.Button, c.getOrElseNullable(SemanticsProperties.Role) { null })
            if (tag.last().isDigit()) assertEquals(tag, "Put in the message box", c.getOrElseNullable(SemanticsActions.OnClick) { null }?.label)
        }
        DENY_FOLLOW_UPS.forEach { assertTrue("whole: $it", has(it)) }
        assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Dismiss suggestions"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    /** Another approval waits after the Deny: that one is answered first, and the suggestions don't come back for the old one. */
    @Test fun anotherApprovalWaitingOffersNothing() {
        val run = asked(); run.approval("a2", "sudo reboot", "Reboot.")
        tap("choice-deny"); until { local.answers.any { it.second == "a1" } }; settle()
        until { has("sudo reboot") }; assertFalse(hasTag("denyFollowUps"))
        tap("choice-once"); until { local.answers.any { it.second == "a2" } }; settle()
        assertFalse(hasTag("denyFollowUps"))
    }
}
