package app.talaria.ui

import androidx.compose.ui.test.junit4.createComposeRule
import app.talaria.api.SessionDto
import app.talaria.api.str
import app.talaria.chat.ChatModel
import app.talaria.chat.ComposeMode
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.send
import app.talaria.ui.common.Toaster
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Which model, provider and effort a message goes out with, also one that was queued, and a pick that fails late (SEND-1, SEND-2, SEND-9). */
class MessageModelTest : UiTest() {
    private val claude = "anthropic/claude-sonnet-5-5"
    private val haiku = "anthropic/claude-haiku-5-5"
    private fun settle(ms: Long = 400) { Quiet.pass(ms) }
    private fun harness() { h = UiHarness("Homelab" to local, timing = timing); until { h.graph.agents.value.size == 1 }; flushed() }
    private fun flushed() { var ok = false; until { if (!ok) h.scope.launch { ok = h.graph.drafts.flush() }; ok } }
    private fun agent() = h.graph.agents.value.single()
    private fun trackers() = h.graph.runs.trackers.value
    private fun edit(change: (app.talaria.data.AgentConfig) -> app.talaria.data.AgentConfig) { h.scope.launch { h.graph.store.updateAgent("agent-0", change) }; until { change(agent()) == agent() } }

    /** A chat's screen, once the agent's models are in. */
    private fun model(s: FakeHermes.Session, name: String? = s.model) = ChatModel(h.graph, h.scope, Toaster(), "agent-0", SessionDto(s.id, model = name)).also { until { h.graph.models.options.value["agent-0"] != null } }
    private fun ui(f: () -> Unit) = compose.runOnUiThread(f)
    private fun say(m: ChatModel, text: String) = ui { m.draft = text; m.send() }
    private fun bodies(): List<JsonObject> = local.requests.filter { it.method == "POST" && it.path == "/v1/runs" }.map { it.json() }
    private fun effort(b: JsonObject) = b["model_options"]?.jsonObject?.get("reasoning")?.jsonObject?.get("effort").let { (it as? JsonPrimitive)?.content }

    @get:Rule override val compose = createComposeRule()
    private val gates = mutableListOf<CountDownLatch>()
    @After fun tearDown() { gates.forEach { it.countDown() }; local.close() }

    // ---- SEND-1: the provider a model goes out with ----
    private fun offers(vararg providers: Pair<String, List<String>>) {
        local.customModelOptions = buildJsonObject {
            put("model", providers[0].second[0]); put("provider", providers[0].first)
            put("providers", buildJsonArray { providers.forEach { (slug, models) -> add(buildJsonObject { put("slug", slug); put("name", slug); put("is_current", slug == providers[0].first); put("models", buildJsonArray { models.forEach { add(JsonPrimitive(it)) } }) }) } })
        }
    }

    @Test fun anOlderChatGoesOutWithItsOwnModelsProvider() {
        offers("openai-codex" to listOf("gpt-5.5"), "openrouter" to listOf(claude)); harness(); edit { it.copy(lastModel = "gpt-5.5", lastProvider = "openai-codex") }
        val m = model(local.newSession("A").also { it.model = claude }); say(m, "go"); until { local.runs.size == 1 }
        assertEquals(claude, bodies().single().str("model")); assertEquals("openrouter", bodies().single().str("provider"))
        until { agent().lastModel == claude }; assertEquals("the pair that was sent is the one kept", "openrouter", agent().lastProvider)
    }

    @Test fun aProviderIsNeverGuessedNorKeptFromAnotherModel() {
        offers("openai-codex" to listOf("gpt-5.5"), "openrouter" to listOf(claude), "anthropic" to listOf(claude)); harness(); edit { it.copy(lastModel = "gpt-5.5", lastProvider = "openai-codex") }
        val m = model(local.newSession("A").also { it.model = claude }); say(m, "go"); until { local.runs.size == 1 }
        assertEquals(claude, bodies().single().str("model")); assertNull("two offer it: Hermes decides", bodies().single().str("provider"))
        until { agent().lastModel == claude }; assertNull(agent().lastProvider)
    }

    /** Re-check r1: Hermes's list leaves a subscription's model out for a while, and a provider billed per use has it too. The chat never moves there by itself. */
    @Test fun aSavedProviderIsNeverSwappedForAnother() {
        offers("openai-codex" to listOf("gpt-5.5"), "openai-api" to listOf("gpt-6.2-sol")); harness(); edit { it.copy(lastModel = "gpt-6.2-sol", lastProvider = "openai-codex") }
        val m = model(local.newSession("A").also { it.model = "gpt-6.2-sol" }); say(m, "go"); until { local.runs.size == 1 }
        assertEquals("gpt-6.2-sol", bodies().single().str("model")); assertEquals("openai-codex", bodies().single().str("provider")); settle()
        assertEquals("openai-codex", agent().lastProvider); assertEquals("openai-codex", m.choice.provider)
    }
    /** A list can leave models out (SPEC 7.2): one it has nowhere, or a provider it doesn't have, says nothing about the pair. */
    @Test fun aPairTheListSaysNothingAboutStays() {
        offers("openai-codex" to listOf("gpt-5.5"), "openrouter" to listOf(claude)); harness(); edit { it.copy(lastModel = "gpt-9-hidden", lastProvider = "openai-codex") }
        say(model(local.newSession("A").also { it.model = "gpt-9-hidden" }), "go"); until { local.runs.size == 1 }; assertEquals("openai-codex", bodies().last().str("provider"))
        edit { it.copy(lastModel = claude, lastProvider = "my-own") }; say(model(local.newSession("B").also { it.model = claude }), "go"); until { local.runs.size == 2 }; assertEquals("my-own", bodies().last().str("provider"))
    }

    // ---- SEND-2: what a queued message goes out with ----

    /** A task on [claude] with "then" queued behind it. */
    private fun queued(before: (ChatModel) -> Unit = {}): ChatModel {
        harness(); val m = model(local.newSession("Q").also { it.model = claude }); say(m, "go"); until { trackers().singleOrNull()?.state?.value?.runId != null }
        assertEquals(claude, bodies().single().str("model")); before(m)
        ui { m.mode = ComposeMode.Queue; m.draft = "then"; m.send() }; until { trackers().single().state.value.queued == "then" }
        return m
    }
    private fun second(): JsonObject { local.latestRun().finish(output = "Done."); until(15_000) { local.runs.size == 2 }; return bodies().last().also { assertEquals("then", it.str("input")) } }

    @Test fun aQueuedMessageGoesOutWithWhatWasPickedMeanwhile() {
        val m = queued(); ui { m.pickModel(haiku, "openrouter"); m.pickEffort("high") }
        second().let { assertEquals(haiku, it.str("model")); assertEquals("openrouter", it.str("provider")); assertEquals("high", effort(it)) }
    }
    @Test fun aQueuedMessageGoesOutWithTheModelPickedBeforeIt() { queued { m -> ui { m.pickModel(haiku, "openrouter") } }; assertEquals(haiku, second().str("model")) }
    @Test fun withoutAPickItGoesOutAsTheTaskBeforeIt() { queued(); second().let { assertEquals(claude, it.str("model")); assertNull(effort(it)) } }
    /** A pick the agent refused shows the old model again: that is what the queued one goes out with. */
    @Test fun aRefusedPickIsNotCarriedByAQueuedMessage() { local.onLock = { it != haiku }; val m = queued(); ui { m.pickModel(haiku, "openrouter") }; until { m.choice.model == claude }; assertEquals(claude, second().str("model")) }
    @Test fun thePickSurvivesARestart() {
        val m = queued(); ui { m.pickModel(haiku, "openrouter"); m.pickEffort("high") }; settle(800)
        trackers().forEach { h.graph.runs.release(it) }; h.scope.cancel(); h.graph.runScope.cancel(); settle(100)
        h = UiHarness("Homelab" to local, restartOf = h, timing = timing)
        until { trackers().singleOrNull()?.state?.value?.queued == "then" }
        second().let { assertEquals(haiku, it.str("model")); assertEquals("openrouter", it.str("provider")); assertEquals("high", effort(it)) }
    }

    /** Review r1 (S1): the chat opened again shows what its queued message goes out with, whatever was picked in another chat meanwhile. */
    @Test fun aChatOpenedAgainKeepsWhatItsQueuedMessageGoesOutWith() {
        val m = queued(); ui { m.pickEffort("high") }; val q = local.sessions.values.single(); until { agent().levels[q.id] == "high" }
        val b = model(local.newSession("B").also { it.model = claude }); ui { b.pickModel(haiku, "openrouter"); b.pickEffort("low") }; until { agent().levels.size == 2 && agent().lastModel == haiku }
        ui { m.close() }; val again = model(q); assertEquals(ModelChoice(claude, "openrouter", "high"), again.choice)
        ui { again.mode = ComposeMode.Queue; again.draft = "more"; again.send() }; until { trackers().single().state.value.queued == "then\n\nmore" }
        local.latestRun().finish(output = "Done."); until(15_000) { local.runs.size == 2 }
        assertEquals("then\n\nmore", bodies().last().str("input")); assertEquals(claude, bodies().last().str("model")); assertEquals("high", effort(bodies().last()))
    }
    @Test fun afterARestartTheChatShowsWhatIsQueued() {
        val m = queued(); ui { m.pickModel(haiku, "openrouter"); m.pickEffort("high") }; settle(800); val q = local.sessions.values.single()
        edit { it.copy(lastModel = claude, lastEffort = "low") }
        trackers().forEach { h.graph.runs.release(it) }; h.scope.cancel(); h.graph.runScope.cancel(); settle(100)
        h = UiHarness("Homelab" to local, restartOf = h, timing = timing); until { h.graph.agents.value.size == 1 }
        val again = model(q, null); until { trackers().singleOrNull()?.state?.value?.queued == "then" }; until { again.choice == ModelChoice(haiku, "openrouter", "high") }
        ui { again.refreshLatest() }; settle(500); assertEquals("the agent's record of the chat, read after it, doesn't take its place", ModelChoice(haiku, "openrouter", "high"), again.choice)
    }
    /** A notice or the tasks sheet opens a chat by its id alone: its own task says which model it is on, not another chat. */
    @Test fun aChatOpenedByItsIdAloneQueuesWithItsOwnModel() {
        harness(); val s = local.newSession("Q").also { it.model = claude }; val m = model(s); say(m, "go"); until { trackers().singleOrNull()?.state?.value?.runId != null }
        ui { m.close() }; until { agent().lastModel == claude }; settle(200); edit { it.copy(lastModel = "gpt-5.5", lastProvider = "openai-codex", lastEffort = "low") }
        val again = model(s, null); ui { again.mode = ComposeMode.Queue; again.draft = "then"; again.send() }; until { trackers().single().state.value.queued == "then" }
        second().let { assertEquals(claude, it.str("model")); assertEquals("openrouter", it.str("provider")); assertNull(effort(it)) }
    }

    /** Re-check r1: "continue", said again within five minutes and queued: while it runs, nothing above it goes. */
    @Test fun aQueuedMessageHidesNothingSaidBeforeIt() {
        harness(); val s = local.newSession("Q").also { with(local) { it.addMessage(msg("user", "continue")); it.addMessage(msg("assistant", "First reply.")) } }
        val m = model(s); until { m.history.size == 2 }; say(m, "go"); until { trackers().singleOrNull()?.state?.value?.runId != null }
        ui { m.mode = ComposeMode.Queue; m.draft = "continue"; m.send() }; until { trackers().single().state.value.queued == "continue" }
        local.latestRun().finish(output = "Second reply."); until(15_000) { local.runs.size == 2 }
        fun answers(m: ChatModel) = m.shownTurns(m.liveRuns(trackers())).map { it.answer }
        until { m.liveRuns(trackers()).size == 1 && answers(m) == listOf("First reply.", "Second reply.") }; settle(); assertEquals(listOf("First reply.", "Second reply."), answers(m))
        val again = model(s); until { again.history.size >= 4 }; settle(); assertEquals("and opened again", listOf("First reply.", "Second reply."), answers(again))
    }

    // ---- SEND-9: a pick that fails late ----

    /** The agent holds its answer about [haiku], then refuses it. */
    private fun held(): CountDownLatch { val gate = CountDownLatch(1).also { gates += it }; local.onLock = { if (it == haiku) { gate.await(10, TimeUnit.SECONDS); false } else true }; return gate }
    private fun locks() = local.requests.count { it.method == "POST" && it.path.endsWith("/model") }

    @Test fun aLateRefusalLeavesALaterModelAlone() {
        harness(); val gate = held(); val m = model(local.newSession("x").also { it.model = claude })
        ui { m.pickModel(haiku, "openrouter") }; until { locks() == 1 }; ui { m.pickModel("vendor/c", "openrouter") }; assertEquals(ModelChoice("vendor/c", "openrouter", null), m.choice)
        gate.countDown(); until { local.sessions.values.single().model == "vendor/c" }; settle(600); assertEquals(ModelChoice("vendor/c", "openrouter", null), m.choice)
    }
    @Test fun aLateRefusalLeavesALaterEffortAlone() {
        harness(); val gate = held(); val m = model(local.newSession("x").also { it.model = claude })
        ui { m.pickModel(haiku, "openrouter") }; until { locks() == 1 }; ui { m.pickEffort("high") }
        gate.countDown(); until { m.choice.model == claude }; settle(); assertEquals(ModelChoice(claude, "openrouter", "high"), m.choice)
    }
    /** A chat opened by its id, a model picked before the agent said which one it has, and refused: the chat's own, never another chat's. */
    @Test fun aRefusedPickBeforeTheChatIsKnownGoesBackToTheChatsOwn() {
        harness(); edit { it.copy(lastModel = "gpt-5.5", lastProvider = "openai-codex") }; local.onLock = { it != haiku }
        val s = local.newSession("x").also { it.model = claude }; lateinit var m: ChatModel
        ui { m = ChatModel(h.graph, h.scope, Toaster(), "agent-0", SessionDto(s.id)); m.pickModel(haiku, "openrouter") }
        until { locks() == 1 }; settle(600); assertEquals(claude, m.choice.model); assertTrue(m.choiceKnown)
    }
    /** ... and when the agent's record is in already and names no model, that is known too: the top of the chat doesn't go on looking for it. */
    @Test fun aRefusedPickInAChatWithoutAModelOfItsOwnIsKnown() {
        harness(); val gate = held(); val s = local.newSession("x").also { it.model = null }; lateinit var m: ChatModel
        ui { m = ChatModel(h.graph, h.scope, Toaster(), "agent-0", SessionDto(s.id)); m.pickModel(haiku, "openrouter") }
        until { locks() == 1 && m.chatInfo?.message_count != null }; gate.countDown(); until { m.choice.model != haiku }; settle(); assertTrue(m.choiceKnown)
    }
    /** Both refused: back to the model the chat had, not to the first refused one. */
    @Test fun twoRefusedPicksGoBackToTheModelBeforeBoth() {
        harness(); val m = model(local.newSession("x").also { it.model = claude }); val gate = CountDownLatch(1).also { gates += it }; local.onLock = { gate.await(10, TimeUnit.SECONDS); false }
        ui { m.pickModel(haiku, "openrouter"); m.pickModel("vendor/c", "openrouter") }; until { locks() == 1 }; assertEquals("vendor/c", m.choice.model); gate.countDown(); until { locks() == 2 }; settle(800); assertEquals(claude, m.choice.model)
    }

    /** Review r1 (N1): the same model picked twice; the first pick's refusal says nothing about the second. */
    @Test fun aLateRefusalLeavesTheSameModelPickedAgainAlone() {
        harness(); val m = model(local.newSession("x").also { it.model = claude }); val one = CountDownLatch(1).also { gates += it }; val two = CountDownLatch(1).also { gates += it }; val n = java.util.concurrent.atomic.AtomicInteger()
        local.onLock = { if (n.incrementAndGet() == 1) { one.await(10, TimeUnit.SECONDS); false } else { two.await(10, TimeUnit.SECONDS); true } }
        ui { m.pickModel(haiku, "openrouter") }; until { n.get() == 1 }; ui { m.pickModel(haiku, "openrouter") }
        one.countDown(); until { n.get() == 2 }; settle(500); assertEquals(haiku, m.choice.model); two.countDown(); settle(500); assertEquals(haiku, m.choice.model)
    }
    /** The older one is taken late and the newest refused: the chat is on that one, "the last model it took". */
    @Test fun aLateYesShowsOnceTheNewerPickWasRefused() {
        harness(); val m = model(local.newSession("x").also { it.model = claude }); val gate = CountDownLatch(1).also { gates += it }
        local.onLock = { if (it == haiku) { gate.await(10, TimeUnit.SECONDS); true } else false }
        ui { m.pickModel(haiku, "openrouter") }; until { locks() == 1 }; ui { m.pickModel("vendor/c", "openrouter") }; assertEquals("vendor/c", m.choice.model)
        gate.countDown(); until { m.choice.model == haiku }; assertEquals("openrouter", m.choice.provider)
    }
}
