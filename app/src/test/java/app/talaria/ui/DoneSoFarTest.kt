package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import app.talaria.fake.FakeHermes
import app.talaria.run.LogItem
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.run.StepStatus
import app.talaria.ui.chat.doneSoFar
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

/** A task that says nothing while it works shows the last few steps it has done, under the live line (1.10.1, #113). */
class DoneSoFarTest : UiTest() {
    /** Send waits 0.8 s after what it does has changed by itself (WRITE-2). */
    private fun pause() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(900); compose.waitForIdle() }

    private fun press(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle() }

    /** Opens "Web server" on the fake, sends [text], and returns once its run has started. */
    private fun startRun(text: String = "Update the server"): FakeHermes.Run {
        val s = local.newSession("Web server")
        h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() && hasTag("liveLine") && h.graph.runs.trackers.value.single().state.value.runId != null }; pause()
        return local.runs.values.single().also { check(it.sessionId == s.id) }
    }

    private fun tool(id: String, status: StepStatus = StepStatus.Ok) = LogItem.Tool(id, "terminal", "step $id", status)
    private val working = RunUi("l", "a", "s", runId = "r", userText = "hi", phase = RunPhase.Running)

    @Test fun doneSoFarNeedsThreeFinishedStepsAClosedLogAndNothingSaid() {
        val three = working.copy(log = listOf(tool("1"), tool("2", StepStatus.Fail), tool("3"), tool("4", StepStatus.Running)))
        assertEquals(listOf("1", "2", "3"), doneSoFar(three, logOpen = false).map { it.id })
        assertEquals("the newest three", listOf("2", "3", "5"), doneSoFar(three.copy(log = three.log + tool("5")), false).map { it.id })
        assertTrue("two aren't enough", doneSoFar(working.copy(log = listOf(tool("1"), tool("2"), tool("3", StepStatus.Running))), false).isEmpty())
        assertTrue("the log is open", doneSoFar(three, logOpen = true).isEmpty())
        assertTrue("it said something", doneSoFar(three.copy(commentary = "Halfway there."), false).isEmpty())
        assertTrue("the answer is coming", doneSoFar(three.copy(answer = "All done"), false).isEmpty())
        assertTrue("it ended", doneSoFar(three.copy(outcome = RunPhase.Done), false).isEmpty())
    }

    /** A model that says nothing while it works: the last few steps show under the live line, until it speaks. Never opens the log. */
    @Test fun aSilentTaskShowsWhatItHasDoneUntilItSaysSomething() {
        val run = startRun()
        run.toolStart("c1", "terminal", "docker ps"); run.toolDone("c1", "terminal")
        run.toolStart("c2", "terminal", "apt update"); run.toolDone("c2", "terminal")
        until { has(" · 2 steps") }
        assertFalse("two steps aren't enough", hasTag("doneSoFar"))
        run.toolStart("c3", "terminal", "df -h"); run.toolDone("c3", "terminal")
        run.toolStart("c4", "terminal", "apt upgrade -y")
        until { hasTag("doneSoFar") }
        val trail = compose.onNodeWithTag("doneSoFar", useUnmergedTree = true).fetchSemanticsNode()
        val said = trail.config[SemanticsProperties.ContentDescription].single()
        assertTrue(said, said.startsWith("Done so far:") && "docker ps" in said && "df -h" in said)
        assertEquals("the log stays closed", "Collapsed", compose.onNodeWithTag("logHeader").fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        assertEquals("no live announcement", null, trail.config.getOrElseNullable(SemanticsProperties.LiveRegion) { null })
        // Its own words take the trail's place.
        run.emit("message.interim", buildJsonObject { put("text", "Containers are fine; upgrading packages next.") })
        until { hasTag("commentary") }
        assertFalse(hasTag("doneSoFar"))
        assertEquals(1, local.runs.size)
        press("logHeader") // the work log still has every step and the note
        until { has("Containers are fine") && has("docker ps") }
    }
}
