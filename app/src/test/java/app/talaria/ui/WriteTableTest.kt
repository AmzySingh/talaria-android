package app.talaria.ui

import androidx.compose.ui.test.junit4.createComposeRule
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.chat.ComposeMode
import app.talaria.chat.Goes
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.RunTracker
import app.talaria.run.Timing
import app.talaria.ui.common.Toaster
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * #196, WRITE-2: every state a task can be in, times everything that can be chosen for the box. Where the words end up is what Send was drawn
 * to do ([ChatModel.Plan]), tapped as it is shown now and tapped as it was drawn before the task changed; and they are in one place only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class WriteTableTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private val h by lazy { UiHarness("Homelab" to local, timing = Timing(answerGapsMs = listOf(20), endedGapsMs = listOf(20), reconnectBackoffMs = listOf(20, 40), sendBackoffMs = listOf(20, 20), undoMs = 2_000)).also { x -> until { x.graph.agents.value.size == 1 } } }
    @After fun tearDown() { local.runRepliesHeld = false; local.close() }

    /** What the task has come to by the tap. The choice is made while it runs, or (*) before it is accepted. */
    private enum class State { Sending /* * */, Running, Approval, Stopping, FailedToGo /* * */, Restarted, Failed, FailedUnread, Stopped, Done, DoneUnread, EmptyUnread, Next, NextAsks }
    /** Nothing, "When it's done", "If it succeeds"; and with "first" waiting already, itself for "If it succeeds": nothing, and "Add to what's waiting". */
    private enum class Choice(val first: Boolean = false) { None, Later, IfOk, Beside(true), With(true) }

    /**
     * into: added to the task. after / ifok: waits behind it. joined: with "first", by its rule. next: waits behind the task that came after it.
     * new: a task of its own. kept: "Not sent: the task didn't succeed". box: nothing was sent.
     */
    private inner class Cell(val state: State, val choice: Choice, n: Int) {
        val s = local.newSession("c$n"); val words = "word$n"; val key = chatKey("agent-0", s.id)
        lateinit var m: ChatModel; lateinit var first: RunTracker
        /** How long the chat takes to be read: longer than the wait for Undo, if there is one. */
        var slowMs = 700L
        fun ui(f: () -> Unit) = compose.runOnUiThread(f)
        fun tasks() = h.graph.runs.trackers.value.filter { it.state.value.let { x -> (x.sessionId ?: x.plannedSessionId) == s.id } }
        fun runs() = local.runs.values.filter { it.sessionId == s.id }.sortedBy { it.id }
        fun now() = first.state.value
        fun wait(what: String, ms: Long = 10_000, cond: () -> Boolean) = try { until(ms, cond) } catch (e: Throwable) { throw AssertionError("$state $choice: $what; ${tasks().map { it.state.value.let { x -> listOf(x.userText, x.runId, x.phase, x.outcome, x.synced, x.queued) } }}", e) }

        fun prepare() {
            ui { m = ChatModel(h.graph, h.scope, Toaster(), "agent-0", SessionDto(s.id, model = s.model, started_at = s.startedAt)) }
            val before = state == State.Sending || state == State.FailedToGo; local.runRepliesHeld = before
            ui { m.draft = "go"; m.send() }; wait("sent") { runs().size == 1 && tasks().size == 1 && m.activeRun(h.graph.runs.trackers.value) != null }; first = tasks().single(); if (!before) wait("accepted") { now().runId != null }
            wait("the box is empty") { m.draft == "" }
            if (choice.first) { ui { m.draft = "first"; m.mode = ComposeMode.IfOk; m.send() }; wait("first waits") { now().queued == "first" && now().queuedIfOk && m.mode == ComposeMode.Steer } }
            ui { m.draft = words; when (choice) { Choice.Later -> m.mode = ComposeMode.Queue; Choice.IfOk, Choice.With -> m.mode = ComposeMode.IfOk; else -> Unit } }
        }
        fun ended(unread: Boolean) { wait("ended") { now().outcome != null }; if (unread) check(!now().synced) else wait("read") { now().synced && tasks().none { it === first } } }
        fun bring() {
            val run = runs().single()
            when (state) {
                State.Sending, State.Running -> Unit
                State.Approval -> { run.approval("a${s.id}", "sudo reboot", "Reboot."); wait("asks") { now().approval != null } }
                State.Stopping -> { local.ignoreStop = true; h.scope.launch { first.stop() }; wait("stopping") { now().stopping } }
                State.FailedToGo -> { local.reachable = false; local.dropAllConnections(); wait("failed to go", 20_000) { now().sendFailed }; local.reachable = true; local.runRepliesHeld = false }
                State.Restarted -> { run.status = "unknown"; run.streamGone = true; local.dropAllConnections(); wait("lost", 20_000) { now().lost } }
                State.Failed -> { run.finish("failed", error = "boom"); ended(false) }
                State.FailedUnread -> { local.messagesDelayMs = slowMs; run.finish("failed", error = "boom"); ended(true) }
                State.Stopped -> { local.messagesDelayMs = slowMs; run.finish("cancelled", output = "", usage = null, transcript = emptyList()); ended(true) }
                State.Done -> { run.finish(output = "Done."); ended(false) }
                State.DoneUnread -> { local.messagesDelayMs = slowMs; run.finish(output = "Done."); ended(true) }
                State.EmptyUnread -> { local.messagesDelayMs = slowMs; run.finish(output = "", usage = null, transcript = emptyList()); ended(true) }
                State.Next, State.NextAsks -> {
                    if (!choice.first) check(h.queue(first, "first"))
                    if (state == State.NextAsks) local.onRunStarted = { r -> r.approval("n${s.id}", "sudo reboot", "Reboot.") }
                    run.finish(output = "Done."); wait("the next one") { tasks().any { it !== first && it.state.value.runId != null && (state == State.Next || it.state.value.approval != null) } && m.activeRun(h.graph.runs.trackers.value) !== first }
                }
            }
        }
        /** Everything held back is let go of; what only waited for that has to have ended up somewhere. */
        fun release() { local.runRepliesHeld = false; local.messagesDelayMs = 0 }
        fun places(words: String = this.words): List<String> = buildList {
            if (words in local.steers) add("into")
            tasks().filter { words in it.state.value.queued.orEmpty() && it.state.value.outcome == null }.forEach { t -> val q = t.state.value; add(if (t !== first) "next" else if (q.queued != words) "joined" else if (q.queuedIfOk) "ifok" else "after") }
            runs().filter { words in it.input }.forEach { add(if (it.input == words) "new" else "joined") }
            if (words in runBlocking { h.rawStore.held(key) }.orEmpty()) add("kept")
            if (words in m.draft) add("box")
        }
        fun finish() { ui { m.close() }; local.ignoreStop = false; local.onRunStarted = {}; runs().filter { !it.terminal }.forEach { it.finish("cancelled", output = "", usage = null, transcript = emptyList()) } }
    }

    private fun spin(ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(5) } }
    private fun table(asDrawnBefore: Boolean, rows: Map<State, String>) {
        assertEquals("every state is in the table", State.entries.toSet(), rows.keys); val wrong = ArrayList<String>(); var n = 0
        for ((state, row) in rows) for ((choice, expected) in Choice.entries.zip(row.split(' ').filter { it.isNotBlank() }.also { check(it.size == Choice.entries.size) { "$state $row" } })) {
            if (expected == "-") continue // another state's by then
            val c = Cell(state, choice, ++n); c.prepare(); val before = c.m.plan(); c.bring(); val shown = c.m.plan()
            c.ui { c.m.send(if (asDrawnBefore) before else shown) }; spin(30); c.release()
            runCatching { until(4_000) { c.places() == listOf(expected) } }; spin(120)
            val places = c.places(); if (places != listOf(expected)) wrong += "$state $choice: $places, not $expected (shown ${shown.goes}, before ${before.goes})"
            if (!asDrawnBefore && c.m.agent != null) {
                val said = when (shown.goes) { Goes.Now -> listOf("into"); Goes.Done -> listOf("after"); Goes.IfOk -> listOf("ifok", "kept"); Goes.Waiting -> listOf("joined", "kept"); Goes.Message -> listOf("new", "next") }
                if (expected != "box" && expected !in said) wrong += "$state $choice: Send says ${shown.goes}, and the table $expected"
            }
            c.finish()
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** Send does what it says: tapped once it has been drawn for what the task has come to. */
    @Test fun tappedAsItIsShown() = table(asDrawnBefore = false, mapOf(
        //                      None  Later IfOk  Beside With
        State.Sending      to "after  after ifok  joined joined",
        State.Running      to "into   after ifok  into   joined",
        State.Approval     to "box    box   box   box    box",
        State.Stopping     to "after  after ifok  joined joined",
        State.FailedToGo   to "new    new   new   new    new",
        State.Restarted    to "new    new   kept  new    kept",
        State.Failed       to "new    new   new   new    new",
        State.FailedUnread to "new    new   new   new    new",
        State.Stopped      to "new    new   new   new    new",
        State.Done         to "new    new   new   -      -",
        State.DoneUnread   to "new    new   new   next   next",
        State.EmptyUnread  to "new    new   new   new    new",
        State.Next         to "into   into  into  into   into",
        State.NextAsks     to "box    box   box   box    box",
    ))

    /** A finger that was faster than the screen: what it was drawn to do holds, for the task it was drawn for. Never into another one, and never now if it was to wait for a success that didn't come. */
    @Test fun tappedAsItWasDrawnBefore() = table(asDrawnBefore = true, mapOf(
        //                      None  Later IfOk  Beside With
        State.Sending      to "after  after ifok  joined joined",
        State.Running      to "into   after ifok  into   joined",
        State.Approval     to "box    box   box   box    box",
        State.Stopping     to "after  after ifok  joined joined",
        State.FailedToGo   to "new    new   kept  kept   kept",
        State.Restarted    to "new    new   kept  new    kept",
        State.Failed       to "new    new   kept  new    kept",
        State.FailedUnread to "new    new   kept  new    kept",
        State.Stopped      to "new    new   kept  new    kept",
        State.Done         to "new    new   new   -      -",
        State.DoneUnread   to "new    new   new   next   joined",
        State.EmptyUnread  to "new    new   kept  new    kept",
        State.Next         to "next   next  next  next   next",
        State.NextAsks     to "box    box   box   box    box",
    ))

    /** #57: the same with Undo on: what the task has come to while the message waited changes nothing about what it was sent to do, and the row says so meanwhile. */
    @Test fun sentWithUndoTheTaskChangesDuringTheWait() {
        val rows = mapOf(
            //                      None  Later IfOk  Beside With
            State.Sending      to "after  after ifok  joined joined",
            State.Running      to "into   after ifok  into   joined",
            State.Approval     to "box    box   box   box    box",
            State.Stopping     to "after  after ifok  joined joined",
            State.FailedToGo   to "new    new   kept  kept   kept",
            State.Restarted    to "new    new   kept  new    kept",
            State.Failed       to "new    new   kept  new    kept",
            State.FailedUnread to "new    new   kept  new    kept",
            State.Stopped      to "new    new   kept  new    kept",
            State.Done         to "new    new   new   -      -",
            State.DoneUnread   to "new    new   new   next   joined",
            State.EmptyUnread  to "new    new   kept  new    kept",
            State.Next         to "next   next  next  next   next",
            State.NextAsks     to "box    box   box   box    box",
        )
        assertEquals(State.entries.toSet(), rows.keys); val wrong = ArrayList<String>(); var n = 300
        for ((state, row) in rows) for ((choice, expected) in Choice.entries.zip(row.split(' ').filter { it.isNotBlank() })) {
            if (expected == "-") continue
            val c = Cell(state, choice, ++n); c.slowMs = 3_500; c.prepare(); undo(true); c.ui { c.m.send() }; check(c.m.holding != null)
            c.bring(); val shown = c.m.plan(); val waits = c.m.holding != null; val runs = c.m.activeRun(h.graph.runs.trackers.value) != null; until { c.m.holding == null }; undo(false); spin(30); c.release()
            runCatching { until(5_000) { c.places() == listOf(expected) } }; spin(120); val places = c.places()
            if (places != listOf(expected) || !waits) wrong += "$state $choice: $places, not $expected (shown ${shown.goes}, waited $waits)"
            val said = when (expected) { "into" -> Goes.Now; "after", "next" -> Goes.Done; "ifok" -> Goes.IfOk; "joined" -> Goes.Waiting; else -> null }
            if (runs && said != null && shown.goes != said) wrong += "$state $choice: the row says ${shown.goes} during the wait, and it goes $expected"
            if (expected != "box" && c.m.mode != ComposeMode.Steer) wrong += "$state $choice: ${c.m.mode} is left for the next message"
            c.finish()
        }
        assertEquals("", wrong.joinToString("\n"))
    }
    private fun undo(on: Boolean) { h.write { updateAgent("agent-0") { it.copy(undoSend = on) } }; until { h.graph.agents.value.single().undoSend == on } }

    /** Sent from the box and from another screen of the chat at the same moment, whatever the task has come to: each once, and never two tasks at work in one chat. */
    @Test fun twoSendsFromDifferentPlaces() {
        val wrong = ArrayList<String>(); var n = 500
        for (state in State.entries) for (choice in listOf(Choice.None, Choice.Later, Choice.Beside, Choice.With)) {
            if (state == State.Approval || state == State.NextAsks || state == State.Done && choice.first) continue
            val c = Cell(state, choice, ++n); val again = "again$n"; c.prepare(); val before = c.m.plan()
            lateinit var other: ChatModel; c.ui { other = ChatModel(h.graph, h.scope, Toaster(), "agent-0", SessionDto(c.s.id, model = c.s.model, started_at = c.s.startedAt)) }; c.wait("the other screen") { other.activeRun(h.graph.runs.trackers.value) === c.first }
            c.bring(); c.ui { c.m.send(before); other.resend(again) }; spin(30); c.release()
            var most = 0; val end = System.currentTimeMillis() + 5_000
            fun atWork() = c.runs().filter { !it.terminal && !(it.input == "go" && state == State.FailedToGo) }.map { it.input } // that one the phone believes never went
            fun settled() = c.places().let { it.size == 1 && it != listOf("box") } && c.places(again).size == 1
            while (System.currentTimeMillis() < end && !settled()) { spin(10); most = maxOf(most, atWork().size) }; repeat(15) { spin(10); most = maxOf(most, atWork().size) }
            if (!settled()) wrong += "$state $choice: ${c.places()} and ${c.places(again)}"; if (most > 1) wrong += "$state $choice: $most at work: ${atWork()}"; c.ui { other.close() }; c.finish()
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** The next task asks something before this screen has taken it in: nothing goes past an approval, chosen or not, from the box or sent again. */
    @Test fun nothingGoesPastAnApprovalOfATaskTheScreenHasntSeen() {
        for ((i, choice) in listOf(Choice.None, Choice.Later).withIndex()) {
            val c = Cell(State.NextAsks, choice, 200 + i); c.prepare(); check(h.queue(c.first, "first")); local.onRunStarted = { r -> r.approval("n${c.s.id}", "sudo reboot", "Reboot.") }; val before = c.m.plan(); c.runs().single().finish(output = "Done.")
            val end = System.currentTimeMillis() + 10_000; while (c.tasks().none { it !== c.first && it.state.value.approval != null } && System.currentTimeMillis() < end) Thread.sleep(5) // the main thread does nothing meanwhile, the screen's part neither
            assertEquals("the screen hasn't seen it", null, c.m.activeRun(h.graph.runs.trackers.value)); c.ui { c.m.send(before); c.m.resend("again${c.words}") }; spin(500)
            assertEquals(listOf("box"), c.places()); assertEquals(0, local.steers.size); assertEquals(null, c.tasks().last().state.value.queued); c.finish()
        }
    }
    /** "Send again" and /retry: into the task that runs, else after it, else a task of their own; never by the rule of what waits behind one that is over. */
    @Test fun sentAgain() {
        val wrong = ArrayList<String>(); var n = 100
        for ((state, expected) in listOf(State.Running to "into", State.Stopping to "joined", State.Restarted to "new", State.FailedUnread to "new", State.Stopped to "new", State.DoneUnread to "next", State.Next to "into", State.NextAsks to "nowhere")) {
            val c = Cell(state, Choice.Beside, ++n); c.prepare(); c.ui { c.m.draft = "typed" }; c.bring(); c.ui { c.m.resend(c.words) }; spin(30); c.release()
            runCatching { until(4_000) { c.places() == listOf(expected) } }; spin(120); val places = c.places().ifEmpty { listOf("nowhere") }; if (places != listOf(expected) || c.m.draft != "typed") wrong += "$state: $places, not $expected; box ${c.m.draft}"; c.finish()
        }
        assertEquals("", wrong.joinToString("\n"))
    }
}
