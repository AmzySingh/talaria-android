package app.talaria.ui

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.robolectric.annotation.Config

/** Searching the chat list: the first message too, older chats one page per tap, a failed page, and an agent that cannot be reached. */
class ListSearchTest : UiTest() {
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
    private fun chat(title: String, vararg turns: Pair<String, String>) = with(local) { newSession(title).also { s -> turns.forEach { (q, a) -> s.addMessage(msg("user", q)); s.addMessage(msg("assistant", a)) } } }
    /** "words1x": each word is looked for by itself, so "words1 here" would find "words10 here" too (IDEA-5). */
    private fun many(n: Int, from: FakeHermes = local) = repeat(n) { i -> with(from) { newSession("Chat $i").also { it.addMessage(msg("user", "words${i}x here")); it.lastActive = 1_000.0 + i } } }
    private fun search(t: String) { if (!hasTag("search")) compose.openListSearch(); compose.onNodeWithTag("search").performTextClearance(); compose.onNodeWithTag("search").performTextInput(t); idle() }
    private fun pages() = local.requests.count { it.path == "/api/sessions" && (it.query["offset"]?.toInt() ?: 0) > 0 }
    @Test fun searchLooksAtTheFirstMessageToo() {
        chat("Server", "Why is the router slow?" to "x"); chat("Other", "Hi" to "x"); list(); until { has("Other") }
        search("ROUTER"); until { !has("Other") }; until { has("Server") && has("Searched all 2 chats.") }
        search("nothing"); until { has("No chats match so far.") && has("Searched all 2 chats.") }
    }
    @Test fun olderChatsAreSearchedOnePagePerTap() {
        many(95); list(); until { has("Chat 94") }; idle(); val n = pages()
        search("words70x here"); until { hasTag("row-${local.sessions.values.first { it.title == "Chat 70" }.id}") }
        search("words5x here"); until { has("No chats match so far.") }; idle(); assertEquals("nothing loads by itself", n, pages()); assertTrue(has("Searched the newest 30 chats.")); assertFalse(has("Searched all"))
        tapTag("searchOlder"); until { has("Searched the newest 60 chats.") }; idle(); assertEquals(n + 1, pages()); assertTrue(has("No chats match so far."))
        tapTag("searchOlder"); until { has("Searched the newest 90 chats.") }; tapTag("searchOlder"); until { has("Chat 5") && has("Searched all 95 chats.") }; assertFalse(hasTag("searchOlder")); assertEquals(n + 3, pages())
    }
    @Test fun anUnreachableAgentIsNamed() {
        chat("Server", "Hi" to "x"); cloud.reachable = false; list("Local" to local, "Cloud" to cloud); until { has("Server") && has("Cloud is unreachable") }
        search("zzz"); until { has("Searched 1 saved or loaded chat. Cloud couldn't be reached.") }; assertFalse(has("Searched all"))
        tapTag("filter-Local"); until { has("Searched all 1 chat.") }
        chosen(compose.onNodeWithTag("filter-Local"), true); chosen(compose.onNodeWithTag("filter-Cloud"), false) // 1.9.5: the agent chips are a group
    }
    @Test fun tryingAgainAsksOnlyTheAgentInView() {
        many(40); many(40, cloud); list("Local" to local, "Cloud" to cloud); until { has("Chat 39") }; tapTag("filter-Local"); search("words1x here"); local.morePagesFail = true; until { hasTag("searchOlder") }; tapTag("searchOlder"); until { hasTag("moreFailed") }; assertTrue("a failed page is not passed off as searched", has("Searched the newest 30 chats."))
        // the other agent's failure is not this one's
        tapTag("filter-Cloud"); until { !hasTag("moreFailed") && hasTag("searchOlder") }; tapTag("filter-Local"); until { hasTag("moreFailed") }; local.morePagesFail = false; tapTag("moreFailed"); until { has("Searched all 40 chats.") && has("Chat 1") }
        assertTrue(cloud.requests.none { it.path == "/api/sessions" && (it.query["offset"]?.toInt() ?: 0) > 0 })
    }
    /** At the end of the list before the first refresh is over (a slow health check): the next page still comes by itself. */
    @Test fun theNextPageComesAlthoughTheEndWasReachedEarly() {
        many(45); local.healthDelayMs = 1500; h = UiHarness("Local" to local, timing = timing); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Chat 44") }; compose.onNodeWithTag("chatList").performScrollToIndex(29); idle(); assertEquals(0, pages()); until { pages() > 0 }
    }
    @Test fun aFailedPageOfChatsShowsARetryRow() {
        repeat(45) { local.newSession("Chat $it").lastActive = 1_000.0 + it }
        local.morePagesFail = true
        list(); until { has("Chat 44") }
        compose.onNodeWithTag("chatList").performScrollToIndex(28)
        waitTag("moreFailed")
        val tries = pages()
        idle(1000)
        assertEquals("no hammering", tries, pages())
        local.morePagesFail = false
        tapTag("moreFailed")
        waitGone("moreFailed")
        until(5000) { runCatching { compose.onNodeWithTag("chatList").performScrollToIndex(45) }.isSuccess }
        waitFor("Chat 0")
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun rowsAndSearchFitASmallScreenWithHugeText() {
        many(40); list(fontScale = 2f); until { has("Chat 39") }; val s = local.sessions.values.first { it.title == "Chat 39" }; h.graph.drafts.setText(chatKey("agent-0", s.id), "x"); until { hasTag("draft-${s.id}") }
        assertTrue(compose.onNodeWithTag("draft-${s.id}", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.width > 40)
        search("zzz"); until { hasTag("searchOlder") }; compose.onNodeWithTag("searchOlder").performScrollTo().assertIsDisplayed()
    }
}
