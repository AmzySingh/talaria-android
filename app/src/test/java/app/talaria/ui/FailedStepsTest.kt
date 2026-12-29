package app.talaria.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import app.talaria.fake.FakeHermes
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import app.talaria.ui.chat.WorkLog
import app.talaria.ui.chat.doneTitle
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Failed steps: the count opens only them, in the log and in a chat (1.10.0, #106). */
class FailedStepsTest : UiTest() {
    /** Opens "Web server" on the fake, sends [text], and returns once its run has started. */
    private fun startRun(text: String = "Check the disks"): FakeHermes.Run {
        val s = local.newSession("Web server"); h = UiHarness("Local" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() && hasTag("liveLine") }; return local.runs.values.single().also { check(it.sessionId == s.id) }
    }

    private val steps = listOf(
        LogItem.Tool("a", "terminal", "ls /srv", StepStatus.Ok),
        LogItem.Tool("b", "terminal", "make build", StepStatus.Fail, output = "exit 2"),
        LogItem.Tool("c", "read_file", "notes.txt", StepStatus.Ok),
        LogItem.Tool("d", "terminal", "rm cache", StepStatus.Fail),
    )

    @Test fun theFailedCountOpensOnlyTheFailedSteps() {
        var open by mutableStateOf(false); var only by mutableStateOf(false)
        compose.setContent { TalariaTheme { WorkLog(steps, false, doneTitle(61_000, 4, 2, false), null, null, open, { open = !open }, { false }, {}, failedOnly = only, onFailedOnly = { only = it }) } }
        assertTrue(texts(), has("Worked for 1m 1s · 4 steps")); assertTrue(hasTag("failedSteps"))
        // Review: a button of its own beside the header, not inside it, and big enough for a finger.
        compose.onNodeWithTag("logHeader", useUnmergedTree = true).assert(androidx.compose.ui.test.hasAnyDescendant(hasTestTag("failedSteps")).not())
        compose.onNodeWithTag("failedSteps", useUnmergedTree = true).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        compose.onNodeWithTag("failedSteps", useUnmergedTree = true).performClick(); compose.waitForIdle()
        assertTrue("opened", open); assertTrue(has("make build") && has("rm cache")); assertFalse("only failed ones", has("ls /srv") || has("notes.txt"))
        assertTrue("said what it is", has("Only the 2 failed steps"))
        compose.onNodeWithTag("allSteps").performClick(); compose.waitForIdle()
        assertTrue(has("ls /srv") && has("notes.txt") && has("make build")); assertFalse(hasTag("allSteps"))
        // Closed and opened from the header: every step again.
        compose.onNodeWithTag("failedSteps", useUnmergedTree = true).performClick(); compose.waitForIdle(); assertFalse(has("ls /srv"))
        compose.onNodeWithTag("logHeader").performClick(); compose.waitForIdle(); assertFalse(open)
        compose.onNodeWithTag("logHeader").performClick(); compose.waitForIdle(); assertTrue(has("ls /srv"))
    }

    @Test fun withNothingFailedThereIsNoButton() {
        compose.setContent { TalariaTheme { WorkLog(steps.filter { it.status == StepStatus.Ok }, false, doneTitle(1_000, 2, 0, false), null, null, false, {}, { false }, {}, onFailedOnly = {}) } }
        assertFalse(hasTag("failedSteps")); assertTrue(has("2 steps"))
    }

    /** In a chat: a finished task's failed steps, from the real log. */
    @Test fun aFinishedTaskOffersItsFailedSteps() {
        val run = startRun()
        run.toolStart("c1", "terminal", "df -h"); run.toolDone("c1", "terminal")
        run.toolStart("c2", "terminal", "smartctl -a /dev/sdz"); run.toolDone("c2", "terminal", error = true, preview = "no such device")
        local.messagesDelayMs = 2_000 // the history is slow: the tap lands on the finished task, before it is the history's
        run.finish(output = "One disk is missing.")
        until { hasTag("steps") }; assertTrue(has("2 steps · 1 failed")) // READ-2: under the reply, not in the line above it
        for (t in listOf("steps", "failedSteps")) { until { hasTag(t) }; compose.onNodeWithTag(t, useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.waitForIdle() }
        until { has("Only the failed step") }; assertTrue(has("smartctl -a /dev/sdz")); assertFalse(has("df -h"))
        assertTrue("still the live turn", h.graph.runs.trackers.value.isNotEmpty())
        // Review: and once the finished turn is the history's, it is still only the failed one.
        local.messagesDelayMs = 0
        until(15_000) { h.graph.runs.trackers.value.isEmpty() }; compose.waitForIdle()
        assertTrue(has("Only the failed step")); assertFalse(has("df -h"))
    }
}
