package app.talaria.ui

import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.swipeDown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Review A1: a chat lives as long as its screen is on the stack, not only while it is drawn. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ChatLifetimeTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }
    private fun loads() = local.requests.count { "/messages" in it.path }
    private fun settle() { compose.waitForIdle(); Thread.sleep(400); compose.waitForIdle() }

    /** Settings (or Jobs, or an agent's edit screen) over a chat and back: the chat isn't loaded again, its words stay. */
    @Test fun anotherScreenOverAChatKeepsIt() {
        with(local) { newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Hello from the web server.")) } }
        val h = UiHarness("Local" to local)
        val nav = Navigator(Screen.List)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, nav = nav) } }
        until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { has("Hello from the web server.") }; settle()
        val before = loads()
        compose.runOnUiThread { nav.push(Screen.Settings) }; until { has("App settings") }
        compose.runOnUiThread { nav.pop() }; until { has("Hello from the web server.") }; settle()
        assertEquals("not loaded again", before, loads())
    }

    /** The control: leaving the chat (Back to the list) and opening it again does load it again (its model went with it). */
    @Test fun leavingAChatLetsItGo() {
        with(local) { newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Hello from the web server.")) } }
        val h = UiHarness("Local" to local)
        val nav = Navigator(Screen.List)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, nav = nav) } }
        until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { has("Hello from the web server.") }; settle()
        val before = loads()
        compose.runOnUiThread { nav.pop() }; until { has("Web server") && !has("Hello from the web server.") }
        compose.onNodeWithText("Web server").performClick(); until { has("Hello from the web server.") }
        // Its words show from the saved copy at once; the load follows (late under a full test run's load). Never: the until fails.
        until { loads() > before }
    }

    /** A chat that leaves the stack, any way, is let go: no longer counted as on screen. */
    @Test fun aChatLeavingTheStackIsLetGo() {
        val s = with(local) { newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Hello from the web server.")) } }
        val h = UiHarness("Local" to local)
        val nav = Navigator(Screen.List)
        val key = app.talaria.data.chatKey("agent-0", s.id)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, nav = nav) } }
        until { has("Web server") }
        for (leave in listOf<(Navigator) -> Unit>({ it.pop() }, { it.replace(Screen.Settings) }, { it.reset(Screen.List) })) {
            compose.runOnUiThread { nav.push(Screen.Chat("agent-0", app.talaria.api.SessionDto(s.id))) }; until { has("Hello from the web server.") }
            until { h.graph.runs.isShown(key) }
            compose.runOnUiThread { leave(nav) }; compose.waitForIdle()
            until { !h.graph.runs.isShown(key) }
            if (nav.current != Screen.List) compose.runOnUiThread { nav.reset(Screen.List) }
        }
    }

    /** Its place in the conversation is kept under another screen: scrolled up to the start, it is still there on coming back. */
    @Test fun itsPlaceIsKept() {
        with(local) { newSession("Web server").also { s -> (1..12).forEach { i -> s.addMessage(msg("user", "question $i.")); s.addMessage(msg("assistant", "reply $i.\n\n" + "A line of the reply.\n\n".repeat(6))) } } }
        val h = UiHarness("Local" to local)
        val nav = Navigator(Screen.List)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, nav = nav) } }
        until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { has("reply 12.") }; settle()
        repeat(20) { if (!has("question 1.")) { compose.onNodeWithTag("conversation").performTouchInput { swipeDown() }; settle() } } // up to the start
        assertTrue("scrolled to the start", has("question 1."))
        compose.runOnUiThread { nav.push(Screen.Settings) }; until { has("App settings") }
        compose.runOnUiThread { nav.pop() }; settle()
        assertTrue("still at the start", has("question 1.")); assertTrue("not jumped to the end", !has("reply 12."))
    }

    /** 1.9.3: after a send too. Only a new send goes to the newest message; coming back to the chat doesn't. */
    @Test fun itsPlaceIsKeptAfterASend() {
        with(local) { newSession("Web server").also { s -> (1..12).forEach { i -> s.addMessage(msg("user", "question $i.")); s.addMessage(msg("assistant", "reply $i.\n\n" + "A line of the reply.\n\n".repeat(6))) } } }
        val h = UiHarness("Local" to local)
        val nav = Navigator(Screen.List)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, nav = nav) } }
        until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { has("reply 12.") }; settle()
        compose.onNodeWithTag("composer").performTextInput("question 13."); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }; local.runs.values.single().finish(output = "reply 13."); until { has("reply 13.") }; settle()
        repeat(25) { if (!has("question 1.")) { compose.onNodeWithTag("conversation").performTouchInput { swipeDown() }; settle() } } // up to the start
        assertTrue("scrolled to the start", has("question 1."))
        compose.runOnUiThread { nav.push(Screen.Settings) }; until { has("App settings") }
        compose.runOnUiThread { nav.pop() }; settle()
        assertTrue("still at the start", has("question 1.")); assertTrue("not jumped to the end", !has("reply 13."))
    }
}
