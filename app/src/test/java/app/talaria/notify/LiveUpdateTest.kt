package app.talaria.notify

import android.app.Notification
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.RunPhase
import app.talaria.run.Timing
import app.talaria.ui.TestApp
import app.talaria.ui.UiHarness
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * 1.9.1: the working notice as an Android 16 Live Update: its clock, the step under way, "needs your approval", and Stop.
 * Robolectric's Android 16 needs Java 21 and the tests run on 17: the compat library writes the promotion request into the
 * extras on every version, so Android 15 checks it, and the rules for promotion are checked one by one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class LiveUpdateTest {
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50))
    @After fun tearDown() { Notifier.private = false; UiHarness.closeAll(); local.close() }

    private fun until(ms: Long = 10_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) { if (System.currentTimeMillis() > end) throw AssertionError("timed out; working = ${h.graph.working()}"); ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(10) }
    }
    private fun harness() { h = UiHarness("Homelab" to local, timing = timing); until { h.graph.agents.value.isNotEmpty() } }
    /** A task on the fake agent, followed by the app. */
    private fun started(): FakeHermes.Run {
        harness(); local.newSession("Disk space").let { s -> ShadowLooper.idleMainLooper(); h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[0], s.id, "check disks", ModelChoice(null, null, null))) }
        until { local.runs.isNotEmpty() && h.graph.runs.states.value.any { it.runId != null } }
        return local.latestRun()
    }
    private fun built(w: Notifier.Working = h.graph.working()): Notification = Notifier.ongoing(h.context, w)
    private fun Notification.title() = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    private fun Notification.text() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    @Test fun itAsksToBeALiveUpdateWithAClockFromTheStart() {
        started(); val began = h.graph.runs.states.value.single().startedAtMs; val n = built()
        assertTrue("asks to be promoted", n.extras.getBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING))
        assertTrue(n.flags and Notification.FLAG_ONGOING_EVENT != 0); assertFalse("never colourised", n.extras.getBoolean(Notification.EXTRA_COLORIZED))
        assertTrue("a clock", n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)); assertEquals(began, n.`when`); assertTrue(began > 0)
        assertTrue(n.title()!!.startsWith("Working · "))
        assertNull("no style: the standard look", n.extras.getString(Notification.EXTRA_TEMPLATE))
        assertNull("no custom views", n.contentView); assertTrue("not a group summary", n.flags and Notification.FLAG_GROUP_SUMMARY == 0)
        Notifier.channels(h.context); val ch = h.context.getSystemService(android.app.NotificationManager::class.java).getNotificationChannel(n.channelId)
        assertTrue("its channel is above min", ch.importance > android.app.NotificationManager.IMPORTANCE_MIN)
    }

    @Test fun theStepUnderWayIsItsText() {
        val r = started(); r.toolStart("c1", "terminal", "df -h"); until { h.graph.working().text == "Homelab · Running df -h" }
        assertEquals("Homelab · Running df -h", built().text())
        r.toolDone("c1", "terminal"); r.toolStart("c2", "read_file", "/etc/fstab"); until { h.graph.working().text == "Homelab · Reading /etc/fstab" }
    }

    @Test fun aLongStepIsOneShortLine() {
        val r = started(); r.toolStart("c1", "terminal", "echo " + "x".repeat(300) + "\n  && ls"); until { h.graph.working().text?.startsWith("Homelab · Running echo") == true }
        val t = h.graph.working().text!!; assertTrue(t, t.length <= 80 && '\n' !in t && t.endsWith("…"))
    }

    /** OUT-5: beside the approval's own notice it doesn't say "Working"; with Android 16's short words for the top of the screen. */
    @Test fun anApprovalIsWaitingForYou() {
        val r = started(); r.approval("apr_1", "rm -rf ./build", "Delete the build folder"); until { h.graph.runs.states.value.single().phase == RunPhase.WaitingApproval && h.graph.working().text == "Homelab is waiting for you" }
        assertEquals("Needs your approval · check disks", built().title()); assertEquals("Homelab is waiting for you", built().text()); assertEquals("Needs you", chip(built()))
        assertEquals("Stop is still there", listOf("Stop"), built().actions.map { it.title.toString() })
        Notifier.private = true; assertEquals("Talaria is working…", built().title()); assertEquals("with app lock on nothing about it", null, chip(built())); Notifier.private = false
        r.settle("apr_1"); until { h.graph.working().text == "Homelab · Thinking…" }
        assertEquals("Working · check disks", built().title()); assertEquals(null, chip(built()))
    }
    /** Stop tapped with the approval still open: neither "Working" nor "Waiting for your approval". */
    @Test fun stoppingWithAnApprovalOpenSaysSo() {
        local.ignoreStop = true; val r = started(); r.approval("apr_1", "rm -rf ./build", "Delete the build folder"); until { h.graph.working().text == "Homelab is waiting for you" }
        h.scope.launch { h.graph.runs.trackers.value.single().stop() }; until { h.graph.runs.states.value.single().stopping }
        assertEquals("Stopping · check disks", built().title()); assertEquals("Homelab", built().text()); assertEquals(null, chip(built()))
    }
    private fun chip(n: Notification): String? = androidx.core.app.NotificationCompat.getShortCriticalText(n)?.toString()

    /** DEC-12: the connection lost while it waits: it isn't working, and it may have been answered elsewhere. */
    @Test fun lostWhileItWaitsItDoesNotSayWorking() {
        val r = started(); r.approval("apr_1", "rm -rf ./build", "Delete the build folder"); until { h.graph.runs.states.value.single().phase == RunPhase.WaitingApproval }
        local.reachable = false; local.dropAllConnections()
        until { h.graph.runs.states.value.single().conn == app.talaria.run.Conn.Reconnecting && h.graph.runs.states.value.single().prompts.isNotEmpty() }
        assertEquals("Reconnecting · check disks", built().title()); assertEquals("Homelab was waiting for you", built().text()); assertEquals(null, chip(built()))
    }

    /** OUT-5: several tasks, one of them waiting: said first, and which chat. */
    @Test fun severalWithOneWaitingSaysSoFirst() {
        started()
        local.newSession("Other").let { s -> h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[0], s.id, "other", ModelChoice(null, null, null))) }
        until { h.graph.runs.states.value.count { it.runId != null } == 2 }
        local.latestRun().approval("apr_1", "ls", "List"); until { h.graph.runs.states.value.any { it.phase == RunPhase.WaitingApproval } }
        val n = built(); assertEquals("1 needs you · 1 working", n.title()); assertEquals("other is waiting", n.text()); assertEquals("Needs you", chip(n))
    }

    // ---- The real service (RunService), as live191 drives it on Android 16 ----
    /**
     * RunService finds its graph on [app.talaria.TalariaApp]: these tests run under it, with the harness's graph put in its
     * place (the field is private to the app; nothing in the app changes for this).
     */
    private fun service(): org.robolectric.android.controller.ServiceController<RunService> {
        val talaria = androidx.test.core.app.ApplicationProvider.getApplicationContext<app.talaria.TalariaApp>()
        app.talaria.TalariaApp::class.java.getDeclaredField("graph").apply { isAccessible = true }.set(talaria, h.graph)
        Shadows.shadowOf(talaria).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS); Notifier.channels(talaria)
        return org.robolectric.Robolectric.buildService(RunService::class.java).create().startCommand(0, 1)
    }
    private fun notices() = Shadows.shadowOf(h.context.getSystemService(android.app.NotificationManager::class.java))
    /** What the working notice says now, as Android has it (null: there is none). */
    private fun shownText(): String? = notices().getNotification(Notifier.ONGOING_ID)?.text()
    /** Past the service's stop grace period, on the main thread's clock. */
    private fun pastTheGrace() = repeat(4) { ShadowLooper.idleMainLooper(RunService.STOP_GRACE_MS / 2, java.util.concurrent.TimeUnit.MILLISECONDS) }

    /**
     * live191 (Android 16) step by step, through the real service: steps, words, then an approval. Each step is posted to
     * Android, and past the stop grace period the service is still running and its notice still says so.
     */
    @Test @Config(application = app.talaria.TalariaApp::class)
    fun live191TheServiceKeepsItsNoticeThroughAnApproval() {
        val r = started(); val svc = service()
        r.toolStart("c1", "terminal", "df -h"); until { shownText() == "Homelab · Running df -h" }
        r.toolDone("c1", "terminal"); r.toolStart("c2", "terminal", "uptime"); until { shownText() == "Homelab · Running uptime" }
        r.toolDone("c2", "terminal"); repeat(15) { r.delta("word$it ") }; until { shownText() == "Homelab · Writing the answer…" }
        r.approval("appr_1", "sudo systemctl restart nginx", "Restart the web server.", timeoutS = 300)
        until { h.graph.runs.states.value.single().phase == RunPhase.WaitingApproval && shownText() == "Homelab is waiting for you" }
        pastTheGrace()
        assertFalse("the service stopped while an approval waits", Shadows.shadowOf(svc.get()).isStoppedBySelf)
        assertFalse(Shadows.shadowOf(svc.get()).isForegroundStopped); assertTrue(h.graph.keepAlive.value)
        assertEquals("the notice is still there and still says so", "Homelab is waiting for you", shownText())
        assertEquals(RunPhase.WaitingApproval, h.graph.runs.states.value.single().phase)
        svc.destroy()
    }

    /** The control: once the task is over, the same service stops after the grace period, so the check above can see a stop. */
    @Test @Config(application = app.talaria.TalariaApp::class)
    fun theServiceStopsOnceTheTaskIsOver() {
        val r = started(); val svc = service()
        r.toolStart("c1", "terminal", "df -h"); until { shownText() == "Homelab · Running df -h" }
        r.toolDone("c1", "terminal"); r.finish(); until { h.graph.runs.states.value.all { it.synced } }
        pastTheGrace(); until { Shadows.shadowOf(svc.get()).isStoppedBySelf }
        assertFalse(h.graph.keepAlive.value)
        svc.destroy(); assertNull("Android takes the notice down with the service", shownText())
    }

    @Test fun aQuestionIsWaitingForYouToo() {
        val r = started(); r.clarify("q1", "Which disk?", listOf("sda", "sdb")); until { h.graph.working().text == "Homelab is waiting for you" }
    }

    @Test fun itHasStopThatNeedsTheUnlockedPhone() {
        val r = started(); val n = built(); val a = n.actions.single()
        assertEquals("Stop", a.title.toString()); assertTrue("not from a locked phone", a.isAuthenticationRequired)
        val sent = Shadows.shadowOf(a.actionIntent).savedIntent
        assertEquals(StopReceiver::class.java.name, sent.component?.className); assertEquals(r.id, sent.getStringExtra("run")); assertEquals(local.baseUrl, sent.getStringExtra("address"))
    }

    @Test fun withAppLockOnItSaysNothingAndHasNoStop() {
        val r = started(); r.toolStart("c1", "terminal", "df -h"); until { h.graph.working().text == "Homelab · Running df -h" }
        Notifier.private = true; val n = built()
        assertEquals("Talaria is working…", n.title()); assertNull(n.text()); assertTrue(n.actions.isNullOrEmpty())
        assertFalse("df -h" in n.extras.toString()); assertFalse("check disks" in n.extras.toString()); assertFalse("Homelab" in n.extras.toString())
        assertTrue("the clock still runs", n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)); assertTrue(n.extras.getBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING))
        assertEquals("the service's key changes too, so it posts again", Notifier.Working("Talaria is working…", startedAtMs = h.graph.working().startedAtMs, agentId = "agent-0", sessionId = h.graph.working().sessionId), h.graph.working().shown())
    }

    @Test fun severalTasksAreCountedWithTheOldestClockAndNoStop() {
        started(); val first = h.graph.runs.states.value.single().startedAtMs
        Thread.sleep(5); local.newSession("Other").let { s -> h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[0], s.id, "other", ModelChoice(null, null, null))) }
        until { h.graph.runs.states.value.count { it.runId != null } == 2 }
        local.latestRun().toolStart("c1", "terminal", "uptime"); ShadowLooper.idleMainLooper(300, java.util.concurrent.TimeUnit.MILLISECONDS)
        val w = h.graph.working(); val n = built(w)
        assertEquals("2 working", n.title()); assertNull(n.text()); assertTrue(n.actions.isNullOrEmpty()); assertEquals(first, n.`when`)
        // 1.10.0: a tap opens the sheet of all of them, not the first one's chat; with app lock on too.
        for (shown in listOf(n, run { Notifier.private = true; built(h.graph.working()) })) {
            val tap = Shadows.shadowOf(shown.contentIntent).savedIntent
            assertTrue(tap.getBooleanExtra(Notifier.EXTRA_TASKS, false)); assertNull(tap.getStringExtra(Notifier.EXTRA_SESSION))
            assertEquals("the action Android's records show (supervise1100 reads it)", Notifier.ACTION_TASKS, tap.action)
        }
    }

    /** The control: one task's notice still opens its chat. */
    @Test fun oneTaskOpensItsChat() {
        started(); val tap = Shadows.shadowOf(built().contentIntent).savedIntent
        assertFalse(tap.getBooleanExtra(Notifier.EXTRA_TASKS, false)); assertEquals(h.graph.runs.states.value.single().sessionId, tap.getStringExtra(Notifier.EXTRA_SESSION)); assertNull(tap.action)
    }

    /** Android throttles updates: streamed words post nothing; a new step posts once. */
    @Test fun streamedWordsDoNotPostAgain() {
        val r = started(); r.toolStart("c1", "terminal", "df -h"); until { h.graph.working().text == "Homelab · Running df -h" }
        val posted = ArrayList<Notifier.Working>(); val poster = OngoingPoster { posted += it }
        val job = h.scope.launch { h.graph.runs.states.collect { poster.update(h.graph.working()) } }
        until { posted.size == 1 }
        r.toolDone("c1", "terminal"); until { posted.lastOrNull()?.text == "Homelab · Thinking…" }
        r.delta("Disk "); until { posted.lastOrNull()?.text == "Homelab · Writing the answer…" }
        val before = posted.size
        repeat(20) { r.delta("word$it ") }; until { h.graph.runs.states.value.single().answer.contains("word19") }; ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("no post for words: ${posted.map { it.text }}", before, posted.size)
        assertEquals(listOf("Homelab · Running df -h", "Homelab · Thinking…", "Homelab · Writing the answer…"), posted.map { it.text })
        poster.repost(h.graph.working()); assertEquals("asked to, it posts again", before + 1, posted.size)
        job.cancel()
    }

    /** Going foreground posts the notice: the next look posts nothing unless what it shows has changed. */
    @Test fun goingForegroundCountsAsPosted() {
        val posted = ArrayList<Notifier.Working>(); val poster = OngoingPoster { posted += it }; val w = Notifier.Working("Working · x", "Homelab · Thinking…", 1L)
        poster.posted(w); poster.update(w); assertTrue(posted.isEmpty())
        poster.update(w.copy(text = "Homelab · Running df -h")); assertEquals(listOf("Homelab · Running df -h"), posted.map { it.text })
    }

    @Test @Config(sdk = [30]) fun olderPhonesGetTheTextAndClockButNoStopBeforeAndroid12() {
        val r = started(); r.toolStart("c1", "terminal", "df -h"); until { h.graph.working().text == "Homelab · Running df -h" }
        val n = built(); assertEquals("Homelab · Running df -h", n.text()); assertTrue(n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)); assertTrue(n.actions.isNullOrEmpty())
    }

    @Test @Config(sdk = [33]) fun android13GetsStopToo() { started(); assertEquals(listOf("Stop"), built().actions.map { it.title.toString() }) }

    /** Android took the start but won't have the service in front (its hours are used up): nothing goes on saying "Working" with a clock. */
    @Test @Config(application = app.talaria.TalariaApp::class)
    fun aServiceRefusedTheForegroundLeavesNoWorkingNotice() {
        started(); val talaria = androidx.test.core.app.ApplicationProvider.getApplicationContext<app.talaria.TalariaApp>()
        app.talaria.TalariaApp::class.java.getDeclaredField("graph").apply { isAccessible = true }.set(talaria, h.graph)
        Shadows.shadowOf(talaria).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS); Notifier.channels(talaria)
        val svc = org.robolectric.Robolectric.buildService(RunService::class.java).create()
        until { shownText() != null } // posted before Android was asked
        Shadows.shadowOf(svc.get()).setThrowInStartForeground(IllegalStateException("refused"))
        svc.startCommand(0, 1); assertTrue(Shadows.shadowOf(svc.get()).isStoppedBySelf); assertFalse(h.graph.keepAlive.value)
        svc.destroy(); ShadowLooper.idleMainLooper()
        assertNull(shownText())
    }

    /** A chat whose name the phone doesn't know goes by the owner's own first words, not by the quote before them, and no emoji is cut in half. */
    @Test fun aChatWithoutANameGoesByTheOwnersWords() {
        harness(); val g = h.graph
        fun quoting(words: String) = app.talaria.history.ReplyQuote.withQuote(words, "The disk is full.")
        assertEquals("check disks", g.names.chat("agent-0", "unknown", quoting("\n  check disks\nand say why")))
        assertEquals("a".repeat(39), g.names.chat("agent-0", "unknown", "a".repeat(39) + "\uD83D\uDE80 go"))
        assertEquals("Your chat", g.names.chat("agent-0", "unknown", ""))
        g.cache.putSessions("agent-0", listOf(app.talaria.api.SessionDto("untitled", rawPreview = "b".repeat(39) + "\uD83D\uDE80 go")))
        assertEquals("b".repeat(39), g.names.chat("agent-0", "untitled", "later words"))
    }

    // ---- Stop ----
    private fun about(r: FakeHermes.Run, address: String = local.baseUrl) = Notifier.Stop(address, r.id, "Disk space")
    private fun said(s: Notifier.Stop): String { var out: String? = null; h.scope.launch { out = stop(h.graph, "agent-0", s) }; until { out != null }; return out!! }
    private fun stops() = local.requests.count { it.method == "POST" && it.path.endsWith("/stop") }
    private fun guard() = Shadows.shadowOf(h.context.getSystemService(android.app.KeyguardManager::class.java))

    @Test fun stopStopsTheTaskAsTheChatDoes() {
        val r = started(); assertEquals("Stopping it.", said(about(r))); assertEquals(1, stops())
        until { h.graph.runs.states.value.none { it.runId == r.id && it.outcome == null } }
    }
    @Test fun onALockedDeviceNothingIsStopped() { val r = started(); guard().setIsDeviceLocked(true); assertEquals("Open the chat to stop it.", said(about(r))); assertEquals(0, stops()) }
    @Test fun underTheLockScreenNothingIsStopped() { val r = started(); guard().setKeyguardLocked(true); assertEquals("Open the chat to stop it.", said(about(r))); assertEquals(0, stops()) }
    @Test fun withAppLockOnNothingIsStopped() {
        val r = started(); var done = false; h.scope.launch { h.graph.store.updateSettings { it.copy(appLock = true) }; done = true }; until { done }
        assertEquals("Open the chat to stop it.", said(about(r))); assertEquals(0, stops())
    }
    @Test fun aTaskThatIsGoneIsNotStopped() {
        // Over, and still followed while its history loads: the notice may still be there then.
        val r = started(); local.messagesDelayMs = 5_000; r.finish(); until { h.graph.runs.trackers.value.any { it.state.value.runId == r.id && it.state.value.outcome != null } }
        assertEquals("That task has already ended.", said(about(r))); assertEquals(0, stops())
    }
    @Test fun anotherRunIsNotStopped() { val r = started(); assertEquals("That task has already ended.", said(Notifier.Stop(local.baseUrl, "run_other", "x"))); assertEquals(0, stops()); assertTrue(r.status != "cancelled") }
    @Test fun anotherAddressIsNotStopped() { val r = started(); assertEquals("That task has already ended.", said(about(r, address = "http://elsewhere:1"))); assertEquals(0, stops()) }
    /** The Stop result has its own place: it does not take the place of the chat's approval notice, and opening the chat takes back both. */
    @Test fun theStopResultLeavesTheChatsOtherNoticeAlone() {
        val r = started(); val session = h.graph.runs.states.value.single().sessionId!!
        Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS); Notifier.channels(h.context)
        Notifier.notice(h.context, Notifier.CH_ATTENTION, "Homelab needs your approval", "rm -rf ./build", "agent-0", session)
        h.scope.launch { stopAndSay(h.context, h.graph, "agent-0", session, about(r)) }
        val nm = Shadows.shadowOf(h.context.getSystemService(android.app.NotificationManager::class.java))
        until { nm.allNotifications.any { it.text() == "Stopping it." } }
        assertTrue("the approval notice is still there: ${nm.allNotifications.map { it.text() }}", nm.allNotifications.any { it.text() == "rm -rf ./build" })
        Notifier.cancel(h.context, "agent-0", session)
        assertTrue("opening the chat takes back both: ${nm.allNotifications.map { it.text() }}", nm.allNotifications.none { it.text() == "rm -rf ./build" || it.text() == "Stopping it." })
    }

}
