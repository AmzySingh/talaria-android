package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.JsonPrimitive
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

/** 1.8 (#37) on screen: the plan with a finished task, and a file change coloured wherever its output shows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class OneEightTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }
    override fun has(t: String) = compose.onAllNodes(hasText(t, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    /** The colour on [line] in the text that shows it. */
    private fun colourOf(line: String) = compose.onAllNodes(hasText(line, substring = true), useUnmergedTree = true).fetchSemanticsNodes().flatMap { n ->
        n.config.getOrNull(SemanticsProperties.Text).orEmpty().flatMap { t -> val i = t.text.indexOf(line); t.spanStyles.filter { i >= 0 && it.start <= i && it.end >= i + line.length }.map { it.item.color } } }.distinct()
    private val ok get() = app.talaria.ui.theme.Palettes.dark[0].ok
    private val fail get() = app.talaria.ui.theme.Palettes.dark[0].fail

    private val plan = """{"todos": [{"id": "1", "content": "Read the logs", "status": "completed"}, {"id": "2", "content": "Fix it", "status": "in_progress"}, {"id": "3", "content": "Old idea", "status": "cancelled"}, {"id": "4", "content": "Test", "status": "pending"}],
        "summary": {"total": 4, "pending": 1, "in_progress": 1, "completed": 1, "cancelled": 1}}"""
    private fun diff(n: Int) = "--- a/x.py\n+++ b/x.py\n@@ -1,${n + 3} +1,${n + 3} @@\n one\n" + (1..n).joinToString("") { "-old $it\n+new $it\n" } + " three\n-x\n+print(\"hi\")\n"
    private val huge = "--- a/x.py\n+++ b/x.py\n@@ -1,2 +1,2 @@\n " + "z".repeat(60_000) + "\n-before\n+after\n"
    private fun patch(d: String) = """{"success": true, "diff": ${JsonPrimitive(d)}, "files_modified": ["x.py"]}"""

    private fun open() {
        val s = local.newSession("Fix the bug")
        with(local) {
            listOf(msg("user", "Fix the bug"), toolCallMsg("p", "todo_list", "{}"), toolResultMsg("p", "todo_list", plan),
                toolCallMsg("c1", "patch", """{"path": "small.py"}"""), toolResultMsg("c1", "patch", patch(diff(1))),
                toolCallMsg("c2", "patch", """{"path": "large.py"}"""), toolResultMsg("c2", "patch", patch(diff(30))),
                toolCallMsg("c3", "patch", """{"path": "huge.py"}"""), toolResultMsg("c3", "patch", patch(huge)),
                toolCallMsg("c4", "tool_call", "{}"), toolResultMsg("c4", "patch", patch(diff(31))),
                msg("assistant", "Fixed.")).forEach { s.addMessage(it) }
        }
        val h = UiHarness("Homelab" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Fix the bug") }; idle(); compose.onNodeWithText("Fix the bug").performClick(); until { has("Fixed.") }; idle()
    }
    private fun step(file: String) { compose.onAllNodes(androidx.compose.ui.test.hasContentDescription(file, substring = true))[0].performSemanticsAction(SemanticsActions.OnClick); idle() }

    @Test fun thePlanIsThereAndOpensOnATap() {
        open(); plan("1 of 3"); assertFalse("it finished", has("when it stopped")); assertTrue(has("Read the logs"))
        assertEquals(listOf("done"), compose.onAllNodes(hasText("Read the logs"), useUnmergedTree = true).fetchSemanticsNodes().map { n -> generateSequence(n) { it.parent }.firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.StateDescription) } })
    }
    /** READ-2: its count is in the line above the answer; the plan itself is the first thing among the steps. */
    private fun plan(count: String) {
        until(15_000) { has(" · plan $count") }; idle(); assertFalse("no card in the chat", hasTag("plan"))
        compose.onAllNodes(hasTestTag("logHeader") and hasText("plan", substring = true)).onLast().performSemanticsAction(SemanticsActions.OnClick); idle(); until { has("Plan · $count done") }
    }
    @Test fun aTaskThatFailedSaysSo() {
        val s = local.newSession("Fix the bug")
        val h = UiHarness("Homelab" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Fix the bug") }; idle(); compose.onNodeWithText("Fix the bug").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput("Go"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        with(local) { local.latestRun().finish("failed", output = "", usage = null, error = "The model failed.", transcript = listOf(toolCallMsg("p", "todo_list", "{}"), toolResultMsg("p", "todo_list", plan))) }
        plan("1 of 3"); assertTrue(has("Plan · 1 of 3 done when it stopped"))
    }
    @Test fun aTaskThatEndedWithoutAnAnswerSaysSo() {
        val s = local.newSession("Half done")
        with(local) { listOf(msg("user", "Fix the bug"), toolCallMsg("p", "todo_list", "{}"), toolResultMsg("p", "todo_list", plan)).forEach { s.addMessage(it) } }
        val h = UiHarness("Homelab" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Half done") }; idle(); compose.onNodeWithText("Half done").performClick(); plan("1 of 3"); assertTrue(has("Plan · 1 of 3 done when it stopped"))
    }
    private fun openSeeded(title: String, vararg rows: kotlinx.serialization.json.JsonObject) {
        val s = local.newSession(title); with(local) { rows.forEach { s.addMessage(it) } }
        val h = UiHarness("Homelab" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has(title) }; idle(); compose.onNodeWithText(title).performClick(); until { hasTag("composer") }; idle()
    }
    private val plan33 = plan.replace("in_progress", "completed").replace("pending", "completed").replace("\"completed\": 1", "\"completed\": 3")

    /** A message sent while it worked starts a turn of its own: the task's plan is its last one, and nothing says it stopped. */
    @Test fun aSteeredTaskThatFinishedSaysSo() {
        with(local) { openSeeded("Steered", msg("user", "Fix the bug"), toolCallMsg("p", "todo_list", "{}"), toolResultMsg("p", "todo_list", plan),
            msg("user", "and the tests"), toolCallMsg("q", "todo_list", "{}"), toolResultMsg("q", "todo_list", plan33), msg("assistant", "All done.")) }
        until { has("All done.") }; idle()
        plan("3 of 3"); assertFalse("no stale plan", has("1 of 3")); assertFalse(has("when it stopped"))
    }
    /** Words after it without a plan of their own: it may have gone on under them, so no "stopped" is claimed. */
    @Test fun aTurnWithMoreAfterItMakesNoClaim() {
        with(local) { openSeeded("Then more", msg("user", "Fix the bug"), toolCallMsg("p", "todo_list", "{}"), toolResultMsg("p", "todo_list", plan), msg("user", "and quickly"), msg("assistant", "Done.")) }
        until { has("Done.") }; plan("1 of 3"); assertFalse(has("when it stopped"))
    }
    /** An empty last reply is still an end. */
    @Test fun aSilentEndIsAnEnd() {
        with(local) { openSeeded("Quiet", msg("user", "Fix the bug"), toolCallMsg("p", "todo_list", "{}"), toolResultMsg("p", "todo_list", plan), msg("assistant", "[SILENT]")) }
        plan("1 of 3"); assertFalse(has("when it stopped"))
    }
    /** The agent didn't keep the reply; the phone did: after coming back to the chat, still not "stopped". */
    @Test fun aKeptReplyIsAnEnd() {
        val s = local.newSession("Kept")
        val h = UiHarness("Homelab" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Kept") }; idle(); compose.onNodeWithText("Kept").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput("Go"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        with(local) { local.latestRun().finish(output = "Fixed it here.", transcript = listOf(toolCallMsg("p", "todo_list", "{}"), toolResultMsg("p", "todo_list", plan))) }
        until(15_000) { has("Fixed it here.") && has(" · plan 1 of 3") }; idle()
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("newChat") }; idle()
        compose.onNodeWithText("Kept").performClick(); until { has("Fixed it here.") }; plan("1 of 3")
        assertFalse(has("when it stopped"))
    }
    @Test fun aBridgedChangeIsColouredInShowAll() {
        open(); compose.onNodeWithTag("logHeader").performClick(); idle(); step("tool_call")
        until { hasTag("showAll") }; compose.onAllNodes(hasTestTag("showAll"), useUnmergedTree = true)[0].performSemanticsAction(SemanticsActions.OnClick); idle()
        until { hasTag("stepOutput") && colourOf("+new 1").isNotEmpty() }; assertEquals(listOf(ok), colourOf("+new 1"))
    }
    @Test fun aShortChangeIsColouredWhereItShows() {
        open(); compose.onNodeWithTag("logHeader").performClick(); idle(); step("small.py")
        until { has("+new 1") }; assertEquals(listOf(ok), colourOf("+new 1")); assertEquals(listOf(fail), colourOf("-old 1")); assertFalse("not the raw row", has("\"success\""))
    }
    @Test fun aLongChangeIsColouredInShowAll() {
        open(); compose.onNodeWithTag("logHeader").performClick(); idle(); step("large.py")
        until { hasTag("showAll") }; compose.onAllNodes(hasTestTag("showAll"), useUnmergedTree = true)[0].performSemanticsAction(SemanticsActions.OnClick); idle()
        until { hasTag("stepOutput") && colourOf("+new 1").isNotEmpty() }; assertEquals(listOf(ok), colourOf("+new 1")); assertTrue("the rest too", has("files_modified"))
        // the same text is searched: what is on screen is found
        compose.onNodeWithTag("outputFind", useUnmergedTree = true).performTextInput("print(\"hi\")"); idle(); until { has("1 of 1") }
    }
    @Test fun aVeryLongLineIsLaidOutInPieces() {
        open(); compose.onNodeWithTag("logHeader").performClick(); idle(); step("huge.py")
        until { hasTag("showAll") }; compose.onAllNodes(hasTestTag("showAll"), useUnmergedTree = true)[0].performSemanticsAction(SemanticsActions.OnClick); idle(); until { hasTag("stepOutput") }; idle()
        val longest = compose.onAllNodes(hasTestTag("stepOutput"), useUnmergedTree = true).fetchSemanticsNodes().flatMap { n -> generateSequence(listOf(n)) { l -> l.flatMap { it.children }.ifEmpty { null } }.flatten() }
            .maxOf { it.config.getOrNull(SemanticsProperties.Text).orEmpty().sumOf { t -> t.text.length } }
        assertTrue("$longest", longest <= 2_000)
    }
}
