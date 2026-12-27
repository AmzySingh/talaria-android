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
import app.talaria.ui.chat.ClockFace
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
        for (t in listOf("Chats", "Today", "Earlier")) assertEquals(t, 1, compose.onAllNodes(hasText(t) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).fetchSemanticsNodes().size)
    }

    /** IDEA-5: the same search where a share chooses its chat. */
    @Test fun sharingFindsAChatByItsWordsInAnyOrder() {
        val s = local.newSession("Backup report for the server"); val o = local.newSession("Backup the NAS"); show(); online(); until { has("Backup the NAS") }
        h.graph.shared.value = app.talaria.SharedText("x"); until { hasTag("shareMore") }; settle()
        compose.onNodeWithTag("shareMore").performClick(); until { hasTag("shareSearch") }; settle()
        compose.onNodeWithTag("shareSearch").performTextInput("server backup")
        until { !hasTag("share-pick-agent-0-${o.id}") }; assertTrue(hasTag("share-pick-agent-0-${s.id}"))
    }

    private fun lookAgain() = compose.runOnUiThread { h.graph.returns.value += 1 }

    /** Archived here, restored on another device: its row is back, and older chats still load to the last. */
    @Test fun aChatRestoredElsewhereComesBack() {
        val all = many(60); val s = all[58]; show(); online(); until { hasTag("row-${s.id}") }; settle()
        archive(s); until { s.archived && has("Chat archived") }; settle(); assertFalse(hasTag("row-${s.id}"))
        val n = lists(); lookAgain(); until { lists() > n }; pass(300); assertFalse("still archived", hasTag("row-${s.id}"))
        s.archived = false; lookAgain(); until { hasTag("row-${s.id}") }
        scrollTo(28, 60); row(all[0]).assertIsDisplayed(); assertFalse(hasTag("moreFailed"))
    }

    /** The same when it was archived from inside the chat. */
    @Test fun aChatArchivedFromItsMenuComesBackToo() {
        val s = many(3)[1]; show(); online(); until { hasTag("row-${s.id}") }; settle()
        row(s).performClick(); until { hasTag("composer") }; settle()
        compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Rename") }; compose.onNodeWithText("Archive").performClick()
        until { s.archived && hasTag("chatList") }; settle(); assertFalse(hasTag("row-${s.id}"))
        s.archived = false; lookAgain(); until { hasTag("row-${s.id}") }
    }

    /** Guard: a list that was asked for before the chat was archived doesn't bring its row back. */
    @Test fun aListFromBeforeTheArchiveDoesntBringTheRowBack() {
        val s = many(3)[1]; show(); online(); until { hasTag("row-${s.id}") }; settle()
        val n = lists(); local.listDelayMs = 2_500; lookAgain(); until { lists() > n }
        archive(s); until { s.archived && has("Chat archived") }; compose.quiet(4_000)
        assertFalse(hasTag("row-${s.id}"))
    }

    private fun manyOnCloud(n: Int) = repeat(n) { i -> cloud.newSession("Far $i").lastActive = 1_000.0 + i }
    private fun older(f: FakeHermes) = f.requests.count { it.path == "/api/sessions" && (it.query["offset"]?.toInt() ?: 0) > 0 }

    /** Filtered on one agent, another one that can't send its older chats says nothing there. */
    @Test fun olderChatsAreAskedOnlyOfTheAgentInView() {
        val all = many(95); manyOnCloud(95); cloud.morePagesFail = true
        show("Local" to local, "Cloud" to cloud); online(); until { has("Chat 94") && has("Far 94") }
        compose.onNodeWithTag("filter-Local").performClick(); until { !has("Far 94") }; settle()
        scrollTo(28, 60, 90, 95); row(all[0]).assertIsDisplayed()
        assertFalse("not Local's failure", hasTag("moreFailed")); assertEquals("not asked", 0, older(cloud))
        compose.onNodeWithTag("filter-Cloud").performClick(); until { has("Far ") }; scrollTo(30); until { hasTag("moreFailed") }
    }

    /** Both were asked under All, and one is slow: the other's next page still comes once that is over, though nothing on its list changed. */
    @Test fun aSlowAgentDoesntEndTheOthersList() {
        val all = many(95); manyOnCloud(95); cloud.morePagesDelayMs = 4_000
        show("Local" to local, "Cloud" to cloud); online(); until { has("Chat 94") && has("Far 94") }; settle()
        scrollTo(58); until { older(cloud) == 1 && older(local) == 1 }
        compose.onNodeWithTag("filter-Local").performClick(); until { !has("Far ") }; settle()
        scrollTo(60, 90, 95); row(all[0]).assertIsDisplayed()
    }

    // ---- times ----

    private val zone = java.util.TimeZone.getDefault()
    @After fun clockBack() { ClockFace.now = System::currentTimeMillis; java.util.TimeZone.setDefault(zone) }
    private val phone: android.app.Application get() = androidx.test.core.app.ApplicationProvider.getApplicationContext()

    @Test fun aRowsTimeIsAsThePhoneIsSet() {
        val t = anHourAgoInTheAfternoon(); android.provider.Settings.System.putString(phone.contentResolver, android.provider.Settings.System.TIME_12_24, "12")
        local.newSession("Server").lastActive = t.toEpochSecond().toDouble(); show(); until { has("Server") }; settle()
        assertTrue(has(t.said("h:mm a"))); assertFalse(has(t.said("HH:mm")))
    }

    /** A chat used now, on a list that nothing else changes, with the time of day in the test's hands. */
    private fun usedNow(): Long {
        val t = System.currentTimeMillis(); ClockFace.now = { t }
        local.newSession("Server").lastActive = t / 1000.0; show(); online(); until { saysNow() && has("Today") }; settle(); return t
    }
    private fun saysNow() = compose.onAllNodes(hasText("now"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun nowDoesntStayOnAListLeftOpen() {
        val t = usedNow(); ClockFace.now = { t + 61_000 }
        compose.mainClock.advanceTimeBy(61_000); until { !saysNow() }
    }

    /** While the phone sleeps no waiting goes on: the time is looked at again when the screen is back. */
    @Test fun nowIsOverAfterThePhoneSlept() {
        val t = System.currentTimeMillis(); ClockFace.now = { t }; val face = ClockFace.of(phone)
        val screen = object : androidx.lifecycle.LifecycleOwner { override val lifecycle = androidx.lifecycle.LifecycleRegistry(this) }
        fun to(s: androidx.lifecycle.Lifecycle.State) { compose.runOnUiThread { screen.lifecycle.currentState = s }; compose.waitForIdle() }
        compose.runOnUiThread { screen.lifecycle.currentState = androidx.lifecycle.Lifecycle.State.RESUMED }
        compose.setContent { androidx.compose.runtime.CompositionLocalProvider(androidx.lifecycle.compose.LocalLifecycleOwner provides screen) { androidx.compose.material3.Text(app.talaria.ui.list.rememberTimeLabel(t / 1000.0, face)) } }
        compose.waitForIdle(); assertTrue(saysNow())
        to(androidx.lifecycle.Lifecycle.State.CREATED); ClockFace.now = { t + 20 * 60_000 }; to(androidx.lifecycle.Lifecycle.State.RESUMED)
        val from = compose.mainClock.currentTime; until(3_000) { !saysNow() }
        assertTrue("not by the wait for the minute's end", compose.mainClock.currentTime - from < 30_000)
    }

    @Test fun todayEndsAtMidnightOnAListLeftOpen() {
        val t = usedNow(); ClockFace.now = { t + 86_400_000 }
        phone.sendBroadcast(android.content.Intent(android.content.Intent.ACTION_TIME_TICK)); until { has("Earlier") && !has("Today") }
    }
}

/** The phone's time zone is set to one where it is between three and four in the afternoon, whenever this runs: an hour ago there, the same day. */
internal fun anHourAgoInTheAfternoon(): java.time.ZonedDateTime {
    val now = java.time.Instant.now(); val ahead = 15 - now.atZone(java.time.ZoneOffset.UTC).hour
    java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("GMT%+03d:00".format(ahead)))
    return now.minusSeconds(3600).atZone(java.time.ZoneId.systemDefault())
}
internal fun java.time.ZonedDateTime.said(pattern: String): String = java.time.format.DateTimeFormatter.ofPattern(pattern, java.util.Locale.getDefault()).format(this)
