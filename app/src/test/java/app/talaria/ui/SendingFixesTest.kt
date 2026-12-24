package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import app.talaria.api.SessionDto
import app.talaria.api.str
import app.talaria.chat.ChatModel
import app.talaria.chat.ComposeMode
import app.talaria.data.Drafts
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.Timing
import app.talaria.run.send
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The 21 Dec review of composing and sending (SEND-n, HLT-8): which model a message goes out with, and that no words are lost on the way. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class SendingFixesTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50))
    private val gates = mutableListOf<CountDownLatch>()
    @After fun tearDown() { gates.forEach { it.countDown() }; local.close() }

    private val claude = "anthropic/claude-sonnet-5-5"
    private val haiku = "anthropic/claude-haiku-5-5"

    private fun settle(ms: Long = 400) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(10) } }
    private fun harness() { h = UiHarness("Homelab" to local, timing = timing); until { h.graph.agents.value.size == 1 }; flushed() }
    private fun flushed() { var ok = false; until { if (!ok) h.scope.launch { ok = h.graph.drafts.flush() }; ok } }
    private fun agent() = h.graph.agents.value.single()
    private fun trackers() = h.graph.runs.trackers.value
    private fun edit(change: (app.talaria.data.AgentConfig) -> app.talaria.data.AgentConfig) { val before = agent(); h.scope.launch { h.graph.store.updateAgent("agent-0", change) }; until { agent() != before } }
    /** A chat's screen, once the agent's models are in. */
    private fun model(s: FakeHermes.Session, name: String? = s.model) = ChatModel(h.graph, h.scope, Toaster(), "agent-0", SessionDto(s.id, model = name)).also { until { h.graph.models.options.value["agent-0"] != null } }
    private fun ui(f: () -> Unit) = compose.runOnUiThread(f)
    private fun say(m: ChatModel, text: String) = ui { m.draft = text; m.send() }
    private fun bodies(): List<JsonObject> = local.requests.filter { it.method == "POST" && it.path == "/v1/runs" }.map { it.json() }
    private fun effort(b: JsonObject) = b["model_options"]?.jsonObject?.get("reasoning")?.jsonObject?.get("effort").let { (it as? JsonPrimitive)?.content }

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

    @Test fun aQueuedMessageGoesOutWithTheModelPickedMeanwhile() { val m = queued(); ui { m.pickModel(haiku, "openrouter") }; second().let { assertEquals(haiku, it.str("model")); assertEquals("openrouter", it.str("provider")) } }
    @Test fun aQueuedMessageGoesOutWithTheModelPickedBeforeIt() { queued { m -> ui { m.pickModel(haiku, "openrouter") } }; assertEquals(haiku, second().str("model")) }
    @Test fun aQueuedMessageGoesOutWithTheEffortPickedMeanwhile() { val m = queued(); ui { m.pickEffort("high") }; second().let { assertEquals("high", effort(it)); assertEquals(claude, it.str("model")) } }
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
        val m = queued(); ui { m.pickEffort("high") }; until { agent().lastEffort == "high" }; val q = local.sessions.values.single()
        val b = model(local.newSession("B").also { it.model = claude }); ui { b.pickModel(haiku, "openrouter"); b.pickEffort("low") }; until { agent().lastEffort == "low" && agent().lastModel == haiku }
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

    // ---- SEND-6, SEND-13: sending again ----

    @Test fun sendAgainPutsTheOldWordsBelowWhatIsInTheBoxOnce() {
        harness(); val m = model(local.newSession("x"))
        ui { m.draft = "other words"; m.resendWithout("Look at this") }; assertEquals("other words\n\nLook at this", m.draft)
        ui { m.resendWithout("Look at this") }; assertEquals("a second tap adds nothing", "other words\n\nLook at this", m.draft)
        ui { m.draft = "Look at this too"; m.resendWithout("Look at this") }; assertEquals("words that only begin the same aren't it", "Look at this too\n\nLook at this", m.draft)
        ui { m.draft = ""; m.resendWithout("Look at this") }; assertEquals("Look at this", m.draft)
    }

    @Test fun aSecondTapOnSendAgainIsNotASecondTask() {
        harness(); val m = model(local.newSession("x"))
        val lock = Drafts::class.java.getDeclaredField("writing").apply { isAccessible = true }.get(h.graph.drafts) as kotlinx.coroutines.sync.Mutex
        until { lock.tryLock() }; ui { m.resend("Again"); m.resend("Again"); lock.unlock() }
        until { local.runs.isNotEmpty() }; settle(600); assertEquals(1, local.runs.size); assertEquals(1, trackers().size)
    }

    // Review r1 (B1): the button itself, tapped as a finger does. Each turn's works once until it is known what became of it.

    private fun buttons() = compose.onAllNodes(hasText("Send again") and hasClickAction())
    /** The oldest turn's: the list is drawn from the bottom up. */
    private fun again() = buttons().let { l -> l[l.fetchSemanticsNodes().withIndex().minByOrNull { it.value.boundsInRoot.top }!!.index] }
    private fun tapAgain() { until { buttons().fetchSemanticsNodes().isNotEmpty() }; again().performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle() }
    private fun live() = trackers().lastOrNull { it.state.value.outcome == null && !it.state.value.sendFailed }
    private fun accepted() = until { live()?.state?.value?.runId != null }
    private fun fail(error: String = "HTTP 500: boom") { accepted(); local.latestRun().finish("failed", output = "", usage = null, error = error, transcript = emptyList()); until(15_000) { live() == null } }
    /** A chat whose message "Again" ended in an error, with its Send again. */
    private fun failedTurn(): FakeHermes.Session { val s = shown(); type("Again"); fail(); until(15_000) { trackers().isEmpty() && buttons().fetchSemanticsNodes().isNotEmpty() }; compose.waitForIdle(); return s } // in the history by now
    private fun sentOnce(runs: Int) { assertEquals("one message", runs, local.runs.size); assertTrue("nothing added: ${local.steers}", local.steers.isEmpty()); assertNull("nothing queued", live()?.state?.value?.queued) }

    @Test fun aDoubleTapWhileTheAgentHasntAnsweredIsOneMessage() {
        failedTurn(); local.runPostDelayMs = 900; tapAgain(); settle(150); tapAgain(); val said = has("Already sent"); accepted(); sentOnce(2)
        local.latestRun().finish(output = "Done."); until(15_000) { has("Done.") }; settle(1500); sentOnce(2); assertTrue("it says so", said)
    }
    @Test fun aDoubleTapOnATaskAlreadyAtWorkIsOneMessage() { failedTurn(); tapAgain(); accepted(); settle(150); tapAgain(); settle(600); sentOnce(2) }
    /** Two taps in one frame, while another task is going to take the words: queued once, and sent once. */
    @Test fun twoTapsBehindAnotherTaskQueueItOnce() {
        failedTurn(); local.runPostDelayMs = 900; type("Other work"); until { live() != null }
        val tap = again().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!; ui { tap(); tap() }
        until { live()?.state?.value?.queued != null }; settle(300); assertEquals("Again", live()?.state?.value?.queued)
        accepted(); local.latestRun().finish(output = "Other done."); until(15_000) { local.runs.size == 3 }; assertEquals("Again", local.latestRun().input); settle(600); sentOnce(3)
    }
    /** The same turn's words while they are handed from the queue to their own task, and while that is at work; once it has ended they can go again. */
    @Test fun wordsOnTheirWayFromTheQueueAreNotSentAgain() {
        harness(); val m = model(local.newSession("x")); say(m, "Other work"); accepted(); local.runPostDelayMs = 900
        ui { m.mode = ComposeMode.Queue; m.resend("Again", "turn") }; until { live()?.state?.value?.queued == "Again" }; ui { m.resend("Again", "turn") }; settle(300); assertEquals("Again", live()?.state?.value?.queued)
        local.latestRun().finish(output = "Other done."); until(15_000) { live()?.state?.value?.userText == "Again" }; ui { m.resend("Again", "turn") }; settle(200); sentOnce(1)
        accepted(); ui { m.resend("Again", "turn") }; settle(400); sentOnce(2)
        local.latestRun().finish(output = "Done."); until(15_000) { live() == null }; ui { m.resend("Again", "turn") }; until { local.runs.size == 3 }
    }
    @Test fun twoTapsIntoAnotherTaskAddItOnce() {
        failedTurn(); type("Other work"); accepted(); local.steerDelayMs = 300
        val tap = again().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!; ui { tap(); tap() }
        until { local.steers.isNotEmpty() }; settle(900); assertEquals(listOf("Again"), local.steers.toList()); tapAgain(); settle(700); assertEquals(listOf("Again"), local.steers.toList()); assertNull(live()?.state?.value?.queued)
    }
    /** What must keep working: the words typed by the owner, and a new Send again once it is known how the last one ended. */
    @Test fun sendAgainWorksAgainOnceItsOutcomeIsKnown() {
        failedTurn(); tapAgain(); accepted(); type("Again"); until { local.steers.toList() == listOf("Again") } // typed: the owner's own
        fail(); assertEquals(2, local.runs.size); compose.waitForIdle(); tapAgain(); until { local.runs.size == 3 }
    }
    @Test fun sendAgainWorksAgainAfterAFailedSend() {
        failedTurn(); local.reachable = false; local.dropAllConnections(); tapAgain(); until(20_000) { hasTag("takeBack") }
        compose.onNodeWithTag("takeBack").performSemanticsAction(SemanticsActions.OnClick); until { trackers().none { it.state.value.sendFailed } }
        local.reachable = true; compose.waitForIdle(); tapAgain(); until(15_000) { local.runs.size == 2 }
    }
    @Test fun sendAgainWorksAgainOnceTakenOutOfTheQueue() {
        failedTurn(); local.runPostDelayMs = 900; type("Other work"); until { live() != null }; tapAgain(); until { live()?.state?.value?.queued == "Again" }
        val t = live()!!; h.scope.launch { t.withdrawQueue { true } }; until { t.state.value.queued == null }; tapAgain(); until { t.state.value.queued == "Again" }
    }
    /** N5: not taken because another message is just being saved: said, not silent. */
    @Test fun sendAgainWhileAnotherMessageIsBeingSavedSaysSo() {
        harness(); val toaster = Toaster(); val s = local.newSession("x"); val m = ChatModel(h.graph, h.scope, toaster, "agent-0", SessionDto(s.id))
        val lock = Drafts::class.java.getDeclaredField("writing").apply { isAccessible = true }.get(h.graph.drafts) as kotlinx.coroutines.sync.Mutex
        until { lock.tryLock() }; ui { m.draft = "typed"; m.send(); m.resend("Again") }; val said = toaster.plain?.text; lock.unlock()
        until { local.runs.isNotEmpty() }; settle(600); assertEquals(listOf("typed"), local.runs.values.map { it.input }); assertTrue("$said", said == "Still saving your last message. Please try again.")
    }

    // ---- SEND-9: a pick that fails late ----

    /** The agent holds its answer about [haiku], then refuses it. */
    private fun held(): CountDownLatch { val gate = CountDownLatch(1).also { gates += it }; local.onLock = { if (it == haiku) { gate.await(10, TimeUnit.SECONDS); false } else true }; return gate }
    private fun locks() = local.requests.count { it.method == "POST" && it.path.endsWith("/model") }

    @Test fun aLateRefusalLeavesALaterModelAlone() {
        harness(); val gate = held(); val m = model(local.newSession("x").also { it.model = claude })
        ui { m.pickModel(haiku, "openrouter") }; until { locks() == 1 }; ui { m.pickModel("vendor/c", "openrouter") }; until { local.sessions.values.single().model == "vendor/c" }
        gate.countDown(); settle(600); assertEquals(ModelChoice("vendor/c", "openrouter", null), m.choice)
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
        ui { m.pickModel(haiku, "openrouter"); m.pickModel("vendor/c", "openrouter") }; until { locks() == 2 }; gate.countDown(); settle(800); assertEquals(claude, m.choice.model)
    }

    /** Review r1 (N1): the same model picked twice; the first pick's refusal says nothing about the second. */
    @Test fun aLateRefusalLeavesTheSameModelPickedAgainAlone() {
        harness(); val m = model(local.newSession("x").also { it.model = claude }); val one = CountDownLatch(1).also { gates += it }; val two = CountDownLatch(1).also { gates += it }; val n = java.util.concurrent.atomic.AtomicInteger()
        local.onLock = { if (n.incrementAndGet() == 1) { one.await(10, TimeUnit.SECONDS); false } else { two.await(10, TimeUnit.SECONDS); true } }
        ui { m.pickModel(haiku, "openrouter") }; until { n.get() == 1 }; ui { m.pickModel(haiku, "openrouter") }; until { n.get() == 2 }
        one.countDown(); settle(500); assertEquals(haiku, m.choice.model); two.countDown(); settle(500); assertEquals(haiku, m.choice.model)
    }
    /** The newest was refused before an older one was taken: the chat is on that one, "the last model it took". */
    @Test fun aLateYesShowsOnceTheNewerPickWasRefused() {
        harness(); val m = model(local.newSession("x").also { it.model = claude }); val gate = CountDownLatch(1).also { gates += it }
        local.onLock = { if (it == haiku) { gate.await(10, TimeUnit.SECONDS); true } else false }
        ui { m.pickModel(haiku, "openrouter") }; until { locks() == 1 }; ui { m.pickModel("vendor/c", "openrouter") }; until { m.choice.model == claude }
        gate.countDown(); until { m.choice.model == haiku }; assertEquals("openrouter", m.choice.provider)
    }

    // ---- HLT-8 ----

    @Test fun aHeldTaskComesBeforeANewerOne() {
        harness(); val s = local.newSession("x"); val m = model(s); fun go(text: String) = h.graph.runs.send(agent(), s.id, text, ModelChoice(null, null, null))
        val first = go("one"); settle(100); val then = go("two"); until { m.trackers(trackers()).size == 2 }
        assertTrue(first.state.value.startedAtMs < then.state.value.startedAtMs)
        assertEquals("the app has let go of the first", listOf(first, then), m.trackers(listOf(then)))
    }

    // ---- SEND-11: commands ----

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun shown(): FakeHermes.Session {
        val s = local.newSession("Web server"); harness(); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("row-${s.id}") }; compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }; compose.waitForIdle(); return s
    }
    private fun type(text: String) { compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick() }

    @Test fun titleWithANameRenamesTheChat() {
        val s = shown(); type("/Title  Holiday plans"); until { s.title == "Holiday plans" && has("Holiday plans") }
        until { h.graph.drafts[chatKey("agent-0", s.id)].text.isEmpty() }; settle(); assertTrue("nothing goes to the agent as a message", local.runs.isEmpty())
    }
    @Test fun aTitleTheAgentRefusesIsBackInTheBox() {
        local.newSession("Taken"); val s = shown(); type("/title Taken"); until { local.requests.any { it.method == "PATCH" } }
        until { h.graph.drafts[chatKey("agent-0", s.id)].text == "/title Taken" }; assertEquals("Web server", s.title); assertTrue(local.runs.isEmpty())
    }
    // Review r1 (S3): the words are in the box, or the chat is renamed, whatever the owner does before the answer.
    private fun asked() = until { local.requests.any { it.method == "PATCH" } }
    @Test fun aRefusedTitleIsBackInTheBoxOfAChatThatWasLeft() {
        local.newSession("Taken"); val s = shown(); local.patchDelayMs = 700; type("/title Taken"); asked(); compose.onNodeWithContentDescription("Back to chats").performClick(); until { !hasTag("composer") }
        until { h.graph.drafts[chatKey("agent-0", s.id)].text == "/title Taken" }
    }
    @Test fun aRefusedTitleGoesBelowWhatWasTypedMeanwhile() {
        local.newSession("Taken"); val s = shown(); local.patchDelayMs = 700; type("/title Taken"); asked(); compose.onNodeWithTag("composer").performTextInput("more")
        until { h.graph.drafts[chatKey("agent-0", s.id)].text == "more\n\n/title Taken" }
    }
    @Test fun aTitleGivenOnTheWayOutIsInTheList() {
        val s = shown(); local.patchDelayMs = 700; type("/title Holiday plans"); asked(); compose.onNodeWithContentDescription("Back to chats").performClick(); until { !hasTag("composer") }
        until { s.title == "Holiday plans" && has("Holiday plans") }; assertEquals("", h.graph.drafts[chatKey("agent-0", s.id)].text)
    }
    @Test fun aCommandWithACapitalIsACommand() { shown(); type("/New"); until { has("Homelab is ready") }; settle(); assertTrue(local.runs.isEmpty()) }
    @Test fun otherWordsAfterACommandAreStillAMessage() { shown(); type("/titles of books I own"); until { local.runs.size == 1 }; assertFalse(has("Rename chat")); assertEquals("/titles of books I own", local.latestRun().input) }
}
