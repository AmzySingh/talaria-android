package app.talaria.notify

import android.app.Notification
import android.app.NotificationManager
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.RunTracker
import app.talaria.run.Timing
import app.talaria.ui.TestApp
import app.talaria.ui.HeldStore
import app.talaria.ui.UiHarness
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** What the phone says, and takes back, while the app isn't on screen: unsent messages, answered questions, tasks it lost touch with, and work without a step yet. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class AwayNoticesTest {
    private val home = FakeHermes()
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50), backgroundGiveUpMs = 700)
    @After fun tearDown() { Notifier.private = false; UiHarness.closeAll(); home.close() }

    private fun until(what: String, ms: Long = 10_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError("not in time: $what; shown: ${active().map { it.tag to it.notification.title() }}; working: ${h.graph.working()}")
            ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(10)
        }
    }
    private fun settle(ms: Long = 500) { app.talaria.ui.Quiet.pass(ms) }

    /** The app away from the screen, its service running, and its notices wired as [app.talaria.AppGraph] does when it watches the process. */
    private fun harness(away: Boolean = true, restartOf: UiHarness? = null, first: () -> Unit = {}, store: (HeldStore) -> Unit = {}) {
        h = UiHarness("Homelab" to home, restartOf = restartOf, timing = timing, wrap = { HeldStore(it).also(store) }); first()
        val g = h.graph
        until("the agents") { g.agents.value.isNotEmpty() }
        Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS); Notifier.channels(h.context)
        g.keepAlive.value = true
        val states = g.javaClass.getDeclaredMethod("onRunStates", List::class.java).apply { isAccessible = true }
        val settled = g.javaClass.getDeclaredMethod("onRunSettled", RunTracker::class.java).apply { isAccessible = true }
        g.runs.onSettled = { settled.invoke(g, it) }
        h.scope.launch { g.runs.states.collect { states.invoke(g, it) } }
        h.scope.launch { g.foreground.collect { states.invoke(g, g.runs.states.value) } }
        g.foreground.value = !away
        ShadowLooper.idleMainLooper()
    }
    /** Android closed the app: everything of it stops, its notices stay up. Opened again, it is in front. */
    private fun reopened(first: () -> Unit = {}) {
        h.graph.runs.trackers.value.forEach { it.cancel() }; h.graph.runScope.cancel(); h.scope.cancel()
        harness(away = false, restartOf = h, first = first)
    }
    /** From another thread: a store write waited for on the main thread can hang the test. */
    private fun prefs(change: (NotifyPrefs) -> NotifyPrefs) { val w = Thread { runBlocking { h.graph.store.updateNotifyPrefs(change) } }.apply { start() }; until("saved") { !w.isAlive } }
    private fun nm() = h.context.getSystemService(NotificationManager::class.java)
    private fun active() = nm().activeNotifications.filter { it.id != Notifier.ONGOING_ID }
    private fun Notification.title() = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
    private fun Notification.text() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
    private fun titles() = active().map { it.notification.title() }
    private fun said(part: String) = titles().any { part in it }

    private fun send(ask: String = "check disks", sid: String? = home.newSession("Disks").id): RunTracker =
        h.graph.runs.prepare(h.graph.agents.value[0], sid, ask, ModelChoice(null, null, null)).also { h.graph.runs.begin(it) }
    private fun running(): Pair<RunTracker, FakeHermes.Run> {
        val before = home.runs.size
        val t = send(); until("the task runs") { home.runs.size > before && t.state.value.runId != null }
        return t to home.latestRun()
    }

    // ---- AND-1: a message that didn't go out ----

    @Test fun aMessageThatWasNotSentWhileAwayIsSaidAndTakenBackOnRetry() {
        harness(); home.runPost429.set(20)
        val t = send()
        until("said") { said("Message not sent · check disks") }
        assertEquals("Homelab · Open the chat to try again.", active().single().notification.text())
        assertEquals(Notifier.CH_ATTENTION, active().single().notification.channelId)
        settle(); assertEquals("once", 1, active().size)
        home.runPost429.set(0)
        h.graph.runs.retry(t)
        until("taken back") { active().isEmpty() }
    }

    @Test fun oneThatMayHaveArrivedIsNeverCalledNotSent() {
        harness(); home.dropRunPostAfterAdmit.set(20)
        home.onRunStarted = { home.reachable = false }
        send()
        until("said") { said("Message may not have arrived · check disks") }
        assertFalse(titles().toString(), said("not sent"))
        assertEquals("Homelab · Open the chat to check.", active().single().notification.text())
    }

    @Test fun aFollowUpThatWasNotSentIsSaidBesideTheTaskThatFinished() {
        harness()
        val (t, run) = running()
        assertTrue(h.queue(t, "then clean up"))
        home.runPost429.set(20)
        run.finish(output = "All fine.")
        until("both") { said("Done · check disks") && said("Message not sent") }
    }

    @Test fun oneThatFailedInFrontOfTheOwnerIsNotSaidLater() {
        harness(away = false); home.runPost429.set(20)
        val t = send()
        until("failed") { t.state.value.sendFailed }
        settle(200); h.graph.foreground.value = false; settle()
        assertEquals(emptyList<String>(), titles())
    }

    // ---- #192, CMP-1: it finished, but an approval ran out while nobody was there ----

    private fun held(how: FakeHermes.Held) { val (_, run) = running(); run.finish(output = "All the rest is done.", transcript = home.heldRows("rm -rf build", home.heldTerminal(how), "All the rest is done.")) }
    /** Nobody saw its end, but its history says it: as its row does. */
    @Test fun oneWhoseEndNobodySawSaysTheSameAsItsRow() {
        harness(); val (t, run) = running(); val sid = t.state.value.sessionId!!
        home.heldRows("rm -rf build", home.heldTerminal(FakeHermes.Held.Missed), "Skipped.").forEach { r -> with(home) { sessions[sid]!!.addMessage(r) } }
        run.streamGone = true; run.statusGone = true; home.dropAllConnections()
        until("said") { active().isNotEmpty() }
        var row: app.talaria.data.Ending? = null; until("stored") { row = runBlocking { h.graph.store.news.first().endings["agent-0/$sid"] }; row != null }
        assertEquals("the row", 1, row!!.approvals); assertEquals("Homelab: finished, but missed your approval", active().single().notification.text())
    }
    @Test fun aMissedApprovalIsSaidWithoutTheCommand() {
        harness(); held(FakeHermes.Held.Missed); until("said") { active().isNotEmpty() }
        val n = active().single().notification
        assertEquals("check disks", n.title()); assertEquals("Homelab: finished, but missed your approval", n.text()); assertFalse("rm -rf" in n.extras.toString())
        assertTrue("nothing to answer with", n.actions.isNullOrEmpty())
        settle(); assertEquals("once", 1, active().size)
    }
    /** #145: the same for a question that ran out, without the question. */
    @Test fun aMissedQuestionIsSaidToo() {
        harness(); val (_, run) = running(); run.finish(output = "I left both.", transcript = home.askedRows("timed_out", "Red or blue?" to "unanswered") + home.msg("assistant", "I left both."))
        until("said") { active().isNotEmpty() }; val n = active().single().notification
        assertEquals("Homelab: finished, but missed your question", n.text()); assertFalse("blue" in n.extras.toString()); assertTrue(n.actions.isNullOrEmpty())
    }
    @Test fun aDeniedOneOrOneThatRanFinishesAsBefore() {
        harness(); held(FakeHermes.Held.Denied); until("said") { said("Done · check disks") }; assertFalse(active().any { "missed" in it.notification.text() })
        nm().cancelAll(); held(FakeHermes.Held.Allowed); until("said") { said("Done · check disks") }; assertFalse(active().any { "missed" in it.notification.text() })
    }
    @Test fun withTheAppLockOnAMissedApprovalSaysNoMoreThanAnyFinishedTask() {
        harness(); Notifier.private = true; held(FakeHermes.Held.Missed); until("said") { active().isNotEmpty() }
        val n = active().single().notification; assertEquals("A task finished", n.title()); assertEquals("", n.text()); assertFalse("missed" in n.extras.toString())
    }

    // ---- Left a moment ago: the screen is gone, the process's own stop comes 1-2 s later ----

    @Test fun aTaskThatEndsJustAfterLeavingIsSaidOnceTheAppIsAway() {
        harness(away = false); val (t, run) = running()
        h.graph.leaving(true)
        run.finish(output = "All fine.")
        until("ended") { t.state.value.outcome != null }
        settle(); assertEquals("not yet", emptyList<String>(), titles())
        h.graph.foreground.value = false
        until("said") { said("Done · check disks") }
        settle(); assertEquals("once", 1, active().size)
        h.graph.foreground.value = true; h.graph.leaving(false); h.graph.leaving(true); nm().cancelAll()
        h.graph.foreground.value = false; settle()
        assertEquals("not again", emptyList<String>(), titles())
    }

    @Test fun oneThatEndsWhileTheScreenOnlyPausedIsNeverSaid() {
        harness(away = false); val (t, run) = running()
        h.graph.leaving(true)
        run.finish(output = "All fine.")
        until("ended") { t.state.value.outcome != null }
        settle(200); h.graph.leaving(false)
        h.graph.leaving(true); h.graph.foreground.value = false; settle()
        assertEquals(emptyList<String>(), titles())
    }

    private fun unread(): Set<String> { var v = emptySet<String>(); Thread { v = runBlocking { h.graph.store.unread.first() } }.apply { start() }.join(5_000); return v }

    /** The chat was open: its reply came after the owner had gone, so it is unread too, with how it ended. */
    @Test fun aReplyThatEndsJustAfterLeavingItsOpenChatIsUnread() {
        harness(away = false); val (t, run) = running(); val key = app.talaria.data.chatKey(t.state.value.agentId, t.state.value.sessionId!!); h.graph.runs.show(this, key)
        h.graph.leaving(true); run.finish(output = "All fine."); until("ended") { t.state.value.outcome != null }
        settle(); assertEquals("not yet", emptySet<String>(), unread())
        h.graph.foreground.value = false; until("unread") { unread() == setOf(key) }
        until("how it ended") { h.graph.news.value.endings[key]?.line == "All fine." }
    }

    /** The screen only paused (a dialog over it, a glance at the notices): they saw it. */
    @Test fun oneThatEndsInTheOpenChatWhileTheScreenOnlyPausedIsRead() {
        harness(away = false); val (t, run) = running(); h.graph.runs.show(this, app.talaria.data.chatKey(t.state.value.agentId, t.state.value.sessionId!!))
        h.graph.leaving(true); run.finish(output = "All fine."); until("ended") { t.state.value.outcome != null }; settle(200); h.graph.leaving(false)
        h.graph.leaving(true); h.graph.foreground.value = false; settle(); assertEquals(emptySet<String>(), unread())
    }

    @Test fun aMessageThatFailsJustAfterLeavingIsSaidOnceTheAppIsAway() {
        harness(away = false); home.runPost429.set(20)
        h.graph.leaving(true)
        val t = send()
        until("failed") { t.state.value.sendFailed }
        settle(200); assertEquals("not yet", emptyList<String>(), titles())
        h.graph.foreground.value = false
        until("said") { said("Message not sent · check disks") }
    }

    @Test fun oneThatFailsWhileTheScreenOnlyPausedIsNeverSaid() {
        harness(away = false); home.runPost429.set(20)
        h.graph.leaving(true)
        val t = send()
        until("failed") { t.state.value.sendFailed }
        settle(200); h.graph.leaving(false)
        h.graph.leaving(true); h.graph.foreground.value = false; settle()
        assertEquals(emptyList<String>(), titles())
    }

    @Test @Config(application = app.talaria.TalariaApp::class)
    fun theScreenSaysWhenItIsLeftAndWhenItIsBack() {
        val g = androidx.test.core.app.ApplicationProvider.getApplicationContext<app.talaria.TalariaApp>().graph
        fun leaving() = g.notices.javaClass.getDeclaredField("leaving").apply { isAccessible = true }.getBoolean(g.notices)
        val a = org.robolectric.Robolectric.buildActivity(app.talaria.MainActivity::class.java).create().start().resume()
        assertFalse(leaving()); a.pause(); assertTrue(leaving()); a.resume(); assertFalse(leaving())
        a.pause().stop(); assertTrue(leaving()); a.destroy()
    }

    @Test fun discardedItsNoticeGoes() {
        harness(); home.runPost429.set(20)
        val t = send()
        until("said") { said("Message not sent") }
        h.graph.runs.discard(t)
        until("gone") { active().isEmpty() }
    }

    // ---- AND-2: a question answered elsewhere ----

    @Test fun anApprovalAnsweredElsewhereTakesItsNoticeBack() {
        harness(); val (_, run) = running()
        run.approval("p1", "ls", "List")
        until("asked") { said("Needs your approval · ") }
        run.settle("p1")
        until("taken back") { active().isEmpty() }
    }

    @Test fun aTimedApprovalToo() {
        harness(); val (_, run) = running()
        run.approval("p1", "ls", "List", timeoutS = 300)
        until("asked") { said("Needs your approval · ") }
        run.settle("p1")
        until("taken back") { active().isEmpty() }
    }

    @Test fun aTaskThatEndsWithRepliesOffTakesItsQuestionBack() {
        harness()
        prefs { it.copy(replies = false) }
        until("replies off") { !h.graph.notifyPrefs.value.replies }
        val (t, run) = running()
        run.clarify("q1", "Which disk?", listOf("sda", "sdb"))
        until("asked") { said("Has a question · ") }
        run.finish(output = "Never mind.")
        until("ended") { t.state.value.synced }
        until("taken back") { active().isEmpty() }
    }

    /** What came in its place stays: only the question itself is taken back. */
    @Test fun whatWasSaidInItsPlaceStays() {
        harness(); val (t, run) = running()
        run.approval("p1", "ls", "List")
        until("asked") { said("Needs your approval · ") }
        Notifier.notice(h.context, Notifier.CH_DONE, "check disks", "Denied.", "agent-0", t.state.value.sessionId)
        run.settle("p1"); until("settled") { t.state.value.prompts.isEmpty() }; settle()
        assertEquals(listOf("Denied."), active().map { it.notification.text() })
    }

    @Test fun theNextQuestionIsStillAsked() {
        harness(); val (_, run) = running()
        run.approval("p1", "ls", "List"); until("asked") { active().any { it.notification.text() == "Homelab: ls" } }
        run.settle("p1"); run.approval("p2", "df", "Free space")
        until("the next") { active().map { it.notification.text() } == listOf("Homelab: df") }
        settle(); assertEquals(listOf("Homelab: df"), active().map { it.notification.text() })
    }

    // ---- AND-5: the app stopped following a task ----

    @Test fun aTaskGivenUpInTheBackgroundIsSaidOnceAndTakenBackInFront() {
        harness(); val (t, run) = running()
        home.reachable = false; home.dropAllConnections()
        until("given up") { t.state.value.parked }
        until("said") { said("Lost touch with Homelab") }
        assertEquals("It may still be working. Open Talaria to check.", active().single().notification.text())
        settle(); assertEquals(1, active().size)
        home.reachable = true; h.graph.foreground.value = true
        until("taken back") { active().isEmpty() }
        until("followed again") { !t.state.value.parked }
        run.finish(output = "All fine.")
    }

    @Test fun aMutedAgentSaysNothingOfIt() {
        harness()
        prefs { it.copy(mutedAgents = setOf("agent-0")) }
        until("muted") { h.graph.notifyPrefs.value.mutedAgents.isNotEmpty() }
        val (t, _) = running()
        home.reachable = false; home.dropAllConnections()
        until("given up") { t.state.value.parked }; settle()
        assertEquals(emptyList<String>(), titles())
    }

    /** RunService finds its graph on [app.talaria.TalariaApp], as in [LiveUpdateTest]. */
    private fun service(): RunService {
        val talaria = androidx.test.core.app.ApplicationProvider.getApplicationContext<app.talaria.TalariaApp>()
        app.talaria.TalariaApp::class.java.getDeclaredField("graph").apply { isAccessible = true }.set(talaria, h.graph)
        return org.robolectric.Robolectric.buildService(RunService::class.java).create().startCommand(0, 1).get()
    }

    @Test @Config(application = app.talaria.TalariaApp::class)
    fun whenAndroidEndsTheServiceTheTasksItLeavesAreSaid() {
        harness(); running(); val svc = service()
        settle(200); assertEquals(emptyList<String>(), titles())
        svc.onTimeout(1, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        until("said") { said("Lost touch with Homelab") }
        h.graph.foreground.value = true
        until("taken back") { active().isEmpty() }
    }

    @Test @Config(application = app.talaria.TalariaApp::class)
    fun whenAndroidEndsTheServiceTheWidgetSaysToCheck() {
        harness(); running(); val svc = service(); val face = h.graph.home.face
        until("working") { face.value.working == 1 }
        svc.onTimeout(1, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        until("to check, as the notice says") { said("Lost touch with Homelab") && face.value.toCheck == 1 && face.value.working == 0 }
        h.graph.foreground.value = true
        until("followed again") { face.value.working == 1 && face.value.toCheck == 0 }
    }

    /** The chat was deleted in the moment its task ended: nothing is said of it, and nothing waits to be read. */
    @Test fun theEndOfATaskInADeletedChatIsNotNews() {
        harness(); val (t, r) = running(); val sid = t.state.value.sessionId!!; val key = app.talaria.data.chatKey("agent-0", sid)
        var unread = emptySet<String>(); h.scope.launch { h.graph.store.unread.collect { unread = it } }
        h.graph.cache.markDeleted("agent-0", sid); r.finish(); until("over") { h.graph.runs.trackers.value.isEmpty() }; settle()
        assertEquals(emptyList<String>(), titles()); val atItsEnd = unread
        h.scope.launch { h.graph.store.setUnread(key, false) }; until("looked at apart") { unread.isEmpty() }
        h.graph.runs.show(this, key); h.graph.runs.endedUnseen(t); settle() // it had ended just as the app was left
        assertEquals("unread at its end, and after the app was left", emptySet<String>() to emptySet<String>(), atItsEnd to unread)
    }

    // ---- notices still up after Android closed the app ----

    @Test fun lostTouchGoesWhenTheAppIsOpenedAfterAndroidClosedIt() {
        harness(); val (t, _) = running()
        home.reachable = false; home.dropAllConnections()
        until("given up") { t.state.value.parked }; until("said") { said("Lost touch with Homelab") }
        home.reachable = true
        reopened()
        until("taken back") { active().isEmpty() }
    }

    @Test fun anUnsentNewChatsNoticeGoesOnceItIsSentAlsoAfterAndroidClosedTheApp() {
        harness(); home.reachable = false
        send(sid = null)
        until("said") { said("Message not sent · check disks") }
        assertEquals("Homelab · Open Talaria to try again.", active().single().notification.text())
        reopened()
        until("there again") { h.graph.runs.trackers.value.any { it.state.value.sendFailed } }
        settle(); assertTrue("still not sent", said("Message not sent"))
        home.reachable = true
        h.graph.runs.retry(h.graph.runs.trackers.value.single())
        until("taken back") { active().isEmpty() }
    }

    /**
     * The same on a busy phone: what the app knows of its tasks comes a moment late just as the message is listed again, so the
     * notices are looked through with the message as it was then. It must be a failed one from the start, or its notice is lost.
     */
    @Test fun anUnsentNoticeStaysAlsoWhenThePhoneIsBusyAtTheRestart() {
        harness(); home.reachable = false; send(sid = null); until("said") { said("Message not sent · check disks") }
        val held = java.util.concurrent.atomic.AtomicInteger()
        reopened(first = {
            val g = h.graph
            h.scope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { // in the very moment it is listed
                g.runs.trackers.first { it.isNotEmpty() }
                val by = System.currentTimeMillis() + 3_000; while (g.runs.states.value.isEmpty() && System.currentTimeMillis() < by) Thread.sleep(5)
                val all = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
                repeat(all) { h.scope.launch(kotlinx.coroutines.Dispatchers.Default) { held.incrementAndGet(); Thread.sleep(1_000) } }
                while (held.get() < all && System.currentTimeMillis() < by) Thread.sleep(5)
            }
        })
        until("there again") { h.graph.runs.trackers.value.any { it.state.value.sendFailed } }
        settle(2_000); assertTrue("it was busy", held.get() > 0); assertTrue("still not sent, still said", said("Message not sent"))
    }

    @Test fun aQuestionAnsweredWhileTheAppWasClosedGoesOnceThatIsKnown() {
        harness(); val (_, run) = running()
        run.approval("p1", "ls", "List"); until("asked") { said("Needs your approval · ") }
        home.reachable = false; home.dropAllConnections(); run.settle("p1")
        reopened(); settle(800)
        assertTrue("it may still be open", said("Needs your approval · "))
        home.reachable = true
        until("taken back") { active().isEmpty() }
    }

    // ---- RUN-5: a Stop that never went through ----

    private fun arrived() = home.requests.count { it.method == "POST" && it.path == "/v1/runs" }
    /** Stopped before it left, so there was never a task to stop: it isn't sent, and nothing is said of a Stop. */
    @Test fun aStopBeforeItLeftKeepsItHereAndHasNothingToSay() {
        var store: HeldStore? = null; harness(store = { store = it }); home.stopAlways = 500
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>(); store!!.gate = gate // it is saved first: that is held
        val t = send(); until("being saved") { store!!.held > 0 }
        h.scope.launch { t.stop() }; settle(200); store!!.gate = null; gate.complete(Unit)
        until("not sent") { t.state.value.sendFailed }; settle(1_500)
        assertFalse(t.state.value.maybe); assertEquals(0, arrived()); assertEquals(emptyList<String>(), titles()); assertEquals("nothing is working", "Talaria", h.graph.working().title)
    }

    @Test fun aStopThatNeverGoesThroughIsSaidWhileAway() {
        harness(); home.runPostDelayMs = 1_000; home.stopAlways = 500
        val t = send(); until("it has arrived, and isn't answered yet") { arrived() == 1 }; assertNull(t.state.value.runId)
        h.scope.launch { t.stop() }
        until("said", 15_000) { active().any { it.notification.title() == "Stop didn't go through · check disks" && it.notification.text() == "Homelab · Open the chat to try again." } }
        settle(); assertEquals("once", 1, active().size)
    }

    // ---- AND-12: the working notice before the first step and after the last ----

    @Test fun whileItIsBeingSentItSaysSo() {
        harness(); home.runPostDelayMs = 3_000
        val t = send(); val sid = t.state.value.sessionId
        until("sending") { h.graph.working().title == "Sending to Homelab…" }
        val w = h.graph.working()
        assertTrue("a clock", w.startedAtMs > 0); assertEquals("agent-0", w.agentId); assertEquals(sid, w.sessionId); assertNull(w.stop)
        Notifier.private = true
        assertEquals("Talaria is working…", h.graph.working().shown().title)
    }

    @Test fun whileTheAgentRestartsItSaysThat() {
        harness(); home.retryAfterS = 5; home.runPost503.set(20)
        send()
        until("restarting") { h.graph.working().text == "Homelab is restarting" }
        assertEquals("Sending to Homelab…", h.graph.working().title)
    }

    @Test fun whileTheReplyIsFetchedItSaysSo() {
        harness(); val (t, run) = running()
        home.messagesDelayMs = 2_000
        run.finish(output = "All fine.")
        until("the reply") { h.graph.working().title == "Getting the reply from Homelab…" }
        assertNotNull(h.graph.working().sessionId)
        until("over") { t.state.value.synced }
        until("nothing left") { h.graph.working().title == "Talaria" }
    }
}
