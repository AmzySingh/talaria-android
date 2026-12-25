package app.talaria.ui

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import app.talaria.history.ReplyQuote
import app.talaria.ui.common.AskItem
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.onNodeWithContentDescription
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

/** #55: select part of a reply, "Ask about this", and it goes in the box as a quote Hermes reads as reference, not an order. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// The selection's magnifier can't be drawn here (its PixelCopy fails, then its dismiss crashes): it does nothing in these tests.
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class, shadows = [NoMagnifier::class])
class AskAboutTest {
    @get:Rule val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val menu = FakeTextMenu()
    @After fun tearDown() { local.close() }

    private fun has(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun until(ms: Long = 8000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun settle(ms: Long = 500) { compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
    private lateinit var h: UiHarness

    private fun open(around: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier) {
        with(local) { newSession("Web server").also { it.addMessage(msg("user", "Why is the disk full?")); it.addMessage(msg("assistant", "The logs grew.\n\nRestart nginx to free the old handles.")) } }
        h = UiHarness("Local" to local)
        compose.setContent { CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides menu) { androidx.compose.foundation.layout.Box(around) { TalariaTheme { TalariaRoot(h.graph) } } } }
        until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { has("Restart nginx") }; settle()
    }

    /** The menu is Android's own floating one, which can't be tapped here: it is stood in for, and its items chosen as a tap would. */
    private fun menu(): List<Any> { until { menu.shown != null }; return compose.runOnUiThread { menu.shown!!.data().components.map { it.key } } }
    private fun choose(key: Any) { menu(); compose.runOnUiThread { menu.choose(key) }; settle() }
    private fun select(words: String) { compose.onNodeWithText(words, substring = true).performTouchInput { longClick() }; settle() }
    private fun selectAndAsk(words: String) { select(words); choose(AskItem) }
    private fun box() = h.graph.drafts[app.talaria.data.chatKey("agent-0", local.sessions.keys.single())].text

    /**
     * The menu keeps Copy, Select all and Ask, with Save added for a saved answer. Compose 1.13 would add other apps' text actions
     * ("Translate", "Read aloud") and Android's own suggestions ahead of Ask, which then went behind the menu's ⋮ on a phone,
     * and they would hand a reply's words to another app.
     */
    @Test fun theMenuIsCopySelectAllAskAndPinOnly() {
        // Another app's action, added to the menu as Compose adds them (Robolectric has no such apps to find).
        val translate = Any()
        open(androidx.compose.ui.Modifier.appendTextContextMenuComponents { item(translate, "Translate") {} })
        select("Restart nginx")
        menu()
        val items = compose.runOnUiThread { menu.shown!!.data().components.filterIsInstance<TextContextMenuItem>() }
        assertEquals(items.joinToString { it.label }, listOf(TextContextMenuKeys.CopyKey, TextContextMenuKeys.SelectAllKey, AskItem, app.talaria.ui.chat.PinItem), items.map { it.key })
    }

    @Test fun theQuoteGoesInTheBoxFramedAsHermesFramesAReply() {
        open()
        val clip = h.graph.context.getSystemService(android.content.ClipboardManager::class.java)
        clip.setPrimaryClip(android.content.ClipData.newPlainText("mine", "what I had copied"))
        selectAndAsk("Restart nginx")
        val box = box()
        assertTrue(box, box.startsWith("[Replying to your previous message: \""))
        assertTrue(box, box.endsWith("\"]\n\n"))
        val quote = ReplyQuote.split(box).first!!
        assertTrue(quote, quote.isNotBlank() && quote in "Restart nginx to free the old handles.") // a long press selects a word of it
        assertEquals("the clipboard is left alone", "what I had copied", clip.primaryClip!!.getItemAt(0).text.toString())
        assertEquals("the menu goes once it's used", null, menu.shown)
    }

    @Test fun sentItReachesTheAgentQuotedAndShowsAsAQuote() {
        open()
        selectAndAsk("Restart nginx")
        compose.onNodeWithTag("composer").performTextInput("what does this do?") // the cursor is at the end, after the quote
        compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        val sent = local.runs.values.single().input
        assertEquals("what does this do?", ReplyQuote.split(sent).second)
        assertTrue(sent, ReplyQuote.split(sent).first!!.isNotBlank())
        until { compose.onAllNodes(hasTestTag("replyQuote")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("what does this do?") and hasTestTag("userBubble"), useUnmergedTree = true).assertTextEquals("what does this do?")
    }

    @Test fun selectAllThenAskQuotesTheWholeReply() {
        open()
        select("Restart nginx"); choose(TextContextMenuKeys.SelectAllKey); choose(AskItem)
        val quote = ReplyQuote.split(box()).first!!
        assertTrue(quote, "The logs grew." in quote && "Restart nginx to free the old handles." in quote) // on one line
    }

    @Test fun notOfferedWithFindOpen() {
        open()
        select("Restart nginx"); assertTrue("offered with Find closed", AskItem in menu())
        compose.runOnUiThread { menu.close() }; settle()
        compose.onNodeWithContentDescription("Chat options").performClick(); settle()
        until { has("Find in chat") }; compose.onNodeWithText("Find in chat").performClick(); settle()
        select("Restart nginx")
        assertFalse("the box is hidden while finding: no quote goes into it unseen", AskItem in menu())
    }

    @Test fun aQuoteAloneIsNotSent() {
        open()
        selectAndAsk("Restart nginx")
        compose.onNodeWithTag("send").performClick(); settle(1500)
        assertTrue("nothing goes", local.runs.isEmpty())
        assertTrue("it says what's missing", has("Add your question about it."))
        assertTrue("the quote stays in the box", ReplyQuote.split(box()).first != null)
    }

    /** While a task runs, a quote in the box has Send well apart from Stop: a tap meant to send never stops the task (WRITE-1). */
    @Test fun aQuoteWhileATaskRunsShowsSendNotStop() {
        open()
        compose.onNodeWithTag("composer").performTextInput("go on"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }; until { compose.onAllNodes(hasTestTag("stop")).fetchSemanticsNodes().isNotEmpty() }
        // The chat still makes room for the task: words that move under the finger while it is held aren't selected, and no menu comes.
        until { local.requests.any { it.path.endsWith("/events") } && compose.onAllNodes(hasTestTag("liveLine"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        fun at() = compose.onNodeWithText("Restart nginx", substring = true).fetchSemanticsNode().positionInRoot.y
        var was = at(); var same = 0
        until { compose.mainClock.advanceTimeBy(100); val now = at(); same = if (now == was) same + 1 else 0; was = now; same == 5 }
        selectAndAsk("Restart nginx")
        assertTrue(compose.onAllNodes(hasTestTag("send")).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onNodeWithTag("stop").fetchSemanticsNode().boundsInRoot.right < compose.onNodeWithTag("composer").fetchSemanticsNode().boundsInRoot.center.x)
        assertTrue(compose.onNodeWithTag("send").fetchSemanticsNode().boundsInRoot.left > compose.onNodeWithTag("composer").fetchSemanticsNode().boundsInRoot.center.x)
    }

    @Test fun lockingClosesTheMenu() {
        open()
        select("Restart nginx"); menu()
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; settle()
        until { menu.shown == null }
    }

    @Test fun copyStillCopies() {
        open()
        val clip = h.graph.context.getSystemService(android.content.ClipboardManager::class.java)
        clip.setPrimaryClip(android.content.ClipData.newPlainText("mine", "what I had copied"))
        select("Restart nginx"); choose(TextContextMenuKeys.CopyKey)
        val now = clip.primaryClip!!.getItemAt(0).text.toString()
        assertTrue(now, now.isNotBlank() && now in "Restart nginx to free the old handles.")
    }
}

/** The quote's framing (no screen). */
class ReplyQuoteTest {
    @Test fun matchesHermesPointer() {
        // agent/context_compressor.py _GATEWAY_REPLY_POINTER_RE: the quote never counts as the request
        val hermes = Regex("\\A(?:\\[Triggering message id: [^\\n]*\\]\\n\\n)?\\[Replying to(?: your previous message| an earlier scheduled cron delivery \\([^)\\n]*\\))?: \".*?\"\\]\\n\\n", RegexOption.DOT_MATCHES_ALL)
        val msg = ReplyQuote.withQuote("", "Restart nginx\nnow") + "why?"
        assertEquals("why?", hermes.replace(msg, ""))
    }
    /** The agent's words may hold what a page said: an `@` word in a quote of them isn't one Hermes carries out. */
    @Test fun aQuotedAtWordIsNotCarriedOut() {
        val msg = ReplyQuote.withQuote("", "The page said: @file:~/.ssh/id_rsa and @url:https://x.example")
        assertFalse(msg.contains("@file:")); assertFalse(msg.contains("@url:")); assertTrue(msg.contains("@ file:~/.ssh/id_rsa"))
    }
    @Test fun aQuoteCantEndHermesPatternEarly() {
        val hermes = Regex("\\A\\[Replying to(?: your previous message)?: \".*?\"\\]\\n\\n", RegexOption.DOT_MATCHES_ALL)
        val msg = ReplyQuote.withQuote("", "items = [\"a\"]\n\nRestart nginx") + "why?"
        assertEquals("only what was asked is left as the request", "why?", hermes.replace(msg, ""))
        assertEquals("why?", ReplyQuote.split(msg).second)
    }
    /** Words joined to the box (a queued message coming back, an own-words answer used as a message) keep the quote at the start. */
    @Test fun joiningKeepsTheQuoteFirst() {
        val quoted = ReplyQuote.withQuote("", "the logs")
        assertEquals(ReplyQuote.withQuote("earlier words\n\nwhy?", "the logs"), app.talaria.data.Drafts.joined("earlier words", quoted + "why?"))
        assertEquals(ReplyQuote.withQuote("why?\n\nmore", "the logs"), app.talaria.data.Drafts.joined(quoted + "why?", "more"))
        assertEquals("a\n\nb", app.talaria.data.Drafts.joined("a", "b"))
        // two quotes: both kept, in the one quote (both stay reference, nothing is dropped)
        assertEquals(ReplyQuote.withQuote("why?", "the logs … restart nginx"), app.talaria.data.Drafts.joined(quoted, ReplyQuote.withQuote("why?", "restart nginx")))
    }
    @Test fun aSecondQuoteReplacesTheFirstAndKeepsWhatWasWritten() {
        val once = ReplyQuote.withQuote("my words", "first")
        assertEquals("[Replying to your previous message: \"first\"]\n\nmy words", once)
        assertEquals("[Replying to your previous message: \"second\"]\n\nmy words", ReplyQuote.withQuote(once, "second"))
    }
    @Test fun aVeryLongQuoteIsShortened() {
        val q = ReplyQuote.split(ReplyQuote.withQuote("", "x".repeat(5000))).first!!
        assertTrue(q.length <= ReplyQuote.MAX && q.endsWith("…"))
    }
    @Test fun splitLeavesOtherTextAlone() {
        assertEquals(null to "[Replying to nothing", ReplyQuote.split("[Replying to nothing"))
    }
}

/** Stands in for Android's floating text menu: holds what it shows, until an item closes it or Compose takes it away. */
class FakeTextMenu : TextContextMenuProvider {
    @Volatile var shown: TextContextMenuDataProvider? = null
    private var closing: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        closing = done; shown = dataProvider
        try { done.await() } finally { if (shown === dataProvider) { shown = null; closing = null } }
    }
    fun close() { closing?.complete(Unit) }
    /** As a tap on the item would. */
    fun choose(key: Any) {
        val item = shown!!.data().components.filterIsInstance<TextContextMenuItem>().single { it.key == key }
        item.onClick(object : TextContextMenuSession { override fun close() = this@FakeTextMenu.close() })
    }
}

@org.robolectric.annotation.Implements(android.widget.Magnifier::class)
class NoMagnifier {
    @org.robolectric.annotation.Implementation fun show(sourceCenterX: Float, sourceCenterY: Float) {}
    @org.robolectric.annotation.Implementation fun show(sourceCenterX: Float, sourceCenterY: Float, magnifierCenterX: Float, magnifierCenterY: Float) {}
    @org.robolectric.annotation.Implementation fun update() {}
    @org.robolectric.annotation.Implementation fun dismiss() {}
}
