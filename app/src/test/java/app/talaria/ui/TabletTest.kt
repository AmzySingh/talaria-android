package app.talaria.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import app.talaria.fake.FakeHermes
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

/** #57: on a wide screen the list and the chat side by side; Ctrl+Enter sends. A phone is as before. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w1100dp-h800dp-land-night-xhdpi", application = TestApp::class)
@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
class TabletTest {
    @get:Rule val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    private fun has(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    private fun until(ms: Long = 8000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private lateinit var h: UiHarness

    private fun show() {
        with(local) {
            newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Hello from the web server.")) }
            newSession("Backups").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Backups are fine.")) }
        }
        h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") && has("Backups") }
    }

    @Test fun nothingOpenSaysSoBesideTheList() {
        show()
        assertTrue(hasTag("chatPlaceholder"))
    }

    @Test fun aChatOpensBesideTheListAndAnotherReplacesIt() {
        show()
        compose.onNodeWithText("Web server").performClick(); until { has("Hello from the web server.") }
        assertTrue("the list stays", hasTag("listPane")); assertFalse(hasTag("chatPlaceholder"))
        compose.onNodeWithText("Backups").performClick(); until { has("Backups are fine.") }
        assertFalse("the first chat was replaced", has("Hello from the web server."))
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("chatPlaceholder") }
        assertTrue("Back goes to the list, not the chat before", !has("Hello from the web server."))
    }

    /** Turning, folding or resizing across 840 dp only resizes: the open chat keeps its state (here: Find open). */
    @Test fun crossingTheWidthKeepsTheChat() {
        with(local) { newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Hello from the web server.")) } }
        h = UiHarness("Local" to local)
        val width = androidx.compose.runtime.mutableIntStateOf(1100)
        compose.setContent {
            val base = androidx.compose.ui.platform.LocalConfiguration.current
            val conf = android.content.res.Configuration(base).apply { screenWidthDp = width.intValue }
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalConfiguration provides conf) { TalariaTheme { TalariaRoot(h.graph) } }
        }
        until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { has("Hello from the web server.") }
        compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Find in chat") }; compose.onNodeWithText("Find in chat").performClick(); until { hasTag("findText") }
        width.intValue = 600; compose.waitForIdle()
        assertFalse("now one at a time", hasTag("listPane"))
        assertTrue("the same chat, Find still open", hasTag("findText"))
        width.intValue = 1100; compose.waitForIdle()
        assertTrue(hasTag("listPane") && hasTag("findText"))
    }

    /** The chat that's open, tapped again in the list: left as it is, not loaded again. */
    @Test fun theOpenChatTappedAgainStaysAsItIs() {
        show()
        compose.onNodeWithText("Web server").performClick(); until { has("Hello from the web server.") }; compose.waitForIdle(); Thread.sleep(300); compose.waitForIdle()
        val loads = local.requests.count { "/messages" in it.path }
        compose.onAllNodes(hasText("Web server") and androidx.compose.ui.test.hasClickAction())[0].performClick(); compose.waitForIdle(); Thread.sleep(300); compose.waitForIdle()
        assertEquals(loads, local.requests.count { "/messages" in it.path })
    }

    /** Deleted from the list beside it: the open chat closes. */
    @Test fun deletingTheOpenChatFromTheListClosesIt() {
        show()
        val id = local.sessions.values.first { it.title == "Web server" }.id
        compose.onNodeWithText("Web server").performClick(); until { has("Hello from the web server.") }
        compose.onNodeWithTag("row-$id").performTouchInput { longClick() }; until { has("Delete…") }
        compose.onNodeWithText("Delete…").performClick(); until { has("Delete this chat?") }
        compose.onNodeWithText("Delete").performClick()
        until { hasTag("chatPlaceholder") }
    }

    /** Archived from the list beside it: the open chat closes (as deleting does). */
    @Test fun archivingTheOpenChatFromTheListClosesIt() {
        show()
        val id = local.sessions.values.first { it.title == "Web server" }.id
        compose.onNodeWithText("Web server").performClick(); until { has("Hello from the web server.") }
        compose.onNodeWithTag("row-$id").performTouchInput { longClick() }; until { has("Archive") }
        compose.onNodeWithText("Archive").performClick()
        until { hasTag("chatPlaceholder") }
    }

    /** Archiving the open chat while its task runs asks first: Cancel leaves the chat open beside the list. */
    @Test fun cancellingTheArchiveLeavesTheChatOpen() {
        show()
        val id = local.sessions.values.first { it.title == "Backups" }.id
        compose.onNodeWithText("Backups").performClick(); until { has("Backups are fine.") }
        compose.onNodeWithTag("composer").performTextInput("and the disks?"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }; until { h.graph.runs.running("agent-0", id) != null }
        compose.onNodeWithTag("row-$id").performTouchInput { longClick() }; until { has("Archive") }
        compose.onNodeWithText("Archive").performClick(); until { hasTag("archiveCancel") }
        compose.onNodeWithTag("archiveCancel").performClick(); compose.waitForIdle(); Thread.sleep(300); compose.waitForIdle()
        assertFalse("still open", hasTag("chatPlaceholder")); assertTrue(has("Backups are fine."))
    }

    /** A reply in the chat beside it: the list looks again (a phone's list did, coming back to it). */
    @Test fun theListBesideItLooksAgainWhenATaskEnds() {
        show()
        compose.onNodeWithText("Backups").performClick(); until { has("Backups are fine.") }
        val looks = local.requests.count { it.path == "/api/sessions" }
        compose.onNodeWithTag("composer").performTextInput("and the disks?"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }; local.runs.values.single().finish(output = "Disks are fine too.")
        until { has("Disks are fine too.") }
        until { local.requests.count { it.path == "/api/sessions" } > looks }
    }

    /** HLT-1: a task that ends and is let go between two redraws still makes the list look again: ends are counted, not what is left. */
    @Test fun theListLooksAgainForATaskThatIsAlreadyLetGo() {
        show()
        compose.onNodeWithText("Backups").performClick(); until { has("Backups are fine.") }
        compose.onNodeWithTag("composer").performTextInput("and the disks?"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() && h.graph.runs.trackers.value.singleOrNull()?.state?.value?.runId != null }
        compose.onNodeWithText("Web server").performClick(); until { has("Hello from the web server.") } // Backups is on no screen now
        val until = System.currentTimeMillis() + 500; until { System.currentTimeMillis() >= until }
        val looks = local.requests.count { it.path == "/api/sessions" }
        local.runs.values.single().finish(output = "Disks are fine too.")
        val end = System.currentTimeMillis() + 10_000
        while (h.graph.runs.trackers.value.isNotEmpty() && System.currentTimeMillis() < end) Thread.sleep(20) // the main thread is busy: nothing is redrawn
        assertTrue("let go", h.graph.runs.trackers.value.isEmpty())
        until { local.requests.count { it.path == "/api/sessions" } > looks }
    }

    /** A sheet of the list's beside a waiting undo-send covers its Undo: taken back. */
    @Test fun aListSheetTakesBackAWaitingSend() {
        with(local) { newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Hello from the web server.")) } }
        h = UiHarness("Local" to local, timing = app.talaria.run.Timing(undoMs = 1500))
        h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }
        until { h.graph.agents.value.single().undoSend }
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }
        val id = local.sessions.values.single().id
        compose.onNodeWithTag("composer").performTextInput("restart nginx"); compose.onNodeWithTag("send").performClick(); compose.waitForIdle()
        assertTrue(hasTag("undoSend"))
        compose.onNodeWithTag("row-$id").performTouchInput { longClick() }
        val end = System.currentTimeMillis() + 4500; compose.waitUntil(9000) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); System.currentTimeMillis() >= end }
        assertTrue("never sent", local.runs.isEmpty())
    }

    /** 1.9.3: the list's "This task is still running" (from a swipe) covers a waiting send's Undo too: taken back. */
    @Test fun theArchiveQuestionTakesBackAWaitingSend() {
        with(local) {
            newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Hello from the web server.")) }
            newSession("Backups").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Backups are fine.")) }
        }
        h = UiHarness("Local" to local, timing = app.talaria.run.Timing(undoMs = 3000))
        h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }
        until { h.graph.agents.value.single().undoSend }
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") && has("Backups") }
        val web = local.sessions.values.first { it.title == "Web server" }.id; val backups = local.sessions.values.first { it.title == "Backups" }.id
        compose.onNodeWithTag("row-$backups").performClick(); until { has("Backups are fine.") }
        compose.onNodeWithTag("composer").performTextInput("and the disks?"); compose.onNodeWithTag("send").performClick()
        until(10_000) { h.graph.runs.running("agent-0", backups) != null } // after its own wait
        compose.onNodeWithTag("row-$web").performClick(); until { has("Hello from the web server.") }
        compose.onNodeWithTag("composer").performTextInput("restart nginx"); compose.onNodeWithTag("send").performClick(); compose.waitForIdle()
        assertTrue(hasTag("undoSend"))
        fun archiveAsked(screenReader: Boolean = false) {
            if (screenReader) { // its "Archive" action: nothing on the list moves, only the question opens
                val a = compose.onNodeWithTag("row-$backups").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.CustomActions].first { it.label == "Archive" }
                compose.runOnUiThread { a.action() }
            } else {
                if (!hasTag("swipeArchive")) compose.onNodeWithTag("row-$backups").performTouchInput { swipeLeft(durationMillis = 300) }
                until { hasTag("swipeArchive") }; compose.onNodeWithTag("swipeArchive").performClick()
            }
            until { hasTag("archiveCancel") }
            val end = System.currentTimeMillis() + 5000; compose.waitUntil(9000) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); System.currentTimeMillis() >= end }
            assertEquals("never sent", 1, local.runs.size)
        }
        archiveAsked()
        // Review: Cancel, send again, and the question a second time (from a screen reader) takes it back too
        compose.onNodeWithTag("archiveCancel").performClick(); compose.waitForIdle()
        until { has("restart nginx") }; compose.onNodeWithTag("send").performClick(); compose.waitForIdle(); until { hasTag("undoSend") }
        archiveAsked(screenReader = true)
    }

    /** A new chat, once sent, is in the list beside it. */
    @Test fun aNewChatShowsInTheListBesideIt() {
        show()
        compose.onNodeWithText("New chat").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput("check the backups"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        val id = local.runs.values.single().sessionId
        until { hasTag("row-$id") }
    }

    @Test fun ctrlEnterSends() {
        show()
        compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput("restart nginx")
        compose.onNodeWithTag("composer").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) } }
        until { local.runs.isNotEmpty() }
        assertEquals("restart nginx", local.runs.values.single().input)
    }

    /** Enter alone is a new line, as before. */
    @Test fun enterAloneDoesNotSend() {
        show()
        compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput("restart nginx")
        compose.onNodeWithTag("composer").performKeyInput { pressKey(Key.Enter) }
        compose.waitForIdle(); Thread.sleep(500); compose.waitForIdle()
        assertTrue(local.runs.isEmpty())
    }
}

/** A phone is as before: one screen at a time. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class PhoneStaysOneScreenTest {
    @get:Rule val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }
    @Test fun aChatIsTheWholeScreen() {
        with(local) { newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Hello.")) } }
        val h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        compose.waitUntil(8000) { ShadowLooper.idleMainLooper(); compose.onAllNodes(hasText("Web server")).fetchSemanticsNodes().isNotEmpty() }
        assertFalse(compose.onAllNodes(hasTestTag("chatPlaceholder")).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("Web server").performClick()
        compose.waitUntil(8000) { ShadowLooper.idleMainLooper(); compose.onAllNodes(hasText("Hello.")).fetchSemanticsNodes().isNotEmpty() }
        assertFalse("no list beside it", compose.onAllNodes(hasTestTag("listPane")).fetchSemanticsNodes().isNotEmpty())
    }
}
