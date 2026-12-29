package app.talaria.ui

import android.content.Intent
import androidx.compose.ui.test.*
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows

/** The sheet behind More on an answer: code in a reply can be shared, and the chat's totals are only on the newest reply. */
class AnswerMoreSheetTest : UiTest() {
    private fun show(harness: UiHarness = UiHarness("Local" to local)) {
        h = harness
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
    }
    private fun openChat(title: String = "Web server") { waitFor(title); compose.onNodeWithText(title).performClick(); waitTag("composer") }

    @Test fun codeBlocksSayTheirLanguageAndRepliesCanBeShared() {
        with(local) { newSession("Web server").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "Run this:\n\n```bash\nls -la\npwd\nid\n```")) } }
        show(); openChat()
        waitFor("bash")
        compose.onNodeWithTag("answerMore").performClick(); idle(800)
        compose.waitUntil(3000) { compose.onAllNodes(hasContentDescription("Share answer")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Share answer").performClick()
        val chooser = Shadows.shadowOf(h.context).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION") val sent = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals("Run this:\n\n```bash\nls -la\npwd\nid\n```", sent.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test fun aReopenedChatShowsOnlyWhatTheChatRecordSays() {
        val s = with(local) { newSession("Web server").also { s ->
            s.model = "vendor/model-x"; s.inputTokens = 30_000; s.outputTokens = 11_000
            s.addMessage(msg("user", "one")); s.addMessage(msg("assistant", "first reply")); s.addMessage(msg("user", "two")); s.addMessage(msg("assistant", "second reply"))
        } }
        show(); openChat(); waitFor("second reply")
        assertTrue(compose.onAllNodes(hasText("41k tokens", substring = true)).fetchSemanticsNodes().isEmpty()) // READ-6: at the end of More
        val more = compose.onAllNodes(hasTestTag("answerMore")); assertEquals(2, more.fetchSemanticsNodes().size)
        fun opened(i: Int) { more[i].performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); waitTag("share") }
        val newest = more.fetchSemanticsNodes().let { l -> l.indices.maxBy { l[it].positionInRoot.y } }
        opened(newest); waitFor("Chat: model-x · 41k tokens in all"); compose.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }; compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); waitGone("share")
        opened(1 - newest); assertTrue(compose.onAllNodes(hasTestTag("chatTotals")).fetchSemanticsNodes().isEmpty()) // not invented for older replies
        assertTrue(s.messages.size == 4)
    }
}
