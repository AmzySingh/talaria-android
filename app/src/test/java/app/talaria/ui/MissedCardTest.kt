package app.talaria.ui

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import app.talaria.fake.FakeHermes
import app.talaria.fake.FakeHermes.Held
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

/** #192, CMP-1: an approval that ran out while the owner was away is said in the chat, from Hermes's own words on the step. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class MissedCardTest {
    @get:Rule val compose = createComposeRule()
    private val local = FakeHermes()
    private val app = mutableStateOf<UiHarness?>(null)
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(400, 600, 800))
    @After fun tearDown() { local.close() }

    private fun nodes(m: SemanticsMatcher) = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes()
    private fun has(t: String) = nodes(hasText(t, substring = true)).isNotEmpty()
    private fun hasTag(t: String) = nodes(hasTestTag(t)).isNotEmpty()
    private fun until(ms: Long = 15_000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun settle(ms: Long = 1_000) { val end = System.currentTimeMillis() + ms; until(ms + 5_000) { System.currentTimeMillis() >= end }; idle() }
    private fun tap(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); idle() }
    private fun box() = compose.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun open() { until { has("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }; idle() }
    private fun ask(text: String = "Clean up"): FakeHermes.Run { val n = local.runs.size; compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick(); until { local.runs.size > n }; return local.latestRun() }
    /** A task that wanted to run `rm -rf build`, and what came of that. */
    private fun ended(result: String, tool: String = "terminal", command: String = "rm -rf build") {
        local.newSession("Web server"); app.value = UiHarness("Homelab" to local, timing = timing)
        compose.setContent { app.value?.let { a -> key(a) { TalariaTheme { TalariaRoot(a.graph) } } } }; open()
        val run = ask(); val rows = local.heldRows(command, result, "All the rest is done.", tool = tool)
        run.toolStart("call-held", tool, command); run.toolDone("call-held", tool, error = true); run.finish(output = "All the rest is done.", transcript = rows)
        until { has("All the rest is done.") && app.value!!.graph.runs.trackers.value.isEmpty() }; idle()
    }

    @Test fun aMissedRequestIsSaidWithItsCommand() {
        ended(local.heldTerminal(Held.Missed)); until { hasTag("missedCard") }
        assertTrue(has("You missed this request. It wasn't run.")); assertTrue(nodes(hasAnyAncestor(hasTestTag("missedCard")) and hasText("rm -rf build")).isNotEmpty())
        assertTrue("both ways out", hasTag("askAgain") && hasTag("dismissMissed")); assertFalse("no Allow", has("Allow"))
        tap("logHeader"); until { has("Timed out, not run") }
    }
    /** #22: it was told as "Done". */
    @Test fun aBrowserScriptThatRanOutIsSaidToo() {
        ended(local.heldBrowser(missed = true), "browser_exec", "print(page_text())"); until { hasTag("missedCard") }
        assertTrue(nodes(hasAnyAncestor(hasTestTag("missedCard")) and hasText("print(page_text())")).isNotEmpty()); assertFalse("no Allow", has("Allow"))
        tap("logHeader"); until { has("Timed out, not run") }
        tap("askAgain"); assertEquals("A command you asked me to approve timed out while I was away. If it's still needed, ask me again now.", box().trim()); assertEquals("nothing sent", 1, local.runs.size)
    }
    /** Only its start is shown: that is said, and it isn't called the exact command. */
    @Test fun aLongCommandSaysThatItIsCut() {
        ended(local.heldTerminal(Held.Missed), command = "cd /srv && a && b && c && d && e && f && g"); until { hasTag("missedCard") }
        assertTrue(has("+2 more")); assertEquals(listOf("Start of the command"), nodes(hasTestTag("missedCommand")).single().config[SemanticsProperties.ContentDescription])
    }
    @Test fun aScriptCutInItsMiddleSaysSoToo() {
        ended(local.heldTerminal(Held.Missed), command = (1..9).joinToString("\n") { "echo $it" }); until { hasTag("missedCard") }; idle(); assertFalse(hasTag("missedMore"))
        assertEquals(listOf("Start of the command"), nodes(hasTestTag("missedCommand")).single().config[SemanticsProperties.ContentDescription])
    }
    /** The same words while the task works, once its history is in, and when the chat is opened again. */
    @Test fun itReadsTheSameLiveAndOpenedAgain() {
        local.newSession("Web server"); app.value = UiHarness("Homelab" to local, timing = timing)
        compose.setContent { app.value?.let { a -> key(a) { TalariaTheme { TalariaRoot(a.graph) } } } }; open()
        val run = ask(); run.toolStart("call-held", "terminal", "rm -rf build"); run.approval("a1", "rm -rf build", timeoutS = 2); until { hasTag("approvalCard") }; settle(2_200)
        run.toolDone("call-held", "terminal", error = true); until { !hasTag("approvalCard") } // stock Hermes: no word that the wait is over
        fun log(): Pair<Boolean, Int> = nodes(hasContentDescription("Ran rm -rf build, failed", substring = true)).any { n -> n.config[SemanticsProperties.ContentDescription].single().endsWith("Timed out, not run") } to nodes(hasText("Timed out, not run")).size
        tap("logHeader"); until { log().first }; val live = log(); assertTrue("$live", live.second >= 1)
        run.finish(output = "All the rest is done.", transcript = local.heldRows("rm -rf build", local.heldTerminal(Held.Missed), "All the rest is done."))
        until { has("All the rest is done.") && app.value!!.graph.runs.trackers.value.isEmpty() }; idle(); if (!log().first) tap("logHeader"); until { log().first }; assertEquals("finished", live, log()); settle()
        val again = UiHarness("Homelab" to local, restartOf = app.value, timing = timing); compose.runOnUiThread { app.value = again }; idle(); open(); until { has("All the rest is done.") }; idle(); if (!log().first) tap("logHeader"); until { log().first }; assertEquals("opened again", live, log())
    }
    /** It only fills the box, after what is there; the owner sends it. */
    @Test fun askMeAgainOnlyFillsTheBox() {
        ended(local.heldTerminal(Held.Missed)); until { hasTag("missedCard") }; val posts = local.requests.count { it.method == "POST" }
        compose.onNodeWithTag("composer").performTextInput("Also the logs."); tap("askAgain"); tap("askAgain")
        val words = "A command you asked me to approve timed out while I was away. If it's still needed, ask me again now."
        assertTrue(box(), box().startsWith("Also the logs.") && box().split(words).size == 2); settle(); assertEquals("nothing sent", posts, local.requests.count { it.method == "POST" }); assertEquals(1, local.runs.size)
    }
    @Test fun dismissedItStaysAwayAfterTheAppIsOpenedAgain() {
        ended(local.heldTerminal(Held.Missed)); until { hasTag("missedCard") }; tap("dismissMissed"); assertFalse(hasTag("missedCard")); settle()
        val again = UiHarness("Homelab" to local, restartOf = app.value, timing = timing); compose.runOnUiThread { app.value = again }; idle(); open(); until { has("All the rest is done.") }; settle()
        assertFalse("remembered", hasTag("missedCard"))
    }
    /** Not dismissed, it is there again: it was only read from the chat. */
    @Test fun leftAloneItIsThereWhenTheAppIsOpenedAgain() {
        ended(local.heldTerminal(Held.Missed)); until { hasTag("missedCard") }; settle()
        val again = UiHarness("Homelab" to local, restartOf = app.value, timing = timing); compose.runOnUiThread { app.value = again }; idle(); open(); until { hasTag("missedCard") }
    }
    @Test fun theNextTaskTakesItAway() {
        ended(local.heldTerminal(Held.Missed)); until { hasTag("missedCard") }
        val run = ask("Thanks"); until { !hasTag("missedCard") }; run.finish(output = "You're welcome."); until { has("You're welcome.") && app.value!!.graph.runs.trackers.value.isEmpty() }; settle(); assertFalse(hasTag("missedCard"))
    }
    private fun nothingSaid(result: String) { ended(result); settle(); assertFalse(hasTag("missedCard")); tap("logHeader"); assertFalse(has("Timed out, not run")) }
    @Test fun aDeniedOneIsNotMissed() = nothingSaid(local.heldTerminal(Held.Denied))
    @Test fun oneThatWasTakenBackIsNotMissed() = nothingSaid(local.heldTerminal(Held.Withdrawn))
    @Test fun theSameWordsPrintedByACommandMeanNothing() = nothingSaid(local.heldTerminal(Held.Allowed, printed = local.heldTerminal(Held.Missed)))
}
