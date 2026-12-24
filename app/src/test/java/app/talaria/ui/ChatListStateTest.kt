package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import app.talaria.fake.FakeHermes
import app.talaria.ui.agents.Reach
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the chat list keeps, says and gives back: its place, an agent that can't answer, archived chats. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ChatListStateTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close(); cloud.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun settle(ms: Long = 800) { compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
    /** Real time passes, the main thread running. */
    private fun pass(ms: Long) { val end = System.currentTimeMillis() + ms; until(ms + 5000) { System.currentTimeMillis() >= end } }
    private fun many(n: Int) = (0 until n).map { i -> with(local) { newSession("Chat $i").also { it.addMessage(msg("user", "words$i here")); it.lastActive = 1_000.0 + i } } }
    private fun show(vararg agents: Pair<String, FakeHermes> = arrayOf("Local" to local)) {
        h = UiHarness(*agents); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { hasTag("newChat") }
    }
    /** Its check is done (#203: online alone comes with the first good answer, while the list may still load). */
    private fun online() = until { h.graph.health.status.value["agent-0"].let { it?.reach == Reach.Online && it.version != null } }
    private fun lists() = local.requests.count { it.method == "GET" && it.path == "/api/sessions" }
    private fun row(s: FakeHermes.Session) = compose.onNodeWithTag("row-${s.id}")
    private fun scrollTo(vararg rows: Int) { for (i in rows) until(20_000) { runCatching { compose.onNodeWithTag("chatList").performScrollToIndex(i) }.isSuccess }; settle() }
    private fun archive(s: FakeHermes.Session) { row(s).performTouchInput { swipeLeft(durationMillis = 300) }; settle(); compose.onNodeWithTag("swipeArchive").performClick() }

    /** SCR-2 */
    @Test fun backFromAChatTheListIsWhereItWas() {
        val s = many(90)[30]; show(); online(); until { has("Chat 89") }
        scrollTo(28, 55, 60); /* the heading is row 0 */ row(s).assertIsDisplayed()
        row(s).performClick(); until { hasTag("composer") }
        val before = lists()
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("chatList") }
        until { lists() > before }; pass(500); settle()
        row(s).assertIsDisplayed()
    }

    /** SCR-2 */
    @Test fun aChatFoundAmongOlderOnesIsStillThereOnComingBack() {
        val s = many(90)[45]; show(); online(); until { has("Chat 89") }
        compose.openListSearch(); compose.onNodeWithTag("search").performTextInput("words45 here"); until { hasTag("searchOlder") }
        compose.onNodeWithTag("searchOlder").performClick(); until { hasTag("row-${s.id}") }
        row(s).performClick(); until { hasTag("composer") }
        val before = lists()
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("chatList") }
        until { lists() > before }; pass(500); settle()
        assertTrue(hasTag("row-${s.id}"))
    }

    /** Guard: at the top it stays at the top, so what comes above the first row is seen. */
    @Test fun atTheTopWhatComesAboveIsSeen() {
        many(20); show(); online(); until { has("Chat 19") }
        local.reachable = false; compose.runOnUiThread { h.graph.returns.value += 1 }
        until { has("Local is unreachable. Showing saved chats.") }
        compose.onNodeWithText("Local is unreachable. Showing saved chats.").assertIsDisplayed()
    }

    /** SCR-6 */
    @Test fun aRejectedKeyIsNotCalledUnreachable() {
        local.newSession("Server"); show(); online(); until { has("Server") }
        local.refuseAll = 401; compose.runOnUiThread { h.graph.returns.value += 1 }
        until { has("Local rejected the key. Showing saved chats.") }; assertFalse(has("unreachable"))
        compose.openListSearch(); compose.onNodeWithTag("search").performTextInput("zzz"); until { has("Searched 1 saved or loaded chat. Local rejected the key.") }
        compose.onNodeWithTag("editAgent-Local").performClick(); until { hasTag("fieldName") }
    }

    /** SCR-6 */
    @Test fun aRestartingAgentIsNotCalledUnreachable() {
        local.newSession("Server"); show(); online(); until { has("Server") }
        local.refuseAll = 503; compose.runOnUiThread { h.graph.returns.value += 1 }
        until { has("Local is restarting. Try again soon. Showing saved chats.") }; assertFalse(has("unreachable")); assertFalse(hasTag("editAgent-Local"))
    }

    /** SCR-9 (a): the list was read, so the agent is there: its dot says so without a pull. */
    @Test fun theDotFollowsWhatTheListFound() {
        local.newSession("Server"); local.reachable = false; show()
        until { h.graph.health.status.value["agent-0"]?.reach == Reach.Unreachable }
        local.reachable = true; compose.runOnUiThread { h.graph.returns.value += 1 }
        until { h.graph.health.status.value["agent-0"]?.reach == Reach.Online } // #203: by the list's own answer, without another check
        local.reachable = false; compose.runOnUiThread { h.graph.returns.value += 1 }
        until { h.graph.health.status.value["agent-0"]?.reach == Reach.Unreachable }
    }

    /** SCR-9 (b) */
    @Test fun oneSlowAgentDoesntKeepTheOthersChecking() {
        cloud.healthDelayMs = 6_000; cloud.listDelayMs = 6_000 /* #203: a list that is read is an answer too */; show("Local" to local, "Cloud" to cloud)
        until(4_000) { h.graph.health.status.value["agent-0"]?.reach == Reach.Online }
        assertNotEquals(Reach.Online, h.graph.health.status.value["agent-1"]?.reach)
    }

    /** SCR-4 (a) */
    @Test fun undoBringsBackEveryChatArchivedInARow() {
        val (a, b, c) = many(3); show(); online(); until { hasTag("row-${a.id}") }; settle()
        archive(a); until { a.archived && has("Chat archived") }; settle()
        archive(b); until { b.archived && has("2 chats archived") }; settle()
        compose.onNodeWithText("Undo").performClick()
        until { !a.archived && !b.archived && hasTag("row-${a.id}") && hasTag("row-${b.id}") }
        assertFalse(c.archived); settle(1000)
        archive(c); until { c.archived && has("Chat archived") } // counted from one again
    }

    /** SCR-23 */
    @Test fun archivingAChatThatIsGoneKeepsItsRowAway() {
        val (a) = many(2); show(); online(); until { hasTag("row-${a.id}") }; settle()
        local.sessions.remove(a.id)
        archive(a); until { has("That chat is no longer on Local.") }; settle()
        assertFalse(hasTag("row-${a.id}"))
    }

    /** SCR-25 */
    @Test fun anAgentWithNoChatsIsNamed() {
        local.newSession("Server"); show("Local" to local, "Cloud" to cloud); until { has("Server") }; online()
        compose.onNodeWithTag("filter-Cloud").performClick()
        until { has("No chats with Cloud yet. Start one below.") }
    }

    /** SCR-25 */
    @Test fun nothingSavedIsNotCalledNoChats() {
        local.newSession("Server"); local.reachable = false; show()
        until { has("Local is unreachable, and no chats are saved on this phone.") }; settle()
        assertFalse(has("Showing saved chats.")); assertFalse(has("No chats yet"))
    }

    /** SCR-25 */
    @Test fun theFirstLoadShowsItIsLoading() {
        local.newSession("Server"); local.listDelayMs = 1500; show()
        until(1_400) { hasTag("listLoading") }
        until { has("Server") }; assertFalse(hasTag("listLoading"))
    }

    /** UX-11 */
    @Test fun theListHasHeadings() {
        many(2); local.newSession("Fresh").lastActive = System.currentTimeMillis() / 1000.0; show(); until { has("Fresh") }
        for (t in listOf("Chats", "TODAY", "EARLIER")) assertEquals(t, 1, compose.onAllNodes(hasText(t) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).fetchSemanticsNodes().size)
    }

    /** IDEA-5: the same search where a share chooses its chat. */
    @Test fun sharingFindsAChatByItsWordsInAnyOrder() {
        val s = local.newSession("Backup report for the server"); val o = local.newSession("Backup the NAS"); show(); online(); until { has("Backup the NAS") }
        h.graph.shared.value = app.talaria.SharedText("x"); until { hasTag("shareMore") }; settle()
        compose.onNodeWithTag("shareMore").performClick(); until { hasTag("shareSearch") }; settle()
        compose.onNodeWithTag("shareSearch").performTextInput("server backup")
        until { !hasTag("share-pick-agent-0-${o.id}") }; assertTrue(hasTag("share-pick-agent-0-${s.id}"))
    }
}
