package app.talaria.ui

import androidx.compose.ui.test.*
import app.talaria.fake.FakeHermes
import app.talaria.run.send
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertTrue
import org.junit.Test

/** The notice that the messages shown are the saved ones: shown when a refresh fails, not during a normal reconnect. */
class SavedMessagesNoticeTest : UiTest() {
    private fun show(harness: UiHarness = UiHarness("Local" to local)) {
        h = harness
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
    }
    private fun openChat(title: String = "Web server") { waitFor(title); compose.onNodeWithText(title).performClick(); waitTag("composer") }
    private fun type(t: String) = compose.onNodeWithTag("composer").performTextInput(t)
    private fun back() = compose.onNodeWithContentDescription("Back to chats").performClick()
    private fun startRun(): FakeHermes.Run {
        local.newSession("Web server")
        show()
        openChat()
        type("Restart nginx please")
        compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        waitTag("liveLine")
        return local.runs.values.single()
    }

    @Test fun aFailedRefreshSaysTheMessagesAreSavedOnes() {
        with(local) { newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "hello there")) } }
        show(); openChat(); waitFor("hello there")
        idle(500)
        assertTrue(!canReach("savedPill"))
        back(); waitFor("Web server")
        local.messagesFail = true
        openChat(); waitFor("hello there")
        waitTag("savedPill")
        shot("18-saved-messages")
        compose.onNodeWithTag("savedRetry").performClick()
        waitTag("savedRetry")
        local.messagesFail = false
        compose.onNodeWithTag("savedRetry").performClick()
        waitGone("savedPill")
    }

    @Test fun noSavedNoticeDuringANormalReconnect() {
        val run = startRun()
        run.toolStart("c1", "terminal", "sleep 100")
        waitFor("Running sleep 100")
        local.reachable = false
        local.dropAllConnections()
        waitTag("connPill")
        assertTrue(!canReach("savedPill"))
        local.reachable = true
    }
}
