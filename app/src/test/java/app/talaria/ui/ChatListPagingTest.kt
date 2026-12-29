package app.talaria.ui

import app.talaria.fake.FakeHermes
import app.talaria.ui.list.ChatListModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** The chat list's paging and search, on its model alone: no screen, a real client and FakeHermes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class ChatListPagingTest {
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var m: ChatListModel
    @After fun tearDown() { local.close() }

    private fun until(ms: Long = 10_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (true) { ShadowLooper.idleMainLooper(); if (cond()) return; if (System.currentTimeMillis() > end) throw AssertionError("not within $ms ms"); Thread.sleep(5) }
    }
    /** "Chat 0" is the oldest. */
    private fun many(n: Int) = (0 until n).map { i -> local.newSession("Chat $i").also { it.lastActive = 1_000.0 + i } }
    private fun open() { h = UiHarness("Local" to local); m = ChatListModel(h.graph, h.scope); refresh() }
    private fun refresh() { m.refresh(withHealth = false, again = true); until { m.loadedOnce && !m.refreshing } }
    private val agents get() = h.graph.agents.value
    private fun titles() = m.rows(agents).map { it.title }
    private fun older() { m.loadMore(); until { !m.loadingMore } }
    private fun toTheEnd() { var n = 0; while (m.olderLeft(agents)) { assertTrue("it ends", ++n < 10); older() } }
    private fun pages() = local.requests.count { it.path == "/api/sessions" && it.query["offset"] != "0" }

    /** SCR-1: Hermes counts only the rows that aren't pinned, so a pinned chat among the 30 newest makes a full page say "no more". */
    @Test fun aPinnedChatUsedLatelyDoesntEndTheList() {
        many(45).last().pinned = true
        open()
        m.search = "zzz"; assertFalse(m.searched(agents), "Searched all" in m.searched(agents)); m.search = ""
        toTheEnd()
        assertEquals((0 until 45).map { "Chat $it" }.toSet(), titles().toSet())
        m.search = "zzz"; assertEquals("Searched all 45 chats.", m.searched(agents))
    }

    /** The same on a later page: an old pin is in that page's 30 rows. */
    @Test fun aPinnedChatOnALaterPageDoesntEndTheListEither() {
        many(95)[45].pinned = true
        open(); toTheEnd()
        assertEquals(95, titles().size)
    }

    /** Guard: more pins than a page holds must not ask for the same page for ever. */
    @Test fun manyPinsDontLoop() {
        many(35).forEach { it.pinned = true }
        open(); toTheEnd()
        assertEquals(35, titles().size); assertEquals("no request for a page that can't be there", 1, pages())
    }
    @Test fun archivedPinsDontLoopEither() {
        many(75).take(35).forEach { it.pinned = true; it.archived = true }
        open(); toTheEnd(); val n = pages(); toTheEnd()
        assertEquals(40, titles().size); assertEquals("the end is the end", n, pages())
    }

    /** #193: read off the list as it comes anyway, no request more; one that may only be further down keeps its words. */
    @Test fun aChatDeletedElsewhereLeavesNoWordsOnThePhone() {
        val all = many(60); all.forEachIndexed { i, s -> s.lastActive = 100_000.0 + i * 100 }; open()
        fun key(i: Int) = app.talaria.data.chatKey("agent-0", all[i].id)
        fun words() = h.graph.news.value.endings.filterValues { it.line != null }.keys
        // From another thread: a store write waited for on the main thread can hang the test.
        val write = Thread { kotlinx.coroutines.runBlocking { for (i in listOf(3, 50, 55)) h.graph.store.setEnded(key(i), app.talaria.data.Ending(app.talaria.data.Ending.How.Finished, (100_000L + i * 100) * 1000, "Line $i")) } }.apply { start() }; until { !write.isAlive }
        until { words().size == 3 }; refresh(); assertEquals("all are there", 3, words().size)
        fun reads() = local.requests.count { it.path == "/api/sessions" }
        val n = reads(); local.sessions.remove(all[50].id); refresh(); until { words() == setOf(key(3), key(55)) }; assertEquals(n + 1, reads())
    }

    /** #193: nor an unread mark: the widget, the tile and the tasks sheet would say "1 to read" of a chat nobody can open. */
    @Test fun aChatDeletedOrArchivedElsewhereIsntUnreadAnyMore() {
        val all = many(60); all.forEachIndexed { i, s -> s.lastActive = 100_000.0 + i * 100 }; open()
        fun key(i: Int) = app.talaria.data.chatKey("agent-0", all[i].id)
        fun unread() = (0 until 60).filter { key(it) in h.graph.news.value.unread }.toSet()
        fun ends() = (0 until 60).filter { key(it) in h.graph.news.value.endings }.toSet()
        h.write { for (i in listOf(3, 4, 50, 52, 55)) setEnded(key(i), app.talaria.data.Ending(app.talaria.data.Ending.How.Finished, (100_000L + i * 100) * 1000)); setUnread(key(5), true); setUnread(key(56), true) }
        until { unread() == setOf(3, 4, 5, 50, 52, 55, 56) }; refresh(); Quiet.pass(500); assertEquals("all are there, or further down", setOf(3, 4, 5, 50, 52, 55, 56), unread())
        // 3, 4 and 5 may only be further down, 56 has no end to tell the time by: theirs stay, until the whole list is known.
        listOf(3, 5, 50, 56).forEach { local.sessions.remove(all[it].id) }; all[52].archived = true
        refresh(); until { unread() == setOf(3, 4, 5, 55, 56) }; assertEquals(setOf(3, 4, 55), ends())
        toTheEnd(); refresh(); until { unread() == setOf(4, 55) }; assertEquals(setOf(4, 55), ends())
        assertEquals("on the widget", 2, app.talaria.home.homeFace(emptyList(), h.graph.news.value.unread, setOf("agent-0"), lockOn = false).toRead)
    }

    /** The phone was away: it learns late of an end, when more than a page of other chats were used since. That one is only further down. */
    @Test fun anEndLearnedLateIsStillToRead() {
        val all = many(60); all.forEachIndexed { i, s -> s.lastActive = 100_000.0 + i * 100 }; open()
        val key = app.talaria.data.chatKey("agent-0", all[3].id) // used last at 100300; the phone learned of its end at 105500
        h.write { setEnded(key, app.talaria.data.Ending(app.talaria.data.Ending.How.Finished, 105_500L * 1000)) }
        until { key in h.graph.news.value.unread }; refresh(); Quiet.pass(700); assertTrue(key in h.graph.news.value.unread)
    }
    /** Archived, the list asked for without it, and Undo meanwhile: the row is back, and so is what is unread in it. */
    @Test fun anUndoWhileTheListIsOnItsWayKeepsTheMark() {
        val all = many(60); all.forEachIndexed { i, s -> s.lastActive = 100_000.0 + i * 100 }; val s = all[55]; open(); s.archived = true
        val key = app.talaria.data.chatKey("agent-0", s.id); fun reads() = local.requests.count { it.path == "/api/sessions" }
        val n = reads(); local.listDelayMs = 800; m.refresh(withHealth = false); until { reads() > n }; Thread.sleep(100)
        s.archived = false; m.upsertLocal("agent-0", app.talaria.api.SessionDto(s.id, title = s.title, last_active = s.lastActive))
        h.write { setEnded(key, app.talaria.data.Ending(app.talaria.data.Ending.How.Finished, 105_500L * 1000)) }; until { key in h.graph.news.value.unread }
        assertTrue("still on its way", m.refreshing); until { !m.refreshing }; Quiet.pass(700); assertTrue(key in h.graph.news.value.unread)
    }
    /** Hermes can go on with a shortened chat under a new id (compression.in_place off): it names the first part, whose mark stays. */
    @Test fun aChatShortenedUnderANewIdKeepsItsMark() {
        val all = many(5); open(); val key = app.talaria.data.chatKey("agent-0", all[2].id)
        h.write { setEnded(key, app.talaria.data.Ending(app.talaria.data.Ending.How.Finished, 2_000_000)) }; until { key in h.graph.news.value.unread }
        local.sessions.remove(all[2].id); local.newSession("Chat 2, shortened").also { it.lastActive = 3_000.0; it.lineageRootId = all[2].id }
        refresh(); Quiet.pass(700); assertTrue(key in h.graph.news.value.unread)
    }
    /** The list was asked for before its task ended: that says nothing of the chat. */
    @Test fun whatEndedWhileTheListWasOnItsWayIsStillToRead() {
        val s = many(3)[1]; open(); val key = app.talaria.data.chatKey("agent-0", s.id); local.sessions.remove(s.id)
        fun reads() = local.requests.count { it.path == "/api/sessions" }
        val n = reads(); local.listDelayMs = 800; m.refresh(withHealth = false); until { reads() > n }
        h.write { setEnded(key, app.talaria.data.Ending(app.talaria.data.Ending.How.Finished, System.currentTimeMillis() + 60_000)) }; until { !m.refreshing }; Quiet.pass(500)
        assertTrue(key in h.graph.news.value.unread)
    }

    /** The list moved twice while older chats loaded: it says so and offers another try; asked again, they come. */
    @Test fun aListThatKeepsMovingSaysSoAndCanBeTriedAgain() {
        many(60); open(); local.newSession("New 1").lastActive = 5_000.0
        fun firsts() = local.requests.count { it.method == "GET" && it.path == "/api/sessions" && it.query["offset"] == "0" }
        val before = firsts(); local.listDelayMs = 600; m.loadMore()
        until { firsts() > before }; Thread.sleep(150); local.newSession("New 2").lastActive = 6_000.0 // read again, and moved again before the next try
        until { !m.loadingMore }; local.listDelayMs = 0
        assertTrue("said", m.loadMoreFailed()); assertTrue(m.olderLeft(agents))
        m.loadMore(userAsked = true); until { !m.loadingMore }; assertFalse(m.loadMoreFailed())
        toTheEnd(); assertEquals(62, titles().size)
    }

    /** SCR-7: what was archived here is gone from the agent's list, so the next page starts that much earlier. */
    @Test fun archivingAFewSkipsNoOlderChats() {
        val all = many(60); open()
        m.rows(agents).take(5).forEach { r -> local.sessions[r.session.id]!!.archived = true; m.hideLocal(r, true) }
        toTheEnd()
        assertEquals(all.filter { !it.archived }.map { it.title }.toSet(), titles().toSet()); assertEquals(55, titles().size)
    }

    /** Restored elsewhere, then deleted or archived again while the list is on its way: that list is older, so the row stays away. */
    @Test fun aListOnItsWayDoesntBringBackWhatIsHiddenAgain() {
        val s = many(5)[2]; open(); val r = m.rows(agents).first { it.session.id == s.id }
        m.hideLocal(r, true); m.archived(r); assertFalse("Chat 2" in titles())
        fun reads() = local.requests.count { it.path == "/api/sessions" }
        val n = reads(); local.listDelayMs = 600; m.refresh(withHealth = false); until { reads() > n }
        m.hideLocal(r, true); until { !m.refreshing }
        assertFalse(titles().toString(), "Chat 2" in titles())
    }

    /** The oldest chat loaded was archived here and restored elsewhere, and the list isn't read again before the next page. */
    @Test fun aRestoredChatDoesntEndTheList() {
        val s = many(100)[70]; open(); val r = m.rows(agents).last(); assertEquals(s.id, r.session.id)
        s.archived = true; m.hideLocal(r, true); m.archived(r); s.archived = false
        toTheEnd()
        assertEquals(100, titles().size); m.search = "zzz"; assertEquals("Searched all 100 chats.", m.searched(agents))
    }

    /** SCR-18: a rename that lands while older chats load stays. */
    @Test fun aRenameWhileOlderChatsLoadStays() {
        many(40); open()
        local.morePagesDelayMs = 600; m.loadMore(); until { pages() == 1 }
        m.upsertLocal("agent-0", m.rows(agents).first().session.copy(title = "Renamed"))
        until { !m.loadingMore }
        assertTrue(titles().toString(), "Renamed" in titles()); assertEquals(40, titles().size)
    }

    /** SCR-2: a refresh nobody asked for keeps the older chats already loaded; what is gone from the newest page goes. */
    @Test fun anAutomaticRefreshKeepsTheOlderChats() {
        val all = many(90); open(); older(); assertTrue("Chat 35" in titles())
        local.sessions.remove(all[80].id)
        refresh()
        assertTrue("still loaded", "Chat 35" in titles()); assertFalse("deleted elsewhere", "Chat 80" in titles())
        toTheEnd(); assertEquals(89, titles().size)
    }

    /** Guard: after a long time away much is new: no gap between that and what was loaded. */
    @Test fun aRefreshAfterALongTimeLeavesNoGap() {
        many(60); open(); older(); assertEquals(60, titles().size)
        repeat(50) { i -> local.newSession("New $i").lastActive = 5_000.0 + i }
        refresh(); assertTrue(m.olderLeft(agents))
        toTheEnd(); assertEquals(110, titles().size)
    }

    /** What went elsewhere among the older chats is no row any more, and the next page doesn't skip as many. */
    private fun goneElsewhere(refreshed: Boolean) {
        val all = many(90); open(); older(); assertTrue("Chat 40" in titles())
        all[40].archived = true; local.sessions.remove(all[45].id)
        if (refreshed) { refresh(); assertFalse("no stale row", "Chat 40" in titles() || "Chat 45" in titles()); assertTrue("kept", "Chat 30" in titles()) }
        toTheEnd()
        assertEquals((0 until 90).filter { it != 40 && it != 45 }.map { "Chat $it" }.toSet(), titles().toSet())
        m.search = "zzz"; assertEquals("Searched all 88 chats.", m.searched(agents))
    }
    @Test fun olderChatsGoneElsewhereGoAndSkipNone() = goneElsewhere(refreshed = true)
    @Test fun olderChatsGoneSinceTheLastLookSkipNone() = goneElsewhere(refreshed = false)

    /** Guard: a new chat elsewhere doesn't push the oldest loaded one out. */
    @Test fun aNewChatKeepsTheOldestLoaded() {
        many(90); open(); older(); local.newSession("New").lastActive = 5_000.0
        refresh(); assertTrue("New" in titles() && "Chat 30" in titles()); assertEquals(61, titles().size)
        toTheEnd(); assertEquals(91, titles().size)
    }

    @Test fun anOldPinUnpinnedElsewhereIsStillFound() {
        val all = many(90); all[40].pinned = true; open(); older()
        all[40].pinned = false; refresh(); toTheEnd()
        assertTrue("Chat 40" in titles()); assertEquals(90, titles().size)
    }

    @Test fun unpinningAnOldChatHereSkipsNone() {
        val all = many(60); all[0].pinned = true; open()
        all[0].pinned = false; m.upsertLocal("agent-0", m.session("agent-0", all[0].id)!!.copy(pinned = false))
        toTheEnd(); assertEquals(60, titles().size)
    }

    /** More pins than a page holds, all newer than the rest: the rest still comes. */
    @Test fun aPageOfOnlyPinsIsNotTheEnd() {
        many(80).takeLast(40).forEach { it.pinned = true }
        open(); toTheEnd(); assertEquals(80, titles().size)
    }

    /** Guard: a pull to refresh is asked for, so it starts over, as it always did. */
    @Test fun aPullToRefreshStartsOver() {
        many(90); open(); older(); assertEquals(60, titles().size)
        m.refresh(withHealth = false, fresh = true); until { !m.refreshing }
        assertEquals(30, titles().size)
    }

    /** IDEA-5, SCR-26: every word, in any order, with or without its accents. */
    @Test fun searchFindsTheWordsInAnyOrder() {
        listOf("Backup report for the server", "Backup the NAS", "Café menu").forEach { local.newSession(it) }
        with(local) { newSession("Untold").also { it.addMessage(msg("user", "Which router is slow?")) } }
        open()
        fun found(q: String): List<String> { m.search = q; return titles() }
        assertEquals(listOf("Backup report for the server"), found("server backup"))
        assertEquals(listOf("Backup the NAS"), found("nas  BACKUP "))
        assertEquals(listOf("Café menu"), found("cafe")); assertEquals(listOf("Café menu"), found("CAFÉ"))
        assertEquals("a word of the title and one of the first message", listOf("Untold"), found("slow untold"))
        assertEquals("every word", emptyList<String>(), found("server nas"))
        assertEquals(4, found(" ").size)
    }
}
