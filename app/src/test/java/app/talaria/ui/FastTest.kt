package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import app.talaria.api.HermesJson
import app.talaria.api.ModelOptions
import app.talaria.api.SessionDto
import app.talaria.api.str
import app.talaria.chat.ChatModel
import app.talaria.chat.ComposeMode
import app.talaria.chat.ModelCatalog
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.Timing
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** #159, Fast: off unless chosen, for one chat and one model, and it goes the way the model and the effort go (SPEC 5.4, 7.2). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class FastTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val claude = "anthropic/claude-sonnet-5-5"
    private val haiku = "anthropic/claude-haiku-5-5"
    private val local = FakeHermes().also { it.fastModels = setOf(claude) }
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50))
    private val gates = mutableListOf<CountDownLatch>()
    @After fun tearDown() { gates.forEach { it.countDown() }; local.runRepliesHeld = false; local.close() }

    private fun settle(ms: Long = 400) { Quiet.pass(ms) }
    private fun harness() { h = UiHarness("Homelab" to local, timing = timing); until { h.graph.agents.value.size == 1 }; var ok = false; until { if (!ok) h.scope.launch { ok = h.graph.drafts.flush() }; ok } }
    private fun restart() {
        settle(800); trackers().forEach { h.graph.runs.release(it) }; h.scope.cancel(); h.graph.runScope.cancel(); settle(100)
        h = UiHarness("Homelab" to local, restartOf = h, timing = timing); until { h.graph.agents.value.size == 1 }
    }
    private fun agent() = h.graph.agents.value.single()
    private fun trackers() = h.graph.runs.trackers.value
    private fun edit(change: (app.talaria.data.AgentConfig) -> app.talaria.data.AgentConfig) { h.scope.launch { h.graph.store.updateAgent("agent-0", change) }; until { change(agent()) == agent() } }
    private fun ui(f: () -> Unit) = compose.runOnUiThread(f)
    private fun model(s: SessionDto?) = ChatModel(h.graph, h.scope, Toaster(), "agent-0", s).also { until { h.graph.models.options.value["agent-0"] != null } }
    private fun model(s: FakeHermes.Session, name: String? = s.model) = model(SessionDto(s.id, model = name))
    private fun chat(title: String = "x", model: String = claude) = local.newSession(title).also { it.model = model }
    private fun say(m: ChatModel, text: String) = ui { m.draft = text; m.send() }
    private fun bodies(): List<JsonObject> = local.requests.filter { it.method == "POST" && it.path == "/v1/runs" }.map { it.json() }
    private fun sent(n: Int): JsonObject { until(15_000) { local.runs.size == n }; return bodies().last() }
    private fun accepted() = until { trackers().lastOrNull()?.state?.value?.runId != null }
    private fun options(b: JsonObject) = b["model_options"]?.toString()
    private val fast = "{\"fast\":true}"

    // ---- the switch ----

    private fun tag(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    private fun picker(m: ChatModel, font: Float = 1f) {
        compose.setContent {
            val d = LocalDensity.current; val agents by h.graph.agents.collectAsState(); val health by h.graph.health.status.collectAsState()
            CompositionLocalProvider(LocalDensity provides Density(d.density, font)) { TalariaTheme { app.talaria.ui.chat.PickerSheet(h.graph, m, agents, health, {}, {}) } }
        }
        until { tag("model-$claude") }; compose.waitForIdle()
    }

    @Test fun theSwitchIsOffUntilTappedAndThenGoesAlong() {
        harness(); val m = model(chat()); picker(m)
        compose.onNodeWithTag("fastSwitch").assertIsOff().assertTextContains("Fast").assertTextContains("Quicker answers. May cost more.")
        assertEquals(Role.Switch, compose.onNodeWithTag("fastSwitch").fetchSemanticsNode().config[SemanticsProperties.Role])
        compose.onNodeWithTag("fastSwitch").performClick(); compose.onNodeWithTag("fastSwitch").assertIsOn()
        say(m, "go"); assertEquals(fast, options(sent(1)))
    }
    @Test fun onlyAModelThatOffersFastHasTheSwitch() {
        harness(); val m = model(chat()); picker(m); compose.onNodeWithTag("fastSwitch").performClick()
        compose.onNodeWithTag("model-$haiku").performScrollTo().performClick(); compose.waitForIdle(); assertFalse(tag("fastSwitch"))
        compose.onNodeWithTag("model-$claude").performScrollTo().performClick(); compose.waitForIdle(); compose.onNodeWithTag("fastSwitch").assertIsOff()
    }
    /** The agent's default can become another model any day: Fast needs one that was chosen. */
    @Test fun theAgentsDefaultModelHasNoSwitch() {
        harness(); edit { it.copy(lastModel = null, lastProvider = null) }; val m = model(null as SessionDto?); picker(m); assertFalse(tag("fastSwitch"))
        ui { m.pickFast(true) }; assertFalse(m.choice.fast)
        compose.onNodeWithTag("model-$claude").performScrollTo().performClick(); compose.waitForIdle(); compose.onNodeWithTag("fastSwitch").assertIsOff()
    }
    @Test @Config(qualifiers = "w320dp-h240dp-night-xhdpi") fun onAShortNarrowScreenWithLargeTextItIsReachable() {
        harness(); val m = model(chat()); picker(m, font = 2f)
        compose.onNodeWithTag("fastSwitch").performScrollTo(); val b = compose.onNodeWithTag("fastSwitch").getBoundsInRoot()
        assertTrue("$b", (b.bottom - b.top).value >= 48f && b.left.value >= 0f && b.right.value <= 320f)
        compose.onNodeWithTag("fastSwitch").performClick(); compose.waitForIdle(); assertTrue(m.choice.fast)
        compose.onNodeWithTag("pickerDone").performScrollTo(); assertTrue(compose.onNodeWithTag("pickerDone").getBoundsInRoot().bottom.value <= 240f)
    }

    // ---- what is sent ----

    @Test fun offIsTheRequestAsItWas() {
        harness(); val m = model(chat()); say(m, "go"); val before = sent(1); assertNull(before["model_options"])
        local.latestRun().finish(output = "Done."); until(15_000) { trackers().isEmpty() }
        ui { m.pickFast(true); m.pickFast(false) }; say(m, "go"); val after = sent(2)
        assertEquals(before.toString(), after.toString()); assertEquals("nor with a chosen effort", "{\"reasoning\":{\"effort\":\"high\"}}", ModelChoice(claude, "openrouter", "high").options().toString())
    }
    @Test fun itGoesWithTheEffort() {
        harness(); val m = model(chat()); ui { m.pickEffort("high"); m.pickFast(true) }; say(m, "go"); assertEquals("{\"reasoning\":{\"effort\":\"high\"},\"fast\":true}", options(sent(1)))
        until { local.requests.count { it.method == "POST" && it.path.endsWith("/model") } == 2 }
    }
    /** The agent's own record of the chat says the same, off included. */
    @Test fun theChatsRecordSaysItToo() {
        harness(); val m = model(chat()); fun locks() = local.requests.filter { it.method == "POST" && it.path.endsWith("/model") }.map { options(it.json()) }
        ui { m.pickFast(true) }; until { locks() == listOf(fast) }; ui { m.pickFast(false) }; until { locks() == listOf(fast, null) }
    }
    /** A list that no longer offers it: not sent. One that leaves the model out for a while (SPEC 7.2) says nothing about it. */
    @Test fun fastGoesOnlyWhileTheAgentOffersIt() {
        harness(); val m = model(chat()); ui { m.pickFast(true) }
        local.modelLists = listOf(listOf(haiku)); reload(); until { ModelCatalog.fast(h.graph.models.options.value["agent-0"], claude, "openrouter") == null }
        picker2(m); say(m, "one"); assertEquals(fast, options(sent(1)))
        local.latestRun().finish(output = "Done."); until(15_000) { trackers().isEmpty() }
        local.modelLists = listOf(listOf(claude, haiku)); local.fastModels = emptySet(); reload(); until { ModelCatalog.fast(h.graph.models.options.value["agent-0"], claude, "openrouter") == false }
        say(m, "two"); assertNull(options(sent(2)))
    }
    /** Not offered any more: the switch says so and can still be turned off. Tapping the model again doesn't send it either. */
    @Test fun notOfferedAnyMoreItCanStillBeTurnedOff() {
        harness(); val m = model(chat()); ui { m.pickFast(true) }; until { locked() == listOf(fast) }; local.fastModels = emptySet(); reload(); until { ModelCatalog.fast(h.graph.models.options.value["agent-0"], claude, "openrouter") == false }
        picker(m); assertTrue("the switch is there", tag("fastSwitch")); compose.onNodeWithTag("fastSwitch").assertIsOn().assertTextContains("Not offered for this model now, so it isn't sent.")
        ui { m.pickModel(claude, "openrouter") }; until { locked().size == 2 }; assertNull(locked().last())
        compose.onNodeWithTag("fastSwitch").performClick(); compose.waitForIdle(); assertFalse(m.choice.fast); assertFalse(tag("fastSwitch"))
    }
    private fun reload() { h.scope.launch { h.graph.models.load("agent-0", refresh = true) } }
    /** The list doesn't say, and Fast is on: the switch is there, to turn it off. */
    private fun picker2(m: ChatModel) {
        compose.setContent { val agents by h.graph.agents.collectAsState(); TalariaTheme { app.talaria.ui.chat.PickerSheet(h.graph, m, agents, emptyMap(), {}, {}) } }
        until { tag("model-$haiku") }; compose.onNodeWithTag("fastSwitch").assertIsOn()
    }

    // ---- another model ----

    @Test fun anotherModelIsNeverFastByItself() {
        local.fastModels = setOf(claude, haiku); harness(); val m = model(chat())
        ui { m.pickFast(true); m.pickModel(haiku, "openrouter") }; assertFalse(m.choice.fast)
        until { agent().lastModel == haiku }; ui { m.pickModel(claude, "openrouter") }; assertFalse("nor the first one again", m.choice.fast)
        say(m, "go"); assertNull(options(sent(1)))
    }
    @Test fun theSameModelAtAnotherProviderIsAnother() {
        twoProviders(); harness(); val m = model(chat()); ui { m.pickFast(true) }; assertTrue(m.choice.fast); ui { m.pickModel(claude, "anthropic") }; assertFalse(m.choice.fast)
        ui { m.pickFast(true); m.pickModel(claude, "anthropic") }; assertTrue("the one it was chosen for, tapped again", m.choice.fast)
    }
    private fun twoProviders() {
        local.customModelOptions = buildJsonObject { put("model", claude); put("provider", "openrouter"); put("providers", buildJsonArray { listOf("openrouter", "anthropic").forEach { p -> add(buildJsonObject {
            put("slug", p); put("name", p); put("models", buildJsonArray { add(JsonPrimitive(claude)) }); put("capabilities", buildJsonObject { put(claude, buildJsonObject { put("fast", true) }) }) }) } }) }
    }
    @Test fun aRefusedModelGivesFastBackToTheOneBefore() {
        harness(); local.onLock = { it != haiku }; val m = model(chat()); ui { m.pickFast(true); m.pickModel(haiku, "openrouter") }; assertFalse(m.choice.fast)
        until { m.choice.model == claude }; assertTrue(m.choice.fast); say(m, "go"); assertEquals(fast, options(sent(1)))
    }
    /** Chosen for the refused model, not for the one it goes back to; nor kept with the chat. */
    @Test fun fastForARefusedModelGoesWithIt() {
        local.fastModels = setOf(claude, haiku); harness(); val gate = CountDownLatch(1).also { gates += it }; local.onLock = { if (it == haiku) { gate.await(10, TimeUnit.SECONDS); false } else true }
        val s = chat(); val m = model(s); ui { m.pickModel(haiku, "openrouter"); m.pickFast(true) }; assertTrue(m.choice.fast); until { agent().fastChats[s.id]?.model == haiku }
        gate.countDown(); until { m.choice.model == claude }; assertFalse(m.choice.fast); until { agent().fastChats[s.id]?.model != haiku }; assertFalse(on(s))
    }
    /** Turned off while the same model, tapped again, is being asked about: the refusal doesn't turn it on again. */
    @Test fun aRefusalNeverTurnsFastOnAgain() {
        harness(); val m = model(chat()); ui { m.pickFast(true) }; until { local.requests.any { it.path.endsWith("/model") } }
        val gate = CountDownLatch(1).also { gates += it }; val n = java.util.concurrent.atomic.AtomicInteger(); local.onLock = { n.incrementAndGet(); gate.await(10, TimeUnit.SECONDS); false }
        ui { m.pickModel(claude, "openrouter") }; until { n.get() == 1 }; ui { m.pickFast(false) }; gate.countDown(); settle(800); assertFalse(m.choice.fast)
    }
    /** SEND-9: the older pick is taken late, and the newer one refused. The older shows, without the Fast of the model shown meanwhile. */
    @Test fun aLateYesDoesNotTakeOverFast() {
        local.fastModels = setOf(claude, haiku); harness(); val gate = CountDownLatch(1).also { gates += it }
        local.onLock = { if (it == haiku) { gate.await(10, TimeUnit.SECONDS); true } else it != "vendor/c" }
        val m = model(chat()); ui { m.pickFast(true); m.pickModel(haiku, "openrouter") }; until { local.requests.count { it.path.endsWith("/model") } == 2 }
        ui { m.pickModel("vendor/c", "openrouter") }; assertEquals("vendor/c", m.choice.model)
        gate.countDown(); until { m.choice.model == haiku }; assertFalse(m.choice.fast)
    }

    /** Picked, and picked again while the agent is asked: what is refused goes back to the switch as it was last seen. */
    @Test fun aModelPickedAgainAndRefusedStaysWithout() {
        harness(); val m = model(chat()); ui { m.pickFast(true) }; until { locked().size == 1 }; local.onLock = { false }
        ui { m.pickModel(haiku, "openrouter"); m.pickModel(claude, "openrouter") }; assertFalse(m.choice.fast); settle(800); assertEquals(ModelChoice(claude, "openrouter", null), m.choice)
    }
    /** The same with the switch itself still on its way: the newer pick is refused first then, and Fast doesn't come back with the older one. */
    @Test fun norDoesItComeBackWhenTheNewerIsRefusedFirst() {
        harness(); val m = model(chat()); val gate = CountDownLatch(1).also { gates += it }; val n = java.util.concurrent.atomic.AtomicInteger(); local.onLock = { if (n.incrementAndGet() == 1) { gate.await(10, TimeUnit.SECONDS); true } else false }
        ui { m.pickFast(true) }; until { n.get() == 1 }; ui { m.pickModel(haiku, "openrouter"); m.pickModel(claude, "openrouter") }; assertFalse(m.choice.fast); gate.countDown(); until { n.get() == 3 }; settle(800)
        assertEquals(listOf(claude, claude, haiku), local.requests.filter { it.method == "POST" && it.path.endsWith("/model") }.map { it.json().str("model") }); assertEquals(ModelChoice(claude, "openrouter", null), m.choice)
    }
    @Test fun aRefusalGoesBackToItAsItWasLeft() {
        harness(); val m = model(chat()); ui { m.pickFast(true) }; until { locked().size == 1 }; local.onLock = { false }
        ui { m.pickModel(haiku, "openrouter"); m.pickModel(claude, "openrouter"); m.pickModel(haiku, "openrouter") }; until { m.choice.model == claude }; settle(); assertFalse(m.choice.fast)
    }
    /** The late yes is for the very pair the chat is on: nothing changes. */
    @Test fun aLateYesForTheSameModelLeavesFastOn() {
        harness(); val m = model(chat()); ui { m.pickFast(true) }; until { locked().size == 1 }
        val gate = CountDownLatch(1).also { gates += it }; local.onLock = { if (it == claude) { gate.await(10, TimeUnit.SECONDS); true } else false }
        ui { m.pickModel(claude, "openrouter") }; until { locked().size == 2 }; ui { m.pickModel(haiku, "openrouter") }; assertEquals(haiku, m.choice.model)
        gate.countDown(); until { m.choice.model == claude }; settle(800); assertTrue(m.choice.fast)
    }
    /** The same, and yet another model is refused after it. */
    @Test fun aLateYesForTheSameModelIsGoneBackToWithFastOn() {
        harness(); val m = model(chat()); ui { m.pickFast(true) }; until { locked().size == 1 }
        val yes = CountDownLatch(1).also { gates += it }; val no = CountDownLatch(1).also { gates += it }
        local.onLock = { when (it) { claude -> { yes.await(10, TimeUnit.SECONDS); true } haiku -> false; else -> { no.await(10, TimeUnit.SECONDS); false } } }
        ui { m.pickModel(claude, "openrouter") }; until { locked().size == 2 }; ui { m.pickModel(haiku, "openrouter"); m.pickModel("vendor/c", "openrouter") }
        yes.countDown(); until { locked().size == 3 }; settle(800); assertEquals("vendor/c", m.choice.model); no.countDown(); until { m.choice.model == claude }; assertTrue(m.choice.fast)
    }
    /** Refused before the agent said which model the chat is on: nothing of the refused one's stays, Fast least of all. */
    @Test fun aRefusalBeforeItsModelIsKnownLeavesNothingOn() {
        local.fastModels = setOf(claude, haiku); harness(); edit { it.copy(lastModel = haiku) }; val s = chat(); local.sessionDelayMs = 3_000; local.onLock = { false }; val m = model(s, null)
        ui { m.pickModel(haiku, "openrouter"); m.pickFast(true) }; assertTrue(m.choice.fast); until { !m.choiceKnown }; assertFalse(m.choice.fast); until { m.choiceKnown }; settle(); assertEquals(claude, m.choice.model); assertFalse(m.choice.fast); assertFalse(on(s))
    }
    private fun locked() = local.requests.filter { it.method == "POST" && it.path.endsWith("/model") }.map { options(it.json()) }

    // ---- what was last chosen counts, not what a task was sent with ----

    private fun on(s: FakeHermes.Session) = agent().fastChats[s.id]?.fast == true
    /** A screen of its own, to be left. */
    private fun screen(s: SessionDto?): Pair<ChatModel, CoroutineScope> { val own = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate); return ChatModel(h.graph, own, Toaster(), "agent-0", s).also { until { h.graph.models.options.value["agent-0"] != null } } to own }
    private fun leave(m: Pair<ChatModel, CoroutineScope>) { ui { m.first.close() }; m.second.cancel() }
    private fun byId(s: FakeHermes.Session) = model(s, null).also { m -> until { m.choiceKnown }; settle() }
    private fun ended() { local.latestRun().finish(output = "Done."); until(15_000) { trackers().isEmpty() } }

    /** Turned off during its task, the app killed, the chat opened from the task's notice (by its id). */
    @Test fun turnedOffDuringItsTaskItStaysOff() {
        harness(); val s = chat("Q"); val m = model(s); ui { m.pickFast(true) }; until { s.id in agent().fastChats }; say(m, "go"); accepted()
        ui { m.pickFast(false) }; restart(); until { trackers().size == 1 }
        val again = byId(s); assertFalse("while it runs", again.choice.fast); ended(); assertFalse("once it has ended", again.choice.fast); say(again, "more"); assertNull(options(sent(2)))
        assertFalse(model(s).choice.fast)
    }
    @Test fun turnedOnDuringItsTaskItStaysOn() {
        harness(); val s = chat("Q"); val m = model(s); say(m, "go"); accepted(); ui { m.pickFast(true) }; restart(); until { trackers().size == 1 }
        val again = byId(s); assertEquals(ModelChoice(claude, "openrouter", null, fast = true), again.choice); ended(); say(again, "more"); assertEquals(fast, options(sent(2)))
    }
    /** Another provider picked, sent, and the chat left before the agent answered the pick. The task ends, the app is killed. */
    @Test fun anotherProviderPickedJustBeforeLeavingStays() {
        twoProviders(); harness(); val s = chat(); val m = screen(SessionDto(s.id, model = claude)); ui { m.first.pickFast(true) }; until { locked().size == 1 }; settle()
        val gate = CountDownLatch(1).also { gates += it }; local.onLock = { gate.await(10, TimeUnit.SECONDS); false }
        ui { m.first.pickModel(claude, "anthropic") }; say(m.first, "go"); sent(1); leave(m)
        local.latestRun().finish(output = "Done."); restart(); gate.countDown(); until(15_000) { trackers().all { it.state.value.outcome != null } }
        assertEquals(ModelChoice(claude, "anthropic", null), model(s).choice)
    }
    @Test fun andWithNothingSent() {
        twoProviders(); harness(); val s = chat(); val m = screen(SessionDto(s.id, model = claude)); ui { m.first.pickFast(true) }; until { locked().size == 1 }; settle()
        val gate = CountDownLatch(1).also { gates += it }; local.onLock = { gate.await(10, TimeUnit.SECONDS); false }
        ui { m.first.pickModel(claude, "anthropic") }; leave(m); restart(); gate.countDown(); assertEquals(ModelChoice(claude, "anthropic", null), model(s).choice)
    }
    /** A new chat, still being sent, has no id yet. */
    @Test fun aNewChatTurnedOffWhileItIsSentStaysOff() {
        h = UiHarness("Homelab" to local, timing = timing.copy(sendBackoffMs = List(8) { 1_000L })); until { h.graph.agents.value.size == 1 }
        val m = screen(null); ui { m.first.pickFast(true) }; local.reachable = false; say(m.first, "go"); until { trackers().size == 1 }; settle(); ui { m.first.pickFast(false) }; leave(m)
        settle(); local.reachable = true; assertEquals("the message is as it was sent", fast, options(sent(1))); accepted(); local.latestRun().finish(output = "Done."); restart()
        assertFalse(model(local.sessions.values.single { it.id == bodies().last().str("session_id") }).choice.fast)
    }
    /** The other way round: left just as it is sent with Fast on, it comes back with it. */
    @Test fun aNewChatLeftAsItIsSentIsStillFast() {
        h = UiHarness("Homelab" to local, timing = timing.copy(sendBackoffMs = List(8) { 1_000L })); until { h.graph.agents.value.size == 1 }
        val m = screen(null); ui { m.first.pickFast(true) }; local.reachable = false; say(m.first, "go"); until { trackers().size == 1 }; leave(m)
        settle(); local.reachable = true; sent(1); accepted(); local.latestRun().finish(output = "Done."); restart()
        assertTrue(model(local.sessions.values.single { it.id == bodies().last().str("session_id") }).choice.fast)
    }
    /** The chat's model was changed elsewhere, and a message has gone with that one: it is newer than what was chosen here before. */
    @Test fun whatWasSentLastIsWhatTheChatIsOn() {
        harness(); val s = chat(); val m = model(s); ui { m.pickFast(true) }; until { s.id in agent().fastChats }; ui { m.close() }
        s.model = haiku; say(model(s), "go"); accepted(); restart(); until { trackers().size == 1 }; byId(s).choice.let { assertEquals(haiku, it.model); assertFalse(it.fast) }
    }
    @Test fun andSoIsWhatWasQueuedLast() {
        harness(); val s = chat(); val m = screen(SessionDto(s.id, model = claude)); ui { m.first.pickFast(true) }; until { s.id in agent().fastChats && locked().size == 1 }; settle(); leave(m)
        val a = screen(SessionDto(s.id, model = claude)); say(a.first, "go"); accepted(); leave(a)
        s.model = haiku; edit { it.copy(lastModel = haiku) }; val b = model(s); assertEquals(haiku, b.choice.model); ui { b.mode = ComposeMode.Queue; b.draft = "then"; b.send() }
        until { trackers().single().state.value.queued == "then" }; restart(); until { trackers().size == 1 }; byId(s).choice.let { assertEquals(haiku, it.model); assertFalse(it.fast) }
    }
    /** Sent before the chat's own model was known: the agent is asked for it first (#204), and it goes with that and with the Fast chosen for it. */
    @Test fun sentBeforeItsModelWasKnown() {
        harness(); val s = chat(); val m = model(s); ui { m.pickFast(true) }; until { s.id in agent().fastChats }; ui { m.close() }; edit { it.copy(lastModel = haiku) }
        local.sessionDelayMs = 2_500; val b = model(s, null); say(b, "go"); accepted(); assertEquals(claude, bodies().single().str("model")); assertEquals(fast, options(bodies().single()))
        until { b.choiceKnown }; assertEquals(claude, b.choice.model); assertTrue(b.choice.fast); local.sessionDelayMs = 0; restart(); until { trackers().size == 1 }; byId(s).choice.let { assertEquals(claude, it.model); assertTrue(it.fast) }
    }
    /** What the phone put away as it closed the app can be older than the last word. */
    @Test fun theLastWordCountsAfterThePhoneClosedTheApp() {
        harness(); val s = chat(); val m = model(s); ui { m.pickFast(true) }; until { s.id in agent().fastChats }; ui { m.pickFast(false) }; settle()
        assertEquals(ModelChoice(claude, "openrouter", "high"), ChatModel(h.graph, h.scope, Toaster(), "agent-0", SessionDto(s.id, model = claude), chosen = ModelChoice(claude, "openrouter", "high", fast = true)).choice)
    }
    /** Changed elsewhere since Fast was on here: what the phone put away is that newer model, and the older record doesn't undo it. */
    @Test fun aModelChangedElsewhereStaysWhenThePhoneClosedTheApp() {
        harness(); val s = chat(); val m = model(s); ui { m.pickFast(true) }; until { s.id in agent().fastChats }; ui { m.close() }
        s.model = haiku; val shown = model(s).choice; assertEquals(haiku, shown.model)
        ChatModel(h.graph, h.scope, Toaster(), "agent-0", SessionDto(s.id, model = haiku), chosen = shown).choice.let { assertEquals(haiku, it.model); assertFalse(it.fast) }
    }
    /** A pick the agent refused after the phone put it away: the chat is still on the model before it, with Fast. */
    @Test fun aRefusedPickIsNotBroughtBackWhenThePhoneClosedTheApp() {
        harness(); val s = chat(); val m = model(s); ui { m.pickFast(true) }; until { s.id in agent().fastChats }
        ChatModel(h.graph, h.scope, Toaster(), "agent-0", SessionDto(s.id, model = claude), chosen = ModelChoice(haiku, "openrouter", null)).choice.let { assertEquals(claude, it.model); assertTrue(it.fast) }
    }
    /** Turned off just before leaving, while the one before is still on its way: the agent still hears of it. */
    @Test fun turnedOffJustBeforeLeavingStillArrives() {
        harness(); val gate = CountDownLatch(1).also { gates += it }; local.onLock = { gate.await(10, TimeUnit.SECONDS); true }
        val m = screen(SessionDto(chat().id, model = claude)); ui { m.first.pickFast(true) }; until { locked().size == 1 }; ui { m.first.pickFast(false) }; leave(m); gate.countDown(); until { locked().size == 2 }; assertNull(locked().last())
    }
    /** Left with an older choice still waiting to go, opened again and another model picked: the older one no longer goes after it. */
    @Test fun whatIsPickedAfterComingBackStays() {
        local.fastModels = setOf(claude, haiku); harness(); val gate = CountDownLatch(1).also { gates += it }; local.onLock = { gate.await(10, TimeUnit.SECONDS); true }
        val s = chat(); val m = screen(SessionDto(s.id, model = claude)); ui { m.first.pickFast(true) }; until { locked().size == 1 }; ui { m.first.pickFast(false) }; leave(m)
        val b = screen(SessionDto(s.id, model = claude)); ui { b.first.pickModel(haiku, "openrouter") }; assertEquals(haiku, b.first.choice.model)
        gate.countDown(); until { locked().size == 2 }; settle(1_000); assertEquals(listOf(claude, haiku), local.requests.filter { it.method == "POST" && it.path.endsWith("/model") }.map { it.json().str("model") })
    }
    /** Until the chat's own model is known the app has only the agent's last one: nothing to turn on, and nothing said to the agent. */
    @Test fun notBeforeTheChatsModelIsKnown() {
        local.fastModels = setOf(claude, haiku); harness(); edit { it.copy(lastModel = haiku) }; val s = chat(); local.sessionDelayMs = 3_000; val m = model(s, null); picker(m); assertFalse(m.choiceKnown)
        assertFalse(tag("fastSwitch")); ui { m.pickFast(true); m.pickEffort("high") }; assertFalse(m.choice.fast); settle(); assertTrue(locked().isEmpty()); assertEquals(claude, s.model)
        until { m.choiceKnown }; assertEquals(claude, m.choice.model); until { tag("fastSwitch") }; compose.onNodeWithTag("fastSwitch").assertIsOff()
    }
    /** On and off at once: the agent's record ends up with the last one. */
    @Test fun onAndOffQuicklyArriveInThatOrder() {
        harness(); val gate = CountDownLatch(1).also { gates += it }; local.onLock = { gate.await(10, TimeUnit.SECONDS); true }
        val m = model(chat()); ui { m.pickFast(true); m.pickFast(false); }; settle(600); assertEquals("one at a time", 1, locked().size); gate.countDown(); until { locked().size == 2 }; assertNull(locked().last())
    }
    /** The agent's edit form saves what it held when it was opened. */
    @Test fun theAgentsFormDoesNotBringAnOldOneBack() {
        harness(); val s = chat(); val m = model(s); val opened = agent(); ui { m.pickFast(true) }; until { s.id in agent().fastChats }
        h.scope.launch { h.graph.store.upsertAgent(opened.copy(name = "Renamed"), null) }; until { agent().name == "Renamed" }; assertTrue(s.id in agent().fastChats)
    }

    // ---- queued, tried again, after a restart ----

    private fun queued(before: (ChatModel) -> Unit = {}): ChatModel {
        harness(); val m = model(chat("Q")); ui { before(m) }; say(m, "go"); accepted()
        ui { m.mode = ComposeMode.Queue; m.draft = "then"; m.send() }; until { trackers().single().state.value.queued == "then" }; return m
    }
    private fun second(): JsonObject { local.latestRun().finish(output = "Done."); return sent(2).also { assertEquals("then", it.str("input")) } }

    @Test fun aQueuedMessageGoesWithFastPickedMeanwhile() { val m = queued(); ui { m.pickFast(true) }; assertNull(options(bodies().single())); assertEquals(fast, options(second())) }
    @Test fun aQueuedMessageGoesWithoutFastTurnedOffMeanwhile() { val m = queued { it.pickFast(true) }; ui { m.pickFast(false) }; assertEquals(fast, options(bodies().single())); assertNull(options(second())) }
    @Test fun aQueuedMessageLosesFastWithItsModel() { val m = queued { it.pickFast(true) }; ui { m.pickModel(haiku, "openrouter") }; second().let { assertEquals(haiku, it.str("model")); assertNull(options(it)) } }
    @Test fun aQueuedMessageKeepsFastThroughARestart() {
        val m = queued(); ui { m.pickFast(true) }; restart(); until { trackers().singleOrNull()?.state?.value?.queued == "then" }
        val again = model(local.sessions.values.single(), null); until { again.choice.fast }; assertEquals(fast, options(second()))
    }
    /** Killed before the agent's answer came: the very same request goes again (another one under its key is refused). */
    @Test fun theSameRequestGoesAgainAfterARestart() {
        harness(); val m = model(chat()); ui { m.pickFast(true) }; local.runRepliesHeld = true; say(m, "go"); until { bodies().size == 1 }
        restart(); until(15_000) { bodies().size >= 2 }; local.runRepliesHeld = false; accepted()
        assertEquals(fast, options(bodies().first())); assertEquals(1, bodies().map { it.toString() }.distinct().size); assertEquals(1, local.runs.size)
    }
    /** WRITE-3: the agent refused it, so it surely isn't there: it goes with what the chat shows. (One that may have arrived: [LevelPerChatTest].) */
    @Test fun triedAgainItGoesAsTheChatShows() {
        harness(); val m = model(chat()); ui { m.pickFast(true) }; settle(); local.refuseAll = 401; say(m, "go"); until(20_000) { trackers().singleOrNull()?.state?.value?.sendFailed == true }
        local.refuseAll = null; ui { m.pickFast(false); m.retrySend(trackers().single()) }; assertNull(options(sent(1)))
    }

    // ---- kept with its chat, and with no other ----

    @Test fun aChatOpenedAgainIsStillFastAndNoOtherIs() {
        harness(); val s = chat("A"); val m = model(s); ui { m.pickFast(true) }; until { s.id in agent().fastChats }; say(m, "go"); sent(1); local.latestRun().finish(output = "Done."); until(15_000) { trackers().isEmpty() }; ui { m.close() }
        assertFalse("another chat", model(chat("B")).choice.fast); assertFalse("a new one", model(null as SessionDto?).choice.fast)
        edit { it.copy(lastModel = haiku, lastProvider = "other") }; restart()
        val again = model(s); assertEquals("with the provider it was chosen for", ModelChoice(claude, "openrouter", null, fast = true), again.choice); say(again, "go"); assertEquals(fast, options(sent(2)))
        ui { again.pickFast(false) }; until { !on(s) }; assertFalse(model(s).choice.fast)
    }
    @Test fun aChatWhoseModelWasChangedElsewhereIsNotFast() {
        local.fastModels = setOf(claude, haiku); harness(); val s = chat(); val m = model(s); ui { m.pickFast(true) }; until { s.id in agent().fastChats }; ui { m.close() }
        s.model = haiku; assertFalse(model(s).choice.fast)
    }
    @Test fun aChatOpenedByItsIdAloneIsFastOnceItsModelIsKnown() {
        harness(); val s = chat(); val m = model(s); ui { m.pickFast(true) }; until { s.id in agent().fastChats }; ui { m.close() }; edit { it.copy(lastModel = haiku) }
        val again = model(s, null); assertFalse("that is another chat's model", again.choice.fast && again.choice.model == haiku); until { again.choiceKnown }; assertEquals(ModelChoice(claude, "openrouter", null, fast = true), again.choice)
    }
    @Test fun aNewChatKeepsItOnceItHasBegun() {
        harness(); val m = model(null as SessionDto?); ui { m.pickFast(true) }; assertTrue(m.choice.fast); say(m, "go"); assertEquals(fast, options(sent(1)))
        val s = local.sessions.values.single(); until { m.sessionId == s.id && s.id in agent().fastChats }; assertTrue(m.choice.fast); assertFalse("the next one", model(null as SessionDto?).choice.fast); assertTrue(model(s).choice.fast)
    }
    @Test fun aDeletedChatIsForgotten() {
        harness(); val s = chat(); val m = model(s); ui { m.pickFast(true) }; until { s.id in agent().fastChats }
        h.scope.launch { h.graph.store.dropChat(chatKey("agent-0", s.id)) }; until { agent().fastChats.isEmpty() }
    }

    // ---- what the agent's list says ----

    @Test fun offeredNotOfferedOrNotSaid() {
        val o = HermesJson.decodeFromString(ModelOptions.serializer(), """{"model":"a","provider":"p","providers":[{"slug":"p","models":["a","b","c"],"capabilities":{"a":{"fast":true},"b":{"fast":false}}},{"slug":"q","models":["a"],"authenticated":false,"capabilities":{"a":{"fast":true}}}]}""")
        assertEquals(listOf(true, false, null, null, null, null), listOf("a" to "p", "b" to "p", "c" to "p", "z" to "p", "a" to "q", "a" to null).map { (m, p) -> ModelCatalog.fast(o, m, p) }); assertNull(ModelCatalog.fast(null, "a", "p"))
    }
}
