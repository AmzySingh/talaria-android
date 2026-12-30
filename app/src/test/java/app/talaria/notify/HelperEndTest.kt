package app.talaria.notify

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import app.talaria.api.SessionDto
import app.talaria.data.chatKey
import app.talaria.fake.FakeHelpers
import app.talaria.fake.FakeHermes
import app.talaria.helpers.HelperBook
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow

/** #222: what became of helpers, said with the app closed: once for each step that sent them, ever, and never more than is known. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = app.talaria.TalariaApp::class)
class HelperEndTest : NoticeTest() {
    private lateinit var chat: FakeHermes.Session
    private val key get() = chatKey("agent-0", chat.id)
    private fun book(): HelperBook = runBlocking { h.rawStore.helperBook() }
    private fun unread() = runBlocking { h.rawStore.unread.first() }
    private fun job(): JobInfo? = h.context.getSystemService(JobScheduler::class.java).getPendingJob(HelperJob.ID)
    /** The notices of helpers: all but the task's own. */
    private fun said() = active().filter { it.tag?.startsWith(Notifier.REPORT) == true }.map { it.notification }
    private fun saidTitles() = said().map { it.title() }
    private fun swipe() { nm().cancelAll() }

    /** The chats' names are on the phone, as after any look at the list. */
    private fun named() { h.graph.cache.putSessions("agent-0", listOf(SessionDto(chat.id, title = "Photo backup"))) }

    /** A reply that ended with helpers sent off, the app away. Its own notice has been swiped away. */
    private fun sentOff(vararg goals: String = arrayOf("Wait for the copy"), id: String = "deleg_0a1b2c3d", first: Boolean = true): FakeHelpers {
        if (first) { chat = home.newSession("Photo backup"); named() }
        val (_, run) = running("Back up the photos", chat.id)
        val f = FakeHelpers(home, chat, goals.toList(), id = id, say = "The copy runs. A helper will report here.", rows = false)
        run.finish(output = "The copy runs. A helper will report here.", transcript = f.sent)
        until("kept, with its helpers") { book().open.any { it.id == id && it.helpers.size == goals.size } }
        until("the reply's own notice") { active().isNotEmpty() }; swipe()
        h.write { setUnread(key, false) }
        return f
    }
    /** The phone's own time from here on. */
    private fun after(ms: Long) { val real = System::currentTimeMillis; val off = h.graph.helpers.now() - real() + ms; h.graph.helpers.now = { real() + off } }
    /** Android wakes the app. */
    private fun check(times: Int = 1) { val all = List(times) { h.scope.launch { h.graph.checkHelpers() } }; until("looked") { all.all { it.isCompleted } }; settle(100) }

    @Test fun aHelperThatReportsBackIsSaidOnce() {
        away(); val f = sentOff()
        val j = job()!!; assertTrue(j.isPeriodic); assertEquals(15 * 60_000L, j.intervalMillis); assertTrue("only with a network", j.requiredNetwork != null); assertFalse("not kept over a restart of the phone: that needs a permission", j.isPersisted)
        check(); assertEquals("it still works", emptyList<String>(), saidTitles()); assertFalse(key in unread())
        f.finishes(f.one, "All 4,210 photos are copied.\n\nTwo couldn't be read."); check()
        assertEquals(listOf("Helper reported back · Photo backup"), saidTitles()); assertEquals("Homelab: All 4,210 photos are copied.\nTwo couldn't be read.", said().single().text())
        assertTrue("the chat too", key in unread()); assertEquals(listOf("agent-0/${f.id}"), book().told); assertEquals(emptyList<Any>(), book().open)
        until("nothing left to look at") { job() == null }
        // Swiped away, looked at again, the app closed by Android and started again: never a second time.
        swipe(); check(); killedAndBack(); named(); check(2); f.reports(); check(); settle()
        assertEquals(emptyList<String>(), saidTitles())
    }

    /** #193: archived meanwhile, nobody can read it: the news is said, and its mark waits until the chat is on the list again. */
    @Test fun aReportForAnArchivedChatLeavesNoMark() {
        away(); val f = sentOff(); h.graph.runs.archived(key); f.finishes(f.one, "Copied."); check()
        assertEquals(listOf("Helper reported back · Photo backup"), saidTitles()); assertFalse(key in unread()); assertTrue(h.graph.runs.unarchived(key))
    }

    /** A new chat, left before the list was looked at again: the phone doesn't know its name, the agent does. */
    @Test fun aChatTheListHasNotSeenYetHasItsNameToo() {
        away(); val f = sentOff(); h.graph.cache.putSessions("agent-0", emptyList()); f.finishes(f.one, "Copied."); check()
        assertEquals(listOf("Helper reported back · Photo backup"), saidTitles())
    }

    /** Nor has the agent one yet: then its first words, as in the chat list. Hermes says those only there. */
    @Test fun aNewChatWithoutANameHasItsFirstWords() {
        away(); val f = sentOff(); chat.title = ""; with(home) { chat.addMessage(msg("user", "Back up the photos")) }; h.graph.cache.putSessions("agent-0", emptyList())
        f.finishes(f.one, "Copied."); check(); assertEquals(listOf("Helper reported back · Back up the photos"), saidTitles())
    }

    /** The name it has now, not the one of when the helper was sent off; and what the phone knows if the agent has none. */
    @Test fun itsNewestNameIsSaid() {
        away(); val f = sentOff(); h.graph.cache.putSessions("agent-0", listOf(SessionDto(chat.id, title = null, rawPreview = "Back up the photos"))); f.finishes(f.one, "Copied."); check()
        assertEquals(listOf("Helper reported back · Photo backup"), saidTitles()); swipe()
        val g = sentOff("The build", id = "deleg_99999999", first = false); chat.title = ""; h.graph.cache.putSessions("agent-0", listOf(SessionDto(chat.id, title = null, rawPreview = "Back up the photos"))); g.finishes(g.one, "Built."); check()
        assertEquals(listOf("Helper reported back · Back up the photos"), saidTitles())
    }

    @Test fun aTapOpensItsChat() {
        away(); val f = sentOff(); f.finishes(f.one, "Done."); check()
        val i = org.robolectric.Shadows.shadowOf(said().single().contentIntent).savedIntent
        assertEquals("agent-0" to chat.id, i.getStringExtra(Notifier.EXTRA_AGENT) to i.getStringExtra(Notifier.EXTRA_SESSION))
        h.graph.lookedAt("agent-0", chat.id); until("seen: it goes") { active().isEmpty() && key !in unread() }
    }

    @Test fun severalHelpersAreOneNoticeWhenTheLastHasEnded() {
        away(); val f = sentOff("web-1", "db-1", "nas")
        f.finishes(f.all[0], "web-1 is fine."); f.finishes(f.all[2], "nas is fine."); check(); assertEquals(emptyList<String>(), saidTitles())
        f.finishes(f.all[1], "db-1 is full."); check(); assertEquals(listOf("Helper reported back · Photo backup"), saidTitles())
        assertEquals("Homelab: 1 of 3\nweb-1 is fine.\n2 of 3\ndb-1 is full.\n3 of 3\nnas is fine.", said().single().text())
    }

    @Test fun twoStepsOfAChatAreTwoNotices() {
        away(); val a = sentOff("The copy"); val b = sentOff("The build", id = "deleg_99999999", first = false)
        a.finishes(a.one, "Copied."); b.breaks(b.one); check()
        assertEquals(setOf("Helper reported back · Photo backup", "Helper didn't finish · Photo backup"), saidTitles().toSet())
        assertEquals("Homelab · Open the chat to look.", said().single { "didn't" in it.title() }.text())
    }

    /** Two steps called in one breath: their times are the same, only what they were asked tells their helpers apart. */
    @Test fun twoStepsSentAtOnceKeepTheirOwnHelpers() {
        away(); chat = home.newSession("Photo backup"); named(); val (_, run) = running("Back up the photos", chat.id)
        val a = FakeHelpers(home, chat, listOf("The copy"), rows = false); val b = FakeHelpers(home, chat, listOf("The build"), id = "deleg_99999999", rows = false)
        run.finish(output = "Both run.", transcript = b.sent.take(2) + a.sent); until("kept, with their helpers") { book().open.associate { it.id to it.helpers } == mapOf(a.id to listOf(a.one.id), b.id to listOf(b.one.id)) }
        // Not known yet when the app closed: found by their times alone, each has one all the same.
        h.write { setHelperBook(HelperBook(helperBook().open.map { it.copy(helpers = emptyList()) })) }; killedAndBack(); named(); check()
        assertEquals(setOf(a.one.id, b.one.id), book().open.flatMap { it.helpers }.toSet()); assertEquals(listOf(1, 1), book().open.map { it.helpers.size })
    }

    @Test fun afterARestartOfTheAgentItSaysThatNobodyKnows() {
        away(); val f = sentOff(); f.killed()
        check(); assertEquals("once isn't sure: it may just have ended", emptyList<String>(), saidTitles())
        check(); assertEquals("nor twice in the same moment", emptyList<String>(), saidTitles())
        after(15 * 60_000); check(); assertEquals(listOf("Helper stopped · Photo backup"), saidTitles())
        assertEquals("Homelab restarted while it worked. Nobody knows if it finished.", said().single().text())
        swipe(); after(15 * 60_000); check(); assertEquals(emptyList<String>(), saidTitles())
    }

    /** The last helper can end between the two answers. */
    @Test fun oneThatEndedMeanwhileDidNotStop() {
        away(); val f = sentOff(); home.activeDelegations.set(0); check(); f.finishes(f.one, "Copied."); after(15 * 60_000); check()
        assertEquals(listOf("Helper reported back · Photo backup"), saidTitles())
    }

    @Test fun anAgentThatDoesNotAnswerIsAskedAgainNextTime() {
        away(); val f = sentOff(); f.finishes(f.one, "Copied."); home.reachable = false; home.dropAllConnections()
        check(); check(); assertEquals(emptyList<String>(), saidTitles()); assertEquals(1, book().open.size)
        home.reachable = true; check(); assertEquals(listOf("Helper reported back · Photo backup"), saidTitles())
    }

    @Test fun aDayWithoutASignOfLifeIsSaidOnce() {
        away(); val f = sentOff(); check(); after(23 * 3_600_000L); f.step(f.one, "wait"); check()
        after(23 * 3_600_000L); check(); assertEquals("a sign yesterday", emptyList<String>(), saidTitles())
        after(2 * 3_600_000L); check(); assertEquals(listOf("Talaria stopped watching · Photo backup"), saidTitles())
        assertEquals("Homelab: no news for a day. Open the chat to look.", said().single().text())
        swipe(); f.finishes(f.one, "Copied."); check(); assertEquals(emptyList<String>(), saidTitles()); until("no more looks") { job() == null }
    }

    /** The phone was off for two days: what the agent says now counts, not how long nobody asked. */
    @Test fun afterDaysWithoutALookTheAgentIsAskedFirst() {
        away(); val f = sentOff(); after(48 * 3_600_000L); home.reachable = false; home.dropAllConnections(); check(2); assertEquals(emptyList<String>(), saidTitles())
        home.reachable = true; f.step(f.one, "wait"); check(); assertEquals("it works", emptyList<String>(), saidTitles())
        f.finishes(f.one, "Copied."); check(); assertEquals(listOf("Helper reported back · Photo backup"), saidTitles())
    }

    @Test fun withTheAppLockOnOnlyGeneralWords() {
        away(); val a = sentOff("The copy"); val b = sentOff("The build", id = "deleg_99999999", first = false)
        Notifier.private = true; a.finishes(a.one, "Copied."); b.breaks(b.one); check()
        assertEquals(setOf("A task has an update", "A task couldn't finish"), saidTitles().toSet()); assertEquals(listOf("", ""), said().map { it.text() })
        for (n in said()) assertFalse(n.extras.keySet().filter { it.startsWith("android.") }.joinToString { n.extras.get(it).toString() }.let { "Photo" in it || "Homelab" in it || "Copied" in it })
    }

    /** What a phone that hides private notices shows of it while locked. */
    @Test fun itsPublicVersionSaysAsLittle() {
        away(); val f = sentOff(); f.finishes(f.one, "Copied."); check()
        assertEquals("A task has an update", said().single().publicVersion.title()); assertEquals("", said().single().publicVersion.text())
    }

    @Test fun withTheseNoticesOffTheChatIsStillUnread() {
        away(NotifyPrefs(replies = false)); val f = sentOff0(); f.finishes(f.one, "Copied."); check()
        assertEquals(emptyList<String>(), saidTitles()); assertTrue(key in unread())
        h.write { updateNotifyPrefs { NotifyPrefs() } }; until("on") { h.graph.notifyPrefs.value.replies }; check(); assertEquals("nor later", emptyList<String>(), saidTitles())
    }
    /** As [sentOff], where no reply has a notice. */
    private fun sentOff0(): FakeHelpers {
        chat = home.newSession("Photo backup"); named(); val (_, run) = running("Back up the photos", chat.id)
        val f = FakeHelpers(home, chat, listOf("Wait for the copy"), rows = false); run.finish(output = "It runs.", transcript = f.sent)
        until("kept") { book().open.any { it.helpers.isNotEmpty() } }; settle(200); h.write { setUnread(key, false) }
        return f
    }

    /** They follow "Replies", not "Helper agents", which is off unless the owner turned it on. */
    @Test fun aMutedAgentSaysNothing() {
        away(NotifyPrefs(mutedAgents = setOf("agent-0"))); val f = sentOff0(); f.finishes(f.one, "Copied."); check(); assertEquals(emptyList<String>(), saidTitles()); assertTrue(key in unread())
    }

    @Test fun withTheAppOpenNothingIsAskedOrSaid() {
        away(); val f = sentOff(); f.finishes(f.one, "Copied."); h.graph.foreground.value = true; settle(200)
        val n = home.requests.count { "/api/sessions/${f.one.id}" in it.path }; check(); assertEquals(n, home.requests.count { "/api/sessions/${f.one.id}" in it.path }); assertEquals(emptyList<String>(), saidTitles())
        val service = Robolectric.buildService(HelperJob::class.java).create().get()
        assertFalse("over at once", service.onStartJob(Shadow.newInstanceOf(JobParameters::class.java)))
        h.graph.foreground.value = false; check(); assertEquals("not lost", listOf("Helper reported back · Photo backup"), saidTitles())
    }

    @Test fun whatWasSeenInTheChatIsNotSaid() {
        away(); val f = sentOff(); f.finishes(f.one, "Copied."); h.graph.openHelpers.seen("agent-0", setOf(f.id)); until("over") { book().open.isEmpty() }
        check(); assertEquals(emptyList<String>(), saidTitles()); assertEquals(listOf("agent-0/${f.id}"), book().told)
        h.graph.openHelpers.note("agent-0", chat.id, listOf(app.talaria.history.SentOff(f.id, goals = f.goals, sentAt = System.currentTimeMillis() / 1000.0))); settle(200); assertEquals("nor kept again", emptyList<Any>(), book().open)
    }

    /** Hermes may drop the report, and summarise the step's row away: until it was on screen its chat has to find it. Read there, it stays; in the chat's own rows it is no longer needed. */
    @Test fun aStepStaysFindableAfterItsNotice() {
        away(); val f = sentOff("The copy", "The check"); f.finishes(f.all[0], "Copied."); f.finishes(f.all[1], "Fine."); check()
        val kept = book().past.single(); assertEquals(f.all.map { it.id }, kept.sent.helpers); assertEquals(2, kept.sent.count); assertFalse(kept.read); assertTrue(h.graph.openHelpers.isNews("agent-0", f.id))
        killedAndBack(); named(); until("read") { h.graph.openHelpers.saved.value.past.size == 1 }; check(); assertEquals("said once", 1, said().size)
        h.graph.openHelpers.seen("agent-0", emptySet(), setOf(f.id)); until("read") { !h.graph.openHelpers.isNews("agent-0", f.id) }; assertTrue(book().past.single().read)
        h.graph.openHelpers.seen("agent-0", setOf(f.id)); until("the chat has it") { book().past.isEmpty() }; assertEquals(listOf("agent-0/${f.id}"), book().told)
    }

    /** In groups each has a report of its own: the step is over with the last of them. */
    @Test fun aStepInGroupsIsReadWithTheLastOfItsReports() {
        away(); chat = home.newSession("Photo backup"); named(); val at = System.currentTimeMillis() / 1000.0
        h.graph.openHelpers.note("agent-0", chat.id, listOf(app.talaria.history.SentOff("deleg_1", listOf("deleg_1-1", "deleg_1-2"), listOf("a", "b"), at, at))); until("kept") { book().open.size == 1 }
        h.graph.openHelpers.seen("agent-0", setOf("deleg_1-1")); settle(200); assertEquals(1, book().open.size)
        h.graph.openHelpers.seen("agent-0", setOf("deleg_1-1", "deleg_1-2")); until("over") { book().open.isEmpty() }
    }

    /** The app reads a task's newest 100 rows at its end: a helper sent off early in a long one isn't in them. */
    /** The reads of the chat's rows that went back to where the task began, also among the summarised ones. */
    private fun readBack() = home.requests.filter { it.query["include_compacted"] == "true" && it.query["tool_preview_chars"] != null }
    private fun shortenedMeanwhile(rows: (List<kotlinx.serialization.json.JsonObject>) -> List<kotlinx.serialization.json.JsonObject> = { it }) {
        away(); chat = home.newSession("Photo backup"); named(); val (t, run) = running("Back up the photos", chat.id)
        run.toolStart("d1", "delegate_task", "1 tasks: Wait for the copy"); run.toolDone("d1", "delegate_task"); until("the step") { t.state.value.log.any { it is app.talaria.run.LogItem.Tool && it.status == app.talaria.run.StepStatus.Ok } }
        val f = FakeHelpers(home, chat, listOf("Wait for the copy"), rows = false); chat.compacted += rows(f.sent.take(2))
        run.finish(output = "All done here.", transcript = (1..10).flatMap { listOf(home.toolCallMsg("c$it", "terminal", """{"command":"ls $it"}"""), home.toolResultMsg("c$it", "terminal", """{"output":"x","exit_code":0}""")) } + home.msg("assistant", "All done here."))
        until("kept, with its helper") { book().open.singleOrNull()?.helpers == listOf(f.one.id) }; until("the reply's own notice") { active().isNotEmpty() }; swipe()
        f.finishes(f.one, "Copied."); check(); assertEquals(listOf("Helper reported back · Photo backup"), saidTitles())
        assertEquals("read once", 1, readBack().size)
    }
    /** Hermes shortened the chat before the task ended: the step's row is only among the summarised ones. */
    @Test fun oneSentOffInAChatShortenedMeanwhileIsSaidToo() = shortenedMeanwhile()
    /** Sent off through Hermes's tool that calls others: such an answer comes cut, and is asked for whole. */
    @Test fun alsoWhenItsAnswerComesCut() = shortenedMeanwhile { l -> l.mapIndexed { i, m -> kotlinx.serialization.json.JsonObject(m + mapOf("id" to kotlinx.serialization.json.JsonPrimitive("${7000 + i}")) + if (i == 1) mapOf("tool_name" to kotlinx.serialization.json.JsonPrimitive("tool_call")) else emptyMap()) } }
    @Test fun aTaskWhoseStepIsInItsNewestRowsReadsNoFurther() { away(); sentOff(); assertEquals(0, readBack().size) }

    @Test fun oneSentOffLongBeforeTheEndIsSaidToo() {
        away(); chat = home.newSession("Photo backup"); named(); val (t, run) = running("Back up the photos", chat.id)
        run.toolStart("d1", "delegate_task", "1 tasks: Wait for the copy"); run.toolDone("d1", "delegate_task"); until("the step") { t.state.value.log.any { it is app.talaria.run.LogItem.Tool && it.status == app.talaria.run.StepStatus.Ok } }
        val f = FakeHelpers(home, chat, listOf("Wait for the copy"), rows = false)
        run.finish(output = "All done here.", transcript = f.sent.take(2) + (1..60).flatMap { listOf(home.toolCallMsg("c$it", "terminal", """{"command":"ls $it"}"""), home.toolResultMsg("c$it", "terminal", """{"output":"x","exit_code":0}""")) } + home.msg("assistant", "All done here."))
        until("kept, with its helper") { book().open.singleOrNull()?.helpers == listOf(f.one.id) }; until("the reply's own notice") { active().isNotEmpty() }; swipe()
        f.finishes(f.one, "Copied."); check(); assertEquals(listOf("Helper reported back · Photo backup"), saidTitles())
    }

    /** More than a page of helpers, and this step's isn't among them (deleted, or none ever began). */
    @Test fun aStepWithoutHelpersIsLookedForFurtherBackOnceAndGivenUp() {
        away(); chat = home.newSession("Photo backup"); named(); val other = home.newSession("Another chat")
        repeat(31) { i -> FakeHelpers(home, other, listOf("Task $i"), id = "deleg_%08x".format(0x1000 + i)).let { it.finishes(it.one, "Fine.") } }
        val (_, run) = running("Back up the photos", chat.id); val f = FakeHelpers(home, chat, listOf("Wait for the copy"), rows = false); home.sessions.remove(f.one.id)
        run.finish(output = "It runs.", transcript = f.sent); until("kept") { book().open.singleOrNull()?.wide == true }; until("the reply's own notice") { active().isNotEmpty() }; swipe(); h.write { setUnread(key, false) }
        check(); after(15 * 60_000); check(); assertEquals("others are at work: it may still come", 1, book().open.size)
        home.activeDelegations.set(0); check(); assertEquals("once isn't sure", 1, book().open.size); after(15 * 60_000); check()
        assertEquals(HelperBook(told = listOf("agent-0/${f.id}")), book()); assertEquals("nothing is known to say", emptyList<String>(), saidTitles()); assertFalse(key in unread())
        assertEquals("further back once", 1, home.requests.count { it.query["source"] == "subagent" && it.query["limit"] == "200" }); until("no more looks") { job() == null }
    }

    /** One of three was deleted on the agent: the others are still said. */
    @Test fun oneDeletedOnTheAgentDoesNotSilenceTheOthers() {
        away(); val f = sentOff("web-1", "db-1", "nas"); home.sessions.remove(f.all[1].id); check(); assertEquals(1, book().open.size)
        f.finishes(f.all[0], "web-1 is fine."); f.finishes(f.all[2], "nas is fine."); check(); assertEquals(listOf("Helper reported back · Photo backup"), saidTitles())
    }

    @Test fun twoLooksAtOnceSayItOnce() {
        away(); val f = sentOff(); f.finishes(f.one, "Copied."); val posts = org.robolectric.Shadows.shadowOf(nm())
        check(3); assertEquals(1, posts.allNotifications.count { "Helper" in it.title() }); assertEquals(1, home.requests.count { it.path == "/api/sessions/${f.one.id}/messages" })
    }

    /** Android closes the app between writing down that it is being said, posting it, and writing down that it was. */
    @Test fun closedWhileItIsBeingSaidItIsNeitherLostNorSaidTwice() {
        away(); val f = sentOff(); f.finishes(f.one, "Copied."); val s = book().open.single()
        h.write { setHelperBook(HelperBook(listOf(s.copy(telling = true)))) }
        killedAndBack(); named(); check(); assertEquals("it wasn't posted", listOf("Helper reported back · Photo backup"), saidTitles())
        h.write { setHelperBook(HelperBook(listOf(s.copy(telling = true)))) }
        val before = home.requests.size; killedAndBack(); named(); assertEquals("its notice stays", 1, said().size); check()
        assertEquals("it was", 0, home.requests.drop(before).count { it.path.endsWith("/messages") && f.one.id in it.path }); assertEquals(emptyList<Any>(), book().open)
    }

    @Test fun aFullPhoneSaysItLater() {
        val full = java.util.concurrent.atomic.AtomicBoolean()
        away(wrap = { inner -> object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> by inner {
            override suspend fun updateData(transform: suspend (t: androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) = if (full.get()) throw java.io.IOException("No space left") else inner.updateData(transform)
        } })
        val f = sentOff(); f.finishes(f.one, "Copied."); full.set(true); check(); assertEquals("it couldn't be sure to say it once", emptyList<String>(), saidTitles())
        full.set(false); check(); assertEquals(listOf("Helper reported back · Photo backup"), saidTitles())
    }

    /** Found among the summarised rows while the phone was full: it is looked for again, not only after the app was started again. */
    @Test fun aStepThatCouldntBeKeptIsLookedForAgain() {
        val full = java.util.concurrent.atomic.AtomicBoolean()
        away(wrap = { inner -> object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> by inner {
            override suspend fun updateData(transform: suspend (t: androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences) = if (full.get()) throw java.io.IOException("No space left") else inner.updateData(transform)
        } })
        chat = home.newSession("Photo backup"); named(); val f = FakeHelpers(home, chat, listOf("Wait for the copy"), at = 1_500.0, rows = false); chat.compacted += f.sent
        fun look() { val done = h.scope.launch { h.graph.openHelpers.lookBack("agent-0", chat.id, emptyList()) }; until("looked") { done.isCompleted } }
        full.set(true); look(); assertEquals(emptyList<Any>(), book().open); assertEquals(1, readBack().size)
        full.set(false); look(); assertEquals(listOf(f.id), book().open.map { it.id }); look(); assertEquals("kept: not again", 2, readBack().size)
    }

    @Test fun nothingIsKeptOrSaidOfADeletedChatOrARemovedAgent() {
        away(); val f = sentOff(); h.graph.cache.markDeleted("agent-0", chat.id); h.graph.openHelpers.drop(key); until("gone") { book().open.isEmpty() }
        f.finishes(f.one, "Copied."); check(); assertEquals(emptyList<String>(), saidTitles())
        val g = sentOff("The build", id = "deleg_99999999"); val done = h.scope.launch { h.graph.removeAgent("agent-0") }; until("removed") { done.isCompleted }
        assertEquals(HelperBook(), book()); g.finishes(g.one, "Built."); check(); assertEquals(emptyList<String>(), saidTitles()); until("no more looks") { job() == null }
    }

    @Test fun whatIsKeptSaysNothingOfTheTask() {
        away(); val f = sentOff("Copy the holiday photos"); val kept = book().toString()
        assertTrue(f.id in kept && f.one.id in kept); for (w in listOf("holiday", "Photo", "photos", "Homelab")) assertFalse(w, w in kept)
    }

    /** Not from before: a step of days ago whose report never came is no news. */
    @Test fun oldStepsAreNotTakenUp() {
        away(); chat = home.newSession("Photo backup"); val f = FakeHelpers(home, chat, listOf("Wait"), at = 2 * 86_400.0)
        val (_, run) = running("Is it done?", chat.id); run.finish(output = "I don't know."); until("its own notice") { active().isNotEmpty() }; settle(300)
        assertEquals(emptyList<Any>(), book().open); assertEquals(null, job()); assertEquals(0, home.requests.count { it.query["source"] == "subagent" }); assertTrue(f.all.isNotEmpty())
    }

    /** Woken only to look at helpers, the app says nothing of tasks that nobody followed meanwhile: it would again every 15 minutes. */
    @Test fun wokenToLookItSaysNothingElse() {
        away(); running("check disks"); h.graph.keepAlive.value = false; settle(200); swipe()
        killedAndBack(service = false) { h.graph.serviceRefused = true; h.graph.wokenToCheck() }; settle(800)
        assertEquals(emptyList<String>(), titles())
    }
}
