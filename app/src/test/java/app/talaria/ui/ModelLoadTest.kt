package app.talaria.ui

import androidx.compose.ui.test.hasTestTag
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.lifecycle.Lifecycle
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import app.talaria.api.ModelOptions
import app.talaria.api.ProviderOption
import app.talaria.chat.ModelCatalog
import app.talaria.fake.FakeHermes
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.ui.chat.liveLineText
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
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

/** #142: while AtomGPU's switcher loads another model, the live line says "Loading <model>…" in place of "Thinking…". */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ModelLoadTest : UiTest() {
    @get:Rule override val compose = createAndroidComposeRule<ComponentActivity>()
    private val local = FakeHermes()

    @After fun tearDown() { local.close() }

    private val base = RunUi("l", "a", "s", runId = "r", userText = "go", phase = RunPhase.Running)

    @Test fun theLineSaysLoadingOnlyWhereItWouldSayThinking() {
        assertEquals("Thinking…", liveLineText(base))
        assertEquals("Loading Glimmer 1.5…", liveLineText(base, loading = "Glimmer 1.5"))
        assertEquals("Writing the answer…", liveLineText(base.copy(answer = "Hi"), loading = "Glimmer 1.5"))
        assertEquals("Sending…", liveLineText(base.copy(phase = RunPhase.Sending), loading = "Glimmer 1.5"))
        assertEquals("Waiting for your approval", liveLineText(base.copy(phase = RunPhase.WaitingApproval), loading = "Glimmer 1.5"))
        // The title's thinking word doesn't change: it reads the line without a load.
        assertEquals(app.talaria.ui.chat.THINKING_WORDS[1], app.talaria.ui.chat.leadWord(base, 3_000, still = false))
    }

    @Test fun theModelIsNamedAsPeopleSayIt() {
        assertEquals("Glimmer 1.5", ModelCatalog.loadLabel("glimmer-1.5"))
        assertEquals("Qwen4-35b-a3b", ModelCatalog.loadLabel("qwen4-35b-a3b"))
        assertEquals("Model", ModelCatalog.loadLabel("org/model"))
    }

    @Test fun onlyAProviderWithItsOwnAddressIsAsked() {
        val o = ModelOptions(listOf(ProviderOption("custom", api_url = "http://100.64.0.10:8080/v1"), ProviderOption("openrouter")), model = "qwen4-35b-a3b", provider = "custom")
        assertTrue(ModelCatalog.switchable(o, "custom"))
        assertTrue("the agent's own provider", ModelCatalog.switchable(o, null))
        assertFalse(ModelCatalog.switchable(o, "openrouter"))
        assertFalse(ModelCatalog.switchable(null, "custom"))
        assertFalse(ModelCatalog.switchable(o.copy(providers = listOf(ProviderOption("custom", api_url = " "))), "custom"))
    }

    @Test fun theStatusIsAskedAtTheAgentsOwnAddress() {
        assertEquals("https://gpu.example.ts.net:8443/switch/status", app.talaria.api.HermesClient.switchStatusUrl("https://gpu.example.ts.net:8443/p/work/".toHttpUrl()).toString())
        assertEquals("https://gpu.example.ts.net:8443/switch/status", app.talaria.api.HermesClient.switchStatusUrl("https://gpu.example.ts.net:8443".toHttpUrl()).toString())
    }

    private lateinit var h: UiHarness

    private fun open() {
        val s = local.newSession("Web server")
        h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }
        compose.onNodeWithText("Web server").performClick()
        until { compose.onAllNodes(hasTestTag("composer")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("composer").performTextInput("Hi")
        compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        check(local.runs.values.single().sessionId == s.id)
        until { compose.onAllNodes(hasTestTag("liveLine")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun polls() = local.requests.count { it.path == "/switch/status" }
    private fun status(loading: String?) = buildJsonObject { put("current", "qwen4-35b-a3b"); put("swapping", loading != null); put("loading", loading); put("inflight", 0) }

    /** Acceptance: a load shows until the first output, then the usual line. Sending meanwhile works as for any running task. */
    @Test fun aLoadShowsUntilTheFirstOutput() {
        local.modelApiUrl = "http://100.64.0.10:8080/v1"
        local.switchStatus = status("glimmer-1.5")
        open()
        until { has("Loading Glimmer 1.5…") }
        assertFalse(has("Thinking…"))
        assertTrue("the switcher isn't sent the agent's key", local.requests.filter { it.path == "/switch/status" }.all { it.header("authorization") == null })
        // Item 2: the box still sends; the agent gets it as it would during any task.
        compose.onNodeWithTag("composer").performTextInput("also this")
        compose.onNodeWithTag("send").performClick()
        until { local.requests.any { it.path.endsWith("/steer") } }
        local.switchStatus = status(null)
        local.runs.values.single().delta("Hello")
        until { has("Writing the answer…") }
        assertFalse(has("Loading Glimmer 1.5…"))
    }

    /** Once the load is over the line goes back to "Thinking…" while it still thinks. */
    @Test fun theLineGoesBackWhenTheLoadEnds() {
        local.modelApiUrl = "http://100.64.0.10:8080/v1"
        local.switchStatus = status("glimmer-1.5")
        open()
        until { has("Loading Glimmer 1.5…") }
        local.switchStatus = status(null)
        until { has("Thinking…") }
    }

    /** FakeHermes, Homelab: no `api_url` on the row, so nothing is asked and nothing changes. */
    @Test fun anAgentWithoutTheAddressIsNeverAsked() {
        local.switchStatus = status("glimmer-1.5")
        open()
        until { has("Thinking…") }
        Thread.sleep(2_500)
        assertEquals(0, polls())
        assertTrue(has("Thinking…"))
    }

    /** A row with an address but no `/switch/status` (404): asked once, then never again, and the line is as today. */
    @Test fun aMissingEndpointIsAskedOnce() {
        local.modelApiUrl = "http://100.64.0.10:8080/v1"
        open()
        until { polls() == 1 }
        compose.mainClock.advanceTimeBy(6_000)
        Thread.sleep(2_500)
        compose.waitForIdle()
        assertEquals(1, polls())
        assertTrue(has("Thinking…"))
        assertNull(local.switchStatus)
    }

    private fun away() { compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED) }
    private fun back() { compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED) }
    /** Lets [ms] go by, on the screen's clock and the main thread's, with real time for the fake to answer. */
    private fun pass(ms: Long) { repeat((ms / 250).toInt()) { compose.mainClock.advanceTimeBy(250); ShadowLooper.idleMainLooper(); Thread.sleep(60) } }

    /**
     * Review r1, 2: the switcher sent its headers and stalls its body. Leaving the app hangs up on it at once (not at the read
     * timeout), and back in the app one asking starts straight away, never two at once.
     */
    @Test fun leavingDuringAStalledAnswerHangsUpAndBackOneAskingRuns() {
        local.modelApiUrl = "http://100.64.0.10:8080/v1"
        local.switchStall = true
        open()
        until { local.switchOpen.get() == 1 }
        away()
        until(2_000) { local.switchOpen.get() == 0 }
        back()
        until(3_000) { polls() == 2 && local.switchOpen.get() == 1 }
        pass(1_000)
        assertEquals(2, polls())
        assertEquals("never two askings at once", 1, local.switchMaxOpen)
    }

    /** Review r1, 3: under the full-screen outline, or behind the app lock, the chat isn't seen: nothing is asked; shown again, it asks again. */
    @Test fun aHiddenChatDoesntAsk() {
        local.modelApiUrl = "http://100.64.0.10:8080/v1"
        local.switchStatus = status("glimmer-1.5")
        open()
        until { has("Loading Glimmer 1.5…") }
        // Covered by the outline.
        compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Outline") }
        compose.onNodeWithText("Outline").performClick(); until { compose.onAllNodes(hasTestTag("outline")).fetchSemanticsNodes().isNotEmpty() }
        pass(500)
        val covered = polls()
        pass(5_000)
        assertEquals("nothing asked under the outline", covered, polls())
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        until { compose.onAllNodes(hasTestTag("outline")).fetchSemanticsNodes().isEmpty() }
        until { polls() > covered }
        // Behind the app lock.
        h.graph.locked.value = true
        pass(500)
        val locked = polls()
        pass(5_000)
        assertEquals("nothing asked behind the lock", locked, polls())
        h.graph.locked.value = false
        until { polls() > locked }
    }
}
