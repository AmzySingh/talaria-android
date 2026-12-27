package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.chat.ComposeMode
import app.talaria.chat.Removed
import app.talaria.data.ActiveRun
import app.talaria.data.Drafts
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.history.ReplyQuote
import app.talaria.run.RunTracker
import app.talaria.run.Timing
import app.talaria.run.queue
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.ToastHost
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.IOException

/**
 * WRITE-9: words that wait (the queued chip) or wait for the owner (kept back, didn't reach the agent) can be had back for 8 s after they were
 * removed: in the message box, unsent. Only what storage has really let go of; never what was sent (docs/SENDING.md).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class RemovedUndoTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { gate.complete(Unit); local.close() }

    /** Storage that is full while [full], and whose writes, while [holds] says so, are answered only once [gate] opens: before they are done with [early], else after. */
    private inner class Store(val inner: DataStore<Preferences>) : DataStore<Preferences> by inner {
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val hold = holds()
            if (hold && early) { held++; gate.await() }
            if (full) throw IOException("No space left on device")
            return inner.updateData(transform).also { if (hold && !early) { held++; gate.await() } }
        }
    }
    @Volatile private var full = false
    @Volatile private var early = false
    @Volatile private var holds: () -> Boolean = { false }
    @Volatile private var held = 0
    @Volatile private var gate = CompletableDeferred<Unit>()
    private fun open() { holds = { false }; gate.complete(Unit) }

    private lateinit var h: UiHarness
    private lateinit var m: ChatModel
    private val toaster = Toaster()
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(400, 400), undoMs = 20_000)
    private fun harness(restartOf: UiHarness? = null) { h = UiHarness("Local" to local, restartOf = restartOf, timing = timing, wrap = ::Store); until { h.graph.agents.value.isNotEmpty() }; flushed() }
    private fun ui(f: () -> Unit) = compose.runOnUiThread(f)
    private fun settle(ms: Long = 500) = Quiet.pass(ms)
    private fun flushed() { var ok = false; until { if (!ok) h.scope.launch { ok = try { h.graph.drafts.flush() } catch (_: IOException) { false } }; ok } }
    private fun <T> apart(f: suspend () -> T): T { var out: Result<T>? = null; val t = Thread { out = runCatching { runBlocking { f() } } }.apply { start() }; val end = System.currentTimeMillis() + 15_000; while (t.isAlive && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(2) }; t.join(100); return (out ?: throw AssertionError("not done after 15 s")).getOrThrow() }
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }

    private fun trackers() = h.graph.runs.trackers.value
    private fun k(s: FakeHermes.Session) = chatKey("agent-0", s.id)
    private fun box(s: FakeHermes.Session) = h.graph.drafts[k(s)].text
    private fun stored(s: FakeHermes.Session) = apart { h.rawStore.drafts() }[k(s)]?.text.orEmpty()
    private fun posts() = local.requests.count { it.method == "POST" && it.path == "/v1/runs" }
    private fun model(s: FakeHermes.Session?, scope: CoroutineScope = h.scope) = ChatModel(h.graph, scope, toaster, "agent-0", s?.let { SessionDto(it.id) })
    /** The Undo on the toast. */
    private fun undo() = ui { toaster.pending!!.let { it.onAction!!(); toaster.dismiss(it.id) } }
    private fun said() = toaster.plain?.text

    /** A chat with a task at work and [words] behind it. */
    private fun waiting(vararg words: String, ifOk: Boolean = false): Pair<FakeHermes.Session, RunTracker> {
        harness(); val s = local.newSession("x"); m = model(s); ui { m.draft = "go"; m.send() }; until { trackers().singleOrNull()?.state?.value?.runId != null }
        val t = trackers().single()
        words.forEach { w -> var ok = false; h.scope.launch { ok = h.graph.runs.queue(t, w, ifOk) }; until { ok } }
        settle(); return s to t
    }
    /** A chat with nothing running, and words kept back and not delivered. */
    private fun cards(held: String? = "held", late: String? = "late"): FakeHermes.Session {
        harness(); val s = local.newSession("x")
        apart { h.rawStore.setUndelivered(k(s), late); held?.let { h.rawStore.removeRun("none", held = k(s) to it) } }
        m = model(s); until { m.heldBack == held && m.undelivered == late }; return s
    }
    private fun kill() { trackers().forEach { h.graph.runs.release(it) }; h.scope.cancel(); h.graph.runScope.cancel(); settle(60) }

    // ---- 1: the three, on screen

    private fun show(s: FakeHermes.Session) { compose.setContent { TalariaTheme { TalariaRoot(h.graph, toaster = toaster) } }; until { hasTag("row-${s.id}") }; idle(); compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }; idle() }
    private fun chat() = with(local) { newSession("Web server").also { it.addMessage(msg("user", "Hi")); it.addMessage(msg("assistant", "Hello")) } }
    private fun removedAndBack(s: FakeHermes.Session, words: String, runs: Int) {
        until { has("Removed") && hasTag("toastButton") }; idle()
        assertEquals("", box(s)); compose.onNodeWithTag("toastButton").performClick()
        until { box(s) == words }; idle(); compose.onNodeWithTag("composer").assertIsFocused()
        assertFalse("the words are there to see: nothing more is said", has("Back in the message box")); assertFalse(hasTag("toastAction"))
        settle(800); assertEquals("nothing was sent", runs, posts()); assertEquals(words, stored(s))
    }
    @Test fun theWaitingChipsCrossHasUndo() {
        harness(); val s = chat(); show(s); compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick(); until { trackers().singleOrNull()?.state?.value?.runId != null }
        val t = trackers().single(); var ok = false; h.scope.launch { ok = h.graph.runs.queue(t, "then this") }; until { ok && hasTag("queuedChip") }; idle()
        compose.onNodeWithContentDescription("Remove queued message").performClick(); until { !hasTag("queuedChip") }
        removedAndBack(s, "then this", 1)
        assertNull(t.state.value.queued); local.latestRun().finish(output = "Done."); until { trackers().all { it.state.value.outcome != null } }; settle(800)
        assertEquals("never back in the queue", 1, posts()); assertEquals("then this", box(s))
    }
    @Test fun dismissingAKeptBackMessageHasUndo() {
        harness(); val s = chat(); apart { h.rawStore.removeRun("none", held = k(s) to "only if") }; show(s); until { hasTag("heldCard") }; idle()
        compose.onNodeWithTag("heldDismiss").performClick(); removedAndBack(s, "only if", 0); assertNull(apart { h.rawStore.held(k(s)) })
    }
    @Test fun dismissingAnUndeliveredMessageHasUndo() {
        harness(); val s = chat(); apart { h.rawStore.setUndelivered(k(s), "too late") }; show(s); until { hasTag("undeliveredChip") }; idle()
        compose.onNodeWithText("Dismiss").performClick(); removedAndBack(s, "too late", 0); assertNull(apart { h.rawStore.undelivered(k(s)) })
    }
    /** "May have been added": those words may be with the agent. */
    @Test fun whatMayHaveArrivedHasNone() {
        harness(); val s = local.newSession("x"); m = model(s); val one = app.talaria.data.Addition("1", "perhaps", "l", "go", 1)
        h.graph.drafts.update(k(s)) { it.copy(additions = listOf(one)) }; flushed()
        ui { m.dismissAddition(one) }; until { m.maybeAdded().isEmpty() }; settle(); assertNull(toaster.pending); assertEquals("", box(s))
    }

    // ---- 2: one toast

    @Test fun aSecondOneJoinsAndUndoBringsBothInOrder() {
        val s = cards(); ui { m.dismissUndelivered() }; until { toaster.pending?.text == "Removed" }
        ui { m.dismissHeld() }; until { toaster.pending?.text == "2 messages removed" }; assertEquals("Undo", toaster.pending?.action)
        undo(); until { box(s) == "late\n\nheld" }; settle(); assertEquals("late\n\nheld", stored(s)); assertEquals(0, posts())
    }
    /** The first tapped can be the last that storage has done with. */
    @Test fun theOrderIsThatOfTheTaps() {
        val a = Removed("a") { "" }; val b = Removed("b") { "" }; var got = emptyList<String>()
        toaster.removed(listOf(b)) { }; toaster.removed(listOf(a)) { all -> got = all.map { it.words } }; toaster.pending!!.onAction!!(); assertEquals(listOf("a", "b"), got)
    }
    @Test fun archivedChatsAndRemovedWordsAreNeverCountedTogether() {
        toaster.removed(listOf(Removed("a") { "" })) { }; toaster.archived { }; assertEquals("Chat archived", toaster.pending?.text)
        toaster.removed(listOf(Removed("b") { "" })) { }; assertEquals("Removed", toaster.pending?.text)
    }
    @Test fun itStays8Seconds() {
        var locked by mutableStateOf(true)
        compose.setContent { TalariaTheme { CompositionLocalProvider(LocalLocked provides locked) { ToastHost(toaster) } } }
        ui { toaster.removed(listOf(Removed("a") { "" })) { } }; compose.waitForIdle(); compose.mainClock.advanceTimeBy(20_000); compose.waitForIdle(); assertFalse("not over the lock screen", hasTag("toastAction"))
        ui { locked = false }; compose.waitForIdle(); compose.mainClock.advanceTimeBy(7_000); compose.waitForIdle(); assertTrue("it waited", hasTag("toastAction"))
        compose.mainClock.advanceTimeBy(2_000); compose.waitForIdle(); assertNull(toaster.pending)
    }

    // ---- 3: where they go

    @Test fun afterWhatIsInTheBox() { val s = cards(late = null); ui { m.draft = "typed" }; ui { m.dismissHeld() }; until { toaster.pending != null }; undo(); until { box(s) == "typed\n\nheld" } }
    @Test fun neverIntoAnAnswer() {
        val (s, t) = waiting("then"); local.latestRun().clarify("q1", "Which disk?", listOf("sda")); until { m.answering?.id == "q1" }
        ui { m.setAnswer(t.state.value.prompts.single(), "my answer") }; ui { m.removeQueued(t, "then") }; until { toaster.pending != null }; undo()
        until { box(s) == "then" }; assertEquals("my answer", m.answerText(t.state.value.prompts.single())); assertEquals("q1", m.answering?.id)
        until { said() == "Back in the message box. It won't be sent by itself." }
    }
    /** The same on screen: the box shows the answer, so it is said where the words went. */
    @Test fun whileAnAnswerIsTypedItSaysWhereTheyWent() {
        harness(); val s = chat(); show(s); compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick(); until { trackers().singleOrNull()?.state?.value?.runId != null }
        val t = trackers().single(); var ok = false; h.scope.launch { ok = h.graph.runs.queue(t, "then this") }; until { ok && hasTag("queuedChip") }
        local.latestRun().clarify("q1", "Which disk?", emptyList()); until { has("Which disk?") }; idle(); compose.onNodeWithTag("composer").performTextInput("my answer"); idle(); assertEquals("", box(s))
        compose.onNodeWithContentDescription("Remove queued message").performClick(); until { hasTag("toastButton") }; idle(); compose.onNodeWithTag("toastButton").performClick()
        until { box(s) == "then this" }; until { has("Back in the message box") }; idle(); compose.onNodeWithTag("composer").assertTextContains("my answer"); assertEquals(1, posts())
    }

    // ---- 4: only what was really removed

    @Test fun removedJustBeforeTheTaskEndedItIsNotSent() {
        val (s, t) = waiting("then"); holds = { true }; ui { m.removeQueued(t, "then") }; until { held > 0 }
        local.latestRun().finish(output = "Done."); settle(800); assertNull("not said before it is saved", toaster.pending); assertEquals(1, posts())
        open(); until { toaster.pending?.text == "Removed" }; until { t.state.value.outcome != null }; settle(800); assertEquals(1, posts())
        undo(); until { box(s) == "then" }; settle(800); assertEquals(1, posts())
    }
    @Test fun theTaskHadThemFirst() {
        val (s, t) = waiting("then"); holds = { h.graph.runs.handedOn(t) }; local.latestRun().finish(output = "Done."); until { held > 0 }
        ui { m.removeQueued(t, "then") }; settle(); assertNull(said()); open(); until { said() == "It had already been sent." }
        assertNull("no Undo for what was sent", toaster.pending); until { posts() == 2 }; settle(800); assertEquals("then", local.latestRun().input); assertEquals(2, posts()); assertEquals("", box(s))
    }
    @Test fun theTaskHadThemFirstAndDidNotSucceed() {
        val (s, t) = waiting("then", ifOk = true); holds = { h.graph.runs.handedOn(t) }; local.latestRun().finish(status = "failed", error = "no"); until { held > 0 }
        ui { m.removeQueued(t, "then") }; settle(); open(); until { said() == "Not sent, kept below: the task didn't succeed." }
        assertNull(toaster.pending); assertEquals("then", apart { h.rawStore.held(k(s)) }); assertEquals(1, posts())
    }
    @Test fun onlyWhatTheChipShowed() {
        val (s, t) = waiting("A", "B"); ui { m.removeQueued(t, "A") }; until { toaster.pending != null && t.state.value.queued == "B" }
        undo(); until { box(s) == "A" }; local.latestRun().finish(output = "Done."); until { posts() == 2 }; assertEquals("B", local.latestRun().input); assertEquals("A", box(s))
    }
    /** Its × and then "Put back" on the message that wasn't sent: what was removed doesn't come along, it is behind Undo. */
    @Test fun removedJustBeforeTheMessageWasPutBack() {
        harness(); val s = local.newSession("x"); apart { h.rawStore.putRun(ActiveRun(null, s.id, "agent-0", userText = "first", localId = "l", idempotencyKey = "k", address = local.baseUrl, failed = true, queued = "then")) }
        kill(); harness(restartOf = h); until { trackers().singleOrNull()?.state?.value?.queued == "then" }; val t = trackers().single(); m = model(s); settle()
        early = true; holds = { true }; ui { m.removeQueued(t, "then") }; until { held > 0 }; ui { m.takeBack(t) }; open()
        until { box(s) == "first" && toaster.pending != null }; settle(); assertEquals("first", box(s)); undo(); until { box(s) == "first\n\nthen" }; assertEquals(0, posts())
    }
    @Test fun aSecondTapOnTheCrossRemovesNothingMore() {
        val (s, t) = waiting("then"); ui { m.removeQueued(t, "then"); m.removeQueued(t, "then") }; until { toaster.pending != null }; settle()
        assertEquals("Removed", toaster.pending?.text); assertNull(said()); undo(); until { box(s) == "then" }; settle(); assertEquals("then", box(s)); ui { toaster.dismiss(toaster.plain!!.id) }
        local.latestRun().finish(output = "Done."); until { t.state.value.outcome != null }; settle(); ui { m.removeQueued(t, "then") }; settle(); assertNull("it was removed, not sent", said()); assertNull(toaster.pending)
    }
    @Test fun anotherScreenHadSentOrMovedThem() {
        val s = cards(); val b = model(s); until { b.heldBack != null && b.undelivered != null }
        ui { b.editHeld { } }; until { box(s) == "held" }; ui { m.dismissHeld() }; settle(); assertNull(toaster.pending); assertNull(m.heldBack)
        ui { b.sendUndelivered() }; until { posts() == 1 }; ui { m.dismissUndelivered() }; settle(); assertNull(toaster.pending); assertNull(m.undelivered); assertEquals("held", box(s))
    }
    @Test fun moreWasKeptBackSince() {
        val s = cards(late = null); apart { h.rawStore.removeRun("none", held = k(s) to "more") }
        ui { m.dismissHeld() }; until { m.heldBack == "held\n\nmore" }; assertNull(toaster.pending); assertEquals("held\n\nmore", apart { h.rawStore.held(k(s)) })
    }
    /** Another one that didn't reach the agent, after Dismiss: it stays as it is, and Undo brings back only what was removed. */
    @Test fun anotherArrivesBetweenDismissAndUndo() {
        val s = cards(held = null); ui { m.dismissUndelivered() }; until { toaster.pending != null }; settle(); apart { h.rawStore.removeRun("none", undelivered = k(s) to "another") }
        undo(); until { box(s) == "late" }; settle(); assertEquals("late", stored(s)); assertEquals("another", apart { h.rawStore.undelivered(k(s)) }); assertEquals(0, posts())
        val b = model(s); until { b.undelivered == "another" }
    }
    /** It came just before Dismiss, and the card didn't show it yet: nothing is removed unseen, and the card shows what there is now. */
    @Test fun anotherArrivedJustBeforeDismiss() {
        val s = cards(held = null); apart { h.rawStore.removeRun("none", undelivered = k(s) to "another") }; val now = apart { h.rawStore.undelivered(k(s)) }!!; assertTrue(now.endsWith("another"))
        ui { m.dismissUndelivered() }; until { m.undelivered == now }; settle(); assertNull(toaster.pending); assertEquals(now, apart { h.rawStore.undelivered(k(s)) }); assertEquals("", box(s))
    }
    @Test fun onAFullPhoneNothingIsRemoved() {
        val s = cards(); full = true
        ui { m.dismissHeld() }; until { said() == "Couldn't save. Try again." }; until { m.heldBack == "held" }; ui { toaster.plain!!.let { toaster.dismiss(it.id) } }
        ui { m.dismissUndelivered() }; until { said() == "Couldn't save. Try again." }; until { m.undelivered == "late" }; assertNull(toaster.pending); full = false; assertEquals("", box(s))
    }
    @Test fun theChipOnAFullPhoneHasNoUndo() { val (_, t) = waiting("then"); full = true; ui { m.removeQueued(t, "then") }; until { said() == "Couldn't save. Try again." }; assertNull(toaster.pending); assertEquals("then", t.state.value.queued); full = false }
    @Test fun undoOnAFullPhoneCanBeTappedAgain() {
        val s = cards(); ui { m.dismissHeld() }; until { toaster.pending != null }; ui { m.dismissUndelivered() }; until { toaster.pending?.removed?.size == 2 }
        full = true; undo(); until { said() == "Couldn't save. Try again." }; assertEquals("", box(s)); assertEquals("2 messages removed", toaster.pending?.text)
        full = false; undo(); until { box(s) == "held\n\nlate" }; settle(); assertEquals("held\n\nlate", stored(s))
    }
    /** What is typed while the write that then fails is under way stays, and the words aren't in the box as well as behind Undo. */
    @Test fun typedWhileUndoCouldNotBeSaved() {
        val s = cards(late = null); ui { m.draft = "a" }; flushed(); ui { m.dismissHeld() }; until { toaster.pending != null }; settle()
        early = true; holds = { true }; undo(); until { box(s) == "a\n\nheld" && held > 0 }; ui { m.draft = "a\n\nheld b" }; full = true; open()
        until { toaster.pending != null }; assertEquals("a b", box(s)); full = false; undo(); until { box(s) == "a b\n\nheld" }
    }

    // ---- 5: a message on its way

    @Test fun aSendThatWaitsIsTakenBackFirst() {
        h = UiHarness("Local" to local, timing = timing, wrap = ::Store); h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }; until { h.graph.agents.value.singleOrNull()?.undoSend == true }; flushed()
        val s = local.newSession("x"); apart { h.rawStore.setUndelivered(k(s), "late") }; m = model(s); until { m.undelivered != null }
        ui { m.dismissUndelivered() }; until { toaster.pending != null }; ui { m.draft = "next"; m.send() }; assertNotNull(m.holding)
        undo(); until { box(s) == "next\n\nlate" }; assertNull("taken back", m.holding); settle(); assertEquals(0, posts()); assertEquals("nothing about a box that changed", "Back in the message box. It won't be sent by itself.", said())
    }
    /** The message is being saved: it goes as it was, and the words come after it, in the emptied box. */
    @Test fun oneThatIsBeingPlacedIsWaitedFor() {
        val s = cards(held = null); ui { m.dismissUndelivered() }; until { toaster.pending != null }; settle(); ui { m.draft = "next" }; flushed(); settle()
        holds = { true }; ui { m.send() }; undo(); settle(); assertEquals(0, posts()); open()
        until { posts() == 1 && box(s) == "late" }; settle(); assertEquals("next", local.latestRun().input); assertEquals(1, posts()); assertEquals("late", stored(s))
    }
    /** It waits for its turn behind another send, with its words still in the box: nothing is added to them, and Undo stays. */
    @Test fun notPlacedInTimeUndoStays() {
        val s = cards(held = null); ui { m.dismissUndelivered() }; until { toaster.pending != null }; settle(); assertTrue(h.graph.starting.tryLock())
        ui { m.draft = "next"; m.send() }; assertTrue(m.placing); undo(); until { said() == "Couldn't save. Try again." }
        assertEquals("next", box(s)); assertEquals("Removed", toaster.pending?.text); h.graph.starting.unlock(); until { posts() == 1 }; assertEquals("next", local.latestRun().input)
        undo(); until { box(s) == "late" }; settle(); assertEquals(1, posts())
    }
    /** The same for words on their way behind a task. */
    @Test fun oneThatIsBeingQueuedIsWaitedFor() {
        val (s, t) = waiting(); apart { h.rawStore.setUndelivered(k(s), "late") }; val b = model(s); until { b.undelivered != null }; ui { b.dismissUndelivered() }; until { toaster.pending != null }; settle()
        ui { m.mode = ComposeMode.Queue; m.draft = "then" }; flushed(); settle()
        early = true; holds = { true }; h.scope.launch { try { t.save() } catch (_: IOException) { } }; until { held > 0 } // the task's own save has its lock
        ui { m.send() }; undo(); settle(); assertEquals("then", box(s)); open(); until { t.state.value.queued == "then" }; until { box(s) == "late" }; assertNull(toaster.notice)
    }

    // ---- 6: by the chat, not the screen

    @Test fun afterLeavingTheChat() {
        harness(); val s = local.newSession("x"); apart { h.rawStore.setUndelivered(k(s), "late") }; val screen = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        m = model(s, screen); until { m.undelivered != null }; ui { m.dismissUndelivered(); m.close(); screen.cancel() }; until { toaster.pending != null }
        undo(); until { box(s) == "late" }; until { said() == "Back in the message box. It won't be sent by itself." }; settle(); assertEquals("late", stored(s)); assertEquals(0, posts())
    }
    private fun newChat(leave: Boolean) {
        harness(); val screen = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate); m = model(null, screen)
        local.reachable = false; ui { m.draft = "go"; m.send() }; until { trackers().size == 1 }; val t = trackers().single()
        var ok = false; h.scope.launch { ok = h.graph.runs.queue(t, "then") }; until { ok }; assertNull(t.state.value.sessionId)
        ui { m.removeQueued(t, "then") }; until { toaster.pending != null }
        if (leave) ui { m.close(); screen.cancel() }
        local.reachable = true; until(20_000) { t.state.value.sendFailed || t.state.value.sessionId != null }
        if (t.state.value.sendFailed) { h.graph.runs.retry(t); until(20_000) { t.state.value.sessionId != null } }
        settle(); undo(); val key = chatKey("agent-0", t.state.value.sessionId!!); until { h.graph.drafts[key].text == "then" }; settle()
        assertEquals("", h.graph.drafts[Drafts.newChat("agent-0")].text); assertEquals(1, local.runs.size); screen.cancel()
    }
    @Test fun aNewChatThatGotItsIdMeanwhile() = newChat(leave = false)
    @Test fun aNewChatThatWasLeftAndGotItsId() = newChat(leave = true)
    @Test fun aDeletedChatGetsNothing() {
        val s = cards(late = null); ui { m.dismissHeld() }; until { toaster.pending != null }; settle(); ui { h.graph.drafts.forgetChat(k(s)) }; undo(); settle(800)
        assertEquals("", box(s)); assertEquals("", stored(s)); assertNull(said()); assertNull(toaster.pending)
    }
    @Test fun aRemovedAgentGetsNothing() {
        cards(late = null); ui { m.dismissHeld() }; until { toaster.pending != null }; settle(); var gone = false; h.scope.launch { gone = h.graph.removeAgent("agent-0") }; until { gone }; undo(); settle(800)
        assertEquals(emptyMap<String, Any>(), apart { h.rawStore.drafts() }); assertNull(said()); assertNull(toaster.pending)
    }
    @Test fun aDoubleTapOnUndoIsOne() {
        val s = cards(late = null); ui { m.dismissHeld() }; until { toaster.pending != null }; val tap = toaster.pending!!.onAction!!
        ui { tap(); tap() }; until { box(s) == "held" }; ui { tap() }; settle(800); assertEquals("held", box(s))
    }

    // ---- 7, and the app killed between

    @Test fun aQuoteComesBackAsTakeBackGivesIt() {
        val words = ReplyQuote.withQuote("why?", "the disk is full"); val (s, t) = waiting(words); ui { m.draft = "typed" }
        ui { m.removeQueued(t, words) }; until { toaster.pending != null }; undo(); val want = Drafts.joined("typed", words); until { box(s) == want }; assertEquals("the quote stays at the start", "the disk is full" to "typed\n\nwhy?", ReplyQuote.split(want))
    }
    @Test fun killedAfterTheCrossNothingIsSent() {
        val (s, t) = waiting("then"); ui { m.removeQueued(t, "then") }; until { toaster.pending != null }; kill(); harness(restartOf = h); until { trackers().size == 1 }; settle()
        assertNull(trackers().single().state.value.queued); local.latestRun().finish(output = "Done."); until { trackers().all { it.state.value.outcome != null } }; settle(800); assertEquals(1, posts()); assertEquals("", box(s))
    }
    @Test fun killedAfterUndoTheyAreInTheBoxAndNowhereElse() {
        val (s, t) = waiting("then"); ui { m.removeQueued(t, "then") }; until { toaster.pending != null }; undo(); until { stored(s) == "then" }; kill(); harness(restartOf = h); until { trackers().size == 1 && box(s) == "then" }
        assertNull(trackers().single().state.value.queued); local.latestRun().finish(output = "Done."); until { trackers().all { it.state.value.outcome != null } }; settle(800); assertEquals(1, posts()); assertEquals("then", box(s))
    }
}
