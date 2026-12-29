package app.talaria.ui

import androidx.compose.ui.test.*
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.data.Drafts
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.queue
import app.talaria.run.send
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.shadows.ShadowLooper

/** Adding words to a running task (docs/SENDING.md): posted at most once, never a new message by itself, and what is told when it is not sure. */
class AddToRunningTaskTest : UiTest() {
    private val other = FakeHermes()
    private var now = 1_000L
    private var start = "1"
    private fun boot() = start to now
    private fun settle(ms: Long = 400) { Quiet.pass(ms) }
    private class Full(val inner: DataStore<Preferences>, val full: AtomicBoolean) : DataStore<Preferences> { override val data = inner.data; override suspend fun updateData(transform: suspend (Preferences) -> Preferences) = if (full.get()) throw IOException("No space left on device") else inner.updateData(transform) }
    private val full = AtomicBoolean()
    private fun harness(vararg agents: Pair<String, FakeHermes> = arrayOf("Homelab" to local)) { h = UiHarness(*agents, timing = timing, boot = ::boot, wrap = { Full(it, full) }); until { h.graph.agents.value.size == agents.size }; flushed() }
    private fun again() { h = UiHarness("Homelab" to local, restartOf = h, timing = timing, boot = ::boot, wrap = { Full(it, full) }); until { h.graph.agents.value.isNotEmpty() }; flushed() }

    /** Never blocks the main thread: a write of the app's may be waiting for it. */
    private fun flushed() { var ok = false; until { if (!ok) h.scope.launch { ok = try { h.graph.drafts.flush() } catch (_: IOException) { false } }; ok } }
    private fun <T> apart(f: suspend () -> T): T { var out: Result<T>? = null; val t = Thread { out = runCatching { runBlocking { f() } } }.apply { start() }; val end = System.currentTimeMillis() + 15_000; while (t.isAlive && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(2) }; t.join(100); return (out ?: throw AssertionError("not done after 15 s")).getOrThrow() }
    private fun agent() = h.graph.agents.value[0]
    private fun trackers() = h.graph.runs.trackers.value
    private fun posts(f: FakeHermes = local) = f.requests.count { it.method == "POST" && it.path == "/v1/runs" }
    private fun model(s: FakeHermes.Session?, t: Toaster = Toaster()) = ChatModel(h.graph, h.scope, t, "agent-0", s?.let { SessionDto(it.id) })
    private fun kill() { trackers().forEach { h.graph.runs.release(it) }; h.scope.cancel(); h.graph.runScope.cancel(); settle(60) }
    private fun show(s: FakeHermes.Session) { compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { hasTag("row-${s.id}") }; idle(); compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }; idle() }
    private fun chat() = with(local) { newSession("Web server").also { it.addMessage(msg("user", "Hi")); it.addMessage(msg("assistant", "Hello")) } }
    private fun writing() = Drafts::class.java.getDeclaredField("writing").apply { isAccessible = true }.get(h.graph.drafts) as kotlinx.coroutines.sync.Mutex
    private fun held(f: () -> Unit) { flushed(); settle(350); until { writing().tryLock() }; compose.runOnUiThread(f); settle(150); writing().unlock(); settle(900) }
    private fun k(s: FakeHermes.Session) = chatKey("agent-0", s.id)
    private class SlowReads(val inner: DataStore<Preferences>) : DataStore<Preferences> { @Volatile var ms = 0L; override val data = kotlinx.coroutines.flow.flow { inner.data.collect { if (ms > 0) kotlinx.coroutines.delay(ms); emit(it) } }; override suspend fun updateData(transform: suspend (Preferences) -> Preferences) = inner.updateData(transform) }

    override val timing = QUICK.copy(sendBackoffMs = listOf(400, 400))

    // ---- adding to a running task: no key, so posted at most once ----
    private lateinit var m: ChatModel
    private lateinit var toaster: Toaster
    private fun k(s: FakeHermes.Session) = chatKey("agent-0", s.id)
    private fun said() = toaster.plain?.text ?: toaster.notice ?: ""
    private fun steerPosts() = local.requests.count { it.path.endsWith("/steer") }
    private fun running(s: FakeHermes.Session = local.newSession("x")): FakeHermes.Session { harness(); toaster = Toaster(); m = model(s, toaster); compose.runOnUiThread { m.draft = "go"; m.send() }; until { trackers().singleOrNull()?.state?.value?.runId != null }; return s }
    private fun add(words: String = "and this") { compose.runOnUiThread { m.draft = words; m.send() } }
    private fun maybe(s: FakeHermes.Session) = h.graph.drafts.maybeAdded(k(s)).map { it.words }
    @Test fun added() { val s = running(); add(); until { said() == "Added to the current task" }; settle(); assertEquals(1, steerPosts()); assertEquals(emptyList<String>(), maybe(s)); assertEquals("", h.graph.drafts[k(s)].text); assertEquals(emptyList<Any>(), apart { h.rawStore.drafts() }[k(s)]?.additions.orEmpty()) }
    /** 1.9.3: Hermes cuts an addition over 65,536 characters (as Python counts them: an emoji is one) and answers as if it took it all. */
    @Test fun tooLongToAddStaysInTheBox() {
        val s = running()
        val most = "😀" + "a".repeat(65_535) // 65,536 for Hermes, 65,537 for Kotlin's length
        add(most); until { said() == "Added to the current task" }; assertEquals(listOf(most), local.steers.toList())
        val over = "😀".repeat(65_537)
        add(over); until { "Too long" in said() }; settle()
        assertEquals("not added", 1, steerPosts()); assertEquals(over, m.draft); assertEquals(app.talaria.chat.ComposeMode.Queue, m.mode)
        compose.runOnUiThread { m.send() }; until { trackers().single().state.value.queued == over }; assertEquals("", h.graph.drafts[k(s)].text)
    }
    /** Review: "Send again" while a task runs, too long to add: it goes after the task; the box and its toggle aren't touched. */
    @Test fun tooLongToAddFromSendAgainGoesAfterIt() {
        val s = running(); val over = "a".repeat(65_537)
        compose.runOnUiThread { m.draft = "typing"; m.resend(over) }; until { trackers().single().state.value.queued == over }
        settle(); assertEquals(0, steerPosts()); assertEquals("typing", m.draft); assertEquals(app.talaria.chat.ComposeMode.Steer, m.mode); assertFalse(said(), "Tap Send" in said()); assertEquals("typing", h.graph.drafts[k(s)].text)
    }
    @Test fun theAnswerIsLost() { val s = running(); local.dropSteerAfterAccept.set(1); add(); until { maybe(s) == listOf("and this") }; settle(900); assertEquals("once, never again", 1, steerPosts()); assertFalse("Not" in said()); assertEquals("", h.graph.drafts[k(s)].text); local.latestRun().waiting.clear(); local.latestRun().finish(output = "Done."); until(15_000) { trackers().isEmpty() || trackers().single().state.value.synced }; settle(); assertEquals("nor at the end of the task", listOf("and this"), maybe(s)); assertEquals("", h.graph.drafts[k(s)].text); assertEquals(1, local.runs.size) }
    /** Something in between answers: the addition may have been added, it is told once and never posted again. */
    @Test fun anAdditionAnsweredBySomethingInBetweenMayHaveBeenAdded() {
        for (status in listOf(408, 400, 409, 502, 500)) {
            val before = steerPosts(); val s = running(); local.steerAfterAccept.set(status); add(); until { maybe(s) == listOf("and this") }; settle()
            assertEquals("$status", 1, steerPosts() - before); assertEquals("", h.graph.drafts[k(s)].text); assertEquals(null, trackers().single().state.value.queued)
            kill(); local.steerAfterAccept.set(null)
        }
    }
    @Test fun refusedForCertainTheWordsAreBack() { val s = running(); local.latestRun().steerOpen = false; add(); until { h.graph.drafts[k(s)].text == "and this" }; settle(); assertEquals(1, steerPosts()); assertEquals(emptyList<String>(), maybe(s)); assertTrue(said(), "Not added" in said()); assertEquals(0, local.steers.size) }
    @Test fun noConnectionAtAllTheWordsAreBack() { val s = running(); local.close(); settle(200); add(); until { h.graph.drafts[k(s)].text == "and this" }; assertEquals(emptyList<String>(), maybe(s)) }
    @Test fun storageFullNothingIsPosted() { val s = running(); full.set(true); add(); settle(600); assertEquals(0, steerPosts()); assertEquals("and this", h.graph.drafts[k(s)].text); assertEquals(emptyList<String>(), maybe(s)); full.set(false) }
    @Test fun itIsSavedBeforeItIsPosted() { val s = running(); local.steerDelayMs = 600; add(); until { steerPosts() == 1 }; assertEquals(listOf("and this"), apart { h.rawStore.drafts() }[k(s)]!!.additions.map { it.words }); assertEquals("not told while it is on its way", emptyList<String>(), maybe(s)); assertEquals("", apart { h.rawStore.drafts() }[k(s)]!!.text) }
    @Test fun killedWhileItIsPostedItMayHaveBeenAdded() { val s = running(); local.steerDelayMs = 500; add(); until { steerPosts() == 1 }; kill(); again(); until { maybe(s) == listOf("and this") }; settle(900); assertEquals("never posted again", 1, steerPosts()); assertEquals("", h.graph.drafts[k(s)].text); again(); until { maybe(s) == listOf("and this") } }
    @Test fun killedBeforeItIsPostedItIsStillOnlyMaybe() { val s = running(); apart { h.rawStore.setDrafts(mapOf(k(s) to app.talaria.data.ChatDraft("", additions = listOf(app.talaria.data.Addition("1", "half way", "l", "go", 1))))) }; kill(); again(); until { maybe(s) == listOf("half way") }; settle(); assertEquals(0, steerPosts()) }
    @Test fun twoInARowAreTwo() { val s = running(); local.steerDelayMs = 200; add("one"); settle(60); add("two"); until { steerPosts() == 2 && maybe(s).isEmpty() && local.steers.size == 2 }; assertEquals(setOf("one", "two"), local.steers.toSet()) }
    @Test fun theSameWordsTwiceAreTold() { val s = running(); local.dropSteerAfterAccept.set(2); add("same"); until { maybe(s).size == 1 }; add("same"); until { maybe(s).size == 2 }; local.latestRun().pendingSteer = "same"; local.latestRun().finish(output = "Done."); until(15_000) { m.undelivered == "same" }; settle(); assertEquals("ambiguous: both stay", 2, maybe(s).size) }
    /** RUN-3: the notice is the chat's own record, written with the task's end; screens only read it. Dismissed, it stays so, whatever screen merges that task later. */
    @Test fun aDismissedNoticeStaysDismissed() {
        val s = running(); local.messagesFail = true; local.latestRun().pendingSteer = "and this"; local.latestRun().finish(output = "Done.") // no history: every screen keeps the task
        until(15_000) { m.undelivered == "and this" }
        compose.runOnUiThread { m.dismissUndelivered() }; until { apart { h.rawStore.undelivered(k(s)) } == null }
        val again = model(s); settle(1500) // another screen of the chat takes the same task and merges it
        assertEquals(null, again.undelivered); assertEquals(null, apart { h.rawStore.undelivered(k(s)) })
    }
    /** They couldn't be saved with the task's end (a full phone): not shown, as nothing could hold them. The task's record stays, and the next start brings them back, once. */
    @Test fun undeliveredWordsThatCouldntBeSavedComeBackAtTheNextStart() {
        val s = running(); full.set(true); local.latestRun().pendingSteer = "and this"; local.latestRun().finish(output = "Done.")
        until(15_000) { trackers().all { it.state.value.synced } }; settle(600)
        assertEquals(null, m.undelivered)
        full.set(false); kill(); again(); m = model(s); until(15_000) { m.undelivered == "and this" }
        compose.runOnUiThread { m.sendUndelivered(); m.sendUndelivered() }; until { posts() == 2 }; settle(900)
        assertEquals(2, posts()); assertEquals("and this", local.latestRun().input); assertEquals(null, apart { h.rawStore.undelivered(k(s)) })
    }
    private class SlowReads(val inner: DataStore<Preferences>) : DataStore<Preferences> { @Volatile var ms = 0L; override val data = kotlinx.coroutines.flow.flow { inner.data.collect { if (ms > 0) kotlinx.coroutines.delay(ms); emit(it) } }; override suspend fun updateData(transform: suspend (Preferences) -> Preferences) = inner.updateData(transform) }
    /** A chat whose first task gave "and this" back, with a second one at work. */
    private fun secondTask(): FakeHermes.Session {
        h = UiHarness("Homelab" to local, timing = timing, boot = ::boot, wrap = { SlowReads(it).also { x -> reads = x } }); until { h.graph.agents.value.isNotEmpty() }; flushed()
        val s = local.newSession("x"); local.messagesFail = true; m = model(s)
        compose.runOnUiThread { m.draft = "go"; m.send() }; until { trackers().singleOrNull()?.state?.value?.runId != null }
        local.latestRun().pendingSteer = "and this"; local.latestRun().finish(output = "Done."); until(15_000) { m.undelivered == "and this" }
        compose.runOnUiThread { m.draft = "again"; m.send() }; until { local.runs.size == 2 && trackers().any { it.state.value.outcome == null && it.state.value.runId != null } }
        return s
    }
    private var reads: SlowReads? = null
    /** A read of the notice that is still on its way when the owner dismisses it doesn't put it back on screen. */
    @Test fun aReadOnItsWayDoesntBringBackADismissedNotice() {
        val s = secondTask(); val t = trackers().single { it.state.value.outcome == null }; var ok = false; h.scope.launch { ok = h.graph.runs.queue(t, "then this", true) }; until { ok }
        // What was queued "if it succeeds" goes out: the notice is read again, slowly, and meanwhile the owner dismisses it.
        reads!!.ms = 1500; local.latestRun().finish(output = "Done."); until { local.runs.size == 3 }; settle(200)
        compose.runOnUiThread { m.dismissUndelivered() }; assertEquals(null, m.undelivered); val end = System.currentTimeMillis() + 2500; while (System.currentTimeMillis() < end) { settle(50); assertEquals(null, m.undelivered) }
        reads!!.ms = 0; assertEquals(null, apart { h.rawStore.undelivered(k(s)) })
    }
    /** The second task gives the same words back, and the card doesn't show it yet as the owner dismisses it: nothing goes unseen, and the card says both. */
    @Test fun theSameWordsAgainAreNotDismissedUnseen() {
        val s = secondTask(); reads!!.ms = 1500; local.latestRun().pendingSteer = "and this"; local.latestRun().finish(output = "Done.")
        until { trackers().all { it.state.value.synced } }; settle(200)
        compose.runOnUiThread { m.dismissUndelivered() }; settle(2500); assertEquals("and this\n\nand this", m.undelivered); reads!!.ms = 0
        compose.runOnUiThread { m.dismissUndelivered() }; settle(); assertEquals(null, m.undelivered); assertEquals(null, apart { h.rawStore.undelivered(k(s)) })
    }
    @Test fun theAgentSaysItDidNotGetThere() { val s = running(); local.dropSteerAfterAccept.set(1); add(); until { maybe(s).size == 1 }; local.latestRun().pendingSteer = "and this"; local.latestRun().finish(output = "Done."); until(15_000) { m.undelivered == "and this" }; until { maybe(s).isEmpty() } }
    /** As above, with words from an earlier task still waiting for "Send now?": both are kept, and what is now sure isn't told as unsure too. */
    @Test fun theAgentsWordCountsBehindWordsThatWaited() { val s = running(); apart { h.rawStore.setUndelivered(k(s), "an earlier one") }; local.dropSteerAfterAccept.set(1); add(); until { maybe(s).size == 1 }; local.latestRun().pendingSteer = "and this"; local.latestRun().finish(output = "Done."); until(15_000) { m.undelivered == "an earlier one\n\nand this" }; until { maybe(s).isEmpty() } }
    /** The same for a question about a quote: joined to what waits, the quote stands at the start of it all. */
    @Test fun theAgentsWordCountsForAQuoteBehindWordsThatWaited() { val s = running(); val asked = app.talaria.history.ReplyQuote.withQuote("why?", "the logs"); apart { h.rawStore.setUndelivered(k(s), "an earlier one") }; local.dropSteerAfterAccept.set(1); add(asked); until { maybe(s) == listOf(asked) }; local.latestRun().pendingSteer = asked; local.latestRun().finish(output = "Done."); until(15_000) { m.undelivered != null && m.undelivered != "an earlier one" }; until { maybe(s).isEmpty() } }
    /** The task ends, and names the words, while the answer to adding them is still awaited. */
    private fun endsBeforeTheAnswer(lost: Boolean, before: String? = null, back: String = "and this"): FakeHermes.Session {
        val s = running(); before?.let { b -> add(b); until { local.steers.size == 1 && h.graph.drafts[k(s)].additions.isEmpty() } }; val had = local.steers.size; val answer = java.util.concurrent.CountDownLatch(1); local.steerHeld.set(answer); if (lost) local.dropSteerAfterAccept.set(1)
        add(); until { local.steers.size == had + 1 }
        local.latestRun().pendingSteer = back; local.latestRun().finish(output = "Done."); until(15_000) { m.undelivered == back }; settle()
        assertEquals("still awaited", 1, h.graph.drafts[k(s)].additions.size)
        answer.countDown(); return s
    }
    private fun onlyThere(s: FakeHermes.Session, back: String = "and this", posts: Int = 1) { until { h.graph.drafts[k(s)].additions.isEmpty() }; settle(1500); assertEquals(back, apart { h.rawStore.undelivered(k(s)) }); assertEquals(back, m.undelivered); assertEquals(emptyList<Any>(), m.added.maybeAdded()); assertEquals("", h.graph.drafts[k(s)].text); assertEquals(posts, steerPosts()) }
    @Test fun anAnswerLostAfterTheEndLeavesTheWordsInOnePlace() = onlyThere(endsBeforeTheAnswer(lost = true))
    @Test fun anAnswerThatCameAfterTheEndLeavesTheWordsInOnePlace() = onlyThere(endsBeforeTheAnswer(lost = false))
    /** An earlier one, accepted in time, is given back with it. */
    @Test fun givenBackWithAnEarlierOneItIsInOnePlaceToo() = "one\nand this".let { onlyThere(endsBeforeTheAnswer(lost = false, before = "one", back = it), it, posts = 2) }
    @Test fun givenBackWithTheSameWordsItIsInOnePlaceToo() = "and this\nand this".let { onlyThere(endsBeforeTheAnswer(lost = false, before = "and this", back = it), it, posts = 2) }
    /** What waits there from another task says nothing about this one, whatever its last words are: nobody said that these failed. */
    @Test fun wordsThatWaitedSettleNothing() {
        val s = running(); apart { h.rawStore.setUndelivered(k(s), "Please check the logs.\n\nthanks") }; local.dropSteerAfterAccept.set(1); add("thanks"); until { maybe(s) == listOf("thanks") }
        val again = model(s); until { again.undelivered != null }; settle(800)
        assertEquals(listOf("thanks"), maybe(s))
    }
    /** Nor does the end of another task, with the very same words. */
    @Test fun anotherTasksEndSettlesNothing() {
        val s = running(); local.dropSteerAfterAccept.set(1); add(); until { maybe(s).size == 1 }; local.latestRun().waiting.clear(); local.latestRun().finish(output = "Done."); until(15_000) { trackers().all { it.state.value.synced } }
        compose.runOnUiThread { m.draft = "again"; m.send() }; until { local.runs.size == 2 && trackers().any { it.state.value.outcome == null && it.state.value.runId != null } }
        local.latestRun().pendingSteer = "and this"; local.latestRun().finish(output = "Done."); until(15_000) { m.undelivered == "and this" }; settle(800)
        assertEquals(listOf("and this"), maybe(s))
    }
    /** Send now sends what its card shows. More came since: nothing goes, the card shows it all, and the next tap sends it all. */
    @Test fun sendNowNeverLeavesOutWordsThatCameSince() {
        harness(); val s = local.newSession("x"); apart { h.rawStore.setUndelivered(k(s), "late words") }; val m = model(s); until { m.undelivered == "late words" && m.choiceKnown }
        apart { h.rawStore.setUndelivered(k(s), "late words\n\nand more") }
        compose.runOnUiThread { m.sendUndelivered() }; until(15_000) { m.undelivered != "late words" }; settle(800)
        assertEquals("late words\n\nand more", m.undelivered); assertEquals("late words\n\nand more", apart { h.rawStore.undelivered(k(s)) }); assertEquals(0, local.runs.size)
        compose.runOnUiThread { m.sendUndelivered() }; until(15_000) { local.runs.size == 1 }; settle()
        assertEquals("late words\n\nand more", local.latestRun().input); assertEquals(null, m.undelivered); assertEquals(null, apart { h.rawStore.undelivered(k(s)) })
    }
    @Test fun stopAtTheSameMoment() { val s = running(); local.steerDelayMs = 200; add(); h.scope.launch { trackers().single().stop() }; until(15_000) { local.latestRun().status == "cancelled" }; settle(900); assertEquals(1, steerPosts()); val all = maybe(s).size + (if ("and this" in h.graph.drafts[k(s)].text) 1 else 0) + local.steers.size; assertEquals(1, all); assertEquals(1, local.runs.size) }
    @Test fun theTaskEndsMeanwhile() { val s = running(); local.steerDelayMs = 400; add(); settle(100); local.latestRun().finish(output = "Done."); settle(1200); assertEquals(1, steerPosts()); assertEquals("never a new message by itself", 1, local.runs.size); assertEquals(1, maybe(s).size + (if ("and this" in h.graph.drafts[k(s)].text) 1 else 0)) }
    @Test fun anEditedAddressGetsNoAddition() { val s = running(); apart { h.graph.store.updateAgent("agent-0") { it.copy(baseUrl = other.baseUrl) } }; until { agent().baseUrl == other.baseUrl }; add(); until { h.graph.drafts[k(s)].text == "and this" }; assertEquals(0, other.requests.count { "run_" in it.path }); assertEquals(0, steerPosts()) }
    @Test fun typedWhileItIsPostedStays() { val s = running(); local.steerDelayMs = 400; local.latestRun().steerOpen = false; add(); settle(100); compose.runOnUiThread { m.draft = "next" }; until { h.graph.drafts[k(s)].text == "and this\n\nnext" } }
    @Test fun aDeletedChatTakesItAlong() { val s = running(); local.dropSteerAfterAccept.set(1); add(); until { maybe(s).size == 1 }; h.graph.drafts.forgetChat(k(s)); settle(600); assertEquals(emptyList<String>(), maybe(s)); assertEquals(null, apart { h.rawStore.drafts() }[k(s)]) }
    @Test fun aRemovedAgentTakesItAlong() { val s = running(); local.dropSteerAfterAccept.set(1); add(); until { maybe(s).size == 1 }; apart { h.graph.store.removeAgent("agent-0") }; assertEquals(emptyMap<String, Any>(), apart { h.rawStore.drafts() }) }
    private fun shown(): FakeHermes.Session { harness(); val s = chat(); show(s); compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick(); until { trackers().singleOrNull()?.state?.value?.runId != null && hasTag("liveLine") }; return s }
    @Test fun theNoticeIsUnderItsTaskAndNothingThereSendsIt() {
        val s = shown(); local.dropSteerAfterAccept.set(1); compose.onNodeWithTag("composer").performTextInput("and this"); compose.onNodeWithTag("send").performClick(); until { hasTag("maybeAdded") }; assertTrue(has("This may have been added") && has("and this") && has("Copy") && has("Dismiss")); assertFalse(has("Not sent") || has("Send now"))
        local.latestRun().waiting.clear(); local.latestRun().finish(output = "All done."); until(15_000) { has("All done.") && trackers().isEmpty() }; idle(); assertTrue(hasTag("maybeAdded")); val under = compose.onNodeWithTag("maybeAdded").fetchSemanticsNode().boundsInRoot.top; assertTrue(under > compose.onAllNodes(hasText("All done.", substring = true)).fetchSemanticsNodes().first().boundsInRoot.top - 1)
        compose.onNodeWithTag("dismissAdded").performClick(); until { !hasTag("maybeAdded") }; settle(); assertEquals(emptyList<Any>(), apart { h.rawStore.drafts() }[k(s)]?.additions.orEmpty()); assertEquals(1, local.runs.size); assertEquals(1, steerPosts())
    }
    @Test fun theNoticeStaysUnderItsTaskWhenAnotherFollows() {
        val s = shown(); local.dropSteerAfterAccept.set(1); compose.onNodeWithTag("composer").performTextInput("and this"); compose.onNodeWithTag("send").performClick(); until { hasTag("maybeAdded") }; local.latestRun().waiting.clear(); local.latestRun().finish(output = "First done."); until(15_000) { has("First done.") && trackers().isEmpty() }; idle()
        compose.onNodeWithTag("composer").performTextInput("second"); compose.onNodeWithTag("send").performClick(); until { local.runs.size == 2 }; local.latestRun().finish(output = "Second done."); until(15_000) { has("Second done.") && trackers().isEmpty() }; idle()
        fun y(t: String) = compose.onAllNodes(hasText(t, substring = true)).fetchSemanticsNodes().first().boundsInRoot.top
        val at = compose.onNodeWithTag("maybeAdded").fetchSemanticsNode().boundsInRoot.top; assertTrue("${y("First done.")} $at ${y("Second done.")}", y("First done.") < at && at < y("Second done."))
    }
    @Test fun itOutlivesTheAppAndIsShownAgain() { val s = shown(); local.dropSteerAfterAccept.set(1); compose.onNodeWithTag("composer").performTextInput("and this"); compose.onNodeWithTag("send").performClick(); until { hasTag("maybeAdded") }; kill(); again(); until { maybe(s) == listOf("and this") } }

    @Test fun sendNowTappedTwiceIsOneMessage() { harness(); val s = local.newSession("x"); apart { h.rawStore.setUndelivered(k(s), "late words") }; val a = model(s); val b = model(s); until { a.undelivered != null && b.undelivered != null }; held { a.sendUndelivered(); a.sendUndelivered(); b.sendUndelivered() }; settle(800); assertEquals(1, local.runs.size); assertEquals(1, trackers().size); assertEquals(null, apart { h.rawStore.undelivered(k(s)) }) }

    /** While the first is being saved one more waits behind it. "Send now" on the words that didn't reach the agent is one too many: it says so, and nothing is lost or sent twice. */
    @Test fun sendNowWhileTheBoxIsStillBeingSavedSaysSoAndKeepsBoth() {
        var store: HeldStore? = null; h = UiHarness("Homelab" to local, timing = timing, boot = ::boot, wrap = { HeldStore(it).also { s -> store = s } }); until { h.graph.agents.value.isNotEmpty() }; flushed()
        local.onRunStarted = { run -> Thread { Thread.sleep(300); run.finish(output = "ok") }.start() }
        val s = local.newSession("x"); apart { h.rawStore.setUndelivered(k(s), "late words") }; val says = Toaster(); val m = model(s, says); until { m.undelivered != null && m.choiceKnown }
        compose.runOnUiThread { m.draft = "first" }; flushed(); settle(400)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>(); store!!.gate = gate
        compose.runOnUiThread { m.send() }; until { m.draft == "" }; assertTrue("still being saved", m.placing)
        compose.runOnUiThread { m.draft = "second"; m.send(); m.sendUndelivered() }
        assertTrue("${says.plain}", "Still saving your last message" in says.plain.toString()); assertEquals("late words", m.undelivered); assertEquals("second", m.draft)
        store!!.gate = null; gate.complete(Unit); until(15_000) { settle(20); local.runs.size == 2 }; settle(800)
        fun sent() = local.runs.values.sortedBy { it.id }.map { it.input }
        assertEquals(listOf("first", "second"), sent()); assertEquals("", m.draft); assertEquals("still there to send", "late words", m.undelivered)
        compose.runOnUiThread { m.sendUndelivered() }; until(15_000) { settle(20); local.runs.size == 3 }; settle(); assertEquals(listOf("first", "second", "late words"), sent()); assertEquals(null, m.undelivered)
    }

    @Test fun theAgentsWordCountsAlsoForAClosedChat() { val s = local.newSession("x"); harness(); val screen = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate); val x = ChatModel(h.graph, screen, Toaster(), "agent-0", SessionDto(s.id)); compose.runOnUiThread { x.draft = "go"; x.send() }; until { trackers().singleOrNull()?.state?.value?.runId != null }; local.dropSteerAfterAccept.set(1); compose.runOnUiThread { x.draft = "and this"; x.send() }; until { maybe(s).size == 1 }; x.close(); screen.cancel(); local.latestRun().pendingSteer = "and this"; local.latestRun().finish(output = "Done."); until(15_000) { apart { h.rawStore.undelivered(k(s)) } == "and this" }; settle(); val again = model(s); until { again.undelivered == "and this" }; until { maybe(s).isEmpty() } }
}
