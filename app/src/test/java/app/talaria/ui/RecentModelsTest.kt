package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import app.talaria.api.HermesJson
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.chat.ComposeMode
import app.talaria.data.AgentConfig
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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

/** #196, WRITE-4: the models used last, each with its thinking level, are one tap away. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class RecentModelsTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val claude = "anthropic/claude-sonnet-5-5"
    private val haiku = "anthropic/claude-haiku-5-5"
    private val local = FakeHermes(); private val cloud = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close(); cloud.close() }

    private fun harness() { h = UiHarness("Homelab" to local, "Cloud" to cloud); until { h.graph.agents.value.size == 2 } }
    private fun agent(i: Int = 0) = h.graph.agents.value[i]
    private fun ui(f: () -> Unit) = compose.runOnUiThread(f)
    private fun edit(change: (AgentConfig) -> AgentConfig) { h.scope.launch { h.graph.store.updateAgent("agent-0", change) }; until { change(agent()) == agent() } }
    private fun screen(s: FakeHermes.Session?): ChatModel { lateinit var m: ChatModel; ui { m = ChatModel(h.graph, h.scope, Toaster(), "agent-0", s?.let { SessionDto(it.id, model = it.model, started_at = it.startedAt) }) }; until { h.graph.models.options.value["agent-0"] != null }; return m }
    private fun chat(title: String = "x") = local.newSession(title).also { it.model = claude }
    private fun used(vararg c: ModelChoice) = edit { it.copy(recent = c.toList()) }
    private fun c(model: String, effort: String? = null) = ModelChoice(model, "openrouter", effort)
    private fun tag(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    private var open by mutableStateOf(true)
    private fun sheet(m: ChatModel, font: Float = 1f) {
        compose.setContent {
            val d = LocalDensity.current; val agents by h.graph.agents.collectAsState(); val health by h.graph.health.status.collectAsState()
            CompositionLocalProvider(LocalDensity provides Density(d.density, font)) { TalariaTheme { if (open) app.talaria.ui.chat.PickerSheet(h.graph, m, agents, health, { open = false }, {}) } }
        }
        until { tag("provider-openrouter") }; compose.waitForIdle()
    }

    /** What messages went with is remembered for that agent, also over a restart; the newest first, each pair once. */
    @Test fun whatWasUsedIsKeptForItsAgent() {
        harness(); val m = screen(chat()); ui { m.pickEffort("high"); m.draft = "go"; m.send() }
        until { agent().recent == listOf(c(claude, "high")) }; until(15_000) { m.activeRun(h.graph.runs.trackers.value)?.state?.value?.runId != null }
        ui { m.pickModel(haiku, "openrouter"); m.pickEffort(null) }; assertEquals("picked isn't used", 1, agent().recent.size)
        ui { m.mode = ComposeMode.Queue; m.draft = "then"; m.send() }; until { agent().recent == listOf(c(haiku), c(claude, "high")) }
        assertTrue("the other agent has its own", agent(1).recent.isEmpty())
        val again = agent().used(c(claude, "high").copy(fast = true)); assertEquals(listOf(c(claude, "high"), c(haiku)), again.recent)
        assertEquals(6, (1..9).fold(agent()) { a, n -> a.used(c("m$n")) }.recent.size); assertEquals("the agent's own model has no name", again, again.used(ModelChoice(null, null, "low")))
        val opened = agent().copy(recent = emptyList(), name = "Renamed"); h.scope.launch { h.graph.store.upsertAgent(opened, null) }; until { agent().name == "Renamed" }; assertEquals(2, agent().recent.size)
        Thread.sleep(500); h.graph.runs.trackers.value.forEach { h.graph.runs.release(it) }; h.graph.runScope.coroutineContext[kotlinx.coroutines.Job]?.cancel(); h = UiHarness("Homelab" to local, "Cloud" to cloud, restartOf = h); until { h.graph.agents.value.size == 2 }; assertEquals(listOf(c(haiku), c(claude, "high")), agent().recent)
        assertTrue("written by 1.12.4", HermesJson.decodeFromString(AgentConfig.serializer(), """{"id":"a","name":"n","baseUrl":"http://x","color":1}""").recent.isEmpty())
    }

    @Test fun oneTapPicksBothAndCloses() {
        harness(); used(c(claude), c(claude, "high"), c(haiku, "low")); val m = screen(chat()); sheet(m)
        compose.onNodeWithTag("recent-0").assertTextEquals("claude-sonnet-5-5 · Agent's own").assertIsSelected()
        compose.onNodeWithTag("recent-1").assertTextEquals("claude-sonnet-5-5 · High").assertIsNotSelected()
        compose.onNodeWithTag("recent-2").assertTextEquals("claude-haiku-5-5"); assertTrue("48 dp", compose.onNodeWithTag("recent-2").getBoundsInRoot().let { (it.bottom - it.top).value >= 48f })
        compose.onNodeWithTag("recent-1").performClick(); until { !open }; assertEquals(c(claude, "high"), m.choice); until { agent().levels.values.toList() == listOf("high") }
        ui { m.draft = "go"; m.send() }; until(15_000) { local.runs.size == 1 }; val b = local.requests.last { it.method == "POST" && it.path == "/v1/runs" }.json()
        assertTrue(b["model_options"].toString(), "high" in b["model_options"].toString())
    }
    @Test fun oneWithoutThinkingTakesTheLevelAway() {
        harness(); used(c(haiku)); val m = screen(chat()); ui { m.pickEffort("high") }; sheet(m); compose.onNodeWithTag("recent-0").performClick(); until { !open }; assertEquals(c(haiku), m.choice)
    }
    /** Under All models a tap leaves the sheet open, and the level as it is. */
    @Test fun aRowUnderAllModelsKeepsItOpen() {
        harness(); used(c(claude, "high")); val m = screen(chat()); ui { m.pickEffort("low") }; sheet(m)
        compose.onNodeWithTag("model-$haiku").performScrollTo().performClick(); until { m.choice.model == haiku }; compose.waitForIdle(); assertTrue(open && tag("pickerBody")); assertEquals("low", m.choice.effort)
        compose.onNodeWithTag("model-$claude").performScrollTo().performClick(); compose.waitForIdle(); compose.onNodeWithTag("recent-0").assertIsNotSelected(); compose.onNodeWithText("High").performClick(); compose.waitForIdle(); compose.onNodeWithTag("recent-0").assertIsSelected()
    }
    @Test fun aModelThatIsGoneIsntOfferedAndNothingIsWithoutTheList() {
        val o = { m: List<String> -> HermesJson.decodeFromJsonElement(app.talaria.api.ModelOptions.serializer(), buildJsonObject { put("model", m.first()); put("provider", "openrouter"); put("providers", buildJsonArray { for (p in listOf("openrouter", "b")) add(buildJsonObject { put("slug", p); put("name", p.uppercase()); put("models", buildJsonArray { m.forEach { add(JsonPrimitive(it)) } }) }) }) }) }
        val list = listOf(c("gone", "high"), c("a"), c("a", "low"), c("x/b"), c("c")); val recent = app.talaria.chat.ModelCatalog.recent(o(listOf("a", "x/b", "c")), list)
        assertEquals("three that are there", listOf(c("a"), c("a", "low"), c("x/b")), recent.map { it.choice }); assertEquals("two have it: whose", "OPENROUTER", recent.first().providerName)
        assertTrue("not known whose", app.talaria.chat.ModelCatalog.recent(o(listOf("a")), listOf(ModelChoice("a", null, null))).isEmpty()); assertTrue(app.talaria.chat.ModelCatalog.recent(null, list).isEmpty())
        harness(); used(c("gone", "high")); sheet(screen(chat())); assertFalse(tag("recentModels")); assertFalse(has("RECENT"))
    }
    /** The agent says no: the chat has the model and the level it had. */
    @Test fun refusedTheChatIsAsItWas() {
        harness(); used(c(haiku), c(claude, "high")); local.modelLists = listOf(listOf(claude, haiku, "other/x")); val m = screen(chat()); ui { m.pickEffort("low") }; until { agent().levels.values.toList() == listOf("low") }
        local.onLock = { it != "other/x" }
        ui { m.pickRecent(ModelChoice("other/x", "openrouter", "high")); m.pickRecent(ModelChoice("other/x", "openrouter", "medium")) }; assertEquals("medium", m.choice.effort)
        until { m.choice.model == claude }; assertEquals("low", m.choice.effort); until { agent().levels.values.toList() == listOf("low") }
    }
    /** A new chat: the agents first, as before; an existing one: whose it is and whom else to ask, under the models. */
    @Test fun whereTheAgentsAre() {
        harness(); used(c(claude)); sheet(screen(null)); assertTrue(tag("agent-agent-0") && tag("agent-agent-1")); assertFalse(tag("askOther-agent-1") || has("This chat is with")); assertTrue(compose.onNodeWithTag("agent-agent-0").getBoundsInRoot().top < compose.onNodeWithTag("recent-0").getBoundsInRoot().top)
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun atTwiceTheTextOnTheNarrowestPhone() {
        harness(); used(c(claude, "high"), c(haiku)); val m = screen(chat()); sheet(m, font = 2f)
        for (t in listOf("recent-0", "recent-1", "askOther-agent-1", "pickerDone")) { val b = compose.onNodeWithTag(t).performScrollTo().getBoundsInRoot(); assertTrue("$t $b", b.left.value >= 0f && b.right.value <= 320.5f && (b.bottom - b.top).value >= 47.9f) }
        compose.onNodeWithTag("recent-1").performScrollTo().performClick(); until { !open }; assertEquals(haiku, m.choice.model)
    }
}
