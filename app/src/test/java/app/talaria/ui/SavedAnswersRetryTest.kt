package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import app.talaria.data.BoardPin
import app.talaria.data.SecretCipher
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Saved answers: a move that couldn't be saved says so; Try again does it, and a move that works takes the error away. */
class SavedAnswersRetryTest : UiTest() {
    private var full = false
    private fun press(m: SemanticsMatcher) { compose.onAllNodes(m)[0].performSemanticsAction(SemanticsActions.OnClick); idle() }
    private fun order() = kotlinx.coroutines.runBlocking { h.graph.pins.cards("agent-0") }.joinToString { it.text.substringBefore(' ') }

    private fun savedAnswers() {
        val s = local.newSession("Servers").also { with(local) { it.addMessage(msg("user", "Where is my backup?")); it.addMessage(msg("assistant", "On the blue drive.")) } }
        h = UiHarness("Homelab" to local, wrapCipher = { c -> object : SecretCipher by c { override fun encrypt(plain: String) = if (full) throw IllegalStateException("no room") else c.encrypt(plain) } })
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { drawn("Servers") }; idle(); compose.onNodeWithText("Servers").performClick(); until { hasTag("composer") }; idle()
        kotlinx.coroutines.runBlocking { for (t in listOf("First note", "Second note", "Third note")) h.graph.pins.save("agent-0", BoardPin(board = "", sessionId = s.id, turn = t, text = t, savedAtMs = System.currentTimeMillis())) }
        compose.openSavedAnswers(); until { drawn("Third note") }; idle()
        full = true; press(hasContentDescription("Move up: Third note")); until { drawn(FAILED) }; full = false; idle()
    }

    @Test fun tryAgainDoesTheChangeThatFailed() {
        savedAnswers(); press(hasText("Try again")); until { !drawn(FAILED) }; idle(); assertEquals("First, Third, Second", order())
    }
    @Test fun aChangeThatWorksTakesTheErrorAway() {
        savedAnswers(); press(hasContentDescription("Move up: Second note")); until { order() == "Second, First, Third" }; idle(); assertFalse(drawn(FAILED))
    }

    private companion object { const val FAILED = "Couldn't save that change." }
}
