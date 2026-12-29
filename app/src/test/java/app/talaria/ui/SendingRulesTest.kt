package app.talaria.ui

import androidx.compose.ui.test.*
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.data.ActiveRun
import app.talaria.data.Drafts
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.RunPhase
import app.talaria.run.RunTracker
import app.talaria.run.queue
import app.talaria.run.send
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.shadows.ShadowLooper

/** docs/SENDING.md rule by rule: how long a key lives, what a status proves, one owner, the address, Stop, the queue and what a full phone does. */
class SendingRulesTest : UiTest() {
    private val other = FakeHermes()
    private var now = 1_000L
    private var start = "1"
    private val hour = 3600_000L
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
    private fun send(s: FakeHermes.Session, text: String) = h.graph.runs.send(agent(), s.id, text, ModelChoice(null, null, null))
    private fun model(s: FakeHermes.Session?, t: Toaster = Toaster()) = ChatModel(h.graph, h.scope, t, "agent-0", s?.let { SessionDto(it.id) })
    private fun kill() { trackers().forEach { h.graph.runs.release(it) }; h.scope.cancel(); h.graph.runScope.cancel(); settle(60) }
    private fun show(s: FakeHermes.Session) { compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { hasTag("row-${s.id}") }; idle(); compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }; idle() }
    private fun chat() = with(local) { newSession("Web server").also { it.addMessage(msg("user", "Hi")); it.addMessage(msg("assistant", "Hello")) } }
    private fun writing() = Drafts::class.java.getDeclaredField("writing").apply { isAccessible = true }.get(h.graph.drafts) as kotlinx.coroutines.sync.Mutex
    private fun held(f: () -> Unit) { flushed(); settle(350); until { writing().tryLock() }; compose.runOnUiThread(f); settle(150); writing().unlock(); settle(900) }
    private fun k(s: FakeHermes.Session) = chatKey("agent-0", s.id)

    override val timing = QUICK.copy(sendBackoffMs = listOf(400, 400))

    // ---- 23 hours ----
    private fun record(s: FakeHermes.Session, failed: Boolean = false) = apart { h.rawStore.putRun(ActiveRun(null, s.id, "agent-0", userText = "old", startedAtMs = System.currentTimeMillis() - 25 * hour, localId = "l", idempotencyKey = "k", address = local.baseUrl, posted = true, failed = failed)) }
    @Test fun aDayLaterNothingGoesOutByItself() { harness(); record(local.newSession("x")); again(); until { trackers().size == 1 }; settle(); assertEquals(0, posts()); assertTrue(trackers().single().state.value.sendFailed) }
    @Test fun aDayLaterTheOldKeyIsNotUsedAgain() { harness(); record(local.newSession("x"), failed = true); again(); until { trackers().size == 1 }; h.graph.runs.retry(trackers().single()); settle(); assertEquals(0, posts()) }
    /** The phone sleeps for a day between two tries of one and the same send. */
    @Test fun aPauseOfADayBetweenTwoTriesEndsThem() {
        harness(); val s = local.newSession("x"); local.dropRunPostAfterAdmit.set(1); local.onRunStarted = { now += 25 * hour; local.forgetKeys() }; val t = send(s, "go"); until { local.runs.size == 1 }; settle(1500); assertEquals("done once", 1, local.runs.size); assertTrue(t.state.value.sendFailed && t.posted)
    }

    private fun restored(posted: Boolean, failed: Boolean, after: () -> Unit) { harness(); val s = local.newSession("x"); now = 1_000; start = "1"; apart { h.rawStore.putRun(ActiveRun(null, s.id, "agent-0", userText = "old", startedAtMs = System.currentTimeMillis(), localId = "l", idempotencyKey = "k", address = local.baseUrl, posted = posted, failed = failed, postedBoot = "1".takeIf { posted }, postedAt = if (posted) 1_000 else 0)) }; after(); again(); until { trackers().size == 1 } }
    @Test fun theKeyIsUsedUpTo23Hours() { restored(posted = true, failed = false) { now += 23 * hour - 1 }; until { posts() == 1 } }
    @Test fun andNotAfter() { restored(posted = true, failed = false) { now += 23 * hour + 1 }; settle(); assertEquals(0, posts()); trackers().single().state.value.let { assertTrue(it.sendFailed && it.maybe && it.tooOld) } }
    @Test fun aRestartOfThePhoneEndsIt() { restored(posted = true, failed = false) { start = "2"; now += 5_000 }; settle(); assertEquals(0, posts()) }
    @Test fun aClockThatWentBackEndsItToo() { restored(posted = true, failed = false) { now = 500 }; settle(); assertEquals(0, posts()) }
    @Test fun whatHasNeverLeftGoesOutWheneverItIs() { restored(posted = false, failed = false) { now += 100 * hour; start = "9" }; until { posts() == 1 } }
    @Test fun aTapIsRefusedWhenTheKeyHasGrownOldMeanwhile() { restored(posted = true, failed = true) { }; val t = trackers().single(); assertFalse(t.state.value.tooOld); now += 24 * hour; h.graph.runs.retry(t); settle(); assertEquals(0, posts()); assertTrue(t.state.value.sendFailed && t.state.value.tooOld); assertEquals("still the owner's", "old", t.state.value.userText) }
    @Test fun aKeyThatIsTooOldCannotBeTapped() { harness(); val s = chat(); record(s, failed = true); again(); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { hasTag("row-${s.id}") }; idle(); compose.onNodeWithTag("row-${s.id}").performClick(); until { has("May have arrived") && has("Check the chat.") }; assertTrue(hasTag("takeBack")); assertFalse(hasTag("fix") || hasTag("sendAgain")); assertFalse(has("Not sent") || has("Tap to")) }
    /** With a key that is still good: a tap never takes it to another machine than the one it may have reached. */
    @Test fun uncertainAndYoungItNeverGoesElsewhereEither() { restored(posted = true, failed = true) { }; apart { h.graph.store.updateAgent("agent-0") { it.copy(baseUrl = other.baseUrl) } }; until { agent().baseUrl == other.baseUrl }; other.newSession("x", trackers().single().state.value.sessionId); h.graph.runs.retry(trackers().single()); settle(); assertEquals(0, posts(other) + posts()); trackers().single().state.value.let { assertTrue(it.sendFailed && it.maybe && it.tooOld) } }
    @Test fun aFullPhoneNeverCrashesASend() { harness(); val s = local.newSession("x"); val thrown = java.util.Collections.synchronizedList(mutableListOf<Throwable>()); val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> thrown += e }); val a = ChatModel(h.graph, scope, Toaster(), "agent-0", SessionDto(s.id)); compose.runOnUiThread { a.draft = "go" }; flushed(); full.set(true); compose.runOnUiThread { a.send() }; settle(800); full.set(false); assertEquals(emptyList<Throwable>(), thrown.toList()); assertEquals("go", h.graph.drafts[chatKey("agent-0", s.id)].text); assertEquals(0, posts()) }
    /** Nobody sees a message, and nothing can be put behind it, before it is saved. */
    @Test fun notSeenBeforeItIsSaved() { harness(); val s = local.newSession("x"); val a = model(s); val b = model(s); val lock = Drafts::class.java.getDeclaredField("writing").apply { isAccessible = true }.get(h.graph.drafts) as kotlinx.coroutines.sync.Mutex; compose.runOnUiThread { a.draft = "go" }; flushed(); until { lock.tryLock() }; compose.runOnUiThread { a.send(); b.send() }; settle(200); assertEquals(emptyList<Any>(), trackers()); lock.unlock(); settle(1500); assertEquals(1, local.runs.size); assertEquals(1, trackers().size); assertEquals(null, trackers().single().state.value.queued) }
    @Test fun aQueuedMessageChangesHandsInOneWrite() { harness(); val s = local.newSession("x"); val m = model(s); compose.runOnUiThread { m.draft = "go"; m.send() }; until { trackers().singleOrNull()?.state?.value?.runId != null }; compose.runOnUiThread { m.mode = app.talaria.chat.ComposeMode.Queue; m.draft = "then" }; flushed(); full.set(true); compose.runOnUiThread { m.send() }; settle(500); full.set(false); assertEquals("then", h.graph.drafts[chatKey("agent-0", s.id)].text); assertEquals(null, trackers().single().state.value.queued); compose.runOnUiThread { m.send() }; until { trackers().single().state.value.queued == "then" }; assertEquals("", h.graph.drafts[chatKey("agent-0", s.id)].text); settle(); assertEquals("then", apart { h.rawStore.activeRuns() }.single().queued) }
    @Test fun putBackTheQueueComesAlong() { harness(); val s = local.newSession("x"); apart { h.rawStore.putRun(ActiveRun(null, s.id, "agent-0", userText = "first", localId = "l", idempotencyKey = "k", address = local.baseUrl, failed = true, queued = "and then")) }; again(); until { trackers().size == 1 }; val m = model(s); compose.runOnUiThread { m.takeBack(trackers().single()) }; until { h.graph.drafts[chatKey("agent-0", s.id)].text == "first\n\nand then" } }
    @Test fun aJobsPageOfAProxyProvesNothing() { val m = app.talaria.jobs.JobsModel::class.java.declaredMethods.first { it.name == "definite" }.apply { isAccessible = true }; harness(); val j = h.graph.jobs("agent-0"); for (st in listOf(400, 404, 408, 409, 499)) { assertEquals("$st", false, m.invoke(j, app.talaria.api.ApiException(app.talaria.api.ApiException.Kind.BadRequest, st), app.talaria.jobs.JobAction.RunNow)); assertEquals("$st", st != 408, m.invoke(j, app.talaria.api.ApiException(app.talaria.api.ApiException.Kind.BadRequest, st, said = "no"), app.talaria.jobs.JobAction.RunNow)) } }

    // ---- what something in between says ----
    /** Whatever status something in between sends, the answer proves nothing: the message may have arrived (SENDING.md, the certain refusals need Hermes's own JSON). */
    @Test fun aStatusFromInBetweenProvesNothing() {
        for (status in listOf(408, 400, 403, 404, 413, 425, 429, 499, 502, 503, 504, 520)) {
            harness(); val s = local.newSession("x"); local.answerAfterAdmit.set(status); local.onRunStarted = { local.reachable = false }
            val before = local.runs.size; val t = send(s, "go"); until { local.runs.size == before + 1 }; settle(); assertTrue("$status proves nothing", t.posted)
            kill(); local.reachable = true; local.onRunStarted = {}; local.answerAfterAdmit.set(null)
        }
    }
    @Test fun uncertainIsNeverCalledNotSent() { harness(); val s = chat(); show(s); local.dropRunPostAfterAdmit.set(1); local.onRunStarted = { local.reachable = false }; compose.onNodeWithTag("composer").performTextInput("maybe"); compose.onNodeWithTag("send").performClick(); until { local.runs.size == 1 }; until(15_000) { trackers().single().state.value.sendFailed }; idle(); assertFalse(has("Not sent")); assertTrue(has("May have arrived")) }
    @Test fun storageFullWhenItIsAcceptedIsStillAccepted() { harness(); val s = local.newSession("x"); local.onRunStarted = { full.set(true) }; val t = send(s, "go"); until { local.runs.size == 1 && t.state.value.runId != null }; settle(); assertFalse("the agent has it", t.state.value.sendFailed); full.set(false); local.latestRun().finish(output = "Done."); until(15_000) { t.state.value.outcome == RunPhase.Done } }

    // ---- one owner ----
    /** The disk is full at Send, has room again a moment later, and then the app is killed. */
    @Test fun fullThenFreeThenKilledTheWordsAreThere() {
        harness(); val s = local.newSession("x"); val k = chatKey("agent-0", s.id); compose.runOnUiThread { h.graph.drafts.setText(k, "precious") }; flushed(); local.reachable = false; val m = model(s); full.set(true); compose.runOnUiThread { m.send() }; Thread.sleep(250); ShadowLooper.idleMainLooper(); full.set(false); settle(900)
        kill(); again(); val everywhere = h.graph.drafts[k].text + trackers().joinToString { it.state.value.userText }; assertTrue("'$everywhere'", "precious" in everywhere)
    }
    @Test fun twoScreensOfOneChatSendItOnce() { harness(); val s = local.newSession("x"); val a = model(s); val b = model(s); compose.runOnUiThread { a.draft = "go"; a.send(); b.send() }; settle(1500); assertEquals(1, local.runs.values.count { "go" in it.input }) }
    /** Kills right after the tap: in storage the words are in the box or in the message, never in neither. */
    @Test fun theBoxAndTheMessageChangeInOneWrite() {
        harness(); val s = local.newSession("x"); val k = chatKey("agent-0", s.id); compose.runOnUiThread { h.graph.drafts.setText(k, "precious") }; flushed(); local.reachable = false
        val seen = java.util.Collections.synchronizedSet(HashSet<Int>()); val done = AtomicBoolean(); val ds = UiHarness::class.java.getDeclaredField("ds").apply { isAccessible = true }.get(h) as DataStore<Preferences>
        val watch = Thread { while (!done.get()) runBlocking { var one: Preferences? = null; try { ds.data.collect { one = it; throw IOException() } } catch (_: IOException) { }; seen += one!!.asMap().values.sumOf { Regex("precious").findAll(it.toString()).count() } } }.apply { start() }
        val m = model(s); compose.runOnUiThread { m.send() }; until(15_000) { trackers().singleOrNull()?.state?.value?.sendFailed == true }; settle(600); done.set(true); watch.join(); assertEquals(setOf(1), seen.toSet())
    }

    // ---- the address it was sent to ----
    @Test fun anEditedAddressGetsNothingOfAnOldTask() {
        harness(); val s = local.newSession("x"); val t = send(s, "go"); until { t.state.value.runId != null }; local.latestRun().approval("a1", "ls", "x"); until { t.state.value.prompts.isNotEmpty() }; apart { h.graph.store.updateAgent("agent-0") { it.copy(baseUrl = other.baseUrl) } }; until { agent().baseUrl == other.baseUrl }
        val p = t.state.value.prompts.single(); local.dropAllConnections(); h.scope.launch { t.stop(); t.approve(p, "once") }; settle(1500); assertEquals(emptyList<String>(), other.requests.map { it.path }.filter { "run_" in it })
    }

    // ---- Stop ----
    @Test fun aStopIsTriedAgainWhileTheRunIsNotThereYet() { harness(); val s = local.newSession("x"); val t = send(s, "go"); until { t.state.value.runId != null }; local.stopNotFound.set(2); h.scope.launch { t.stop() }; until(15_000) { local.latestRun().status == "cancelled" } }
    @Test fun aStopBetweenALostAnswerAndItsRepeatStopsTheTask() { harness(); val s = local.newSession("x"); local.answerAfterAdmit.set(502); val t = send(s, "go"); until { local.runs.size == 1 }; h.scope.launch { t.stop() }; until(20_000) { local.latestRun().status == "cancelled" || t.state.value.sendFailed }; assertEquals("cancelled", local.latestRun().status); assertEquals(1, local.runs.size) }

    // ---- the other requests ----
    /** A copy may exist, and the original is marked ended: not "Can't reach". #110: the copy has the phone's own id, so it is looked up and opened. */
    @Test fun aCopyWhoseAnswerIsLostIsSaid() { harness(); val s = chat(); show(s); local.forkDropsReply.set(1); compose.onNodeWithTag("composer").performTextInput("/branch"); compose.onNodeWithTag("send").performClick(); until { has("Chat copied") }; assertEquals("not done twice by itself", 2, local.sessions.size) }
    /** A 408 from in between isn't "already answered": the card stays, and can be answered. */
    @Test fun anApprovalAnswered408Stays() { harness(); val s = local.newSession("x"); val t = send(s, "go"); until { t.state.value.runId != null }; local.latestRun().approval("a1", "ls", "x"); until { t.state.value.prompts.isNotEmpty() }; val p = t.state.value.prompts.single(); local.approvalStatus.set(408); var r: RunTracker.Result? = null; h.scope.launch { r = t.approve(p, "deny") }; until { r != null }; assertEquals(RunTracker.Result.Failed, r); assertEquals(listOf(p), t.state.value.prompts) }
    /** An own-words answer is never called closed because of something in between. */
    @Test fun aQuestionAnswered400ByAProxyStays() { harness(); val s = local.newSession("x"); val t = send(s, "go"); until { t.state.value.runId != null }; local.latestRun().clarify("c1", "Which?", listOf("A")); until { t.state.value.prompts.isNotEmpty() }; val p = t.state.value.prompts.single(); local.approvalStatus.set(400); var r: RunTracker.Result? = null; h.scope.launch { r = t.answer(p, "mine") }; until { r != null }; assertEquals(RunTracker.Result.Failed, r); assertEquals(listOf(p), t.state.value.prompts) }

    /** Only the read of the running tasks fails (the one AppStore.activeRuns makes), [fail] times. */
    private class Unread(val inner: DataStore<Preferences>, val fail: java.util.concurrent.atomic.AtomicInteger) : DataStore<Preferences> {
        override val data = kotlinx.coroutines.flow.flow { if (Throwable().stackTrace.any { it.methodName == "activeRuns" } && fail.getAndDecrement() > 0) throw IOException("I/O error"); emitAll(inner.data) }
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences) = inner.updateData(transform)
    }
    /** 1.9.3: one failed read of the running tasks at a start is read again, not taken for none (they'd stay out of sight until the next start). */
    @Test fun aFailedReadAtAStartIsReadAgain() {
        harness(); val s = local.newSession("x"); val t = send(s, "go"); until { t.state.value.runId != null }; val id = t.state.value.runId; kill()
        val fail = java.util.concurrent.atomic.AtomicInteger(1)
        h = UiHarness("Homelab" to local, restartOf = h, timing = timing, boot = ::boot, wrap = { Unread(it, fail) })
        until { fail.get() <= 0 }
        until(15_000) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); trackers().singleOrNull()?.state?.value?.runId == id } // the clock moves on to the read again
    }

    /** Review: a task begun (and let go of) while the read of the running tasks is tried again isn't started a second time by that read. */
    @Test fun aTaskBegunMeanwhileIsntRestoredToo() {
        harness(); val s = local.newSession("x")
        val fail = java.util.concurrent.atomic.AtomicInteger(1)
        h = UiHarness("Homelab" to local, restartOf = h, timing = timing, boot = ::boot, wrap = { Unread(Full(it, full), fail) }); until { fail.get() <= 0 }
        val t = send(s, "go"); until { t.state.value.runId != null }; flushed()
        full.set(true); h.graph.runs.discard(t); settle(); full.set(false) // its record couldn't be removed
        val end = System.currentTimeMillis() + 7_000; until(15_000) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); System.currentTimeMillis() > end } // the read again is done
        assertEquals(emptyList<Any>(), trackers()); assertEquals(1, posts())
    }

    @Test fun stoppedWhileHermesIsGoingDownItIsNotSent() { harness(); val s = local.newSession("x"); local.drainingCode = "gateway_draining"; local.runPost503.set(1); val t = send(s, "go"); until { posts() == 1 }; settle(300); h.scope.launch { t.stop() }; until(20_000) { t.state.value.sendFailed || local.runs.isNotEmpty() }; settle(2500); assertEquals(0, local.runs.size); assertFalse(t.state.value.maybe) }

    @Test fun theAgentIsNotSwitchedWhileTheFirstMessageIsBeingSaved() { harness("Homelab" to local, "AtomGPU" to other); val m = model(null); compose.runOnUiThread { m.draft = "go" }; held { m.send(); m.pickAgent("agent-1") }; until { local.runs.size + other.runs.size == 1 }; settle(); assertEquals("the chat belongs to the agent that is shown", if (local.runs.size == 1) "agent-0" else "agent-1", m.agentId) }
    @Test fun aChatIsOnlyEverAdoptedFromItsOwnAgent() { harness("Homelab" to local, "AtomGPU" to other); val m = model(null); compose.runOnUiThread { m.draft = "go"; m.send() }; until { local.runs.size == 1 && m.sessionId != null }; assertEquals("agent-0", m.agentId); assertTrue(local.sessions.containsKey(m.sessionId)) }
    @Test fun removingTheQueueNeverTakesWhatIsJustBeingQueued() { harness(); val s = local.newSession("x"); val m = model(s); compose.runOnUiThread { m.draft = "go"; m.send() }; until { trackers().singleOrNull()?.state?.value?.runId != null }; compose.runOnUiThread { m.mode = app.talaria.chat.ComposeMode.Queue; m.draft = "precious" }; held { m.send(); trackers().single().let { t -> h.scope.launch { t.clearQueue() } } }; val all = h.graph.drafts[k(s)].text + trackers().single().state.value.queued.orEmpty(); assertEquals("precious", all) }
    /** RUN-1: the chip goes only once storage has the queue without it. On a full phone it stays and says so; a restart then doesn't bring back words the owner saw go, and none goes out. */
    @Test fun aQueueClearedOnAFullPhoneStaysAndSaysSo() {
        harness(); val s = chat(); show(s); val t = send(s, "go"); until { t.state.value.runId != null }
        var queued = false; h.scope.launch { queued = h.graph.runs.queue(t, "later") }; until(15_000) { queued } // the screen goes on meanwhile: a write of its own may be before this one
        until { apart { h.rawStore.activeRuns() }.singleOrNull()?.queued == "later" && hasTag("queuedChip") }
        full.set(true); compose.onNodeWithContentDescription("Remove queued message").performClick(); until { has("Couldn't save. Try again.") }; settle(300)
        assertEquals("the chip stays", "later", t.state.value.queued); assertTrue(hasTag("queuedChip"))
        full.set(false); compose.onNodeWithContentDescription("Remove queued message").performClick(); until { !hasTag("queuedChip") }
        assertEquals(null, apart { h.rawStore.activeRuns() }.single().queued)
        kill(); again(); until { trackers().size == 1 }; settle(300); assertEquals(null, trackers().single().state.value.queued)
        local.latestRun().finish(); until { trackers().all { it.state.value.outcome != null } }; settle(500); assertEquals(1, posts())
    }
    @Test fun clearOnlyTakesWhatTheChipShows() { harness(); val s = local.newSession("x"); val t = send(s, "go"); until { t.state.value.runId != null }; assertTrue(h.queue(t, "A")); settle(200); apart { t.clearQueue("A") }; until { t.state.value.queued == null }; settle(200); assertEquals(null, apart { h.rawStore.activeRuns() }.single().queued); h.queue(t, "A"); h.queue(t, "B"); settle(200); apart { t.clearQueue("A") }; until { t.state.value.queued == "B" }; apart { t.clearQueue("other") }; settle(300); assertEquals("B", t.state.value.queued) }
    @Test fun stoppedBeforeItEverLeftItDoesNotGoOutAtTheNextStart() { harness(); val s = local.newSession("x"); apart { h.rawStore.putRun(ActiveRun(null, s.id, "agent-0", userText = "go", startedAtMs = System.currentTimeMillis(), localId = "l", idempotencyKey = "k", address = local.baseUrl, stop = true)) }; again(); until { trackers().singleOrNull()?.state?.value?.sendFailed == true }; settle(); assertEquals(0, posts()); assertFalse(trackers().single().state.value.maybe) }
    /** The first message of a new chat is still being saved (its box is empty already) when the next is sent: one chat, one after the other. */
    @Test fun sentWhileANewChatsFirstMessageIsBeingSavedItGoesAfterItInTheSameChat() {
        var store: HeldStore? = null; h = UiHarness("Homelab" to local, timing = timing, boot = ::boot, wrap = { HeldStore(it).also { s -> store = s } }); until { h.graph.agents.value.isNotEmpty() }; flushed()
        local.onRunStarted = { run -> Thread { Thread.sleep(300); run.finish(output = "ok") }.start() }
        val m = model(null); compose.runOnUiThread { m.draft = "first" }; flushed(); settle(400) // no other write is left to be held in its place
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>(); store!!.gate = gate
        compose.runOnUiThread { m.send() }; until { m.draft == "" }; assertTrue("still being saved", m.placing && trackers().isEmpty())
        compose.runOnUiThread { m.draft = "secon"; m.send(); m.draft = "second"; m.send() }; settle(200); assertEquals("in the box until then", "second", m.draft)
        store!!.gate = null; gate.complete(Unit); until(15_000) { settle(20); local.runs.size == 2 }; settle()
        assertEquals("one chat", 1, local.sessions.size); assertEquals(listOf("first", "second"), local.runs.values.sortedBy { it.id }.map { it.input }); assertEquals("", m.draft)
    }

    /** That save fails: neither has gone, and both are in the box. */
    @Test fun ifANewChatsFirstMessageCantBeSavedTheNextDoesntGoEither() {
        val full = java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.CompletableDeferred<Unit>?>()
        h = UiHarness("Homelab" to local, timing = timing, boot = ::boot, wrap = { real -> object : DataStore<Preferences> by real { override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences { full.get()?.await(); return real.updateData(transform) } } }); until { h.graph.agents.value.isNotEmpty() }; flushed()
        val m = model(null); compose.runOnUiThread { m.draft = "first" }; flushed(); settle(400)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>(); full.set(gate) // every write from here on, until they all fail
        compose.runOnUiThread { m.send() }; until { m.draft == "" }; assertTrue("still being saved", m.placing)
        compose.runOnUiThread { m.draft = "second"; m.send() }; settle(200); full.set(null); gate.completeExceptionally(IOException("No space left on device")); until { !m.placing }; settle(600)
        assertEquals(0, posts()); assertTrue(trackers().isEmpty()); assertTrue(m.draft, "first" in m.draft && "second" in m.draft)
        compose.runOnUiThread { m.send() }; until(15_000) { settle(20); local.runs.size == 1 }; settle(); assertEquals(1, posts()); assertEquals(1, local.sessions.size); assertEquals("", m.draft)
    }
    /** Undo send is on, and the new chat gets its id while the second message waits: it is the same box still. */
    @Test fun aChatThatGetsItsIdDuringTheUndoWaitStillSends() {
        h = UiHarness("Homelab" to local, timing = timing.copy(undoMs = 3_000), boot = ::boot); until { h.graph.agents.value.isNotEmpty() }; flushed()
        h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }; until { h.graph.agents.value.single().undoSend }
        local.onRunStarted = { run -> Thread { Thread.sleep(300); run.finish(output = "ok") }.start() }
        val latch = java.util.concurrent.CountDownLatch(1); local.newSessionGate = latch; val t = Toaster(); val m = model(null, t)
        compose.runOnUiThread { m.draft = "first"; m.send() }; until(15_000) { settle(20); trackers().size == 1 && m.draft == "" }
        compose.runOnUiThread { m.draft = "second"; m.send() }; assertTrue(m.holding != null && m.sessionId == null)
        latch.countDown(); until { settle(20); m.sessionId != null }; assertTrue("it waits still", m.holding != null)
        until(20_000) { settle(20); local.runs.size == 2 }; assertEquals(null, t.plain); assertEquals(1, local.sessions.size)
        assertEquals(listOf("first", "second"), local.runs.values.sortedBy { it.id }.map { it.input })
    }
    private class Gate(val inner: DataStore<Preferences>) : DataStore<Preferences> { @Volatile var hold: java.util.concurrent.CountDownLatch? = null; @Volatile var fail = false; val calls = java.util.concurrent.atomic.AtomicInteger(); override val data = inner.data
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences { calls.incrementAndGet(); val w = hold; hold = null; if (w != null) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { w.await() }; if (fail && w != null) throw IOException("No space left on device"); return inner.updateData(transform) } }
    private var gate: Gate? = null
    private fun gated() { h = UiHarness("Homelab" to local, timing = timing, boot = ::boot, wrap = { Gate(it).also { g -> gate = g } }); until { h.graph.agents.value.isNotEmpty() }; flushed() }
    private fun watch(word: String, f: () -> Unit): Set<Int> { val seen = java.util.Collections.synchronizedSet(HashSet<Int>()); val done = AtomicBoolean(); val ds = UiHarness::class.java.getDeclaredField("ds").apply { isAccessible = true }.get(h) as DataStore<Preferences>
        val w = Thread { while (!done.get()) runBlocking { var one: Preferences? = null; try { ds.data.collect { one = it; throw IOException() } } catch (_: IOException) { }; seen += one!!.asMap().values.sumOf { Regex(word).findAll(it.toString()).count() } } }.apply { start() }; f(); done.set(true); w.join(); return seen }
    /** The task ends after the first look at its status, so stopAndArchive waits 500 ms on the main thread's clock, which stands still unless it is moved on. */
    @Test fun stopAndArchiveTakesTheQueueBackInOneWrite() { harness(); local.stopTakesMs = 300; val s = local.newSession("x"); val m = model(s); compose.runOnUiThread { m.draft = "go"; m.send() }; until { trackers().singleOrNull()?.state?.value?.runId != null }; compose.runOnUiThread { m.mode = app.talaria.chat.ComposeMode.Queue; m.draft = "precious"; m.send() }; until { trackers().single().state.value.queued == "precious" && h.graph.drafts[k(s)].text == "" }; settle(500)
        var r: Boolean? = null; val seen = watch("precious") { h.scope.launch { r = app.talaria.ui.ChatActions(h.graph, Toaster()).stopAndArchive(agent(), SessionDto(s.id), trackers().single()) { } }; until(20_000) { settle(20); r != null }; settle(400) }; assertEquals(setOf(1), seen); assertEquals("precious", h.graph.drafts[k(s)].text); assertEquals(1, local.runs.size) }
    @Test fun stopAndArchiveOnAFullPhoneLosesNothingAndStopsNothing() { harness(); val s = local.newSession("x"); val m = model(s); compose.runOnUiThread { m.draft = "go"; m.send() }; until { trackers().singleOrNull()?.state?.value?.runId != null }; compose.runOnUiThread { m.mode = app.talaria.chat.ComposeMode.Queue; m.draft = "precious"; m.send() }; until { trackers().single().state.value.queued == "precious" }; settle(500); full.set(true); val thrown = java.util.Collections.synchronizedList(mutableListOf<Throwable>()); var r: Boolean? = null
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> thrown += e }).launch { r = app.talaria.ui.ChatActions(h.graph, Toaster()).stopAndArchive(agent(), SessionDto(s.id), trackers().single()) { } }; until(15_000) { r != null || thrown.isNotEmpty() }; full.set(false); assertEquals(emptyList<Throwable>(), thrown.toList()); assertEquals(false, r); assertEquals("precious", trackers().single().state.value.queued); assertEquals("", h.graph.drafts[k(s)].text); assertEquals("running", local.latestRun().status) }
    /** The task ended while the phone was full, so its record stayed behind its queued successor's: put back, neither is left. */
    @Test fun putBackAfterAFullPhoneLeavesNoOldTaskThatSendsIt() { harness(); val s = local.newSession("x"); val m = model(s); compose.runOnUiThread { m.draft = "go"; m.send() }; until { trackers().singleOrNull()?.state?.value?.runId != null }; compose.runOnUiThread { m.mode = app.talaria.chat.ComposeMode.Queue; m.draft = "precious"; m.send() }; until { trackers().single().state.value.queued == "precious" }; settle(500); full.set(true); local.latestRun().finish(output = "Done."); until(20_000) { trackers().any { it.state.value.userText == "precious" && it.state.value.sendFailed } }; full.set(false); val t = trackers().single { it.state.value.userText == "precious" }; compose.runOnUiThread { m.takeBack(t) }; until { h.graph.drafts[k(s)].text == "precious" }; settle(500); kill(); again(); settle(1500); assertEquals("precious", h.graph.drafts[k(s)].text); assertEquals("never sent by itself", 1, local.runs.size) }
    /** A write that was already on its way never brings back what the owner has taken back. */
    @Test fun aLateWriteNeverBringsBackWhatWasTakenBack() { gated(); val s = local.newSession("x"); local.runPost429.set(9); val t = send(s, "precious"); until { t.state.value.sendFailed }; settle(300); val latch = java.util.concurrent.CountDownLatch(1); gate!!.hold = latch; h.scope.launch { t.stop() } /* Stop saves it: that write is on its way */; settle(200); val m = model(s); compose.runOnUiThread { m.takeBack(t) }; settle(400); latch.countDown(); until { h.graph.drafts[k(s)].text == "precious" }; settle(500); assertEquals(emptyList<Any>(), apart { h.rawStore.activeRuns() }); assertEquals("precious", apart { h.rawStore.drafts() }[k(s)]?.text) }
    @Test fun aLateWriteNeverBringsBackWhatWasThrownAway() { gated(); val s = local.newSession("x"); local.runPost429.set(9); val t = send(s, "gone"); until { t.state.value.sendFailed }; settle(300); val latch = java.util.concurrent.CountDownLatch(1); gate!!.hold = latch; h.scope.launch { t.stop() } /* Stop saves it: that write is on its way */; settle(200); h.graph.runs.discard(t); settle(300); latch.countDown(); settle(600); assertEquals(emptyList<Any>(), apart { h.rawStore.activeRuns() }) }
    @Test fun anUncertainSendNeverCountsAsStopped() { harness(); val s = local.newSession("x"); local.answerAfterAdmit.set(500); val t = send(s, "go"); until { t.state.value.sendFailed }; assertTrue(t.state.value.maybe); var r: RunTracker.Ended? = null; h.scope.launch { r = t.stopAndConfirm(1_000) }; until { r != null }; assertFalse("$r", r == RunTracker.Ended.Yes) }
    /** Stop, then the app killed, then the phone's clock set forward: still stopped, not forgotten. */
    @Test fun aStopIsFollowedWhateverTheClockSays() { harness(); val s = local.newSession("x"); now = 1_000; apart { h.rawStore.putRun(ActiveRun(null, s.id, "agent-0", userText = "go", startedAtMs = System.currentTimeMillis() - 50 * 60_000, localId = "l", idempotencyKey = "k", address = local.baseUrl, posted = true, stop = true, postedBoot = "1", postedAt = 1_000)) }; again(); until { posts() == 1 }; until(15_000) { local.latestRun().status == "cancelled" } }
    @Test fun aRollbackKeepsWhatWasTypedElsewhere() { gated(); val s = local.newSession("x"); compose.runOnUiThread { h.graph.drafts.setText(k(s), "words") }; flushed(); settle(350); val latch = java.util.concurrent.CountDownLatch(1); gate!!.fail = true; gate!!.hold = latch; var r: Drafts.Moved? = null; h.scope.launch { r = h.graph.drafts.move(k(s)) { it.copy(text = "") } }; settle(150); compose.runOnUiThread { h.graph.drafts.update(k(s)) { it.copy(answers = listOf(app.talaria.data.SavedAnswer("c", 1, "mine"))) } }; latch.countDown(); until { r != null }; assertEquals(Drafts.Moved.NotSaved, r); assertEquals("words", h.graph.drafts[k(s)].text); assertEquals(listOf("mine"), h.graph.drafts[k(s)].answers.map { it.text }) }
    @Test fun aRunningTaskIsNeverTriedAgain() { harness(); val s = local.newSession("x"); val t = send(s, "go"); until { t.state.value.runId != null }; h.graph.runs.retry(t); settle(800); assertEquals(1, posts()); assertEquals(1, local.runs.size) }
    @Test fun takenBackFromADeletedChatItIsGone() { harness(); val s = local.newSession("x"); local.runPost429.set(9); val t = send(s, "go"); until { t.state.value.sendFailed }; val m = model(s); h.graph.drafts.forgetChat(k(s)); compose.runOnUiThread { m.takeBack(t) }; settle(500); assertEquals(0, trackers().size) }

    /** The app has let go of the first task: a held one still comes before a newer one. */
    @Test fun aHeldTaskComesBeforeANewerOne() {
        harness(); val s = local.newSession("x"); val m = model(s)
        val first = send(s, "one"); settle(100); val then = send(s, "two"); until { m.trackers(trackers()).size == 2 }
        assertTrue(first.state.value.startedAtMs < then.state.value.startedAtMs); assertEquals(listOf(first, then), m.trackers(listOf(then)))
    }
}
