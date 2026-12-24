package app.talaria.ui

import androidx.compose.ui.test.junit4.createComposeRule
import app.talaria.api.SessionDto
import app.talaria.api.str
import app.talaria.chat.ChatModel
import app.talaria.chat.ComposeMode
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.RunPhase
import app.talaria.run.Timing
import app.talaria.ui.common.Toaster
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * #204: a chat opened by its id alone (from a notice, a link) and written in before the agent has said its model. The message goes
 * with the chat's own model, never with the one another chat used last; once, and never held back without saying so.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TestApp::class)
class OwnModelTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val claude = "anthropic/claude-sonnet-5-5"
    private val haiku = "anthropic/claude-haiku-5-5"
    private val local = FakeHermes().also { it.fastModels = setOf(claude) }
    private lateinit var h: UiHarness
    private var timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50))
    private val gates = mutableListOf<CountDownLatch>()
    @After fun tearDown() { gates.forEach { it.countDown() }; local.runRepliesHeld = false; local.close() }

    private fun settle(ms: Long = 400) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(10) } }
    private fun agent() = h.graph.agents.value.single()
    private fun trackers() = h.graph.runs.trackers.value
    private fun state() = trackers().single().state.value
    private fun ui(f: () -> Unit) = compose.runOnUiThread(f)
    private fun bodies(): List<JsonObject> = local.requests.filter { it.method == "POST" && it.path == "/v1/runs" }.map { it.json() }
    private fun options(b: JsonObject) = b["model_options"]?.toString().orEmpty()
    private fun accepted() = until(15_000) { trackers().lastOrNull()?.state?.value?.runId != null }
    private fun say(m: ChatModel, text: String) = ui { m.draft = text; m.send() }

    /** The agent's last model is another chat's. */
    private fun chat(model: String? = claude): FakeHermes.Session {
        h = UiHarness("Homelab" to local, timing = timing); until { h.graph.agents.value.size == 1 }; var ok = false; until { if (!ok) h.scope.launch { ok = h.graph.drafts.flush() }; ok }
        h.write { updateAgent("agent-0") { it.copy(lastModel = haiku) } }; until { agent().lastModel == haiku }
        return local.newSession("x").also { it.model = model }
    }
    private fun byId(s: FakeHermes.Session, scope: CoroutineScope = h.scope) = ChatModel(h.graph, scope, Toaster(), "agent-0", SessionDto(s.id))
    /** The agent takes its time to say the chat's model, and the message is sent before that. */
    private fun sentEarly(s: FakeHermes.Session, slowMs: Long = 2_000): ChatModel {
        local.sessionDelayMs = slowMs; val m = byId(s); until { h.graph.models.options.value["agent-0"] != null }; assertFalse(m.choiceKnown)
        say(m, "go"); until { trackers().size == 1 && m.draft == "" }; return m
    }

    private fun provider(b: JsonObject) = b.str("provider")
    /** Android closes the app and it is started again. */
    private fun killed() {
        trackers().forEach { h.graph.runs.release(it) }; h.scope.cancel(); h.graph.runScope.cancel(); settle(100); local.sessionDelayMs = 0
        h = UiHarness("Homelab" to local, restartOf = h, timing = timing); until { h.graph.agents.value.size == 1 }
    }

    @Test fun itGoesWithTheChatsOwnModelOnceItIsKnown() {
        val s = chat(); val m = sentEarly(s); settle()
        assertTrue("nothing goes yet", bodies().isEmpty()); assertEquals("and the chat says that it is sending", RunPhase.Sending, state().phase); assertFalse(state().sendFailed)
        accepted(); assertEquals(claude, bodies().single().str("model")); assertEquals("openrouter", bodies().single().str("provider")); assertEquals("go", bodies().single().str("input"))
        settle(); assertEquals("once", 1, bodies().size); assertEquals(claude, state().requestedModel); assertTrue(m.choiceKnown); assertEquals(claude, m.choice.model)
        until { agent().lastModel == claude } // as with every message sent
    }

    @Test fun whatIsQueuedBehindItGoesWithItToo() {
        val s = chat(); val m = sentEarly(s); say(m, "then"); until { state().queued == "then" }
        accepted(); local.latestRun().finish(output = "Done."); until(15_000) { bodies().size == 2 }
        assertEquals(listOf("go" to claude, "then" to claude), bodies().map { it.str("input") to it.str("model") })
    }

    /** The effort picked while the model isn't known is the owner's, the model stays the chat's. */
    @Test fun anEffortPickedMeanwhileGoesWithTheNextOneAndTheChatsModel() {
        val s = chat(); val m = sentEarly(s); ui { m.pickEffort("high"); m.mode = ComposeMode.Queue }; say(m, "then"); until { state().queued == "then" }
        accepted(); until { m.choiceKnown }; settle(); assertEquals(claude to "high", m.choice.model to m.choice.effort)
        local.latestRun().finish(output = "Done."); until(15_000) { bodies().size == 2 }
        assertEquals(claude, bodies()[0].str("model")); assertFalse("high" in options(bodies()[0]))
        assertEquals(claude, bodies()[1].str("model")); assertTrue(options(bodies()[1]), "high" in options(bodies()[1]))
    }

    /** Nobody has the chat open any more as the agent answers: what was picked in it still goes with what was queued. */
    private fun theEffortStays(gone: (ChatModel, CoroutineScope) -> Unit) {
        val s = chat(); val own = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate); local.sessionDelayMs = 3_000; val m = byId(s, own); say(m, "go"); until { trackers().size == 1 && m.draft == "" }
        ui { m.pickEffort("high"); m.mode = ComposeMode.Queue }; say(m, "then"); until { state().queued == "then" }; settle(); assertTrue(bodies().isEmpty()); gone(m, own)
        accepted(); local.latestRun().finish(output = "Done."); until(15_000) { bodies().size == 2 }
        assertEquals(listOf("go" to claude, "then" to claude), bodies().map { it.str("input") to it.str("model") }); assertEquals(listOf(false, true), bodies().map { "high" in options(it) })
    }
    @Test fun anEffortPickedMeanwhileStaysWhenTheChatIsLeft() = theEffortStays { m, own -> ui { m.close() }; own.cancel() }
    @Test fun anEffortPickedMeanwhileStaysWhenTheAppIsClosed() = theEffortStays { _, own -> own.cancel(); killed() }

    /** Android closes the app while the agent is still being asked: the next start asks again, and sends it once. */
    @Test fun killedBeforeTheAgentSaidItItStillGoesWithTheChatsModel() {
        val s = chat(); sentEarly(s, slowMs = 4_000); settle(600); assertTrue(bodies().isEmpty())
        killed(); accepted(); assertEquals(claude to "openrouter", bodies().single().let { it.str("model") to provider(it) }); settle(); assertEquals(1, bodies().size)
    }

    /** Closed after it had left, before the agent's answer: the very same request goes again (another one under its key is refused). */
    @Test fun killedAfterItLeftTheSameRequestGoesAgain() {
        val s = chat(); local.runRepliesHeld = true; sentEarly(s, slowMs = 1_000); until(15_000) { bodies().size == 1 }
        trackers().forEach { h.graph.runs.release(it) }; h.scope.cancel(); h.graph.runScope.cancel(); settle(100)
        h = UiHarness("Homelab" to local, restartOf = h, timing = timing); until { h.graph.agents.value.size == 1 }
        until(15_000) { bodies().size >= 2 }; local.runRepliesHeld = false; accepted()
        assertEquals(claude, bodies().first().str("model")); assertEquals(1, bodies().map { it.toString() }.distinct().size); assertEquals(1, local.runs.size)
    }

    @Test fun leftAtOnceItStillGoes() {
        val s = chat(); val own = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate); local.sessionDelayMs = 1_500; val m = byId(s, own)
        say(m, "go"); until { trackers().size == 1 }; ui { m.close() }; own.cancel()
        accepted(); assertEquals(claude, bodies().single().str("model"))
    }

    /** No answer: it says that it wasn't sent (certain: nothing left the phone), and tried again it goes once, with the chat's own model. */
    @Test fun withNoAnswerItIsNotSentAndSaysSo() {
        val s = chat(); val m = byId(s); until { m.choiceKnown }; ui { m.close() }
        local.reachable = false; local.dropAllConnections(); val b = byId(s); say(b, "go"); until(20_000) { trackers().singleOrNull()?.state?.value?.sendFailed == true }
        assertFalse("certain", state().maybe); assertTrue(bodies().isEmpty())
        local.reachable = true; ui { b.retrySend(trackers().single()) }; accepted()
        assertEquals(claude, bodies().single().str("model")); until { b.choiceKnown }; assertEquals(claude, b.choice.model); settle(); assertEquals(1, bodies().size)
    }

    /** Offline from the start, so the agent's list of models isn't in either: it is read before the message goes, for the provider. */
    @Test fun offlineFromTheStartItGoesWithItsProviderToo() {
        val s = chat(); local.reachable = false; val m = byId(s); say(m, "go"); until(20_000) { trackers().singleOrNull()?.state?.value?.sendFailed == true }; settle(); assertNull(h.graph.models.options.value["agent-0"])
        local.reachable = true; ui { m.retrySend(trackers().single()) }; accepted(); assertEquals(claude to "openrouter", bodies().single().let { it.str("model") to provider(it) })
    }
    /** That list can't be read, or takes too long: the message goes all the same, and names no provider (SPEC 7.2). */
    @Test fun withoutTheListItGoesAndNamesNoProvider() {
        timing = timing.copy(askMs = 1_500); val s = chat(); local.sessionDelayMs = 600; local.modelsFail = true; val m = byId(s); say(m, "go"); accepted(); assertEquals(claude to null, bodies().single().let { it.str("model") to provider(it) })
        local.latestRun().finish(output = "Done."); until { trackers().isEmpty() || state().synced }; ui { m.close() }
        local.modelsFail = false; local.modelsDelayMs = 20_000; val b = byId(local.newSession("y").also { it.model = claude }); h.write { updateAgent("agent-0") { it.copy(lastModel = haiku, lastProvider = null) } }; until { agent().lastModel == haiku }
        say(b, "slow"); until(8_000) { bodies().size == 2 }; assertEquals(claude to null, bodies()[1].let { it.str("model") to provider(it) }); local.modelsDelayMs = 0
    }
    /** An agent that takes the question and never answers it: "Not sent" before long, and nothing has left. */
    @Test fun anAgentThatHangsIsNotWaitedForLong() {
        timing = timing.copy(askMs = 300); val s = chat(); local.sessionDelayMs = 25_000; say(byId(s), "go"); until(8_000) { trackers().singleOrNull()?.state?.value?.sendFailed == true }
        assertFalse("certain", state().maybe); assertTrue(bodies().isEmpty())
    }

    /** The agent takes the message with the model picked for it, but not the change for the chat: that shows its own model again, whatever its task went with. */
    @Test fun aModelTheAgentRefusedDoesntComeBackByItself() {
        val s = chat(); val gate = CountDownLatch(1).also { gates += it }; local.onLock = { gate.await(20, TimeUnit.SECONDS); false }; local.sessionDelayMs = 6_000
        val m = byId(s); ui { m.pickModel(haiku, "openrouter") }; say(m, "go"); accepted(); assertEquals(haiku, bodies().single().str("model"))
        gate.countDown(); until { !m.choiceKnown }; local.latestRun().delta("Working"); settle(); assertFalse("not known again yet", m.choiceKnown)
        until(15_000) { m.choiceKnown }; assertEquals(claude, m.choice.model)
    }

    /** What is queued behind that task goes with what the chat shows: its own model, not the refused one, also when nobody has it open. */
    @Test fun whatIsQueuedDoesntGoWithARefusedModel() {
        val s = chat(); val gate = CountDownLatch(1).also { gates += it }; local.onLock = { gate.await(20, TimeUnit.SECONDS); false }; local.sessionDelayMs = 20_000
        val own = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate); val m = byId(s, own); ui { m.pickModel(haiku, "openrouter") }; say(m, "go"); accepted()
        ui { m.pickEffort("high"); m.mode = ComposeMode.Queue }; say(m, "then"); until { state().queued == "then" }
        gate.countDown(); until { !m.choiceKnown }; settle(); ui { m.close() }; own.cancel(); local.sessionDelayMs = 0
        local.latestRun().finish(output = "Done."); until(15_000) { bodies().size == 2 }
        assertEquals(listOf("go" to haiku, "then" to claude), bodies().map { it.str("input") to it.str("model") }); assertEquals("openrouter", provider(bodies()[1])); assertTrue("high" in options(bodies()[1]))
    }
    /** Two providers offer it, and the owner picked one of them while the agent was asked: that one is named. */
    @Test fun theProviderPickedMeanwhileIsNamed() {
        fun row(slug: String) = kotlinx.serialization.json.buildJsonObject { put("slug", JsonPrimitive(slug)); put("name", JsonPrimitive(slug)); put("authenticated", JsonPrimitive(true)); put("models", kotlinx.serialization.json.JsonArray(listOf(claude, haiku).map(::JsonPrimitive))) }
        local.customModelOptions = kotlinx.serialization.json.buildJsonObject { put("model", JsonPrimitive(haiku)); put("provider", JsonPrimitive("first")); put("providers", kotlinx.serialization.json.JsonArray(listOf(row("first"), row("second")))) }
        val s = chat(); val m = sentEarly(s, slowMs = 3_000); settle(200); ui { m.pickModel(claude, "second") }; until(2_500) { agent().lastProvider == "second" }; assertTrue(bodies().isEmpty())
        accepted(); assertEquals(claude to "second", bodies().single().let { it.str("model") to provider(it) })
    }
    /** Stopped before it left, an automatic retry cancelled too, and the app started again: tried again it is a message like any other, and its end is news. */
    @Test fun afterARestartAStoppedOneGoesAndItsEndIsNews() {
        val s = chat(); h.write { putRun(app.talaria.data.ActiveRun(null, s.id, "agent-0", userText = "go", startedAtMs = System.currentTimeMillis(), localId = "l", idempotencyKey = "k", address = agent().baseUrl, requestedModel = claude, failed = true, stop = true, retryCancelled = true)) }
        killed(); until { trackers().singleOrNull()?.state?.value?.sendFailed == true }; val t = trackers().single(); h.graph.runs.retry(t); accepted(); settle(); assertTrue(stops().isEmpty()); assertEquals(1, bodies().size)
        local.latestRun().finish(output = "Done."); until(15_000) { t.state.value.synced }; assertFalse(t.suppressNotice)
    }
    /** Written from a moment before the agent said the model, but after it had: the next start asks again, and never sends without one. */
    @Test fun aRecordFromJustBeforeTheAnswerAsksAgain() {
        val s = chat(); sentEarly(s, slowMs = 600); accepted(); settle(); val before = state().copy(requestedModel = null, runId = null)
        h.write { h.graph.runs.persist(before) }; var asks: Boolean? = null; h.write { asks = activeRuns().single().asksModel }; until { asks != null }; assertEquals(true, asks)
    }

    @Test fun stoppedWhileItWaitsNothingGoes() {
        val s = chat(); sentEarly(s); settle(200); val t = trackers().single(); h.scope.launch { t.stop() }
        until(15_000) { t.state.value.sendFailed }; settle(1_000); assertTrue(bodies().isEmpty()); assertFalse(t.state.value.maybe)
        // Tried again it goes, as any that isn't sent: that Stop is over.
        local.sessionDelayMs = 0; h.graph.runs.retry(t); accepted(); assertEquals(claude, bodies().single().str("model")); settle(); assertEquals(1, bodies().size); assertTrue(stops().isEmpty())
    }
    private fun stops() = local.requests.filter { it.method == "POST" && it.path.endsWith("/stop") }
    /** One that may have left is another matter: tried again, it is only sent to be able to stop it. */
    @Test fun aStopStillCountsForAMessageThatMayHaveLeft() {
        val s = chat(); val m = ChatModel(h.graph, h.scope, Toaster(), "agent-0", SessionDto(s.id, model = claude)); local.runRepliesHeld = true; say(m, "go"); until { bodies().size == 1 }
        val t = trackers().single(); h.scope.launch { t.stop() }; settle(200); local.reachable = false; local.dropAllConnections(); until(20_000) { t.state.value.sendFailed }; assertTrue(t.state.value.maybe)
        local.runRepliesHeld = false; local.reachable = true; h.graph.runs.retry(t); until(15_000) { stops().isNotEmpty() }; assertEquals(1, local.runs.size)
    }

    /** The agent names no model for the chat: then the last-used one it is, as the chat shows. */
    @Test fun aChatWithNoModelOfItsOwnGoesWithTheLastUsedOne() {
        val s = chat(model = null); val m = sentEarly(s, slowMs = 1_000); accepted()
        assertEquals(haiku, bodies().single().str("model")); until { m.choiceKnown }; assertEquals(haiku, m.choice.model)
    }

    /** Picked in the chat while the agent is still being asked: what it then says is older than that. */
    @Test fun aModelPickedMeanwhileIsNotUndone() {
        val s = chat(); h.write { updateAgent("agent-0") { it.withChosen(s.id, app.talaria.run.ModelChoice(claude, "openrouter", null, fast = true)) } }; until { s.id in agent().fastChats }
        val gate = CountDownLatch(1).also { gates += it }; local.onLock = { gate.await(20, TimeUnit.SECONDS); true } // the agent takes the pick only later
        val m = sentEarly(s); settle(200); ui { m.pickModel(haiku, "openrouter") }; until { agent().fastChats[s.id]?.model == haiku }
        accepted(); settle(); bodies().single().let { assertEquals("sent before the pick", claude to "openrouter", it.str("model") to provider(it)); assertTrue("and Fast as it was then", "fast" in options(it)) }
        assertEquals(haiku, agent().fastChats[s.id]?.model); assertEquals(haiku, m.choice.model); assertEquals(haiku, agent().lastModel)
    }

    /** A chat whose model is known, or new, or picked, waits for nothing. */
    @Test fun nothingElseWaits() {
        val s = chat(); local.sessionDelayMs = 5_000
        val m = ChatModel(h.graph, h.scope, Toaster(), "agent-0", SessionDto(s.id, model = claude)); say(m, "known"); until(4_000) { bodies().size == 1 }; assertEquals(claude, bodies()[0].str("model"))
        val b = byId(local.newSession("y").also { it.model = claude }); ui { b.pickModel(haiku, "openrouter") }; say(b, "picked"); until(4_000) { bodies().size == 2 }; assertEquals(haiku, bodies()[1].str("model"))
        val n = ChatModel(h.graph, h.scope, Toaster(), "agent-0", null); say(n, "new"); until(4_000) { bodies().size == 3 }
        assertNull(trackers().firstOrNull { it.state.value.sendFailed }); assertEquals("", h.graph.drafts[chatKey("agent-0", s.id)].text)
    }
}
