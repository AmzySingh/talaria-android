package app.talaria.ui

import app.talaria.data.AgentConfig
import app.talaria.fake.FakeHermes
import app.talaria.ui.list.ChatListModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** 0.0.12: the chat list with chats from elsewhere when an agent hangs, fails or is slow, on its model alone: no screen, a real client and [FakeHermes]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class OthersModelTest {
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var m: ChatListModel

    /** The phone's clock goes on as time does: what the list waits for at most runs out. */
    private fun until(ms: Long = 15_000, what: () -> String = { "" }, cond: () -> Boolean) {
        val began = System.currentTimeMillis(); var at = began
        while (true) {
            val now = System.currentTimeMillis(); ShadowLooper.idleMainLooper(now - at, TimeUnit.MILLISECONDS); at = now
            if (cond()) return
            if (now - began > ms) throw AssertionError("not within $ms ms ${what()}")
            Thread.sleep(5)
        }
    }
    private fun pass(ms: Long) { val end = System.currentTimeMillis() + ms; until(ms + 1_000) { System.currentTimeMillis() >= end } }
    private fun chats(on: FakeHermes, n: Int, name: String, source: String, from: Double, step: Double = 10.0) =
        List(n) { i -> on.newSession("$name $i").also { it.source = source; it.lastActive = from - i * step } }
    private fun open(vararg agents: Pair<String, FakeHermes>, again: Boolean = false) {
        h = if (again) UiHarness(*agents, restartOf = h) else UiHarness(*agents)
        m = ChatListModel(h.graph, h.scope); m.askOthers(true); m.refresh(withHealth = false)
    }
    private fun read() { until { m.loadedOnce && !m.refreshing }; pass(400) }
    private fun refresh(fresh: Boolean = false) { m.refresh(withHealth = false, fresh = fresh); read() }
    private val agents: List<AgentConfig> get() = h.graph.agents.value
    private fun titles() = m.rows(agents).map { it.title }
    /** The screen: [n] rows from the [at]th on. */
    private fun see(at: Int, n: Int = 8) = m.rows(agents).drop(at).take(n).map { it.key }.also { m.look(it, top = at == 0) }
    private fun more(asked: Boolean = false) { m.loadMore(userAsked = asked); until(60_000) { !m.loadingMore } }
    private fun toTheEnd() { var n = 0; while (m.end != null) { assertTrue("it ends", n++ < 60); see(titles().size - 8); more() }; see(titles().size - 8) }
    private fun lists(f: FakeHermes, source: String?) = f.requests.filter { it.method == "GET" && it.path == "/api/sessions" && it.query["source"] == source }

    /** One agent's own older pages failed and the other's went on below: "Tap to try again" reads them down to there, and what is on screen stays. */
    @Test fun aRetryOfOlderChatsKeepsTheScreen() {
        chats(local, 200, "L", "api_server", 10_000.0); val c = chats(cloud, 300, "C", "api_server", 9_995.0)
        open("Local" to local, "Cloud" to cloud); read()
        cloud.morePagesFail = true; toTheEnd(); assertTrue(m.loadMoreFailed()); assertEquals("L 199", titles().last())
        val on = m.rows(agents).takeLast(8).map { it.key }; m.look(on, false)
        cloud.morePagesFail = false; cloud.morePagesDelayMs = 100
        m.loadMore(userAsked = true); var least = on.size
        until(60_000) { least = minOf(least, m.rows(agents).count { it.key in on }); !m.loadingMore }
        assertEquals("on screen all the while", on.size, least); assertFalse(m.loadMoreFailed())
        val now = titles(); assertTrue("read down to there", c.filter { it.lastActive > 10_000.0 - 1_990 }.all { it.title in now })
        toTheEnd(); assertEquals(500, titles().size)
    }

    private fun savedWithMoreBelow() {
        chats(local, 200, "L", "api_server", 10_000.0); chats(cloud, 5, "C", "api_server", 9_995.0); chats(cloud, 100, "T", "telegram", 9_994.0, 1.0); chats(cloud, 250, "J", "cron", 9_993.5, 1.0)
        open("Local" to local, "Cloud" to cloud); read()
        until { h.folder.walkTopDown().count { it.name.startsWith("o_") } == 2 }; pass(300)
    }
    /** Local's 30 newest are in the list soon, though what Cloud had saved ends far above them, and nobody says that anything failed. [ms]: until Cloud has answered. */
    private fun othersComeSoon(ms: Long) {
        val began = System.currentTimeMillis(); until { titles().isNotEmpty() }; see(0)
        until(5_000, { "of Local's: ${titles().count { it.startsWith("L ") }}, all ${titles().size}" }) { m.loadMore(); titles().count { it.startsWith("L ") } >= 30 }
        assertTrue("after 2 seconds, ${System.currentTimeMillis() - began}", System.currentTimeMillis() - began < 4_500)
        assertFalse("nothing failed", m.loadMoreFailed())
        // The answers come while the owner reads further down: they wait for the top, and nothing calls that a failure.
        val on = see(20); pass(maxOf(0, ms - (System.currentTimeMillis() - began)) + 500)
        assertFalse("it only waits", m.loadMoreFailed()); assertEquals("nothing moved", on, m.rows(agents).map { it.key }.let { l -> l.subList(l.indexOf(on.first()), l.indexOf(on.last()) + 1) })
        cloud.listDelayMs = 0; cloud.othersDelayMs = 0; see(0); pass(500); toTheEnd()
        assertEquals("all of it in the end", 305, titles().size); assertFalse(m.loadMoreFailed())
    }
    @Test fun aSlowAgentsSavedChatsHoldTheOthersForTwoSeconds() { savedWithMoreBelow(); cloud.listDelayMs = 6_000; open("Local" to local, "Cloud" to cloud, again = true); othersComeSoon(12_000) }
    @Test fun alsoWhenOnlyTheListsFromElsewhereAreSlow() { savedWithMoreBelow(); cloud.othersDelayMs = 6_000; open("Local" to local, "Cloud" to cloud, again = true); othersComeSoon(6_000) }

    /** The newest of any kind couldn't be read once: "Couldn't load more chats" goes with the next look, or with a tap on it. */
    @Test fun theFailedLineGoesOnceItWorksAgain() {
        chats(local, 100, "T", "telegram", 10_000.0); chats(local, 150, "J", "cron", 10_000.0); chats(local, 50, "L", "api_server", 9_999.0)
        open("Local" to local); read(); assertFalse(m.loadMoreFailed())
        for (tap in listOf(false, true)) {
            local.othersFail = true; refresh(fresh = true); assertTrue(m.loadMoreFailed())
            local.othersFail = false; see(10); if (tap) more(asked = true) else refresh()
            pass(400); assertFalse("tap: $tap", m.loadMoreFailed())
        }
    }

    /** The newest of any kind couldn't be read. Back in the app they are, and "Tap to try again" is tapped meanwhile: it counts once that is over. */
    @Test fun aTapWhileTheNewestAreReadAgainCounts() {
        chats(local, 300, "L", "api_server", 10_000.0); chats(cloud, 300, "T", "telegram", 9_999.0); chats(cloud, 400, "J", "cron", 9_998.0, 8.0)
        open("Local" to local, "Cloud" to cloud); read()
        see(0); cloud.othersFail = true; refresh(fresh = true); toTheEnd(); assertTrue(m.loadMoreFailed())
        val on = m.rows(agents).takeLast(8).map { it.key }; cloud.othersFail = false; cloud.othersDelayMs = 300
        fun asked() = cloud.requests.count { it.method == "GET" && it.path == "/api/sessions" && it.query["source"] != "api_server" }
        val n = asked(); m.refresh(withHealth = false); until { asked() > n }
        m.loadMore(userAsked = true); until(60_000) { !m.loadingMore && !m.refreshing }; pass(1_000)
        assertFalse("tapped once", m.loadMoreFailed()); assertTrue("on screen still", m.rows(agents).map { it.key }.containsAll(on))
        assertTrue("down to there", titles().count { it.startsWith("T ") } > 250)
    }

    /** One agent's lists hang: the other's are read all the same. */
    @Test fun anAgentThatHangsLeavesTheOthersAlone() {
        for (s in listOf("telegram", "discord", "slack", "signal", "local")) { chats(local, 3, "L $s", s, 10_000.0); chats(cloud, 3, "C $s", s, 9_999.0) }
        chats(cloud, 2, "Own", "api_server", 9_000.0)
        open("Local" to local, "Cloud" to cloud); read(); see(0)
        local.othersDelayMs = 4_000; cloud.listDelayMs = 200
        cloud.newSession("New").also { it.source = "telegram"; it.lastActive = 11_000.0 }
        m.refresh(withHealth = false); until(3_000) { "New" in titles() }
    }

    /** Far down, a return reads the lists again by 200, not by 30. */
    @Test fun aReturnAsksForManyAtOnce() {
        chats(local, 700, "T", "telegram", 10_000.0); chats(local, 450, "L", "api_server", 9_999.0)
        open("Local" to local); read(); toTheEnd(); assertEquals(1_150, titles().size); val on = see(titles().size - 8)
        local.requests.clear(); refresh(); pass(600)
        assertEquals("nothing on screen went", on, m.rows(agents).filter { it.key in on }.map { it.key })
        assertTrue("Telegram: ${lists(local, "telegram").size}", lists(local, "telegram").size in 1..5); assertTrue("own: ${lists(local, "api_server").size}", lists(local, "api_server").size in 1..4)
    }

    /** Hermes names nobody who could have chats at the computer: they are asked once, and if there are none not on every return. */
    @Test fun aSourceWithoutChatsIsNotAskedOnEveryReturn() {
        chats(local, 40, "T", "telegram", 10_000.0); chats(local, 250, "J", "cron", 10_000.0, 1.0); chats(local, 10, "L", "api_server", 9_999.0)
        open("Local" to local); read(); toTheEnd(); see(0); assertTrue(lists(local, "tui").isNotEmpty())
        local.requests.clear(); refresh(); pass(300)
        assertTrue(lists(local, "telegram").isNotEmpty()); for (s in listOf("cli", "tui", "desktop")) assertEquals(s, 0, lists(local, s).size)
        local.newSession("First of them").also { it.source = "tui"; it.lastActive = 9_990.0 }; refresh(fresh = true); until { "First of them" in titles() }
    }

    /** Hermes goes on with a copy under another id (its row: the first one's parent and start, the last one's id): still one row for both. */
    @Test fun aCopyShortenedUnderANewIdStandsForBoth() {
        local.newSession("Dentist", "tg1").also { it.source = "telegram"; it.lastActive = 5_000.0 }
        val copy = local.newSession("Dentist #2", "copytip").also { it.parentId = "tg1"; it.lastActive = 9_000.0 }
        open("Local" to local); read(); assertEquals(listOf("Dentist #2"), titles())
        copy.lineageRootId = "copyroot"; refresh(); assertEquals(listOf("Dentist #2"), titles())
    }

    /** Pulled down, then scrolled before the answer: a source seen for the first time joins once the list is back at its top. */
    @Test fun aSourceFoundWhileScrolledDownJoinsAtTheTop() {
        chats(local, 60, "L", "api_server", 10_000.0); chats(local, 5, "T", "telegram", 9_999.0, 100.0)
        open("Local" to local); read(); see(0)
        chats(local, 20, "D", "discord", 9_998.0, 20.0); local.othersDelayMs = 700
        m.refresh(withHealth = false, fresh = true); pass(300); val on = see(6); local.othersDelayMs = 0
        until { !m.refreshing }; pass(1_500); assertEquals(on, m.rows(agents).map { it.key }.let { l -> l.subList(l.indexOf(on.first()), l.indexOf(on.last()) + 1) })
        see(0); until { titles().count { it.startsWith("D ") } > 3 }
    }

    /** A row that names itself as the chat it goes on from is still a chat. */
    @Test fun aRowThatNamesItselfIsShown() {
        val s = local.newSession("Dentist", "tg1").also { it.source = "telegram"; it.lineageRootId = "tg1" }; val mine = local.newSession("Mine", "own1").also { it.lineageRootId = "own1" }
        open("Local" to local); read(); assertEquals(setOf(s.title, mine.title), titles().toSet())
    }

    // ---- the app lock, and a start that is scrolled at once ----

    private fun fromElsewhere() = local.requests.filter { it.path == "/health/detailed" || it.path == "/api/sessions" && it.query["source"] != "api_server" }
    /** Locked while requests of a load still wait for their turn: they aren't sent, nothing counts as failed, and after the lock all is read again. */
    @Test fun lockedDuringALoadTheRestIsNotAsked() {
        for (s in listOf("telegram", "discord", "slack", "signal", "local", "whatsapp", "email", "sms")) chats(local, 3, s, s, 10_000.0)
        chats(local, 3, "Own", "api_server", 9_000.0)
        open("Local" to local); read(); see(0); local.requests.clear(); local.othersDelayMs = 700
        m.refresh(withHealth = false); until { fromElsewhere().size >= 2 }; pass(100)
        val before = fromElsewhere().size; h.graph.locked.value = true; pass(3_000)
        assertEquals("sent from behind the lock", before, fromElsewhere().size); assertFalse(m.loadMoreFailed()); assertEquals(27, titles().size)
        local.othersDelayMs = 0; local.newSession("New one").also { it.source = "sms"; it.lastActive = 11_000.0 }
        h.graph.locked.value = false; refresh(); assertTrue("read again", "New one" in titles())
    }
    @Test fun lockedDuringAPullAskedTwiceTheSecondIsNotMade() {
        chats(local, 5, "T", "telegram", 10_000.0); chats(local, 250, "J", "cron", 10_000.0); chats(local, 3, "Own", "api_server", 9_000.0)
        open("Local" to local); read(); see(0); local.requests.clear(); local.othersDelayMs = 1_000
        m.refresh(withHealth = false, fresh = true); until { fromElsewhere().isNotEmpty() && !m.refreshing }
        m.refresh(withHealth = false); until { !m.refreshing }; pass(100)
        val before = fromElsewhere().size; h.graph.locked.value = true; pass(3_000)
        assertEquals("sent from behind the lock", before, fromElsewhere().size)
    }
    /** Scrolled before the agent's first answer after a start: a source that is older than the 60 saved rows comes once the list is at its top. */
    @Test fun scrolledBeforeTheFirstAnswerNoSourceIsMissing() {
        chats(local, 100, "T", "telegram", 10_000.0, 1.0); chats(local, 20, "D", "discord", 9_890.0, 1.0); chats(local, 40, "L", "api_server", 9_999.5, 4.0)
        open("Local" to local); read(); until { h.folder.walkTopDown().count { it.name.startsWith("o_") } == 1 }; pass(500)
        local.listDelayMs = 900; open("Local" to local, again = true); until { titles().size > 20 }; see(5); read(); local.listDelayMs = 0
        see(0); pass(1_500); toTheEnd()
        assertEquals(20, titles().count { it.startsWith("D ") }); assertEquals(160, titles().size)
    }
}
