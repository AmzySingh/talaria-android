package app.talaria.ui

import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import app.talaria.fake.FakeHermes
import app.talaria.history.FileChange
import app.talaria.ui.chat.ChangesSheet
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Sheets over a chat: they say that something waits, take back a message waiting to go, keep the list place, and show an undelivered message in full. */
class SheetsOverChatTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private fun press(n: SemanticsNodeInteraction) { n.performSemanticsAction(SemanticsActions.OnClick) }
    private fun tap(tag: String) { press(node(tag)); idle() }
    private fun back() { compose.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() } }
    private fun heading(n: androidx.compose.ui.semantics.SemanticsNode) = n.config.getOrNull(SemanticsProperties.Heading) != null
    override val timing = QUICK.copy(sendBackoffMs = listOf(400, 600, 800), undoMs = 1500)
    private fun show() { h = UiHarness("Homelab" to local, timing = timing); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { hasTag("newChat") }; idle() }
    private fun open(title: String) { until { drawn(title) }; compose.onNodeWithText(title).performClick(); until { hasTag("composer") }; idle() }
    /** The chat open with a task working in it. */
    private fun start(title: String = "Web server"): FakeHermes.Run {
        val s = local.newSession(title); if (!started) show(); open(title)
        compose.onNodeWithTag("composer").performTextInput("Restart nginx"); compose.onNodeWithTag("send").performClick()
        until { local.runs.values.any { it.sessionId == s.id } && hasTag("liveLine") }; idle()
        return local.runs.values.last { it.sessionId == s.id }
    }
    /** Not waited for on the main thread: a write by the working task that is before it needs that thread, and both would wait for ever. */
    private fun undoSend() { h.scope.launch { h.graph.store.updateAgent("agent-0") { it.copy(undoSend = true) } }; until { h.graph.agents.value.single().undoSend }; idle() }
    /** Longer than Undo waits (its clock is real time). */
    private fun pastUndo() { val end = System.currentTimeMillis() + 2300; until(6000) { System.currentTimeMillis() >= end } }

    @Test fun aSheetSaysAnApprovalWaitsAndOneTapShowsIt() {
        val run = start(); compose.openSavedAnswers(); until { drawn("Saved copies for this agent") }; idle()
        assertFalse(hasTag("sheetWaiting"))
        run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("sheetWaiting") }
        assertTrue("nothing closed by itself", drawn("Saved copies for this agent"))
        node("sheetWaiting").assertHeightIsAtLeast(48.dp); tap("sheetWaiting")
        until { !drawn("Saved copies for this agent") && hasTag("approvalCard") }; assertTrue(local.answers.isEmpty())
    }
    /** Read aloud: the spot was there before, is a live region, and gets the words itself (a line that only appears may not be read). */
    @Test fun theSheetsLineIsSpoken() {
        val run = start(); compose.openSavedAnswers(); until { drawn("Saved copies for this agent") }; idle()
        val spots = compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion), useUnmergedTree = true).fetchSemanticsNodes().filter { it.size.height > 0 }.map { it.id }.toSet()
        run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("sheetWaiting") }
        val n = node("sheetWaiting").fetchSemanticsNode()
        assertTrue("it was there already", n.id in spots)
        assertEquals(androidx.compose.ui.semantics.LiveRegionMode.Polite, n.config.getOrNull(SemanticsProperties.LiveRegion))
        assertEquals("Waiting for you · tap to see", n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(""))
        assertEquals("one stop, not two", emptyList<Any>(), n.children.flatMap { it.config })
    }
    @Test fun aSheetOpenedOverAWaitingApprovalSaysNothing() {
        val run = start(); run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("approvalCard") }; idle()
        compose.openSavedAnswers(); until { drawn("Saved copies for this agent") }; idle()
        assertFalse("the owner opened it over the card", hasTag("sheetWaiting"))
    }

    private fun box() = compose.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    private fun answered(title: String, reply: String) = with(local) { newSession(title).also { it.addMessage(msg("user", "How?")); it.addMessage(msg("assistant", reply)) } }

    @Test fun theSourcesSheetTakesBackAWaitingSend() {
        answered("Prices", "Prices went up.\n\nSources: [Disk prices](https://example.com/a), [Why](https://example.org/b)"); show(); undoSend(); open("Prices"); until { hasTag("sources") }
        compose.onNodeWithTag("composer").performTextInput("wait for me"); compose.onNodeWithTag("send").performClick(); compose.waitForIdle(); assertTrue(hasTag("undoSend"))
        tap("sources"); until { hasTag("sourceList") }; pastUndo()
        assertTrue("never sent behind the sheet", local.runs.isEmpty()); assertEquals("still in the box", "wait for me", box())
    }
    @Test fun theTasksSheetTakesBackAWaitingSend() {
        answered("Prices", "Prices went up."); start(); press(compose.onAllNodes(hasContentDescription("Back to chats"))[0]); until { hasTag("newChat") }; idle()
        undoSend(); open("Prices"); until { hasTag("needsYou") }
        compose.onNodeWithTag("composer").performTextInput("wait for me"); compose.onNodeWithTag("send").performClick(); compose.waitForIdle(); assertTrue(hasTag("undoSend"))
        tap("needsYou"); until { hasTag("tasksTitle") }; pastUndo()
        assertEquals("only the first task", 1, local.runs.size); assertEquals("still in the box", "wait for me", box())
    }

    @Test fun twoChangesWithOnePathAreTwoRows() {
        val c = FileChange("docs/README.md", FileChange.Kind.Edited, 1, 0, "+a\n", null)
        compose.setContent { TalariaTheme { ChangesSheet(listOf(c, c.copy(diff = "+b\n")), onOpen = {}, onDismiss = {}) } }
        until { hasTag("changeList") }; idle()
        assertEquals(2, compose.onAllNodes(hasTestTag("change"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test fun theSourcesTitleIsAHeading() {
        val cited = app.talaria.links.CitedReply("x", listOf(app.talaria.links.Source(app.talaria.links.WebAddress.parse("https://example.com/a")!!, "A page")), emptyList())
        compose.setContent { TalariaTheme { app.talaria.ui.chat.SourcesSheet(cited) {} } }; until { hasTag("sourceList") }
        assertTrue(heading(compose.onNodeWithText("Sources").fetchSemanticsNode()))
    }

    @Test fun closingOneFilesChangesGoesBackToTheSamePlaceInTheList() {
        fun j(s: String) = kotlinx.serialization.json.JsonPrimitive(s).toString()
        val diff = (10..59).joinToString("") { n -> "--- a/file$n.txt\n+++ b/file$n.txt\n@@ -1 +1 @@\n-a\n+b\n" }
        with(local) { newSession("Tidy").also { s -> listOf(msg("user", "Tidy"), toolCallMsg("c1", "patch", "{}"), toolResultMsg("c1", "patch", """{"success": true, "diff": ${j(diff)}}"""), msg("assistant", "Tidied.")).forEach { s.addMessage(it) } } }
        show(); open("Tidy"); until { hasTag("changes") }; tap("changes"); until { hasTag("changeList") }
        node("changeList").performScrollToIndex(49); idle(); assertTrue(drawn("file59.txt"))
        press(compose.onAllNodes(hasTestTag("change") and androidx.compose.ui.test.hasAnyDescendant(hasText("file59.txt")), useUnmergedTree = true)[0]); idle(); until { hasTag("stepOutput") }
        back(); idle(); until { hasTag("changeList") }
        assertTrue("still at the end of the list", drawn("file59.txt"))
    }

    @Test fun allOfAnUndeliveredMessageCanBeReadFirst() {
        val words = (1..10).joinToString("\n") { "Undelivered line $it" }
        val run = start(); run.pendingSteer = words; run.finish(output = "Done."); until { hasTag("undeliveredChip") }; idle()
        node("undeliveredOpen").assertHeightIsAtLeast(48.dp); tap("undeliveredOpen"); until { hasTag("queuedText") }
        assertEquals(words, node("queuedText").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text })
        assertEquals("nothing sent by reading", 1, local.runs.size)
        tap("queuedTakeBack"); until { local.runs.size == 2 }; assertEquals(words, local.latestRun().input); idle(); assertFalse(hasTag("queuedText"))
    }
}
