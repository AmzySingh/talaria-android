package app.talaria.ui

import androidx.compose.ui.test.*
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A chat a compaction summarised: its whole chat is read on its own page (the way there: ReplyRowTest, FindScreenTest). */
class SummarisedChatTest : UiTest() {
    private fun show() { h = UiHarness("Local" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } } }

    /** A chat nothing was summarised in offers nothing. */
    @Test fun nothingSummarisedOffersNothing() {
        local.newSession("Short chat").also { s -> with(local) { s.addMessage(msg("user", "Hi")); s.addMessage(msg("assistant", "Hello.")) } }
        show(); until { has("Short chat") }
        compose.onNodeWithText("Short chat").performClick(); until { has("Hello.") }
        Thread.sleep(500); until { true }
        assertFalse(hasTag("showCompacted"))
    }

    /** A long chat's whole view pages back as it's scrolled up: the oldest summarised message comes. */
    @Test fun theWholeChatPagesBack() {
        val s = local.newSession("Very long chat")
        with(local) {
            (1..40).forEach { s.addMessage(msg(if (it % 2 == 1) "user" else "assistant", "old message $it")) }
            s.addMessage(msg("user", "Latest question")); s.addMessage(msg("assistant", "Latest answer."))
            repeat(40) { s.compacted.add(s.messages.removeAt(0)) }
        }
        show(); until { has("Very long chat") }
        compose.onNodeWithText("Very long chat").performClick(); until { has("Latest answer.") }
        until { canReach("showCompacted") }; compose.onNodeWithTag("showCompacted").performClick()
        until { canReach("wholeChat") }
        // Older pages come as the top is reached; the last says it's the start (a load cancelled as the spinner took its place never did).
        until(10_000) { runCatching { compose.onNodeWithTag("wholeChat").performScrollToKey("more") }; has("The start of the chat") }
        assertTrue(has("old message 1"))
        assertEquals("each page asked for once", 2, local.requests.count { it.query["include_compacted"] != null && it.query["limit"] == "30" })
    }
}
