package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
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

/** #109 on screen: the Recorded changes pill under a reply, and a second opinion that only fills another chat's box. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ChangesOpinionTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private val office = FakeHermes()
    @After fun tearDown() { local.close(); office.close() }
    override fun has(t: String) = compose.onAllNodes(hasText(t, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun box() = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().joinToString { it.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty() }

    /** Check the actions actually offered by each visible reply's menu, including ineligible replies. */
    private fun opinionCount(): Int {
        val menus = compose.onAllNodes(hasTestTag("answerMore"), useUnmergedTree = true)
        val count = menus.fetchSemanticsNodes().size
        var opinions = 0
        repeat(count) { i ->
            menus[i].performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); idle()
            if (hasTag("secondOpinion")) opinions++
            compose.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }; idle()
        }
        return opinions
    }

    private val edit = "--- a/app.py\n+++ b/app.py\n@@ -1,3 +1,3 @@\n one\n-old line\n+new line\n three\n"
    private val created = "--- a/notes.md\n+++ b/notes.md\n@@ -0,0 +1,2 @@\n+# Notes\n+more\n"
    private fun j(s: String) = JsonPrimitive(s).toString()

    private fun open(question: String = "Fix the bug in @file:app.py") {
        val s = local.newSession("Fix the bug")
        with(local) {
            listOf(msg("user", question),
                toolCallMsg("c1", "patch", """{"path": "app.py"}"""), toolResultMsg("c1", "patch", """{"success": true, "diff": ${j(edit)}, "files_modified": ["app.py"], "lint": {"status": "error", "output": "app.py:2: SyntaxError"}}"""),
                toolCallMsg("c2", "patch", "{}"), toolResultMsg("c2", "patch", """{"success": true, "diff": ${j(created)}, "files_created": ["notes.md"]}"""),
                toolCallMsg("c3", "patch", "{}"), toolResultMsg("c3", "patch", """{"success": false, "error": "Could not find a match", "files_modified": ["never.py"]}"""),
                toolCallMsg("c4", "terminal", """{"command": "cat log | tail -n 5"}"""), toolResultMsg("c4", "terminal", """{"output": "secret tool output", "exit_code": 0}"""),
                msg("assistant", "Fixed it. See @url:https://example.com/x")).forEach { s.addMessage(it) }
        }
        val h = UiHarness("Homelab" to local, "Office" to office); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Fix the bug") }; idle(); compose.onNodeWithText("Fix the bug").performClick(); until { has("Fixed it.") }; idle()
    }

    @Test fun theChangesAreUnderTheReplyAndOpenFileByFile() {
        open(); until { hasTag("changes") }
        assertTrue(has("2 files"))
        compose.onNodeWithTag("changes", useUnmergedTree = true).assertHeightIsAtLeast(48.dp).performClick(); idle()
        until { has("notes.md") }
        assertFalse("a failed patch changed nothing", has("never.py"))
        assertTrue(has("The linter found a problem"))
        assertFalse("closed until tapped", has("+new line"))
        compose.onAllNodes(hasTestTag("change"), useUnmergedTree = true)[0].performClick(); idle() // app.py: in the order the task changed them
        until { hasTag("stepOutput") && has("+new line") }; assertTrue(has("SyntaxError"))
    }

    /** Review round 1: a file Hermes named with a lint problem but no diff still opens, to the linter's words. */
    @Test fun aLintProblemWithoutADiffOpens() {
        val s = local.newSession("Tidy the config")
        with(local) {
            listOf(msg("user", "Tidy the config"), toolCallMsg("c1", "patch", "{}"),
                toolResultMsg("c1", "patch", """{"success": true, "diff": "", "files_modified": ["conf.py"], "lint": {"status": "error", "output": "conf.py:1: E999"}}"""),
                msg("assistant", "Tidied.")).forEach { s.addMessage(it) }
        }
        val h = UiHarness("Homelab" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Tidy the config") }; idle(); compose.onNodeWithText("Tidy the config").performClick(); until { hasTag("changes") }; idle()
        compose.onNodeWithTag("changes", useUnmergedTree = true).performClick(); idle(); until { hasTag("change") }
        compose.onAllNodes(hasTestTag("change"), useUnmergedTree = true)[0].performClick(); idle()
        until { hasTag("stepOutput") && has("conf.py:1: E999") }
    }

    /** Review round 1: the reply's pill says it in words, singular where it is one. */
    @Test fun countsAreReadOutInWords() {
        assertEquals("1 line added, 1 removed", app.talaria.ui.chat.countWords(1, 1))
        assertEquals("12 lines added, 3 removed", app.talaria.ui.chat.countWords(12, 3))
        open(); until { hasTag("changes") }
        assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Recorded changes, 2 files, 3 lines added, 1 removed"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
    }

    /** Review round 1: two addresses, in words. Two loopback ports can be two tunnels to anywhere. */
    @Test fun whereItGoesInWords() {
        assertEquals(null, app.talaria.ui.chat.elsewhere("http://10.0.0.5:8642", "http://10.0.0.5:8643"))
        assertEquals("On another machine than", app.talaria.ui.chat.elsewhere("http://10.0.0.5:8642", "https://box.tail1.ts.net"))
        assertEquals("It may be on another machine than", app.talaria.ui.chat.elsewhere("http://127.0.0.1:8642", "http://localhost:9000"))
        assertEquals(null, app.talaria.ui.chat.elsewhere("http://127.0.0.1:8642", "http://localhost:8642"))
    }

    @Test fun aSecondOpinionShowsWhatGoesAndOnlyFillsANewChat() {
        open(); compose.onNodeWithTag("answerMore").performClick(); idle(); until { hasTag("secondOpinion") }
        compose.onNodeWithTag("secondOpinion", useUnmergedTree = true).assertHeightIsAtLeast(48.dp).performClick(); idle()
        until { hasTag("opinionPreview") }
        val preview = compose.onNodeWithTag("opinionPreview", useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)!!.joinToString("") { it.text }
        assertTrue(preview, preview.contains("Fix the bug in ＠file:app.py") && preview.contains("See ＠url:https://example.com/x"))
        assertFalse("no reference stays live", Regex("@(file|url):").containsMatchIn(preview))
        assertFalse("no tool output", preview.contains("secret tool output") || preview.contains("tail -n 5"))
        val where = compose.onNodeWithTag("opinionWhere", useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)!!.joinToString { it.text }
        assertEquals("two local ports may be two tunnels", "It may be on another machine than Homelab. Attachments and steps are left out.", where); assertTrue("the only other agent", has("Ask Office"))
        compose.onNodeWithTag("opinionOpen", useUnmergedTree = true).assertHeightIsAtLeast(48.dp).performClick(); idle()
        until { box() == preview }
        assertTrue("nothing sent anywhere", office.runs.isEmpty() && local.runs.isEmpty())
        // Sent from there, it goes to the agent picked, in a chat of its own: this chat is as it was.
        compose.onNodeWithTag("send").performClick()
        until { office.runs.isNotEmpty() }
        assertEquals(preview, office.runs.values.single().input)
        assertTrue(local.runs.isEmpty())
    }

    /** Review round 1: only under a whole reply. Not one cut at the length limit, one Hermes says failed, a helper's result, or a stopped one. */
    @Test fun noSecondOpinionOnAReplyThatIsntWhole() {
        val s = local.newSession("Mixed")
        with(local) {
            fun row(json: String) = kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject
            listOf(msg("user", "Write it"), row("""{"role": "assistant", "content": "Part one", "finish_reason": "length"}"""),
                msg("user", "Fix it"), msg("assistant", "Working on it"), row("""{"role": "assistant", "content": "Your request was not processed.", "display_kind": "failed_turn"}"""),
                row("""{"role": "user", "content": "[helper done] deleg_0a1b result", "display_kind": "async_delegation_complete"}"""), msg("assistant", "The helper finished."),
                msg("user", "Thanks"), msg("assistant", "Welcome.")).forEach { s.addMessage(it) }
        }
        val h = UiHarness("Homelab" to local, "Office" to office); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Mixed") }; idle(); compose.onNodeWithText("Mixed").performClick(); until { has("Welcome.") }; idle()
        assertEquals("only under the whole one", 1, opinionCount())
        // Stopped: none while it shows, and none once it is in the history.
        compose.onNodeWithTag("composer").performTextInput("Go on"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        local.latestRun().delta("Half an ans"); until { has("Half an ans") }
        local.latestRun().finish("cancelled", output = "", usage = null, transcript = listOf(local.msg("assistant", "Half an ans")))
        until { !hasTag("liveLine") }; idle()
        assertEquals(1, opinionCount())
    }
}
