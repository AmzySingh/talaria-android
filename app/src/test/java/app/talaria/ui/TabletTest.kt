package app.talaria.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** #57: on a wide screen the list and the chat side by side; Ctrl+Enter sends. A phone is as before. */
@Config(qualifiers = "w1100dp-h800dp-land-night-xhdpi")
@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
class TabletTest : UiTest() {


    private fun show() {
        with(local) {
            newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Hello from the web server.")) }
            newSession("Backups").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Backups are fine.")) }
        }
        h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") && has("Backups") }
    }

    @Test fun aChatOpensBesideTheListAndAnotherReplacesIt() {
        show()
        assertTrue("nothing open says so", hasTag("chatPlaceholder"))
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
        compose.openFindBar("Hello")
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

    /** Deleted or archived from the list beside it: the open chat closes. */
    @Test fun deletingOrArchivingTheOpenChatFromTheListClosesIt() {
        show()
        val web = local.sessions.values.first { it.title == "Web server" }.id; val backups = local.sessions.values.first { it.title == "Backups" }.id
        compose.onNodeWithText("Web server").performClick(); until { has("Hello from the web server.") }
        compose.onNodeWithTag("row-$web").performTouchInput { longClick() }; until { has("Delete…") }
        compose.onNodeWithText("Delete…").performClick(); until { has("Delete this chat?") }
        compose.onNodeWithText("Delete").performClick()
        until { hasTag("chatPlaceholder") }
        compose.onNodeWithText("Backups").performClick(); until { has("Backups are fine.") }
        compose.onNodeWithTag("row-$backups").performTouchInput { longClick() }; until { has("Archive") }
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

    /** A task that ends beside the list makes it look again, also one that is let go between two redraws (HLT-1): ends are counted, not what is left. */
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
class PhoneStaysOneScreenTest : UiTest() {
    @Test fun aChatIsTheWholeScreen() {
        with(local) { newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Hello.")) } }
        h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        waitFor("Web server")
        assertFalse(hasTag("chatPlaceholder"))
        compose.onNodeWithText("Web server").performClick()
        waitFor("Hello.")
        assertFalse("no list beside it", hasTag("listPane"))
    }
}
