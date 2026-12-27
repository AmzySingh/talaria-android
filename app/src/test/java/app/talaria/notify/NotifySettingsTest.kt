package app.talaria.notify

import android.app.Notification
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.RunPhase
import app.talaria.run.Timing
import app.talaria.ui.TestApp
import app.talaria.ui.UiHarness
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * #132: finer notification settings, through the app's own notices as they are posted while it is away (§8.1): by kind,
 * by agent, quiet for a while after leaving the app, and a helper that finished. The defaults post exactly what they did.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestApp::class)
class NotifySettingsTest {
    private val home = FakeHermes()
    private val gpu = FakeHermes()
    private lateinit var h: UiHarness
    /** What the notices were last given: the tasks' own state can be a step ahead of them. */
    @Volatile private var seen: List<app.talaria.run.RunUi> = emptyList()
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50))
    /** The phone's time since it started, as the app reads it here. */
    @Volatile private var now = 10_000_000L
    @After fun tearDown() { Notifier.private = false; UiHarness.closeAll(); home.close(); gpu.close() }

    private fun until(ms: Long = 10_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) { if (System.currentTimeMillis() > end) throw AssertionError("timed out; posted = ${posted().map { it.title() }}"); ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); Thread.sleep(10) }
    }
    /** A little while for anything that would be posted to be posted. */
    private fun settle() { app.talaria.ui.Quiet.pass(600) }

    /** The app as it runs: its notices wired as [app.talaria.AppGraph] wires them when it watches the process. */
    private fun harness(two: Boolean = false, prefs: NotifyPrefs? = null) {
        h = if (two) UiHarness("Homelab" to home, "AtomGPU" to gpu, timing = timing) else UiHarness("Homelab" to home, timing = timing)
        until { h.graph.agents.value.isNotEmpty() }
        if (prefs != null) { h.write { updateNotifyPrefs { prefs } }; until { h.graph.notifyPrefs.value == prefs } }
        h.graph.elapsed = { now }
        Shadows.shadowOf(h.context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS); Notifier.channels(h.context)
        h.graph.keepAlive.value = true // the foreground service keeps the streams attached
        val g = h.graph
        val settled = g.javaClass.getDeclaredMethod("onRunSettled", app.talaria.run.RunTracker::class.java).apply { isAccessible = true }
        val states = g.javaClass.getDeclaredMethod("onRunStates", List::class.java).apply { isAccessible = true }
        g.runs.onSettled = { t -> settled.invoke(g, t) }
        h.scope.launch { g.runs.states.collect { states.invoke(g, it); seen = it } }
    }
    private fun away() { h.graph.foreground.value = false; settle() }

    /** A task on [fake]'s agent, followed by the app. */
    private fun started(fake: FakeHermes = home, ask: String = "check disks"): FakeHermes.Run {
        val agent = h.graph.agents.value.first { it.baseUrl == fake.baseUrl }
        val before = fake.runs.size
        fake.newSession("Chat $ask").let { s -> ShadowLooper.idleMainLooper(); h.graph.runs.begin(h.graph.runs.prepare(agent, s.id, ask, ModelChoice(null, null, null))) }
        until { fake.runs.size > before && h.graph.runs.states.value.any { it.agentId == agent.id && it.runId == fake.latestRun().id } }
        return fake.latestRun()
    }

    private fun posted(): List<Notification> = Shadows.shadowOf(h.context.getSystemService(android.app.NotificationManager::class.java)).allNotifications
    private fun Notification.title() = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
    private fun titles() = posted().map { it.title() }.toSet()
    /** Posted without sound, buzz or pop-up, whatever its channel says (NotificationCompat's setSilent). */
    private fun Notification.quiet() = group == "silent" && groupAlertBehavior == Notification.GROUP_ALERT_SUMMARY
    private fun approval(r: FakeHermes.Run) { r.approval("apr_${r.id}", "rm -rf ./build", "Delete the build folder"); until { h.graph.runs.states.value.any { it.runId == r.id && it.phase == RunPhase.WaitingApproval } } }
    private fun done(r: FakeHermes.Run, status: String = "completed") { if (status == "completed") r.finish(output = "All good.") else r.finish(status = status, error = "It broke."); until { h.graph.runs.states.value.firstOrNull { it.runId == r.id }?.synced != false } } // read once: it can go between two looks
    private fun helperStarts(r: FakeHermes.Run) {
        r.emit("subagent.start", buildJsonObject { put("preview", "count the files") })
        until { seen.any { s -> s.runId == r.id && s.log.any { it is app.talaria.run.LogItem.Tool && it.helper && it.status == app.talaria.run.StepStatus.Running } } }
    }
    private fun helperEnds(r: FakeHermes.Run, failed: Boolean = false) {
        r.emit("subagent.complete", buildJsonObject { put("preview", "There are 42 files."); put("status", if (failed) "failed" else "completed") })
        until { seen.any { s -> s.runId == r.id && s.log.any { it is app.talaria.run.LogItem.Tool && it.helper && it.status == if (failed) app.talaria.run.StepStatus.Fail else app.talaria.run.StepStatus.Ok } } }
    }

    /** Nothing set: an approval and a finished task are posted as before, with sound; a helper that finished isn't said. */
    @Test fun withTheDefaultsTheNoticesAreAsBefore() {
        harness(); val r = started(); away()
        assertEquals(NotifyPrefs(), h.graph.notifyPrefs.value)
        helperStarts(r); helperEnds(r); settle()
        assertTrue("no helper notice: ${titles()}", posted().isEmpty())
        approval(r); until { posted().isNotEmpty() }
        val ask = posted().single(); assertTrue(ask.title(), ask.title().startsWith("Needs your approval · ")); assertFalse(ask.quiet())
        now += 60_000; done(r); until { posted().any { it.title().startsWith("Done · ") } }
        assertFalse("with sound, as before", posted().single { it.title().startsWith("Done · ") }.quiet())
    }

    /** OUT-1: the phone cuts off a long title's end, so the state comes first; the second line starts with the agent. */
    @Test fun everyNoticeStartsWithItsState() {
        harness(prefs = NotifyPrefs(helpers = true))
        fun Notification.text() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        fun chat(n: Int) = "Please look at the disks of machine no $n"
        fun last() = posted().single().let { it.title() to it.text() }
        fun next() { Notifier.cancelAll(h.context); until { posted().isEmpty() } }
        val a = started(ask = chat(1)); away()
        helperStarts(a); helperEnds(a); until { posted().isNotEmpty() }; assertEquals("A helper finished · ${chat(1)}" to "Homelab", last()); next()
        approval(a); until { posted().isNotEmpty() }; assertEquals("Needs your approval · ${chat(1)}" to "Homelab: rm -rf ./build", last()); next()
        done(a); until { posted().isNotEmpty() }; assertEquals("Done · ${chat(1)}" to "Homelab: All good.", last()); next()
        val b = started(ask = chat(2)); b.clarify("q1", "Which disk?", listOf("sda", "sdb")); until { posted().isNotEmpty() }
        assertEquals("Has a question · ${chat(2)}" to "Homelab: Which disk?", last())
        done(b, status = "failed"); until { posted().singleOrNull()?.title()?.startsWith("Couldn't finish") == true }; assertEquals("Couldn't finish · ${chat(2)}", last().first); assertTrue(last().second, last().second.startsWith("Homelab")); next()
        // The lock screen's rules are as they were: hidden, not a word of it.
        Notifier.private = true; val c = started(ask = chat(3)); approval(c); until { posted().isNotEmpty() }
        assertEquals("A task needs you" to "", last()); assertFalse(posted().single().extras.toString().let { "Homelab" in it || "machine" in it || "rm -rf" in it })
    }

    /** The owner's own Stop interrupts the helpers too: that isn't news. */
    @Test fun aHelperStoppedWithItsTaskIsNotSaid() {
        harness(prefs = NotifyPrefs(helpers = true)); val r = started(); away(); helperStarts(r)
        home.ignoreStop = true // the task's own end is still to come
        h.scope.launch { h.graph.runs.trackers.value.single().stop() }; until { seen.any { it.runId == r.id && it.stopping } }
        r.emit("subagent.complete", buildJsonObject { put("preview", "interrupted"); put("status", "interrupted") })
        until { seen.any { s -> s.runId == r.id && s.log.any { it is app.talaria.run.LogItem.Tool && it.helper && it.status == app.talaria.run.StepStatus.Fail } } }; settle()
        assertTrue("no helper notice: ${titles()}", posted().isEmpty())
    }

    /** An agent turned off posts nothing, not even trouble; the other agent's notices are as before. */
    @Test fun anAgentTurnedOffPostsNothing() {
        harness(two = true); val gpuId = h.graph.agents.value.first { it.baseUrl == gpu.baseUrl }.id
        h.write { updateNotifyPrefs { it.copy(mutedAgents = setOf(gpuId)) } }; until { gpuId in h.graph.notifyPrefs.value.mutedAgents }
        val g1 = started(gpu, "train"); val g2 = started(gpu, "eval"); val home1 = started(home, "backups"); away()
        approval(g1); done(g2, status = "failed"); settle()
        assertTrue("nothing from the muted agent: ${titles()}", posted().isEmpty())
        approval(home1); until { posted().isNotEmpty() }
        assertTrue(titles().toString(), posted().single().title().startsWith("Needs your approval · "))
    }

    /** Approvals and questions off: none is posted (nor later). Replies off: a finished task isn't, a failed one still is. */
    @Test fun eachKindHasItsOwnSwitchAndAFailureIsAlwaysSaid() {
        harness(prefs = NotifyPrefs(asks = false, replies = false))
        val a = started(ask = "one"); val b = started(ask = "two"); val c = started(ask = "three"); away()
        approval(a); a.clarify("q1", "Which disk?", listOf("sda", "sdb"))
        until { h.graph.runs.states.value.any { it.runId == a.id && it.prompts.any { p -> p.id == "q1" } } }
        done(b); settle()
        assertTrue("no ask, no reply: ${titles()}", posted().isEmpty())
        done(c, status = "failed"); until { posted().isNotEmpty() }
        assertTrue(titles().toString(), posted().single().title().startsWith("Couldn't finish · "))
    }

    /** Quiet after leaving the app: a reply within 5 minutes comes without sound; an approval or a failure never; after 5 minutes, with sound. */
    @Test fun quietAfterLeavingIsForRepliesInTheFirstFiveMinutes() {
        harness(prefs = NotifyPrefs(quietAfterApp = true))
        val a = started(ask = "one"); val b = started(ask = "two"); val c = started(ask = "three"); val d = started(ask = "four"); away()
        now += 60_000
        done(a); until { posted().any { it.title() == "Done · one" } }
        assertTrue("quiet a minute after leaving", posted().single { it.title() == "Done · one" }.quiet())
        approval(b); until { posted().any { it.title() == "Needs your approval · two" } }
        assertFalse("an approval is never quiet", posted().single { it.title() == "Needs your approval · two" }.quiet())
        done(c, status = "failed"); until { posted().any { it.title() == "Couldn\'t finish · three" } }
        assertFalse("a failure is never quiet", posted().single { it.title() == "Couldn\'t finish · three" }.quiet())
        now += QUIET_MS
        done(d); until { posted().any { it.title() == "Done · four" } }
        assertFalse("with sound after 5 minutes", posted().single { it.title() == "Done · four" }.quiet())
    }

    /** Helpers on: a helper that finishes while the task goes on is said beside the chat's approval, never in its place. */
    @Test fun aHelperThatFinishedIsSaidBesideTheApproval() {
        harness(prefs = NotifyPrefs(helpers = true)); val r = started(); away()
        helperStarts(r); helperEnds(r); until { posted().isNotEmpty() }
        val helper = posted().single(); assertEquals("A helper finished · check disks", helper.title())
        assertEquals("whose it is, never what the helper said", "Homelab", helper.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        assertFalse("helpers are quiet only when asked", helper.quiet())
        approval(r); until { posted().size == 2 }
        assertEquals(setOf("Needs your approval · check disks", "A helper finished · check disks"), titles())
    }

    /**
     * Review of the first green run: an approval marks the step under way (a working helper) as waiting, and a task that ends
     * closes its open steps. Neither is the helper's end: only the task's own notices are posted.
     */
    @Test fun aHelperIsNotSaidToFinishByAnApprovalOrByTheTasksEnd() {
        harness(prefs = NotifyPrefs(helpers = true)); val r = started(); away()
        helperStarts(r); approval(r); until { posted().isNotEmpty() }; settle()
        assertEquals(setOf("Needs your approval · check disks"), titles())
        done(r); until { titles() == setOf("Done · check disks") }; settle()
        assertEquals("the task's end, not the helper's", setOf("Done · check disks"), titles())
    }

    /**
     * Break D found the test above doesn't reach this: the task's end (its open steps closed with it) is one state, given to the
     * app's notices as such. Its helpers aren't said to have finished; the same helper ending while its task goes on is (control).
     */
    @Test fun aTaskThatEndsDoesNotSayItsHelpersFinished() {
        harness(prefs = NotifyPrefs(helpers = true)); away()
        val g = h.graph; val onStates = g.javaClass.getDeclaredMethod("onRunStates", List::class.java).apply { isAccessible = true }
        val helper = app.talaria.run.LogItem.Tool("h1", "delegate_task", "count the files", app.talaria.run.StepStatus.Running, helper = true)
        fun task(id: String) = app.talaria.run.RunUi(id, g.agents.value.single().id, "s-$id", runId = "r-$id", userText = id, phase = RunPhase.Running, log = listOf(helper))
        val ok = helper.copy(status = app.talaria.run.StepStatus.Ok)
        onStates.invoke(g, listOf(task("ends"))); onStates.invoke(g, listOf(task("ends").copy(phase = RunPhase.Finishing, outcome = RunPhase.Done, log = listOf(ok)))); settle()
        assertTrue(titles().toString(), posted().isEmpty())
        onStates.invoke(g, listOf(task("goes on"))); onStates.invoke(g, listOf(task("goes on").copy(log = listOf(ok)))); settle()
        assertEquals(setOf("A helper finished · goes on"), titles())
    }

    /** A helper only seen once it had finished (helpers turned on meanwhile, or a replay after a restart) isn't said. */
    @Test fun aHelperNotSeenWorkingIsNotSaid() {
        harness(); val r = started(); away()
        helperStarts(r)
        h.write { updateNotifyPrefs { it.copy(helpers = true) } }; until { h.graph.notifyPrefs.value.helpers }
        helperEnds(r); settle()
        assertTrue(titles().toString(), posted().isEmpty())
    }

    /** With app lock on, a helper's notice says nothing about the chat, like every other. */
    @Test fun withAppLockOnAHelperSaysNothingAboutTheChat() {
        harness(prefs = NotifyPrefs(helpers = true)); val r = started(); away()
        Notifier.private = true
        helperStarts(r); helperEnds(r); until { posted().isNotEmpty() }
        val n = posted().single(); assertEquals("its task goes on: not “finished”", "A task has an update", n.title()); assertFalse(n.extras.toString(), "check disks" in n.extras.toString())
    }
    @Test fun helpersAreQuietOnlyDuringTheFirstFiveMinutes() {
        harness(prefs = NotifyPrefs(helpers = true, quietAfterApp = true))
        val a = started(ask = "early"); val b = started(ask = "later"); away()
        now += 60_000
        helperStarts(a); helperEnds(a); until { titles().contains("A helper finished · early") }
        assertTrue(posted().single { it.title() == "A helper finished · early" }.quiet())
        now += QUIET_MS
        helperStarts(b); helperEnds(b); until { titles().contains("A helper finished · later") }
        assertFalse(posted().single { it.title() == "A helper finished · later" }.quiet())
    }

    @Test fun aFailedHelperSaysItCouldNotFinish() {
        harness(prefs = NotifyPrefs(helpers = true)); val r = started(); away()
        helperStarts(r); helperEnds(r, failed = true); until { posted().isNotEmpty() }
        assertEquals(setOf("A helper couldn\'t finish · check disks"), titles())
        assertEquals("Homelab", posted().single().extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
    }

    @Test fun aRestartIsAlwaysSaidUnlessItsAgentIsMuted() {
        harness(two = true, prefs = NotifyPrefs(asks = false, replies = false, quietAfterApp = true))
        val gpuId = h.graph.agents.value.first { it.baseUrl == gpu.baseUrl }.id
        h.write { updateNotifyPrefs { it.copy(mutedAgents = setOf(gpuId)) } }
        until { gpuId in h.graph.notifyPrefs.value.mutedAgents }
        val a = started(ask = "home restart"); val b = started(gpu, "muted restart"); away()
        now += 60_000
        for ((fake, r) in listOf(home to a, gpu to b)) {
            r.status = "unknown"; r.streamGone = true; fake.dropAllConnections()
            until { h.graph.runs.states.value.any { it.runId == r.id && it.phase == RunPhase.Unknown } }
        }
        until { titles().contains("Agent restarted · home restart") }; settle()
        assertEquals(setOf("Agent restarted · home restart"), titles())
        assertFalse("a restart is never quiet", posted().single().quiet())
    }

    @Test fun unmutingTheLastRemainingAgentRestoresItsNotices() {
        harness(two = true)
        val homeId = h.graph.agents.value.first { it.baseUrl == home.baseUrl }.id
        val gpuId = h.graph.agents.value.first { it.baseUrl == gpu.baseUrl }.id
        runBlocking {
            h.graph.store.updateNotifyPrefs { it.copy(mutedAgents = setOf(homeId)) }
            h.graph.store.removeAgent(gpuId)
        }
        until { h.graph.agents.value.size == 1 && homeId in h.graph.notifyPrefs.value.mutedAgents }
        val muted = started(ask = "muted"); away(); approval(muted); settle()
        assertTrue("still muted until the owner changes it", posted().isEmpty())
        h.write { updateNotifyPrefs { it.copy(mutedAgents = it.mutedAgents - homeId) } }
        until { h.graph.notifyPrefs.value.mutedAgents.isEmpty() }
        val restored = started(ask = "restored"); approval(restored)
        until { titles().contains("Needs your approval · restored") }
        assertEquals(setOf("Needs your approval · restored"), titles())
    }

}
