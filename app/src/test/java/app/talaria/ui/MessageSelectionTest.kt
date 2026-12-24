package app.talaria.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.talaria.chat.WholeChat
import app.talaria.history.ReplyQuote
import app.talaria.ui.common.CopyMessageItem
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.Toaster
import app.talaria.ui.chat.UserBubble
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h844dp-night-xhdpi", application = TestApp::class, shadows = [NoMagnifier::class])
class MessageSelectionTest {
    @get:Rule val compose = mainThreadComposeRule()
    private val menu = FakeTextMenu()
    private lateinit var clipboard: ClipboardManager
    private var copied = 0
    private val toaster = Toaster()
    private val message = "Check all backups please.\nKeep the full message."
    private fun show(scale: Float = 2f, status: String? = null, onRetry: (() -> Unit)? = null, sent: String = message, with: String = "", around: Modifier = Modifier) {
        compose.setContent {
            clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, scale), LocalTextContextMenuToolbarProvider provides menu, LocalToaster provides toaster) {
                TalariaTheme { Box(around) { UserBubble(sent, with = with, status = status, onTapStatus = onRetry, onCopied = { copied++ }) } }
            }
        }
        compose.runOnUiThread { clipboard.setPrimaryClip(ClipData.newPlainText("before", "Keep this clipboard")) }
    }
    private fun clip() = clipboard.primaryClip?.getItemAt(0)?.text?.toString()

    @Test fun aNormalTapNeverCopiesAndThereIsNoPermanentCopyButton() {
        show()
        compose.onNodeWithTag("copyMine").assertDoesNotExist()
        compose.onNodeWithContentDescription("Copy your message").assertDoesNotExist()
        compose.onNodeWithTag("userBubble").assertHasNoClickAction().performTouchInput { click() }
        assertEquals("Keep this clipboard", clip()); assertEquals(0, copied)
    }

    @Test fun talkBackCanCopyTheFullMessage() {
        show(sent = ReplyQuote.withQuote(message, "The agent's quoted reply."), with = "1 file")
        compose.onNodeWithTag("replyQuote").assertTextContains("The agent's quoted reply.", substring = true)
        compose.onNodeWithTag("userBubble").assertTextEquals("$message\n[1 file]")
        val node = compose.onNodeWithTag("userBubble")
        val actions = node.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val copy = actions.single { it.label == "Copy message" }
        compose.runOnUiThread { assertTrue(copy.action()) }
        assertEquals(message, clip()); assertEquals(1, copied)
    }

    @Test fun longPressKeepsSelectionAndOffersCopyMessageForTheWholeBody() {
        val translate = Any()
        show(1.5f, sent = ReplyQuote.withQuote(message, "The agent's quoted reply."), with = "1 file",
            around = Modifier.appendTextContextMenuComponents { item(translate, "Translate") {} })
        compose.onNodeWithTag("replyQuote").assertTextContains("The agent's quoted reply.", substring = true)
        compose.onNodeWithTag("userBubble").assertTextEquals("$message\n[1 file]")
        compose.onNodeWithTag("userBubble").performTouchInput { longClick() }
        compose.waitUntil(5000) { menu.shown != null }
        val items = compose.runOnUiThread { menu.shown!!.data().components.filterIsInstance<TextContextMenuItem>() }
        assertTrue("ordinary selected-text Copy remains", items.any { it.key == TextContextMenuKeys.CopyKey })
        assertTrue("Select all remains", items.any { it.key == TextContextMenuKeys.SelectAllKey })
        assertEquals("external app actions never receive the message", listOf(TextContextMenuKeys.CopyKey, TextContextMenuKeys.SelectAllKey, CopyMessageItem), items.map { it.key })
        assertFalse(items.any { it.key == translate || it.label == "Translate" })
        val copy = items.single { it.label == "Copy message" }
        assertEquals("selection alone does not copy", "Keep this clipboard", clip())
        compose.runOnUiThread { menu.choose(copy.key) }
        compose.waitUntil(5000) { menu.shown == null }
        assertEquals(message, clip()); assertEquals(1, copied)
    }

    /** READ-12: a folded question isn't copied as if it were all of it: the gap is in the copy too. Copy message takes everything. */
    @Test fun selectAllOnAFoldedQuestionCopiesItsGapToo() {
        val lines = (1..80).map { "line $it" }
        show(1f, sent = lines.joinToString("\n"))
        fun choose(key: Any) {
            compose.onNodeWithTag("userBubble").performTouchInput { longClick(androidx.compose.ui.geometry.Offset(50f, 30f)) }
            compose.waitUntil(5000) { menu.shown != null }
            if (key == TextContextMenuKeys.CopyKey) { compose.runOnUiThread { menu.choose(TextContextMenuKeys.SelectAllKey) }; compose.waitForIdle(); compose.waitUntil(5000) { menu.shown != null } }
            compose.runOnUiThread { menu.choose(key) }; compose.waitForIdle()
        }
        choose(TextContextMenuKeys.CopyKey)
        assertEquals(lines.take(8) + "…" + lines.takeLast(2), clip()!!.lines())
        choose(CopyMessageItem)
        assertEquals(lines, clip()!!.lines())
    }

    @Test fun oversizedMessagesKeepTheClipboardAndExplainBothCopyPaths() {
        // UTF-8 bytes, not characters: the body is shorter than MAX_BYTES but still too big to copy.
        val body = "Check backups " + "é".repeat(WholeChat.MAX_BYTES / 2)
        show(scale = 1f, sent = body)
        val explanation = "This message is too long to copy at once. Nothing was copied."
        val action = compose.onNodeWithTag("userBubble").fetchSemanticsNode().config[SemanticsActions.CustomActions]
            .single { it.label == "Copy message" }
        compose.runOnUiThread { assertTrue(action.action()) }
        assertEquals("Keep this clipboard", clip()); assertEquals(0, copied)
        assertEquals(explanation, toaster.notice)
        compose.runOnUiThread { toaster.closeNotice() }
        compose.onNodeWithTag("userBubble").performTouchInput { longClick(androidx.compose.ui.geometry.Offset(50f, 30f)) }
        compose.waitUntil(5000) { menu.shown != null }
        compose.runOnUiThread { menu.choose(CopyMessageItem) }
        compose.waitUntil(5000) { menu.shown == null }
        assertEquals("Keep this clipboard", clip()); assertEquals(0, copied)
        assertEquals(explanation, toaster.notice)
    }

    @Test fun failedMessageStillRetriesOnlyFromItsStatus() {
        var retried = 0
        show(status = "Not sent · Tap to retry", onRetry = { retried++ })
        compose.onNodeWithTag("userBubble").performTouchInput { click() }
        assertEquals(0, retried); assertEquals("Keep this clipboard", clip())
        compose.onNodeWithText("Not sent · Tap to retry").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, retried); assertEquals(0, copied)
    }
}
