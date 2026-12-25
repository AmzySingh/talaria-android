package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** READ-2 (#194): a finished task has one line above its answer; its plan and steps are a tap away, from there and from under the answer. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class QuietLineTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private val font = mutableFloatStateOf(1f)
    @After fun tearDown() { local.close() }

    private fun nodes(m: SemanticsMatcher) = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes()
    override fun has(text: String) = nodes(hasText(text, substring = true)).isNotEmpty()
    private fun tag(t: String) = nodes(hasTestTag(t)).isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    /** In a sheet Robolectric doesn't deliver a touch; what the touch would do is asked for directly. */
    private fun press(t: String, at: Int = 0) { until { nodes(hasTestTag(t)).size > at }; compose.onAllNodes(hasTestTag(t), useUnmergedTree = true)[at].performSemanticsAction(SemanticsActions.OnClick); idle() }
    private fun words(t: String, at: Int = 0): String = compose.onAllNodes(hasTestTag(t))[at].fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text }
    private fun inSheet(text: String) = nodes(hasText(text, substring = true) and hasAnyAncestor(hasTestTag("stepsSheet"))).isNotEmpty()
    private fun top(m: SemanticsMatcher) = nodes(m).last().positionInRoot.y
    private fun step(label: String) = compose.onNode(hasContentDescription(label, substring = true) and hasAnyAncestor(hasTestTag("stepsSheet"))).performSemanticsAction(SemanticsActions.OnClick).also { idle() }
    private fun back() { compose.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }; idle() }
    private fun closeSheet() { back(); until { !tag("stepsSheet") }; idle() }

    private val plan = """{"todos": [{"id": "1", "content": "Read the logs", "status": "completed"}, {"id": "2", "content": "Fix it", "status": "in_progress"}, {"id": "3", "content": "Test", "status": "pending"}], "summary": {"total": 3, "pending": 1, "in_progress": 1, "completed": 1, "cancelled": 0}}"""
    private fun ran(id: String, command: String, output: String = "ok", error: String? = null) = with(local) {
        listOf(toolCallMsg(id, "terminal", """{"command": ${JsonPrimitive(command)}}"""), toolResultMsg(id, "terminal", """{"output": ${JsonPrimitive(output)}, "exit_code": ${if (error == null) 0 else 100}, "error": ${error?.let { JsonPrimitive(it).toString() }}}"""))
    }
    private fun planned(id: String = "p") = with(local) { listOf(toolCallMsg(id, "todo_list", "{}"), toolResultMsg(id, "todo_list", plan)) }
    private fun patched(id: String = "f") = with(local) { listOf(toolCallMsg(id, "patch", """{"path": "web.yml"}"""), toolResultMsg(id, "patch", """{"success": true, "diff": "--- a/web.yml\n+++ b/web.yml\n@@ -1,2 +1,2 @@\n one\n-old\n+new\n", "files_modified": ["web.yml"]}""")) }
    private fun chat(vararg rows: JsonObject) { val s = local.newSession("Web server"); with(local) { rows.forEach { s.addMessage(it) } } }
    private fun open(shown: String) {
        h = UiHarness("Homelab" to local)
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font.floatValue)) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { has("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { has(shown) }; idle()
    }
    private fun user(t: String) = local.msg("user", t)
    private fun agent(t: String) = local.msg("assistant", t)
    private fun send(t: String): FakeHermes.Run { val n = local.runs.size; compose.onNodeWithTag("composer").performTextInput(t); compose.onNodeWithTag("send").performClick(); until { local.runs.size > n && tag("liveLine") }; return local.latestRun() }

    /** What the owner sees between question and answer, and below it. */
    @Test fun oneLineAboveTheAnswerAndTheEvidenceBelowIt() {
        chat(user("Fix it"), *planned().toTypedArray(), *ran("a", "df -h").toTypedArray(), *ran("b", "apt-get update", "", "No lock").toTypedArray(), *patched().toTypedArray(), agent("Fixed it.\n\nSources: [The notes](https://example.com/notes)"))
        open("Fixed it")
        assertFalse("no card for the plan", tag("plan"))
        assertTrue(words("logHeader"), Regex("Worked( for \\S+)? · 4 steps · plan 1 of 3").matches(words("logHeader")))
        assertFalse("what failed is said below", tag("failedSteps"))
        assertEquals("4 steps · 1 failed", words("steps"))
        for (w in listOf("1 file", "+1 −1", "1 source")) assertTrue(w, has(w)); assertFalse(has("Recorded changes"))
        val row = listOf("steps", "changes", "sources").map { compose.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot }
        assertTrue("in this order: $row", row.zipWithNext().all { (a, b) -> b.top >= a.bottom || b.top == a.top && b.left >= a.right })
        assertTrue("below the answer", row.all { it.top > top(hasTestTag("answer")) })
        for (t in listOf("steps", "changes", "sources")) compose.onNodeWithTag(t).assertHeightIsAtLeast(48.dp)
    }

    @Test fun bothOpenThePlanAndTheStepsInASheetAndTheChatStaysAsItIs() {
        chat(user("Fix it"), *planned().toTypedArray(), *ran("a", "df -h").toTypedArray(), *ran("b", "uptime").toTypedArray(), agent("Fixed it."))
        open("Fixed it."); val line = top(hasTestTag("logHeader")); val answer = top(hasTestTag("answer"))
        for (from in listOf("logHeader", "steps")) {
            press(from); until { tag("stepsSheet") }
            assertTrue(from, inSheet("3 steps") && inSheet("Plan · 1 of 3 done") && inSheet("Read the logs") && inSheet("df -h") && inSheet("uptime"))
            assertTrue("the plan first", top(hasTestTag("plan")) < top(hasContentDescription("Ran df -h", substring = true)))
            assertEquals("nothing opened in the chat", line, top(hasTestTag("logHeader")), 1f); assertEquals(answer, top(hasTestTag("answer")), 1f)
            closeSheet()
        }
    }

    /** Its calls were in rows that aren't here: there is nothing to look up, so the plan stays where it can be seen. */
    @Test fun aPlanWithoutStepsKeepsItsCard() {
        chat(user("Fix it"), local.toolResultMsg("gone", "todo_list", plan), agent("Fixed it."))
        open("Fixed it."); assertTrue(tag("plan") && has("Plan · 1 of 3 done")); assertFalse(tag("steps")); assertFalse(has("plan 1 of 3"))
    }

    /** No answer, so nothing below it: the line itself says what failed, and that opens only those. */
    @Test fun withoutAnAnswerTheLineSaysWhatFailed() {
        chat(user("Fix it"), *ran("a", "df -h").toTypedArray(), *ran("b", "apt-get update", "", "No lock").toTypedArray())
        open("Fix it"); until { tag("failedSteps") }; assertFalse(tag("steps"))
        press("failedSteps"); until { tag("stepsSheet") }
        assertTrue(inSheet("Only the failed step") && inSheet("apt-get update")); assertFalse(inSheet("df -h"))
        press("allSteps"); assertTrue(inSheet("df -h") && inSheet("apt-get update")); assertFalse(inSheet("Only the failed step"))
    }

    /** From the end of a reply, the first failed step is two taps away. */
    @Test fun theFailedStepsAreTwoTapsFromTheEndOfTheReply() {
        chat(user("Fix it"), *ran("a", "df -h").toTypedArray(), *ran("b", "apt-get update", "", "No lock").toTypedArray(), agent("Fixed it."))
        open("Fixed it."); press("steps"); assertTrue(inSheet("df -h")); press("failedSteps")
        assertTrue(inSheet("apt-get update")); assertFalse(inSheet("df -h")); closeSheet()
        press("steps"); assertTrue("opened again: all of them", inSheet("df -h"))
    }

    @Test fun aStepHasItsWholeCommandAndItsOutputInFullLeadsBackToTheSteps() {
        val command = "cd /srv/stack &&\ndocker compose up -d"
        chat(user("Fix it"), *ran("a", "uptime").toTypedArray(), *ran("b", command, (1..900).joinToString("\n") { "line $it" }).toTypedArray(), agent("Fixed it."))
        open("Fixed it."); press("steps"); step("docker compose")
        assertEquals(command, words("stepCommand")); assertTrue(nodes(hasContentDescription("Copy the command")).isNotEmpty())
        press("showAll"); until { tag("stepOutput") }; assertFalse(tag("stepsSheet"))
        back(); until { tag("stepsSheet") }; idle()
        assertTrue("still open there", tag("stepCommand")); closeSheet(); assertTrue(has("Fixed it."))
    }

    @Test fun chaptersAreInTheSheet() {
        chat(user("Fix it"), local.toolCallMsg("a", "terminal", """{"command": "docker ps"}""", "Looking first."), local.toolResultMsg("a", "terminal", """{"output": "x", "exit_code": 0}"""),
            local.toolCallMsg("b", "terminal", """{"command": "apt upgrade"}""", "Now the upgrade."), local.toolResultMsg("b", "terminal", """{"output": "", "exit_code": 100, "error": "No lock"}"""), agent("Fixed it."))
        open("Fixed it."); press("logHeader"); until { tag("stepsSheet") }
        assertTrue(inSheet("Looking first.") && inSheet("Now the upgrade.") && inSheet("1 step · 1 failed")); assertFalse(inSheet("docker ps")); assertTrue("a failure stays in sight", inSheet("apt upgrade"))
        press("chapter"); assertTrue(inSheet("docker ps"))
    }

    /** #223: words added to a task cut it in two: each answer has its own steps. */
    @Test fun theCountsBelongToTheRightAnswer() {
        chat(user("Check the disks"), *ran("a", "df -h").toTypedArray(), *ran("b", "lsblk").toTypedArray(), agent("The disks are fine."), local.steerRow("Also check /var"), *ran("c", "du -sh /var", "", "No access").toTypedArray(), agent("I can't read /var."))
        open("I can't read /var."); assertEquals(listOf("2 steps", "1 step · 1 failed"), listOf(words("steps", 0), words("steps", 1)).sortedDescending())
        val first = if (words("steps", 0) == "2 steps") 0 else 1
        press("steps", first); assertTrue(inSheet("df -h") && inSheet("lsblk")); assertFalse(inSheet("du -sh")); closeSheet()
        press("steps", 1 - first); assertTrue(inSheet("du -sh")); assertFalse(inSheet("df -h"))
    }

    // ---- from a task at work to a finished one ----

    /** The moment it ends it looks as it does in the history: nothing on the screen moves when it goes there. Only the plan's count joins the line then: Hermes doesn't send a plan whole while a task runs. */
    @Test fun nothingMovesWhenAFinishedTaskGoesToTheHistory() {
        chat(user("Hello"), agent("Hi there.")); open("Hi there.")
        val run = send("Fix it"); run.toolStart("a", "terminal", "df -h"); run.toolDone("a", "terminal"); run.toolStart("b", "terminal", "apt-get update"); run.toolDone("b", "terminal"); run.toolStart("p", "todo_list", "planning 3 task(s)"); run.toolDone("p", "todo_list"); until { has("3 steps") }
        assertFalse("while it works, as before", tag("steps"))
        local.messagesDelayMs = 8_000
        run.finish(output = "Fixed it.", transcript = ran("a", "df -h") + ran("b", "apt-get update") + planned() + agent("Fixed it."))
        until { tag("steps") }; idle(); assertTrue("still the live one", h.graph.runs.trackers.value.isNotEmpty()); assertEquals("3 steps", words("steps")); assertFalse("not known yet", has("plan 1 of 3"))
        fun places() = listOf("logHeader", "answer", "steps", "copyAnswer").map { top(hasTestTag(it)) }
        val before = places(); press("steps"); assertTrue(inSheet("df -h"))
        local.messagesDelayMs = 0; until(20_000) { h.graph.runs.trackers.value.isEmpty() }; idle()
        assertTrue("the sheet stays as it was", inSheet("df -h") && inSheet("apt-get update")); closeSheet(); assertTrue(words("logHeader", nodes(hasTestTag("logHeader")).lastIndex), has("· 3 steps · plan 1 of 3")); assertFalse("no card", tag("plan"))
        for ((a, b) in before.zip(places())) assertEquals("$before ${places()}", a, b, 1f)
    }

    /** Read in the chat while it ran, the steps stay there until they are closed; from then on they open in the sheet. */
    @Test fun aLogLeftOpenStaysUntilItIsClosed() {
        chat(user("Hello"), agent("Hi there. " + "More words about it. ".repeat(120))); open("Hi there.") // more than the screen holds
        val run = send("Fix it"); run.toolStart("a", "terminal", "df -h"); run.toolDone("a", "terminal"); until { has("1 step") }
        press("logHeader"); until { nodes(hasContentDescription("Ran df -h", substring = true)).isNotEmpty() }; assertFalse(tag("stepsSheet"))
        run.finish(output = "Fixed it.", transcript = planned() + ran("a", "df -h") + agent("Fixed it.")); until(20_000) { has("Fixed it.") && h.graph.runs.trackers.value.isEmpty() }; idle()
        fun here() = nodes(hasContentDescription("Ran df -h", substring = true)).isNotEmpty()
        assertTrue("still open", here()); assertFalse(tag("stepsSheet"))
        // A little above the end: at the very end there is nothing below to fill the room that closing leaves.
        compose.onNodeWithTag("conversation").performTouchInput { down(center); repeat(8) { moveBy(androidx.compose.ui.geometry.Offset(0f, 50f)) }; advanceEventTime(500); up() }; idle()
        val y = nodes(hasTestTag("logHeader")).last().positionInRoot.y
        press("logHeader", nodes(hasTestTag("logHeader")).lastIndex); idle(); assertFalse(here()); assertFalse(tag("stepsSheet")); assertEquals("closed under the finger", y, nodes(hasTestTag("logHeader")).last().positionInRoot.y, 4f)
        press("logHeader", nodes(hasTestTag("logHeader")).lastIndex); until { tag("stepsSheet") }; assertTrue(inSheet("df -h") && inSheet("Read the logs"))
    }

    @Config(qualifiers = "w320dp-h640dp-night-xhdpi")
    @Test fun nothingIsCutOffOnASmallPhoneWithLargeText() {
        font.floatValue = 2f
        chat(user("Fix it"), *planned().toTypedArray(), *ran("a", "df -h").toTypedArray(), *ran("b", "apt-get update", "", "No lock").toTypedArray(), *patched().toTypedArray(), agent("Fixed it."))
        open("Fixed it.")
        fun whole(m: SemanticsMatcher, from: String) { val out = mutableListOf<TextLayoutResult>(); compose.onNode(m, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(out) }; val l = out.single(); assertFalse(from, l.didOverflowHeight || (0 until l.lineCount).any { l.getLineRight(it) > l.size.width + 1f }) } // the width the text was offered can be more than it takes
        whole(hasText("4 steps · 1 failed"), "steps"); whole(hasText("1 file"), "files"); whole(hasText("+1 −1"), "counts"); whole(hasText("· plan 1 of 3", substring = true), "line")
        val width = compose.onRoot().fetchSemanticsNode().boundsInRoot.width
        for (t in listOf("steps", "changes", "logHeader")) assertTrue(t, compose.onNodeWithTag(t).fetchSemanticsNode().boundsInRoot.right <= width)
        press("steps"); whole(hasTestTag("stepsTitle"), "title"); assertTrue(tag("failedSteps"))
        compose.onNodeWithTag("failedSteps", useUnmergedTree = true).assertHeightIsAtLeast(48.dp)
    }
}
