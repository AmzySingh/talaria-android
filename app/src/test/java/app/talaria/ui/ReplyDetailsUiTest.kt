package app.talaria.ui

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import app.talaria.fake.FakeHermes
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
import org.robolectric.annotation.GraphicsMode

/** 1.9.2 (#102): the "Reply details" sheet, at the end of a reply's More (1.12.4, READ-6). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ReplyDetailsUiTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    private lateinit var h: UiHarness
    private val graph = androidx.compose.runtime.mutableStateOf<app.talaria.AppGraph?>(null)
    private fun waitFor(text: String, ms: Long = 8000) = try { until(ms) { has(text) } } catch (e: Throwable) {
        System.err.println("SCREEN while waiting for '$text': " + compose.onAllNodes(androidx.compose.ui.test.isRoot(), useUnmergedTree = true).printToString(maxDepth = 40).lines().filter { "Text = " in it }.joinToString(" | ") { it.trim() })
        throw e
    }
    /** The newest reply's More, or the one above it. Asked for directly: a sheet is a window of its own. */
    private fun openMore(newest: Boolean = true) {
        val all = compose.onAllNodes(hasTestTag("answerMore")); val at = all.fetchSemanticsNodes().let { l -> l.indices.sortedByDescending { l[it].positionInRoot.y } }
        all[at[if (newest) 0 else 1]].performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); until { tagged("share") }
    }
    private fun closeMore() { compose.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); until { !tagged("share") } }
    private fun offered(newest: Boolean): Boolean { openMore(newest); return tagged("openDetails").also { closeMore() } }
    private fun openDetails() { openMore(); until { tagged("openDetails") } /* read from the phone, a moment after the chat */; compose.onNodeWithTag("openDetails").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); until { tagged("replyDetails") } }
    private fun replies() = compose.onAllNodes(hasTestTag("answerMore")).fetchSemanticsNodes().size
    private fun tagged(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    /** READ-18: all but the totals is under "More numbers". */
    private fun more() { until { tagged("moreNumbers") }; compose.onNodeWithTag("moreNumbers").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.waitForIdle() }
    private fun openChat() { waitFor("Web server"); compose.onNodeWithText("Web server").performClick(); until { tagged("composer") } }

    /** A chat with an older reply in it, and a task sent and finished in it. */
    private fun finishOne(usage: kotlinx.serialization.json.JsonObject, step: Double = 1.5): FakeHermes.Session {
        val s = with(local) { newSession("Web server").also { it.addMessage(msg("user", "Earlier")); it.addMessage(msg("assistant", "An older reply.")) } }
        h = UiHarness("Local" to local); graph.value = h.graph
        compose.setContent { androidx.compose.runtime.key(graph.value) { TalariaTheme { TalariaRoot(graph.value!!) } } }
        openChat(); waitFor("An older reply.")
        assertFalse(offered(newest = true)) // Hermes keeps no details of a reply: none for one this phone didn't see end
        compose.onNodeWithTag("composer").performTextInput("How is the disk?")
        compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        val run = local.runs.values.single()
        run.toolStart("c1", "terminal", "df -h"); run.toolDone("c1", "terminal", duration = step)
        run.delta("Disk is fine.")
        Thread.sleep((step * 1000).toLong() + 100) // the task takes at least as long as its step
        run.finish(output = "Disk is fine.", usage = usage)
        waitFor("Disk is fine."); until { replies() == 2 }
        // The live reply gives way to the chat's history: a tap before that would land on the one going away.
        until(15_000) { h.graph.runs.trackers.value.isEmpty() }; until { replies() == 2 }
        openMore(); until { tagged("openDetails") }; closeMore(); assertFalse(offered(newest = false))
        return s
    }

    @Test fun theSheetShowsExactSpeedsAndStaysAfterAReopen() {
        val s = finishOne(local.timedUsage())
        openDetails(); waitFor("Reply details"); more()
        for (t in listOf("Generation speed", "64.9 tok/s", "Prompt processing", "1,998.4 tok/s", "KV-cached tokens", "Time to first text", "Tool time", "1.5 s", "Cached input")) assertTrue(t, has(t))
        assertTrue(!has("Estimated output speed"))
        // The app closed and opened again: the phone still has them, for that reply only.
        h = UiHarness("Local" to local, restartOf = h)
        compose.runOnUiThread { graph.value = h.graph }
        until { !tagged("replyDetails") }
        openChat(); waitFor("Disk is fine."); waitFor("An older reply."); until { replies() == 2 }
        assertFalse(offered(newest = false))
        openDetails(); more(); waitFor("64.9 tok/s")
        // The agent removed: they go with it.
        var gone = false
        h.scope.launch { h.graph.removeAgent("agent-0"); gone = true }
        until { gone }
        assertEquals(emptyMap<String, Any>(), h.graph.cache.details("agent-0", s.id))
    }

    @Test fun withoutTimingsItSaysItIsAnEstimate() {
        finishOne(kotlinx.serialization.json.buildJsonObject { put("input_tokens", kotlinx.serialization.json.JsonPrimitive(3000)); put("output_tokens", kotlinx.serialization.json.JsonPrimitive(300)) }, step = 0.01) // the fake task is quicker than a real step
        openDetails(); more()
        waitFor("Estimated output speed"); waitFor("tok/s")
        assertTrue(has("estimate"))
        assertTrue(!has("Generation speed") && !has("Prompt processing"))
    }

    /** Opened the moment the reply ends: the live reply gives way to the chat's history, and the sheet stays. */
    @Test fun theSheetStaysWhenTheReplyMovesIntoTheHistory() {
        with(local) { newSession("Web server").also { it.addMessage(msg("user", "Earlier")); it.addMessage(msg("assistant", "An older reply.")) } }
        h = UiHarness("Local" to local); graph.value = h.graph
        compose.setContent { androidx.compose.runtime.key(graph.value) { TalariaTheme { TalariaRoot(graph.value!!) } } }
        openChat(); waitFor("An older reply.")
        compose.onNodeWithTag("composer").performTextInput("How is the disk?"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        val run = local.runs.values.single()
        local.messagesDelayMs = 3_000 // the history comes a little later
        run.delta("Disk is fine."); run.finish(output = "Disk is fine.", usage = local.timedUsage())
        until { replies() == 2 }; assertTrue("still live", h.graph.runs.trackers.value.isNotEmpty())
        openDetails(); more()
        local.messagesDelayMs = 0
        until(15_000) { h.graph.runs.trackers.value.isEmpty() }; compose.waitForIdle()
        assertTrue("the sheet is still open", tagged("replyDetails")); assertTrue(has("64.9 tok/s"))
    }

    /** The app restarted while the agent worked: the reply is followed again from the start, so when its first words came isn't known. */
    @Test fun aReplyFollowedAgainAfterARestartHasNoTimeToFirstText() {
        with(local) { newSession("Web server").also { it.addMessage(msg("user", "Earlier")); it.addMessage(msg("assistant", "An older reply.")) } }
        h = UiHarness("Local" to local); graph.value = h.graph
        compose.setContent { androidx.compose.runtime.key(graph.value) { TalariaTheme { TalariaRoot(graph.value!!) } } }
        openChat(); waitFor("An older reply.")
        compose.onNodeWithTag("composer").performTextInput("How is the disk?"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() && h.graph.runs.states.value.any { it.runId != null } }
        val run = local.runs.values.single()
        run.delta("Disk is fine.")
        h = UiHarness("Local" to local, restartOf = h)
        compose.runOnUiThread { graph.value = h.graph }
        openChat(); until { h.graph.runs.trackers.value.isNotEmpty() }
        run.finish(output = "Disk is fine.", usage = local.timedUsage())
        waitFor("Disk is fine."); until(15_000) { h.graph.runs.trackers.value.isEmpty() }; until { replies() == 2 }
        openDetails(); more()
        waitFor("Total time"); assertTrue(!has("Time to first text"))
    }
}
