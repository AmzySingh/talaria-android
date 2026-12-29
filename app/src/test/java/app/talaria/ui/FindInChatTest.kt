package app.talaria.ui

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import app.talaria.fake.FakeHermes
import app.talaria.ui.chat.findWords
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Find in a chat: stepping through the turns, never claiming more than was loaded, and a chat that could not be read. */
class FindInChatTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    @Before fun vpnOn() = setNetworks(ctx, wifi = true, vpn = true)
    private fun tap(text: String) { compose.onNodeWithText(text).performClick(); idle() }
    private fun tapTag(tag: String) { compose.onNodeWithTag(tag).performClick(); idle() }
    private fun list(vararg agents: Pair<String, FakeHermes> = arrayOf("Local" to local), fontScale: Float = 1f) {
        h = UiHarness(*agents, timing = timing)
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { hasTag("newChat") && h.graph.health.status.value.size == agents.size }; idle()
    }
    private fun open(s: FakeHermes.Session) { until { hasTag("row-${s.id}") }; idle(); tapTag("row-${s.id}"); until { hasTag("composer") }; idle() }
    private fun type(text: String) { compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick() }
    private fun ask(text: String): FakeHermes.Run { val n = local.runs.size; type(text); until { local.runs.size > n && hasTag("liveLine") }; return local.latestRun() }
    private fun chat(title: String, vararg turns: Pair<String, String>) = with(local) { newSession(title).also { s -> turns.forEach { (q, a) -> s.addMessage(msg("user", q)); s.addMessage(msg("assistant", a)) } } }
    private fun find(t: String) { compose.onNodeWithTag("findText").performTextClearance(); compose.onNodeWithTag("findText").performTextInput(t); idle() }
    private fun openFind(words: String) { compose.openFindBar(words); idle() }
    @Test fun findStepsThroughTheTurns() {
        val long = (1..60).joinToString("\n\n") { "Paragraph $it about something else." }
        val s = chat("Web server", "About the router" to long, "Second" to "Nothing here.", "Third" to "The ROUTER is fine.", "Fourth" to long); list(); open(s); until { has("Fourth") }
        val before = local.requests.size; openFind("router"); assertFalse("the box makes room", hasTag("composer"))
        find("router"); until { has("1 of 2 in all 8 messages.") }; compose.onNodeWithText("The ROUTER is fine.", substring = true).assertIsDisplayed()
        tapTag("findNext"); until { has("2 of 2") }; compose.onNodeWithText("About the router").assertIsDisplayed()
        tapTag("findNext"); assertTrue(has("2 of 2")); tapTag("findPrevious"); until { has("1 of 2") }; compose.onNodeWithText("Third").assertIsDisplayed()
        find("zebra"); until { has("No match in all 8 messages.") }
        assertEquals("the agent isn't asked", before, local.requests.size); assertTrue(runBlocking { h.graph.store.drafts() }.isEmpty())
        tapTag("findClose"); until { hasTag("composer") }; assertFalse(hasTag("findWords"))
    }
    @Test fun findNeverClaimsMoreThanWasLoaded() {
        // What was asked of the agent, not counting #56's look at whether a compaction summarised earlier messages (one at the start).
        fun asked() = local.requests.count { it.query["include_compacted"] == null }
        val s = chat("Long", *(1..40).map { "question $it." to "reply $it." }.toTypedArray()); list(); open(s); until { has("reply 40.") }; openFind("reply 40."); idle()
        val quiet = asked(); find("question 27."); until { has("1 of 1 in the newest ") }; repeat(5) { ShadowLooper.idleMainLooper(); idle(); Thread.sleep(50) }; assertEquals("at the top of what is loaded, and still nothing loads by itself", quiet, asked())
        find("question 2."); until { has("No match in the newest ") }; assertFalse(has("in all")); val n = asked(); idle(); assertEquals(n, asked())
        var taps = 0; while (hasTag("findOlder") && taps < 9) { val was = asked(); tapTag("findOlder"); taps++; until { asked() == was + 1 }; until { !has("No match") || hasTag("findOlder") || !has("newest") }; idle(); assertEquals("one page per tap", was + 1, asked()) }
        assertTrue("$taps", taps in 1..3); until { has("1 of 1 in all 80 messages.") }; compose.onNode(hasText("question 2.") and hasTestTag("userBubble")).assertIsDisplayed()
    }
    /** A page can start in the middle of a long task: with its question loaded, the match in it is still the one shown. */
    @Test fun olderMessagesDoNotMoveTheMatchShown() {
        val s = local.newSession("Long"); val short = (1..20).map { "Question $it" to "Line.\n\n".repeat(6) }
        with(local) {
            s.addMessage(msg("user", "The first zebra")); s.addMessage(msg("assistant", "Seen."))
            s.addMessage(msg("user", "A long task")); repeat(75) { s.addMessage(toolCallMsg("c$it", "terminal", "{\"command\": \"ls $it\"}")); s.addMessage(toolResultMsg("c$it", "terminal", "ok")) }; s.addMessage(msg("assistant", "The task's zebra."))
            for ((q, a) in short + ("Newest" to "The newest zebra.")) { s.addMessage(msg("user", q)); s.addMessage(msg("assistant", a)) }
        }
        list(); open(s); until { has("The newest zebra.") }; openFind("zebra"); until { has("1 of 1 in the newest ") }
        tapTag("findOlder"); until { has("1 of 2 in the newest ") }; tapTag("findNext"); until { has("2 of 2 in the newest ") }
        tapTag("findOlder"); until { has("of 3 in all ") }; assertTrue(texts(), has("2 of 3 in all "))
        tapTag("findNext"); until { has("3 of 3 in all ") }; compose.onNodeWithText("The first zebra").assertIsDisplayed()
    }
    @Test fun aChatThatCouldNotBeReadIsNotSearched() {
        val s = chat("Web server", "Hi" to "Hello"); list(); until { hasTag("row-${s.id}") }; local.reachable = false; local.dropAllConnections(); open(s); until(15_000) { has("Can't") }
        // 0.0.5: nothing to find, so the button is off; the pinch still opens the screen, which is honest about it.
        compose.onNodeWithTag("openFind").assertIsNotEnabled()
        compose.onNodeWithTag("conversation").performTouchInput { pinch(Offset(centerX, centerY - 300f), Offset(centerX, centerY - 40f), Offset(centerX, centerY + 300f), Offset(centerX, centerY + 40f), 300) }; until { hasTag("chatFind") }
        compose.onNodeWithTag("chatFind").performTextInput("hello"); until { has("This chat couldn't be loaded, so nothing was searched.") }; assertFalse(has("in all"))
    }
    @Test fun findWordsAreHonest() {
        assertEquals("Loading this chat…", findWords(0, 0, 0, hasOlder = false, saved = false, loading = true))
        assertEquals("No match in the 4 messages loaded so far.", findWords(0, 0, 4, hasOlder = false, saved = false, loading = true))
        assertEquals("No match in the newest 12 messages.", findWords(0, 0, 12, hasOlder = true, saved = false))
        assertEquals("No match in all 1 message.", findWords(0, 0, 1, hasOlder = false, saved = false))
        assertEquals("No match in the 12 messages saved on this phone.", findWords(0, 0, 12, hasOlder = false, saved = true))
        assertEquals("2 of 3 in the newest 12 messages.", findWords(3, 1, 12, hasOlder = true, saved = false))
        // 0.0.5: the list has them all, none of them "the one shown".
        assertEquals("3 found in the newest 12 messages.", findWords(3, null, 12, hasOlder = true, saved = false))
        assertEquals("1 found in the 4 messages saved on this phone.", findWords(1, null, 4, hasOlder = true, saved = true))
        assertEquals("1 found in the 4 messages loaded so far.", findWords(1, null, 4, hasOlder = false, saved = false, failed = true))
        assertEquals("No match in all 1 message.", findWords(0, null, 1, hasOlder = false, saved = false))
    }
    @Test fun aPromptStaysInReachWhileFinding() {
        val s = chat("Web server", "Hi" to "Hello"); list(); open(s); val r = ask("go"); openFind("Hello"); r.approval("a1", "ls", "List"); until { hasTag("approvalCard") }; compose.onNodeWithTag("choice-deny").assertIsDisplayed()
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun findFitsASmallScreenWithHugeText() {
        val s = chat("Web server", *(1..40).map { "question $it." to "reply $it." }.toTypedArray()); list(fontScale = 2f); open(s); until { has("reply 40.") }; openFind("reply"); find("question")
        until { hasTag("findWords") }; for (t in listOf("findNext", "findPrevious", "findClose", "findText", "findWords", "findOlder")) compose.onNodeWithTag(t).assertIsDisplayed()
        assertTrue(compose.onNodeWithTag("findText").fetchSemanticsNode().boundsInRoot.width >= 80)
    }
}
