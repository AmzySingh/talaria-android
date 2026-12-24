package app.talaria.ui

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.talaria.SharedText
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

/** #110 (14): shared text into any chat the list holds, not only the three last touched. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ShareAnyChatTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close(); cloud.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun top(t: String) = compose.onNodeWithTag(t, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun tapTag(t: String) { compose.onNodeWithTag(t).performClick(); idle() }
    private fun chat(f: FakeHermes, title: String, at: Double) = with(f) { newSession(title).also { s -> s.addMessage(msg("user", "q $title")); s.addMessage(msg("assistant", "Answer in $title.")); s.lastActive = at } }
    private fun list(vararg agents: Pair<String, FakeHermes>) {
        h = UiHarness(*agents)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("newChat") && h.graph.health.status.value.let { m -> m.size == agents.size && m.values.none { it.reach == app.talaria.ui.agents.Reach.Checking || it.reach == app.talaria.ui.agents.Reach.Online && it.version == null } } }; idle() // each check is over: nothing of it is asked for later
    }
    private fun pick(f: FakeHermes, agent: String, s: FakeHermes.Session) = "share-pick-$agent-${s.id}"
    private fun <T> apart(f: suspend () -> T): T { var out: Result<T>? = null; val t = Thread { out = runCatching { kotlinx.coroutines.runBlocking { f() } } }.apply { start() }; until(15_000) { !t.isAlive }; return out!!.getOrThrow() }
    private fun two(): Pair<FakeHermes.Session, FakeHermes.Session> {
        val mine = chat(local, "Web server", 1_800_000_000.0); val theirs = chat(cloud, "Cloud notes", 1_800_000_100.0)
        list("Local" to local, "Cloud" to cloud); until { has("Cloud notes") && has("Web server") }
        return mine to theirs
    }
    private fun choosing() { h.graph.shared.value = SharedText("x"); until { hasTag("shareSheet") }; tapTag("shareMore"); until { hasTag("shareSearch") } }

    @Test fun anyChatCanBeChosenPinnedFirstAndNothingIsFetched() {
        val chats = (1..5).map { chat(local, "Chat $it", 1_800_000_000.0 + it * 1000) }
        chats[0].pinned = true
        list("Local" to local); until { has("Chat 5") }
        val asked = local.requests.size
        h.graph.shared.value = SharedText("the log line"); until { hasTag("shareSheet") }
        assertTrue("the three last touched stay", hasTag("share-chat-agent-0-${chats[4].id}"))
        tapTag("shareMore"); until { hasTag(pick(local, "agent-0", chats[1])) }
        assertTrue("every chat the list holds", chats.all { hasTag(pick(local, "agent-0", it)) })
        assertTrue("pinned first", chats.drop(1).all { top(pick(local, "agent-0", chats[0])) < top(pick(local, "agent-0", it)) })
        assertEquals("nothing is asked of the agent", asked, local.requests.size)
        compose.onNodeWithTag("shareSearch").performTextInput("chat 2"); idle()
        assertTrue(hasTag(pick(local, "agent-0", chats[1]))); assertFalse(hasTag(pick(local, "agent-0", chats[2])))
        tapTag(pick(local, "agent-0", chats[1])); until { hasTag("composer") && has("Answer in Chat 2.") }
        compose.onNodeWithTag("composer").assertTextEquals("the log line")
        assertTrue("nothing is sent", local.requests.none { it.method == "POST" })
    }

    @Test fun theChatsCanBeNarrowedToOneAgent() {
        val mine = chat(local, "Web server", 1_800_000_000.0)
        val theirs = chat(cloud, "Cloud notes", 1_800_000_100.0)
        list("Local" to local, "Cloud" to cloud); until { has("Cloud notes") && has("Web server") }
        h.graph.shared.value = SharedText("x"); until { hasTag("shareSheet") }
        tapTag("shareMore"); until { hasTag(pick(local, "agent-0", mine)) && hasTag(pick(cloud, "agent-1", theirs)) }
        tapTag("shareFilter-agent-1")
        assertTrue(hasTag(pick(cloud, "agent-1", theirs))); assertFalse(hasTag(pick(local, "agent-0", mine)))
        tapTag("shareFilter-all"); assertTrue(hasTag(pick(local, "agent-0", mine)))
    }

    @Test fun aChosenChatsDraftIsAskedAbout() {
        val chats = (1..4).map { chat(local, "Chat $it", 1_800_000_000.0 + it * 1000) }
        list("Local" to local); until { has("Chat 4") }
        val key = app.talaria.data.chatKey("agent-0", chats[0].id); h.graph.drafts.setText(key, "mine")
        h.graph.shared.value = SharedText("theirs"); until { hasTag("shareSheet") }
        tapTag("shareMore"); until { hasTag(pick(local, "agent-0", chats[0])) }
        tapTag(pick(local, "agent-0", chats[0])); until { has("Add it to your draft?") }
        assertEquals("mine", h.graph.drafts[key].text)
        compose.onNodeWithText("Add it").performClick(); until { hasTag("composer") }
        assertEquals("mine\n\ntheirs", h.graph.drafts[key].text)
    }

    @Test fun nothingShowsWhileLocked() {
        chat(local, "Web server", 1_800_000_000.0)
        list("Local" to local); until { has("Web server") }
        h.graph.shared.value = SharedText("x"); until { hasTag("shareSheet") }
        tapTag("shareMore"); until { hasTag("shareSearch") }
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; idle()
        assertFalse(hasTag("shareSearch")); assertFalse(compose.onAllNodes(hasText("Web server")).fetchSemanticsNodes().any())
    }

    /** Review: Back in the chooser goes back to the share, not away with it. The search box is named once. */
    @Test fun backInTheChooserGoesBackToTheShare() {
        chat(local, "Web server", 1_800_000_000.0)
        list("Local" to local); until { has("Web server") }
        choosing()
        assertEquals(1, compose.onAllNodes(hasText("Search chat titles") or androidx.compose.ui.test.hasContentDescription("Search chat titles")).fetchSemanticsNodes().size)
        compose.runOnUiThread { (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }; idle()
        assertTrue("still shared", h.graph.shared.value != null)
        assertTrue(hasTag("shareSheet")); assertFalse(hasTag("shareSearch"))
    }

    /** Review: shared before the list has loaded (the share started the app): its chats are offered once they're there. */
    @Test fun sharedBeforeTheListLoadedStillOffersItsChats() {
        val c = chat(local, "Web server", 1_800_000_000.0)
        local.listDelayMs = 1_000
        h = UiHarness("Local" to local)
        h.graph.shared.value = SharedText("x")
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("shareSheet") }
        until { hasTag("share-chat-agent-0-${c.id}") }
        tapTag("shareMore"); until { hasTag(pick(local, "agent-0", c)) }
    }

    /** Review: the agent narrowed to is removed meanwhile: the other chats show again, with no choice left that can't be undone. */
    @Test fun removingTheAgentNarrowedToShowsTheRest() {
        val (mine, theirs) = two()
        choosing(); tapTag("shareFilter-agent-1"); assertFalse(hasTag(pick(local, "agent-0", mine)))
        apart { h.graph.removeAgent("agent-1") }
        until { hasTag(pick(local, "agent-0", mine)) }
        assertFalse(hasTag(pick(cloud, "agent-1", theirs))); assertFalse(has("No chat matches."))
    }

    /** Review: the words and the agent chosen stay through the question about a draft, and through the lock. */
    @Test fun theSearchStaysThroughTheDraftQuestionAndTheLock() {
        val (mine, theirs) = two()
        h.graph.drafts.setText(app.talaria.data.chatKey("agent-0", mine.id), "mine")
        choosing(); tapTag("shareFilter-agent-0"); compose.onNodeWithTag("shareSearch").performTextInput("e"); idle()
        fun kept() { compose.onNodeWithTag("shareSearch").assertTextEquals("e"); assertTrue(hasTag(pick(local, "agent-0", mine))); assertFalse(hasTag(pick(cloud, "agent-1", theirs))) }
        kept()
        tapTag(pick(local, "agent-0", mine)); until { has("Add it to your draft?") }
        compose.onNodeWithText("Cancel").performClick(); until { hasTag("shareSearch") }
        kept()
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; idle(); assertFalse(hasTag("shareSearch"))
        compose.runOnUiThread { h.graph.locked.value = false }; until { hasTag("shareSearch") }
        kept()
    }

    /** Review 3: shared as the app starts, a slower agent's chats still come in once its list does, and nothing shown is reordered. */
    @Test fun aSlowerAgentsChatsStillComeIn() {
        val mine = chat(local, "Web server", 1_800_000_000.0)
        val theirs = chat(cloud, "Cloud notes", 1_800_000_100.0)
        cloud.listDelayMs = 2_000
        h = UiHarness("Local" to local, "Cloud" to cloud)
        h.graph.shared.value = SharedText("x")
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("share-chat-agent-0-${mine.id}") }
        until { hasTag("share-chat-agent-1-${theirs.id}") }
        // Newer, but it came later: below, not above what was shown (the sheet itself grows upwards).
        assertTrue("what was shown stays first", top("share-chat-agent-0-${mine.id}") < top("share-chat-agent-1-${theirs.id}"))
        tapTag("shareMore"); until { hasTag(pick(local, "agent-0", mine)) && hasTag(pick(cloud, "agent-1", theirs)) }
    }
}
