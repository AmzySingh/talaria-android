package app.talaria.helpers

import app.talaria.api.HermesClient
import app.talaria.api.HermesJson
import app.talaria.api.MessageDto
import app.talaria.fake.FakeHelpers
import app.talaria.fake.FakeHermes
import app.talaria.history.HelperRows
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #222: what is said of a chat's helpers, and what is asked of the agent for it. */
class HelperWatchTest {
    private val fake = FakeHermes()
    private val client = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp())
    @Volatile private var later = 0L
    private val watch = HelperWatch({ client }) { System.currentTimeMillis() + later }
    private val chat = fake.newSession("Servers").also { s -> with(fake) { s.addMessage(msg("user", "Check all three servers")) } }
    @After fun tearDown() = fake.close()

    private fun rows() = chat.messages.map { HermesJson.decodeFromJsonElement(MessageDto.serializer(), it) }
    private fun look(live: Double? = null): Helpers { answered = runBlocking { watch.look("a", chat.id, HelperRows.sent(rows()), HelperRows.ended(rows()), live) }; return watch.seen("a", chat.id).value }
    private var answered = false
    /** What was asked since the last time: L the list, H its health, M rows of a helper. */
    private var before = 0
    private fun asked(): String = fake.requests.drop(before).joinToString("") { r -> if (r.path == "/health/detailed") "H" else if ("/messages" in r.path) "M" else if (r.query["source"] == "subagent" && r.query["include_children"] == "true") "L" else if (Regex("/api/sessions/[^/]+").matches(r.path)) "1" else "?" }.also { before = fake.requests.size }

    @Test fun oneAtWorkAndTheLeastThatIsAsked() {
        val h = FakeHelpers(fake, chat, listOf("disks", "updates"), at = 120.0); h.step(h.all[0], "df -h"); h.step(h.all[1], "apt list")
        val s = look(); assertEquals(2, s.working.size); assertEquals(listOf("disks", "updates"), s.all.map { it.task }); assertTrue(answered); assertFalse(s.old)
        assertEquals("the list, and whether anything works", "LH", asked())
        look(); assertEquals("then the list alone", "L", asked())
        later = HelperWatch.EVERY_MS * 3; look(); assertEquals("every third time both", "LH", asked())
    }

    @Test fun howOneEndedIsInItsLastRow() {
        val h = FakeHelpers(fake, chat, listOf("disks", "updates", "backups"), at = 120.0)
        h.finishes(h.all[0], "The disks couldn't be read."); h.breaks(h.all[1]); h.step(h.all[2], "ls")
        assertEquals("it ended: never that its work was done", listOf(HelperState.Finished, HelperState.Unfinished, HelperState.Working), look().all.map { it.state })
        assertEquals("LHMM", asked()); look(); assertEquals("once", "L", asked())
        assertEquals("The disks couldn't be read.", watch.lastRow("a", chat.id, h.all[0].id)?.text)
    }

    /** One that was killed stays open in Hermes's list for ever. */
    @Test fun afterARestartNoneIsSaidToWork() {
        val h = FakeHelpers(fake, chat, listOf("copy"), at = 120.0); h.step(h.one, "cp"); assertEquals(1, look().working.size)
        h.killed(); later = 30_000; before = fake.requests.size
        assertEquals("one such answer isn't enough", HelperState.Silent, look().all.single().state); assertEquals("nor said without looking for one that just ended", "LHL", asked())
        assertEquals(HelperState.Restarted, look().all.single().state); assertEquals("LH", asked())
        assertEquals("it stays so", HelperState.Restarted, look().all.single().state); assertEquals("and isn't asked again", "L", asked())
        // Another group works: that doesn't bring this one back. A new row of its own does.
        fake.activeDelegations.set(1); later = 90_000; assertEquals(HelperState.Restarted, look().all.single().state)
        h.row(h.one, fake.msg("assistant", "Still here."), ago = -60.0); assertEquals(HelperState.Working, look().all.single().state)
    }

    @Test fun oneThatEndedBetweenTwoAnswersDidntStop() {
        val h = FakeHelpers(fake, chat, listOf("disks"), at = 60.0); h.finishes(h.one, "Fine."); val ended = h.one.endedAt; h.one.endedAt = null
        fake.onDetailed = { h.one.endedAt = ended }
        assertEquals(HelperState.Finished, look().all.single().state); assertEquals("LHLM", asked())
    }

    @Test fun afterHalfAnHourWithoutASignItIsSaid() {
        val h = FakeHelpers(fake, chat, listOf("disks"), at = 4_000.0); h.step(h.one, "sleep", ago = 29 * 60.0)
        assertEquals(HelperState.Working, look().all.single().state)
        later = 2 * 60_000; val s = look().all.single()
        assertEquals(HelperState.Silent, s.state); assertFalse(s.over); assertEquals(h.one.lastActive * 1000, s.lastSignMs!!.toDouble(), 2_000.0)
    }

    @Test fun withoutAnAnswerWhatWasSeenStaysAndIsOld() {
        FakeHelpers(fake, chat, listOf("disks"), at = 60.0); val first = look()
        fake.refuseAll = 503; val s = look()
        assertFalse(answered); assertTrue(s.old); assertEquals("when it was seen", first.atMs, s.atMs); assertEquals(first.all, s.all)
        fake.refuseAll = null; assertFalse(look().old)
    }

    /** Its step isn't in the chat's saved rows until the task ends. */
    @Test fun aTaskStillAtWorkHasSentSomeOff() {
        val h = FakeHelpers(fake, chat, listOf("Count the files in all folders"), at = 5.0, rows = false)
        assertTrue(look().all.isEmpty())
        val one = look(live = h.one.startedAt - 3).all.single(); assertEquals(HelperState.Working, one.state); assertEquals("Count the files in all folders", one.task); assertEquals(HelperWatch.LIVE, one.step)
        with(fake) { h.sent.forEach { chat.addMessage(it) } }; assertEquals("then with its step", h.id, look().all.single().step)
    }

    /** #222 r1: the list has only the agent's 30 newest helpers, of every chat. One that was found stays, and is asked for by itself. */
    @Test fun oneThatWasFoundIsNeverLostBehindNewerOnes() {
        fake.activityOnlyInLists = true // as v1.0.0 and v1.0.8 answer for one alone
        val h = FakeHelpers(fake, chat, listOf("disks", "updates"), at = 1_500.0); h.step(h.all[0], "df", ago = 1_200.0); h.finishes(h.all[1], "Fine.", ago = 1_100.0); many()
        assertEquals("found further back", listOf(HelperState.Working, HelperState.Finished), look().all.map { it.state }); assertEquals("LLHM", asked())
        later = HelperWatch.EVERY_MS; assertEquals(listOf(HelperState.Working, HelperState.Finished), look().all.map { it.state }); assertEquals("the open one alone, not all of them again", "L1", asked())
        assertEquals("the same sign of life", h.all[0].lastActive * 1000, watch.seen("a", chat.id).value.all[0].lastSignMs!!.toDouble(), 2_000.0)
        h.step(h.all[0], "df -h", ago = 1.0) /* else a quick machine gives it the same moment as the 31 after it */; many(50); assertEquals("something new", System.currentTimeMillis().toDouble(), look().all[0].lastSignMs!!.toDouble(), 5_000.0); assertEquals("L1M", asked())
        h.finishes(h.all[0], "Full."); many(100); val s = look(); assertEquals(listOf(HelperState.Finished, HelperState.Finished), s.all.map { it.state }); assertEquals("Full.", watch.lastRow("a", chat.id, h.all[0].id)?.text); asked()
        look(); assertEquals("over: nothing more of it", "L", asked())
    }
    /** More than a page of helpers of another chat, all newer. */
    private fun many(from: Int = 0) { val o = fake.newSession("Another chat"); repeat(31) { i -> FakeHelpers(fake, o, listOf("Task $i"), id = "deleg_%08x".format(0x1000 + from + i), at = 0.0).let { it.finishes(it.one, "Fine.") } } }

    /** Of three, two were on the first page: the third is looked for further back too, once. */
    @Test fun oneOfThreeFurtherBackIsFoundToo() {
        val h = FakeHelpers(fake, chat, listOf("disks", "updates", "backups"), at = 1_500.0); h.finishes(h.all[0], "Fine.", ago = 1_200.0); many(); h.finishes(h.all[1], "Fine."); h.step(h.all[2], "ls")
        val s = look(); assertEquals(listOf("disks", "updates", "backups"), s.all.map { it.task }); assertEquals("LLHMM", asked())
        // One that isn't there at all: once.
        fake.sessions.remove(h.all[0].id); val w = HelperWatch({ client }); before = fake.requests.size
        repeat(2) { runBlocking { w.look("a", chat.id, HelperRows.sent(rows()), emptySet()) } }; assertEquals("LLHML", asked())
    }

    /** Deleted on the agent, it is gone; that isn't a failed look. */
    @Test fun oneDeletedOnTheAgentGoes() {
        val h = FakeHelpers(fake, chat, listOf("disks"), at = 1_500.0); h.step(h.one, "df", ago = 1_200.0); many(); assertEquals(1, look().all.size)
        fake.sessions.remove(h.one.id); assertTrue(look().all.isEmpty()); assertTrue(answered); asked(); look(); assertEquals("L", asked())
    }

    /** Differences under half a minute between the two clocks aren't corrected. */
    @Test fun aTaskAtWorkAndAnAgentWhoseClockIsBehind() {
        val h = FakeHelpers(fake, chat, listOf("Count the files"), at = 5.0, rows = false)
        assertEquals("Count the files", look(live = h.one.startedAt + 20).all.single().task); watch.forget("a/")
        h.finishes(h.one, "12.", ago = 4.0); assertTrue("it was over before the task began", look(live = h.one.startedAt + 20).all.isEmpty())
    }

    @Test fun lookingGoesOnOnlyWhileItCanTellMore() {
        val h = FakeHelpers(fake, chat, listOf("disks"), at = 60.0); val open = HelperRows.sent(rows()); val now = System.currentTimeMillis()
        assertTrue(look().goesOn(open, now)); h.finishes(h.one, "Fine.")
        assertTrue("its report comes within minutes", look().goesOn(open, now)); assertFalse("or never", look().goesOn(open, now + Helpers.LATE_MS + 5_000))
        assertFalse("it isn't open", look().goesOn(emptyList(), now))
        assertTrue("not listed yet", Helpers().goesOn(open, now - 30_000)); assertFalse("long gone", Helpers().goesOn(open, now + 3_600_000))
    }

    @Test fun whatIsForgottenIsGone() {
        FakeHelpers(fake, chat, listOf("disks")); look(); watch.forget("b/"); assertEquals(1, watch.seen("a", chat.id).value.all.size)
        watch.forget("a/"); assertTrue(watch.seen("a", chat.id).value.all.isEmpty())
    }
}
