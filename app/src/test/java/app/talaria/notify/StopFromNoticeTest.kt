package app.talaria.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/** #197, OUT-10: one tap on Stop or Deny, one quiet result. One that didn't work sounds and stays, and no other notice of the chat is taken away. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = app.talaria.TalariaApp::class)
class StopFromNoticeTest : AwayPhone() {
    private fun stopPosts() = home.requests.count { it.method == "POST" && it.path.endsWith("/stop") }

    // ---- Stop ----

    @Test fun oneStopLeavesOneQuietNotice() {
        away(); home.ignoreStop = true; val (_, run) = running() // it ends when the test says so
        tapStop(); until("stopping") { texts() == listOf("Stopping it.") }
        assertTrue("no sound", only().quiet()); assertEquals("check disks", only().title())
        run.finish("cancelled", output = "", usage = null, transcript = emptyList())
        until("stopped") { titles() == listOf("Stopped · check disks") }; settle()
        assertEquals(1, active().size); assertEquals("Homelab", only().text()); assertTrue("no sound", only().quiet())
        assertEquals("sent once", 1, stopPosts())
    }

    /** The owner tapped: with replies off, or the agent's notices off, "Stopping it." doesn't stay for good either. */
    @Test fun itsEndIsSaidAlsoWithRepliesOffOrTheAgentMuted() {
        away(NotifyPrefs(replies = false, mutedAgents = setOf("agent-0"))); home.ignoreStop = true; val (_, run) = running()
        tapStop(); until("stopping") { texts() == listOf("Stopping it.") }
        run.finish("cancelled", output = "", usage = null, transcript = emptyList())
        until("stopped") { titles() == listOf("Stopped · check disks") }; assertTrue(only().quiet())
    }

    @Test fun aTaskThatFinishedFirstIsSaidToHaveFinished() {
        away(); home.ignoreStop = true; val (_, run) = running()
        tapStop(); until("stopping") { texts() == listOf("Stopping it.") }
        run.finish(output = "All fine.")
        until("done") { titles() == listOf("Done · check disks") }; settle()
        assertEquals("one notice", 1, active().size); assertEquals("Homelab: All fine.", only().text()); assertFalse("the Stop didn't work: with a sound", only().quiet())
    }

    /** Hermes says the task is no longer one to stop: its end takes the place of "already ended". */
    @Test fun oneThatEndsAsTheStopArrivesLeavesOneNotice() {
        away(); home.ignoreStop = true; val (_, run) = running(); val button = stopButton()
        home.messagesDelayMs = 1_500; run.finish(output = "All fine."); until("ended, its reply being fetched") { h.graph.runs.states.value.single().outcome != null }
        tapStop(button); until("ended") { texts() == listOf("That task has already ended.") }; assertTrue("one tap, one sound: the end's", only().quiet())
        until("done") { titles() == listOf("Done · check disks") }; settle(); assertEquals(1, active().size); assertFalse("the end's", only().quiet())
    }

    @Test fun aStopFromElsewhereIsAsBefore() {
        away(); val (_, run) = running()
        run.finish("cancelled", output = "", usage = null, transcript = emptyList())
        until("stopped") { titles() == listOf("Stopped · check disks") }; assertFalse("with a sound, as before", only().quiet())
    }

    @Test fun oneThatDidNotWorkSoundsAndStays() {
        away(); val (_, run) = running(); val button = stopButton(); home.stopAlways = 502
        tapStop(button); until("said") { texts() == listOf("Couldn't reach Homelab. Open the chat.") }
        assertFalse(only().quiet()); assertEquals("it stays", 0L, only().timeoutAfter)
        run.finish(output = "All fine."); until("done too") { "Done · check disks" in titles() }; settle()
        assertTrue("and stays beside the end", "Couldn't reach Homelab. Open the chat." in texts()); assertFalse(titled("Done").quiet())
    }

    @Test fun afterAndroidClosedTheAppTheEndStillTakesItsPlace() {
        away(); home.ignoreStop = true; val (_, run) = running()
        tapStop(); until("stopping") { texts() == listOf("Stopping it.") }
        killedAndBack(); until("followed again") { h.graph.runs.states.value.any { it.runId == run.id && it.outcome == null } }; settle()
        assertEquals("still on its way", listOf("Stopping it."), texts())
        run.finish("cancelled", output = "", usage = null, transcript = emptyList())
        until("stopped") { titles() == listOf("Stopped · check disks") }; assertTrue(only().quiet())
    }

    /** Android starts the app for the tap: its tasks aren't back yet, so nothing can be said of this one until they are. */
    @Test fun aTapThatStartsTheAppLeavesOneNotice() {
        away(); home.ignoreStop = true; val (_, run) = running(); val button = stopButton()
        killedAndBack { tapStop(button) }; until("stopping") { texts() == listOf("Stopping it.") }; assertTrue(only().quiet())
        run.finish("cancelled", output = "", usage = null, transcript = emptyList())
        until("stopped") { titles() == listOf("Stopped · check disks") }; settle(); assertEquals(1, active().size); assertEquals(1, stopPosts())
    }

    /** The task is there only once the phone is unlocked, after the tap was looked at: the words still belong to the very task that is stopped. */
    @Test fun theWordsBelongToTheTaskThatIsStopped() {
        away(); home.ignoreStop = true; val (t, run) = running(); val button = stopButton(); val guard = Shadows.shadowOf(h.context.getSystemService(android.app.KeyguardManager::class.java))
        @Suppress("UNCHECKED_CAST") val followed = h.graph.runs.javaClass.getDeclaredField("_trackers").apply { isAccessible = true }.get(h.graph.runs) as kotlinx.coroutines.flow.MutableStateFlow<List<app.talaria.run.RunTracker>>
        guard.setKeyguardLocked(true); followed.value = emptyList(); tapStop(button); settle(200); followed.value = listOf(t); guard.setKeyguardLocked(false)
        until("stopping") { texts() == listOf("Stopping it.") }
        run.finish("cancelled", output = "", usage = null, transcript = emptyList()); until("ended") { t.state.value.synced }
        until("stopped") { titles() == listOf("Stopped · check disks") }; settle(); assertEquals(1, active().size)
    }

    /** The order outlives the app; opened again, the agent refuses it for good. The chat says so, and the notice is no longer true. */
    @Test fun aStopGivenUpWhileTheAppIsOpenTakesItsWordsBack() {
        away(); home.ignoreStop = true; running()
        tapStop(); until("stopping") { texts() == listOf("Stopping it.") }
        settle(300); home.stopAlways = 500; killedAndBack(open = true); until("given up") { h.graph.runs.states.value.any { it.stopUndone } }
        until("taken back") { active().isEmpty() }
    }

    @Test fun withTheAppOpenTheScreenSaysTheRest() {
        away(); home.ignoreStop = true; val (t, run) = running()
        tapStop(); until("stopping") { texts() == listOf("Stopping it.") }
        h.graph.foreground.value = true; run.finish("cancelled", output = "", usage = null, transcript = emptyList()); until("ended") { t.state.value.synced }
        until("taken back") { active().isEmpty() }
    }

    @Test fun theChatsApprovalAndItsOtherTaskKeepTheirNotices() {
        away(); val sid = home.newSession("Disks").id; home.stopTakesMs = 800
        running("first", sid); val button = stopButton()
        val (_, other) = running("second", sid); other.approval("p2", "rm -rf build", "Delete it"); until("asked") { titles() == listOf("Needs your approval · second") }
        tapStop(button); until("both") { titles().toSet() == setOf("Needs your approval · second", "Stopped · first") }; settle()
        assertEquals("the approval is still there", listOf("Deny", "Review"), titled("Needs").actions.map { it.title.toString() })
        other.settle("p2"); other.finish(output = "All fine.")
        until("the other's end") { titles().toSet() == setOf("Done · second", "Stopped · first") }; assertFalse("nobody stopped that one", titled("Done").quiet())
    }

    @Test fun twoTasksStoppedInOneChatHaveOneEach() {
        away(); val sid = home.newSession("Disks").id
        val (one, _) = running("first", sid); tapStop(); until("the first") { titles() == listOf("Stopped · first") && one.state.value.synced }
        running("second", sid); until("its Stop") { h.graph.working().stop?.chat == "second" }; tapStop()
        until("both") { titles().toSet() == setOf("Stopped · first", "Stopped · second") }; settle(); assertEquals(2, active().size)
    }

    /** The agent has another address since: its old task isn't stopped, and no end may ever come to say more. So this isn't said in silence. */
    @Test fun aStopAfterTheAddressChangedIsHeard() {
        away(); running(); val button = stopButton()
        h.write { upsertAgent(h.graph.agents.value[0].copy(baseUrl = "http://127.0.0.1:1"), home.apiKey) }; until("the new address") { h.graph.agents.value[0].baseUrl != home.baseUrl }
        tapStop(button); until("said") { "That task has already ended." in texts() }
        assertFalse("with a sound", active().single { it.notification.text() == "That task has already ended." }.notification.quiet()); assertEquals(0, stopPosts())
    }

    // ---- another task of the chat ends by itself ----

    @Test fun anotherTasksEndLeavesWhatIsAsked() {
        for (what in listOf("an approval", "a timed approval", "a question")) {
            away(); val sid = home.newSession("Disks").id; val (_, first) = running("first", sid); val (_, second) = running("second", sid)
            if (what == "a question") second.clarify("q2", "Which disk?", listOf("sda", "sdb")) else second.approval("p2", "rm -rf build", "Delete it", timeoutS = if (what == "a timed approval") 300 else null)
            val asked = if (what == "a question") "Has a question · second" else "Needs your approval · second"
            until("$what: asked") { titles() == listOf(asked) }
            first.finish(output = "All fine."); until("$what: both") { titles().toSet() == setOf(asked, "Done · first") }; settle(); assertEquals(what, 2, active().size)
            assertEquals(what, if (what == "a question") listOf("sda", "sdb") else listOf("Deny", "Review"), titled(asked).actions.map { it.title.toString() }.take(2)); assertFalse("$what: the end sounds", titled("Done").quiet())
            Notifier.cancel(h.context, "agent-0", sid); until("$what: opening the chat takes back both") { active().isEmpty() }; app.talaria.ui.UiHarness.closeAll()
        }
    }

    /** One end of a chat is up at a time, as before: the next one takes its place, wherever it is said. */
    @Test fun theEndsOfAChatDontPileUp() {
        away(); val sid = home.newSession("Disks").id; val (_, first) = running("first", sid); val (_, second) = running("second", sid); val (_, third) = running("third", sid)
        second.approval("p2", "rm -rf build", "Delete it"); until("asked") { titles() == listOf("Needs your approval · second") }
        first.finish(output = "All fine."); until("the first") { titles().toSet() == setOf("Needs your approval · second", "Done · first") }
        third.finish(output = "All fine."); until("the third in its place") { titles().toSet() == setOf("Needs your approval · second", "Done · third") }; settle(); assertEquals(2, active().size)
        second.settle("p2"); second.finish(output = "All fine."); until("only the last") { titles() == listOf("Done · second") }; settle(); assertEquals(1, active().size)
    }

    // ---- Deny ----

    private fun asked(sid: String = home.newSession("Disks").id, timeoutS: Int? = null): Pair<app.talaria.fake.FakeHermes.Run, android.content.Intent> {
        val (_, run) = running(sid = sid); run.approval("p1", "rm -rf build", "Delete it", timeoutS = timeoutS)
        until("asked") { titles().any { "Needs your approval" in it } }
        return run to denyButton(titled("Needs your approval"))
    }

    @Test fun deniedIsQuietAndGoesByItself() {
        away(); val (_, button) = asked()
        tapDeny(button); until("denied") { texts() == listOf("Denied.") }; settle()
        assertEquals("the approval's own is gone", 1, active().size); assertTrue("no sound", only().quiet()); assertEquals(10_000L, only().timeoutAfter)
        assertEquals(listOf("deny"), home.answers.map { it.third })
        assertTrue("its timer never runs in the chat's own place", active().single().tag != null)
    }

    /** Android starts the app for the tap: the approval read again isn't said again while its Deny is on its way. */
    @Test fun aDenyThatStartsTheAppIsNotAskedAgain() {
        away(); val (_, button) = asked(); val before = only(); home.respondDelayMs = 2_000
        killedAndBack { tapDeny(button) }; until("read again") { h.graph.runs.states.value.any { it.prompts.isNotEmpty() } }; settle(300)
        assertTrue("posted a second time", before === only()); until("denied") { texts() == listOf("Denied.") }; assertEquals(listOf("deny"), home.answers.map { it.third })
    }

    @Test fun aTimedApprovalsNoticeGoesToo() {
        away(); val (_, button) = asked(timeoutS = 300)
        tapDeny(button); until("denied") { texts() == listOf("Denied.") }; settle(); assertEquals(1, active().size)
    }

    @Test fun aDenyThatDidNotWorkSoundsAndStays() {
        away(); val (_, button) = asked(); home.approvalStatus.set(502)
        tapDeny(button); until("said") { texts() == listOf("It isn't known whether it was denied. Open the chat.") }
        assertFalse(only().quiet()); assertEquals(0L, only().timeoutAfter)
    }

    /** While the Deny is on its way another task of the chat asks: whatever becomes of the Deny, that approval's notice stays. */
    @Test fun aNewerApprovalIsNeverTakenAway() {
        for (fails in listOf(false, true)) {
            away(); val sid = home.newSession("Disks").id; val (_, button) = asked(sid)
            val (_, other) = running("second", sid); other.approval("p2", "df -h", "Free space"); until("the newer one") { titles() == listOf("Needs your approval · second") }
            if (fails) home.approvalStatus.set(502)
            tapDeny(button); until("said") { active().size == 2 }; settle()
            assertTrue("$fails: ${titles()}", "Needs your approval · second" in titles())
            assertEquals(listOf("Deny", "Review"), titled("Needs").actions.map { it.title.toString() })
            Notifier.cancelAll(h.context); home.approvalStatus.set(null); app.talaria.ui.UiHarness.closeAll()
        }
    }

    /** Opening the chat takes back all of it. */
    @Test fun openingTheChatTakesBackTheResults() {
        away(); home.ignoreStop = true; val sid = home.newSession("Disks").id; val (run, button) = asked(sid)
        tapDeny(button); until("denied") { texts() == listOf("Denied.") }
        until("working again") { h.graph.working().stop != null }; tapStop(); until("both") { texts().toSet() == setOf("Denied.", "Stopping it.") }
        Notifier.cancel(h.context, "agent-0", sid); until("gone") { active().isEmpty() }; assertFalse(run.terminal)
    }

    /** Nothing of a locked phone, or the app lock, is looser than it was. */
    @Test fun onALockedPhoneNeitherDoesAnything() {
        away(); val (_, deny) = asked(); val stop = android.content.Intent(h.context, StopReceiver::class.java).putExtra("agent", "agent-0").putExtra("session", h.graph.runs.states.value.single().sessionId)
            .putExtra("address", home.baseUrl).putExtra("run", home.latestRun().id).putExtra("chat", "check disks")
        Shadows.shadowOf(h.context.getSystemService(android.app.KeyguardManager::class.java)).setIsDeviceLocked(true)
        tapDeny(deny); tapStop(stop); until("both said") { texts().toSet() == setOf("Open the chat to answer.", "Open the chat to stop it.") }
        assertEquals(0, stopPosts()); assertTrue(home.answers.isEmpty()); assertTrue(active().none { it.notification.quiet() })
    }
}
