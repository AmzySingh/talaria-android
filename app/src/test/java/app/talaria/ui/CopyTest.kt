package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import app.talaria.ui.chat.AnswerFooter
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every Copy goes through the one guarded copy: what the clipboard can't take is said, not a crash. What each Copy gives, and the size of a reply's buttons. */
class CopyTest : UiTest() {

    private fun copyAnswer(text: String): Pair<Boolean, Toaster> {
        val toaster = Toaster(); var copied = false
        compose.setContent { CompositionLocalProvider(LocalToaster provides toaster) { TalariaTheme { AnswerFooter(text, onCopied = { copied = true }, onEdit = null) } } }
        compose.onNodeWithContentDescription("Copy answer").performClick(); compose.waitForIdle()
        return copied to toaster
    }

    @Test fun aHugeAnswerIsNotCopiedAndSaysSo() {
        val (copied, toaster) = copyAnswer("é".repeat(app.talaria.chat.WholeChat.MAX_BYTES))
        assertFalse(copied)
        assertEquals("This message is too long to copy at once. Nothing was copied.", toaster.notice)
    }

    /** The control: an ordinary answer is copied. */
    @Test fun anOrdinaryAnswerIsCopied() {
        val (copied, toaster) = copyAnswer("Disk is fine.")
        assertTrue(copied); assertEquals(null, toaster.notice)
    }

    private fun clip() = (h.context.getSystemService(android.content.ClipboardManager::class.java)).primaryClip?.getItemAt(0)?.text?.toString()
    private fun chatWithHistory() {
        val s = local.newSession("Disk space on ci-1")
        with(local) { s.addMessage(msg("user", "Why is ci-1 running out of disk?")); s.addMessage(msg("assistant", "**/var** is 91% full.\n\n```sh\ndu -sh /var\n```")) }
        h = UiHarness("Local" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Disk space on ci-1") }; compose.onNodeWithText("Disk space on ci-1").performClick(); until { has("91% full") }
    }

    /** TalkBack can copy exactly what you sent, without a permanent button. */
    @Test fun yourMessageCopiesWithItsAccessibilityAction() {
        chatWithHistory()
        val actions = compose.onNodeWithTag("userBubble").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnUiThread { actions.single { it.label == "Copy message" }.action() }; until { has("Copied") }
        assertEquals("Why is ci-1 running out of disk?", clip())
    }

    /** The chat's menu copies all of it, each message after who said it. */
    @Test fun theWholeChatCopiesFromTheMenu() {
        chatWithHistory()
        compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Copy whole chat") }
        compose.onNodeWithText("Copy whole chat").performSemanticsAction(SemanticsActions.OnClick); until { has("Copied 2 messages") }
        assertEquals("You:\nWhy is ci-1 running out of disk?\n\nLocal:\n**/var** is 91% full.\n\n```sh\ndu -sh /var\n```", clip())
    }

    /** Reply actions keep 48 dp targets. */
    @Test fun repliesButtonsMeetThe48dpFloor() {
        chatWithHistory()
        for (label in listOf("Copy answer", "More reply actions", "Ask again: puts your question back in the message box to change")) {
            val n = compose.onAllNodes(hasContentDescription(label)).fetchSemanticsNodes().first()
            val dp = with(androidx.compose.ui.unit.Density(n.layoutInfo.density.density)) { n.size.height.toDp().value to n.size.width.toDp().value }
            assertTrue("$label is $dp", dp.first >= 47.5f && dp.second >= 47.5f)
        }
    }
}
