package app.talaria.ui

import app.talaria.run.send
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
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
import app.talaria.run.Timing
import app.talaria.run.queue
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.launch
import androidx.compose.ui.test.onNodeWithContentDescription
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** Each fault found in sending (docs/SENDING.md), reproduced on 1.5.0 before it was fixed. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class SendFindingsTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val other = FakeHermes()
    private lateinit var h: UiHarness
    private var now = 1_000L
    private var start = "1"
    private val hour = 3600_000L
    private fun boot() = start to now
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(400, 400))
    @After fun tearDown() { local.close(); other.close() }

    private fun settle(ms: Long = 400) { Quiet.pass(ms) }
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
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
    private fun inBetween(status: Int) { harness(); val s = local.newSession("x"); local.answerAfterAdmit.set(status); local.onRunStarted = { local.reachable = false; }; val t = send(s, "go"); until { local.runs.size == 1 }; settle(); assertTrue("$status proves nothing", t.posted) }
    @Test fun a408ProvesNothing() = inBetween(408)
    @Test fun a400FromAProxyProvesNothing() = inBetween(400)
    @Test fun a404FromAProxyProvesNothing() = inBetween(404)
    @Test fun a403FromAProxyProvesNothing() = inBetween(403)
    @Test fun a413FromAProxyProvesNothing() = inBetween(413)
    @Test fun a425ProvesNothing() = inBetween(425)
    @Test fun a429FromAProxyProvesNothing() = inBetween(429)
    @Test fun a499ProvesNothing() = inBetween(499)
    @Test fun a502ProvesNothing() = inBetween(502)
    @Test fun a503FromAProxyProvesNothing() = inBetween(503)
    @Test fun a504ProvesNothing() = inBetween(504)
    @Test fun a520ProvesNothing() = inBetween(520)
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
    @Test fun uncertainItNeverGoesElsewhere() { harness(); record(local.newSession("x"), failed = true); again(); until { trackers().size == 1 }; apart { h.graph.store.updateAgent("agent-0") { it.copy(baseUrl = other.baseUrl) } }; until { agent().baseUrl == other.baseUrl }; h.graph.runs.retry(trackers().single()); settle(); assertEquals(0, posts(other)) }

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
    private fun unsure(status: Int) { val s = running(); local.steerAfterAccept.set(status); add(); until { maybe(s) == listOf("and this") }; settle(); assertEquals(1, steerPosts()); assertEquals("", h.graph.drafts[k(s)].text); assertEquals(null, trackers().single().state.value.queued) }
    @Test fun added408() = unsure(408)
    @Test fun added400FromAProxy() = unsure(400)
    @Test fun added409FromAProxy() = unsure(409)
    @Test fun added502() = unsure(502)
    @Test fun added500() = unsure(500)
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

    // ---- the last review ----
    private fun writing() = Drafts::class.java.getDeclaredField("writing").apply { isAccessible = true }.get(h.graph.drafts) as kotlinx.coroutines.sync.Mutex
    private fun held(f: () -> Unit) { flushed(); settle(350); until { writing().tryLock() }; compose.runOnUiThread(f); settle(150); writing().unlock(); settle(900) }
    @Test fun stoppedWhileHermesIsGoingDownItIsNotSent() { harness(); val s = local.newSession("x"); local.drainingCode = "gateway_draining"; local.runPost503.set(1); val t = send(s, "go"); until { posts() == 1 }; settle(300); h.scope.launch { t.stop() }; until(20_000) { t.state.value.sendFailed || local.runs.isNotEmpty() }; settle(2500); assertEquals(0, local.runs.size); assertFalse(t.state.value.maybe) }
    @Test fun sendNowTappedTwiceIsOneMessage() { harness(); val s = local.newSession("x"); apart { h.rawStore.setUndelivered(k(s), "late words") }; val a = model(s); val b = model(s); until { a.undelivered != null && b.undelivered != null }; held { a.sendUndelivered(); a.sendUndelivered(); b.sendUndelivered() }; settle(800); assertEquals(1, local.runs.size); assertEquals(1, trackers().size); assertEquals(null, apart { h.rawStore.undelivered(k(s)) }) }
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
    /** The task said that the words didn't get there while nobody had the chat open. */
    @Test fun theAgentsWordCountsAlsoForAClosedChat() { val s = local.newSession("x"); harness(); val screen = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate); val x = ChatModel(h.graph, screen, Toaster(), "agent-0", SessionDto(s.id)); compose.runOnUiThread { x.draft = "go"; x.send() }; until { trackers().singleOrNull()?.state?.value?.runId != null }; local.dropSteerAfterAccept.set(1); compose.runOnUiThread { x.draft = "and this"; x.send() }; until { maybe(s).size == 1 }; x.close(); screen.cancel(); local.latestRun().pendingSteer = "and this"; local.latestRun().finish(output = "Done."); until(15_000) { apart { h.rawStore.undelivered(k(s)) } == "and this" }; settle(); val again = model(s); until { again.undelivered == "and this" }; until { maybe(s).isEmpty() } }
    @Test fun aRunningTaskIsNeverTriedAgain() { harness(); val s = local.newSession("x"); val t = send(s, "go"); until { t.state.value.runId != null }; h.graph.runs.retry(t); settle(800); assertEquals(1, posts()); assertEquals(1, local.runs.size) }
    @Test fun takenBackFromADeletedChatItIsGone() { harness(); val s = local.newSession("x"); local.runPost429.set(9); val t = send(s, "go"); until { t.state.value.sendFailed }; val m = model(s); h.graph.drafts.forgetChat(k(s)); compose.runOnUiThread { m.takeBack(t) }; settle(500); assertEquals(0, trackers().size) }
}
