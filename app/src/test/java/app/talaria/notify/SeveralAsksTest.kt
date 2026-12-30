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
    /** Put up again after Android closed the app, with what its button needs now, what was up already makes no sound. */
    @Test fun whatWasUpAlreadyMakesNoSoundAgain() {
        for (deny in listOf(false, true)) {
            away(); val (_, run) = running(); run.ask("a"); shows(build); run.ask("b"); shows(build, logs); val button = denyButton(of(build)); assertFalse(of(logs).quiet())
            killedAndBack { if (deny) tapDeny(button) }; until("read again") { h.graph.runs.states.value.any { it.prompts.isNotEmpty() } }
            until("deny $deny: without a sound") { of(logs).quiet() && (deny || of(build).quiet()) }; shows(if (deny) "Denied." else build, logs); next(); home.answers.clear()
        }
    }
    @Test fun aQuestionThatWasUpMakesNoneEither() { away(); val (_, run) = running(); run.ask("q"); shows(question); killedAndBack(); until("without a sound") { only().quiet() }; shows(question) }
    @Test fun aCommandReplacedMeanwhileDoes() {
        away(); val (_, run) = running(); run.ask("a"); shows(build); h.graph.runs.trackers.value.forEach { it.cancel() }; run.replace("a", "rm -rf logs"); killedAndBack(); shows(logs); assertFalse(only().quiet())
    }
    /** From an older version, or from before the key of the prints was lost: said again without a sound, and Deny on it works then. */
    @Test fun oneWhoseCommandCantBeToldIsPutUpAgainQuietly() {
        for (older in listOf(true, false)) {
            away(); val (t, run) = running(); run.ask("a"); shows(build)
            if (older) {
                Notifier.cancelAll(h.context); val key = "${t.localId}|a|1"
                Notifier.notice(h.context, Notifier.CH_ATTENTION, "Needs your approval · check disks", build, "agent-0", t.state.value.sessionId, about = key, deny = Notifier.Deny(home.baseUrl, run.id, "a", 1, about = key))
            } else loseKey()
            killedAndBack(); until("older $older: without a sound") { only().quiet() }; shows(build); assertEquals(0, posts()); tapDeny(denyButton(only())); shows("Denied."); assertEquals(1, posts()); home.requests.clear(); next()
        }
    }
    private fun loseKey() { h.graph.runs.trackers.value.forEach { it.cancel() }; java.io.File(h.folder, "print-key").delete() }

    // ---- after a restart one is read before the other: each comes over a connection of its own, or one event after another ----

    private fun read(id: String) = h.graph.runs.states.value.any { s -> s.prompts.any { it.id == id } }
    /** All that was said about [id] stays on its way until the returned is called. */
    private fun FakeHermes.Run.holdBack(id: String): () -> Unit = synchronized(lock) {
        val held = backlog.filter { (_, e) -> e?.get("prompt_id").toString() == "\"$id\"" }
        assertFalse(held.isEmpty()); backlog.removeAll(held)
        return { synchronized(lock) { backlog.addAll(held); lock.notifyAll() } }
    }
    /**
     * [first] waits, and [second] too, asked by the same task or by another of the chat ([tasks]). Android closes the app, [meanwhile] happens
     * to the second, and the app is back and has read only the first. Returns what lets it read the second.
     */
    private fun readOneByOne(tasks: Int, first: String, second: String, told: Boolean = true, meanwhile: FakeHermes.Run.() -> Unit = {}): () -> Unit {
        away(); val sid = home.newSession("Disks").id; val (_, one) = running("first", sid); val two = if (tasks == 2) running("second", sid).second else one
        one.ask(first); shows(said(first)); if (told) { two.ask(second); shows(said(first), said(second)) }
        h.graph.runs.trackers.value.forEach { it.cancel() }; two.meanwhile(); var go = {}
        killedAndBack { go = two.holdBack(second) }; until("the first is read") { read(first) }; settle(500); assertFalse(read(second)); return go
    }
    /** Both were up: neither sounds again. */
    private fun neitherSoundsAgain(tasks: Int, first: String, second: String) {
        val go = readOneByOne(tasks, first, second); val case = "$tasks tasks, $first, $second"
        // Of one task the second can't be told from one that was settled, until it is read. Another task that wasn't read yet keeps its own.
        if (tasks == 2) shows(said(first), said(second)) else assertTrue(case, said(first) in texts())
        go(); until("the second is read") { read(second) }; shows(said(first), said(second))
        for (id in listOf(first, second)) assertTrue("$case: $id is up without a sound", of(said(id)).quiet()); next()
    }
    @Test fun oneTasksSecondReadLaterMakesNoSoundAgain() { neitherSoundsAgain(1, "a", "b"); neitherSoundsAgain(1, "q", "a") }
    @Test fun anotherTasksReadLaterStaysUpAndMakesNoSoundAgain() { neitherSoundsAgain(2, "a", "b"); neitherSoundsAgain(2, "a", "q"); neitherSoundsAgain(2, "q", "a") }
    /** Settled while the app was closed: its notice goes, at the latest as that is read. */
    @Test fun whatWasSettledMeanwhileGoes() {
        for (tasks in listOf(1, 2)) for (second in if (tasks == 2) listOf("b", "q") else listOf("b")) {
            val go = readOneByOne(tasks, "a", second) { settle(second) }; go(); shows(build); assertTrue("$tasks tasks, $second", only().quiet()); next()
        }
    }
    /** Asked while the app was closed: nobody was told of it. */
    @Test fun aNewOneReadLaterSounds() {
        for (tasks in listOf(1, 2)) { val go = readOneByOne(tasks, "a", "b", told = false) { ask("b") }; shows(build); go(); shows(build, logs); assertFalse("$tasks tasks", of(logs).quiet()); assertTrue(of(build).quiet()); next() }
    }
    /** The number was heard, this command wasn't. */
    @Test fun anotherCommandUnderAHeardNumberReadLaterSounds() {
        val disks = "Homelab: rm -rf disks"
        for (tasks in listOf(1, 2)) { val go = readOneByOne(tasks, "a", "b") { replace("b", "rm -rf disks") }; go(); shows(build, disks); assertFalse("$tasks tasks", of(disks).quiet()); assertTrue(of(build).quiet()); next() }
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
    /** The key of the prints is gone: which command that notice showed can't be told any more. */
    @Test fun withTheKeyLostItOnlyOpensTheChat() {
        away(); val (_, run) = running(); run.ask("a"); shows(build); val old = denyButton(only()); loseKey()
        killedAndBack { tapDeny(old) }; until("read again") { h.graph.runs.states.value.any { it.prompts.isNotEmpty() } }; shows(inChat); assertEquals(0, posts()); assertEquals(1, run.pending.size)
    }
    /** Whoever may read all notices can't try out commands on it, with the app lock on or off. */
    @Test fun nothingInItTellsWhetherAGuessIsRight() {
        for (lock in listOf(false, true)) {
            away(); Notifier.private = lock; running().second.ask("a"); until("up") { active().size == 1 }; val n = only(); val guess = app.talaria.attach.SentPictures.sha256("rm -rf build".toByteArray())
            @Suppress("DEPRECATION") for (k in n.extras.keySet()) assertFalse("$lock: $k", guess in n.extras.get(k).toString())
            if (!lock) denyButton(n).let { i -> assertFalse(guess in i.dataString.orEmpty()); @Suppress("DEPRECATION") for (k in i.extras!!.keySet()) assertFalse(k, guess in i.extras!!.get(k).toString()) }
            next(); Notifier.private = false
        }
    }
    /** Tapped twice: one Deny goes, and the second tap never says that nothing was denied. */
    @Test fun aSecondTapSaysNothingOfItsOwn() {
        away(); val (_, run) = running(); run.ask("a"); shows(build); val b = denyButton(only()); home.respondDelayMs = 1_000
        tapDeny(b); tapDeny(b); shows("Denied."); settle(1_000); assertEquals(listOf("Denied."), texts()); assertEquals(1, posts()); assertEquals(1, home.answers.size)
    }
    /** The reading took long, and then the Deny did: it may have arrived, so it is never said that it wasn't sent. */
    @Test fun aDenyWithoutAnAnswerInTimeIsCalledUnknown() {
        away(); val (_, run) = running(); run.ask("a"); shows(build); val hold = CountDownLatch(1); run.statusHeld.set(hold); home.respondDelayMs = 9_000
        tapDeny(denyButton(only())); until("being read") { run.statusHeld.get() == null }; settle(1_000); hold.countDown(); until("on its way") { posts() == 1 }
        val unknown = "It isn't known whether it was denied. Open the chat."
        shows(unknown); until("it did arrive") { home.answers.size == 1 }; shows(unknown); assertEquals(1, posts())
    }
    /** Another task's approval is up beside the question: that says nothing about the answer. */
    @Test fun anAnswerBesideAnotherTasksApprovalIsSaid() {
        away(); val sid = home.newSession("Disks").id; val (_, one) = running("first", sid); val (_, two) = running("second", sid); one.ask("a"); shows(build); two.ask("q"); shows(build, question)
        AnswerReceiver().onReceive(h.context, org.robolectric.Shadows.shadowOf(of(question).actions.first { it.title.toString() == "sda" }.actionIntent).savedIntent)
        shows(build, "Your answer was sent."); assertEquals(listOf("Deny", "Review"), of(build).labels())
    }
    /** The command itself is in the notice, and nowhere in what its button carries. */
    @Test fun theButtonDoesNotCarryTheCommand() {
        away(); running().second.ask("a"); shows(build); val i = denyButton(only())
        assertFalse("rm -rf" in i.dataString.orEmpty()); @Suppress("DEPRECATION") for (k in i.extras!!.keySet()) assertFalse(k, "rm -rf" in i.extras!!.get(k).toString())
    }
}
