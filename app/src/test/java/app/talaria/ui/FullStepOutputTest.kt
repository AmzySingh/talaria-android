package app.talaria.ui

import androidx.compose.ui.test.*
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A step's full output: opened in full and laid out lazily, shortened when enormous, and what only the phone has says so. */
class FullStepOutputTest : UiTest() {
    private fun show(harness: UiHarness = UiHarness("Local" to local)) {
        h = harness
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
    }
    private fun openChat(title: String = "Web server") { waitFor(title); compose.onNodeWithText(title).performClick(); waitTag("composer") }
    private fun back() = compose.onNodeWithContentDescription("Back to chats").performClick()

    private fun chatWithOutput(output: String) = with(local) {
        newSession("Web server").also { s ->
            s.addMessage(msg("user", "Show the log"))
            s.addMessage(toolCallMsg("c1", "terminal", """{"command":"journalctl"}"""))
            s.addMessage(toolResultMsg("c1", "terminal", output))
            s.addMessage(msg("assistant", "Here it is."))
        }
    }

    private fun openStep() {
        openChat()
        waitTag("logHeader")
        compose.onNodeWithTag("logHeader").performClick()
        idle(500)
        compose.onNodeWithText("journalctl").performClick()
        idle(500)
    }

    @Test fun aLongStepOpensInFullAndIsLaidOutLazily() {
        chatWithOutput((1..7000).joinToString("\n") { "log line number $it" }) // about 150,000 characters
        show(); openStep()
        assertTrue(has("log line number 1") && !has("log line number 100\n"))
        shot("14-step-preview")
        compose.onNodeWithTag("showAll").performClick()
        waitTag("stepOutput")
        idle(800)
        assertTrue(!has("log line number 7000") && !canReach("shortened"))
        shot("15-step-output")
        compose.onNodeWithTag("copyOutput").performClick()
        val clip = h.context.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
        assertTrue(clip.startsWith("log line number 1\n") && clip.endsWith("log line number 7000"))
        compose.onNodeWithTag("stepOutput").performScrollToIndex(70)
        compose.waitUntil(5000) { compose.onAllNodes(hasText("log line number 1\n", substring = true)).fetchSemanticsNodes().size <= 1 }
    }

    @Test fun anEnormousOutputSaysItIsShortened() {
        chatWithOutput("q".repeat(250_000))
        show(); openStep()
        compose.onNodeWithTag("showAll").performClick()
        waitTag("shortened")
        waitFor("the first 200,000 of 250,000 characters")
    }

    @Test fun onlyThePhonesCopySaysTheRestIsOnTheAgent() {
        val s = chatWithOutput("w".repeat(9_000))
        show(); openChat(); waitFor("Here it is."); back(); waitFor("Web server")
        local.messagesFail = true
        openStep()
        compose.onNodeWithTag("showAll").performClick()
        waitFor("only the start is saved on this phone (2,000 of 9,000 characters)")
        assertTrue(s.messages.isNotEmpty())
    }

    @Test fun aShortenedRowOutsideTheRefreshedPageIsLoadedInFull() {
        val s = chatWithOutput("w".repeat(9_000))
        with(local) { repeat(3) { s.addMessage(msg("user", "early $it")); s.addMessage(msg("assistant", "reply $it")) } }
        show(); openChat(); waitFor("reply 2"); back(); waitFor("Web server")
        // While away: enough new rows that the next page overlaps what's saved but no longer reaches the long step.
        with(local) { repeat(11) { s.addMessage(msg("user", "later $it")); s.addMessage(msg("assistant", "later reply $it")) } }
        val m = app.talaria.chat.ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(s.id))
        until { m.history.any { it.text == "later reply 10" } }
        assertTrue(m.history.none { it.talaria_cut != null } && m.hasOlder)
        m.loadOlder()
        until { m.history.any { it.role == "tool" } }
        assertEquals(9_000, m.history.single { it.role == "tool" }.text.length)
        assertEquals(s.messages.size, m.history.size) // nothing skipped
    }

    @Test fun aShortStepHasNoShowAll() {
        chatWithOutput("ok")
        show(); openStep()
        assertTrue(!canReach("showAll"))
        waitFor("Copy")
    }
}
