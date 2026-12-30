package app.talaria.notify

import android.app.Notification
import android.content.Intent
import app.talaria.fake.FakeHermes
import app.talaria.run.RunTracker
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch

/**
 * A chat that asks for more than one thing at once: every approval has a notice of its own, beside the question's, and each goes when its own
 * is settled. And one that asks for something else under the same number: the notice of the old command answers nothing any more.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = app.talaria.TalariaApp::class)
class SeveralAsksTest : NoticeTest() {
    private val question = "Homelab: Which disk?"
    private val build = "Homelab: rm -rf build"
    private val logs = "Homelab: rm -rf logs"
    private val gone = "That request is gone. Nothing was denied."
    private val inChat = "Open the chat to answer."

    private fun FakeHermes.Run.ask(id: String) { when (id) { "q" -> clarify("q", "Which disk?", listOf("sda", "sdb")); "a" -> approval("a", "rm -rf build"); "b" -> approval("b", "rm -rf logs"); else -> error(id) } }
    private fun said(id: String) = when (id) { "q" -> question; "a" -> build; else -> logs }
    private fun Notification.labels() = actions.orEmpty().map { it.title.toString() }
    private fun of(text: String): Notification = active().single { it.notification.text() == text }.notification
    private fun shows(vararg text: String) { until("shown: ${text.toList()}") { texts().sorted() == text.sorted() }; settle(300); assertEquals(text.sorted(), texts().sorted()) }
    private fun posts() = home.requests.count { it.method == "POST" && it.path.endsWith("/approval") }
    private fun waiting(t: RunTracker, n: Int) = until("$n wait") { t.state.value.prompts.size == n }
    private fun next() { Notifier.cancelAll(h.context); app.talaria.ui.UiHarness.closeAll() }

    // ---- each has its own ----

    /** [first] waits, [second] comes: both are said. Settled in either order, each takes back only its own. */
    private fun both(first: String, second: String) {
        for (settled in listOf(first, second)) for (timeout in listOf(false, true)) {
            away(); val (t, run) = running(); val case = "$first, $second, settled $settled first"
            run.ask(first); shows(said(first))
            if (timeout) run.approval(second, said(second).removePrefix("Homelab: "), timeoutS = 300) else run.ask(second)
            waiting(t, 2); shows(said(first), said(second))
            for (id in listOf(first, second)) assertEquals("$case: $id", if (id == "q") emptyList() else listOf("Deny", "Review"), of(said(id)).labels())
            assertFalse("$case: it sounds", of(said(second)).quiet())
            run.settle(settled); shows(said(if (settled == first) second else first))
            run.settle(if (settled == first) second else first); shows(); next()
        }
    }
    @Test fun aQuestionThenAnApproval() = both("q", "a")
    @Test fun twoApprovals() = both("a", "b")

    /** As before: a question that comes second waits for its turn, and is said then. */
    @Test fun anApprovalThenAQuestion() {
        away(); val (t, run) = running(); run.ask("a"); shows(build); run.ask("q"); waiting(t, 2); shows(build)
        run.settle("a"); shows(question); assertEquals(listOf("sda", "sdb", "Reply"), only().labels())
    }
    @Test fun threeOfThem() {
        away(); val (t, run) = running(); run.ask("a"); shows(build); run.ask("q"); run.ask("b"); waiting(t, 3); shows(build, logs)
        run.settle("a"); shows(question, logs); run.settle("b"); shows(question); run.settle("q"); shows()
    }
    @Test fun allAtOnceAsTheScreenIsLeft() {
        away(open = true); val (t, run) = running(); for (id in listOf("q", "a", "b")) run.ask(id); waiting(t, 3); settle(300); assertEquals(emptyList<String>(), texts())
        h.graph.foreground.value = false; shows(question, build, logs)
    }
    /** Two tasks of one chat: neither's takes the other's place. */
    @Test fun ofTwoTasksOfAChat() {
        away(); val sid = home.newSession("Disks").id; val (_, one) = running("first", sid); val (_, two) = running("second", sid)
        one.ask("q"); shows(question); two.ask("a"); shows(question, build); one.settle("q"); shows(build); two.settle("a"); shows()
    }
    @Test fun ofTwoTasksOfAChatTheApprovalFirst() {
        away(); val sid = home.newSession("Disks").id; val (_, one) = running("first", sid); val (_, two) = running("second", sid)
        one.ask("a"); shows(build); two.ask("q"); shows(build, question); one.settle("a"); shows(question); two.settle("q"); shows()
    }

    @Test fun denyOnTheSecondDeniesOnlyThat() {
        away(); val (t, run) = running(); run.ask("a"); shows(build); run.ask("b"); waiting(t, 2); shows(build, logs)
        tapDeny(denyButton(of(logs))); shows(build, "Denied."); assertEquals(listOf(Triple(run.id, "b", "deny")), home.answers.toList())
    }
    /** It didn't work: that is said in the place of the one that was tapped, and the other one stays. */
    @Test fun aDenyThatFailedLeavesTheOther() {
        away(); val (t, run) = running(); run.ask("q"); shows(question); run.ask("a"); waiting(t, 2); shows(question, build)
        home.approvalStatus.set(502); tapDeny(denyButton(of(build))); shows(question, "It isn't known whether it was denied. Open the chat.")
        Notifier.cancel(h.context, "agent-0", t.state.value.sessionId!!); shows()
    }

    /** What was said of the first is all there is about it while it waits: the next one doesn't take that away. */
    @Test fun whatADenyLedToStaysBesideTheNext() {
        val unknown = "It isn't known whether it was denied. Open the chat."
        away(); val (t, run) = running(); run.ask("a"); shows(build); home.approvalStatus.set(502); tapDeny(denyButton(only())); shows(unknown)
        run.ask("b"); waiting(t, 2); shows(unknown, logs); run.settle("b"); shows(unknown)
    }

    @Test fun afterARestartNoneIsThereTwice() {
        for (first in listOf("q", "a")) {
            away(); val (_, run) = running(); run.ask(first); shows(said(first)); val second = if (first == "q") "a" else "b"
            run.ask(second); shows(said(first), said(second)); killedAndBack(); until("read again") { h.graph.runs.states.value.any { it.prompts.size == 2 } }; shows(said(first), said(second))
            run.settle(first); shows(said(second)); run.settle(second); shows(); next()
        }
    }
    /** The second came while Android had the app closed. */
    @Test fun oneThatCameWhileTheAppWasClosed() {
        away(); val (_, run) = running(); run.ask("a"); shows(build); h.graph.runs.trackers.value.forEach { it.cancel() }; run.ask("b"); killedAndBack(); shows(build, logs)
        run.settle("a"); shows(logs)
    }

    /** With the app lock on, or hidden by a locked phone: how many there are, and nothing of them. */
    @Test fun onALockedPhoneNoMoreIsSaid() {
        for (lock in listOf(false, true)) {
            away(); Notifier.private = lock; guard().setKeyguardLocked(true); val (t, run) = running(); run.ask("q"); run.ask("a"); run.ask("b"); waiting(t, 3); until("all three") { active().size == 3 }; settle(300)
            for (n in active().map { it.notification }) {
                val open = listOfNotNull(n.publicVersion, n.takeIf { lock })
                for (o in open) { assertEquals("A task needs you", o.title()); assertFalse("$o", listOf("rm -rf", "Which disk", "check disks", "Homelab").any { it in o.extras.toString() }) }
                assertTrue(n.publicVersion.actions.isNullOrEmpty()); assertTrue("${n.labels()}", n.labels().all { it == "Review" || (it == "Deny" && !lock) })
                assertTrue(n.actions.orEmpty().filter { it.title == "Deny" }.all { it.isAuthenticationRequired })
            }
            guard().setKeyguardLocked(false); next(); Notifier.private = false
        }
    }

    // ---- another command under the same number ----

    @Test fun aReplacedCommandIsSaidAndTheOldNoticeGoes() {
        for (timeout in listOf(null, 300)) {
            away(); val (_, run) = running(); run.approval("a", "rm -rf build", timeoutS = timeout); shows(build); val old = denyButton(only())
            run.replace("a", "rm -rf logs"); shows(logs); assertEquals(listOf("Deny", "Review"), only().labels()); assertFalse("it sounds", only().quiet())
            tapDeny(old); shows(logs, gone); assertEquals("nothing was sent", 0, posts()); assertEquals(1, run.pending.size)
            tapDeny(denyButton(of(logs))); until("denied") { "Denied." in texts() }; assertEquals(listOf(Triple(run.id, "a", "deny")), home.answers.toList()); home.answers.clear(); home.requests.clear(); next()
        }
    }
    /** Nobody follows the task: only the agent knows that it asks for something else now. */
    @Test fun aNoticeFromBeforeTheChangeDeniesNothing() {
        away(); val (_, run) = running(); run.ask("a"); shows(build); val old = denyButton(only())
        h.graph.runs.trackers.value.forEach { h.graph.runs.release(it) }; run.replace("a", "rm -rf logs")
        tapDeny(old); until("said") { gone in texts() }; assertEquals(0, posts()); assertEquals(1, run.pending.size)
    }
    @Test fun norAfterAndroidClosedTheApp() {
        away(); val (_, run) = running(); run.ask("a"); shows(build); val old = denyButton(only())
        h.graph.runs.trackers.value.forEach { it.cancel() }; run.replace("a", "rm -rf logs"); killedAndBack { tapDeny(old) }
        until("the new one is said") { logs in texts() }; settle(300); assertFalse(build in texts()); assertEquals(0, posts()); assertEquals(1, run.pending.size)
        tapDeny(denyButton(of(logs))); until("denied") { "Denied." in texts() }; assertEquals(1, posts())
    }
    /** What it asks now can't be read: nothing is sent on trust, and nothing is claimed. */
    @Test fun withTheAgentOutOfReachNothingIsSent() {
        away(); val (_, run) = running(); run.ask("a"); shows(build); val old = denyButton(only())
        home.reachable = false; tapDeny(old); until("said") { "Couldn't reach Homelab. Open the chat." in texts() }; assertEquals(0, posts()); assertEquals(1, run.pending.size)
    }
    /** The phone was locked again while the agent was asked. */
    @Test fun lockedWhileItWasReadNothingIsSent() {
        away(); val (_, run) = running(); run.ask("a"); shows(build); val old = denyButton(only()); val hold = CountDownLatch(1); run.statusHeld.set(hold)
        tapDeny(old); until("being read") { run.statusHeld.get() == null }; guard().setIsDeviceLocked(true); hold.countDown()
        until("said") { inChat in texts() }; assertEquals(0, posts())
    }
    /** A notice still up from an older version of the app: which command it showed isn't known. */
    @Test fun anOlderVersionsNoticeOnlyOpensTheChat() {
        away(); val (_, run) = running(); run.ask("a"); shows(build)
        tapDeny(Intent(denyButton(only())).apply { removeExtra("asked") }); until("said") { inChat in texts() }; assertEquals(0, posts()); assertEquals(1, run.pending.size)
    }
    /** The command itself is in the notice, and nowhere in what its button carries. */
    @Test fun theButtonDoesNotCarryTheCommand() {
        away(); running().second.ask("a"); shows(build); val i = denyButton(only())
        assertFalse("rm -rf" in i.dataString.orEmpty()); @Suppress("DEPRECATION") for (k in i.extras!!.keySet()) assertFalse(k, "rm -rf" in i.extras!!.get(k).toString())
    }
}
