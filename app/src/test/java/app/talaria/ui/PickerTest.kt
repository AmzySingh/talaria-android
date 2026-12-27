package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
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
import org.robolectric.shadows.ShadowLooper

/** The picker always shows what's selected, and picks up models Hermes lists a moment later. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class PickerTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    private fun tag(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    private fun calls() = local.requests.filter { it.path == "/api/model/options" }
    private fun assertSummaryNotSelected() {
        val node = compose.onNodeWithTag("currentModel").fetchSemanticsNode()
        assertFalse("informational currentModel summary must not expose Selected semantics", SemanticsProperties.Selected in node.config)
    }
    private fun selectedModelRadios() = compose.onAllNodes(
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton) and isSelected() and
            SemanticsMatcher("a model's row, not an agent's") { it.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.startsWith("model-") == true }
    ).fetchSemanticsNodes()

    /** Opens an existing chat locked to [model] and its picker. */
    private fun openPicker(model: String?, noLastModel: Boolean = false) {
        local.newSession("Ops").model = model
        val h = UiHarness("Local" to local)
        if (noLastModel) {
            h.write { updateAgent("agent-0") { it.copy(lastModel = null, lastProvider = null) } }
            until { h.graph.agents.value.firstOrNull()?.let { it.lastModel == null } == true }
        }
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { compose.onAllNodes(hasText("Ops")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Ops").performClick()
        until { tag("composer") }
        compose.onNodeWithTag("picker").performClick()
        until { tag("pickerBody") }
    }

    @Test fun aModelTheAgentDidNotListIsStillShownInFullAsSelected() {
        val name = "vendor/a-very-long-model-name-that-would-not-fit-on-one-line-of-the-sheet-900k"
        openPicker(name)
        until { tag("model-anthropic/claude-haiku-5-5") }
        compose.onNodeWithTag("currentModel").assertTextEquals(name)
        assertSummaryNotSelected()
        assertEquals("unlisted model marks no catalog row selected", 0, selectedModelRadios().size)
    }

    @Test fun noChosenModelShowsTheAgentsDefault() {
        openPicker(null, noLastModel = true)
        until { tag("model-anthropic/claude-sonnet-5-5") }
        compose.onNodeWithTag("model-anthropic/claude-sonnet-5-5").assertIsSelected().assertTextEquals("claude-sonnet-5-5 · Default")
        assertFalse("its row says it", tag("currentModel"))
    }

    @Test fun theSelectedModelShowsWhileTheListLoads() {
        local.modelsDelayMs = 1500
        openPicker("vendor/m")
        compose.onNodeWithTag("currentModel").assertTextEquals("vendor/m")
        assertSummaryNotSelected()
    }

    @Test fun theSelectedModelShowsWhenTheListCannotBeLoaded() {
        local.modelsFail = true
        openPicker("vendor/m")
        until { compose.onAllNodes(hasText("Couldn't load the models", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("currentModel").assertTextEquals("vendor/m")
        assertSummaryNotSelected()
    }

    @Test fun modelsHermesListsAMomentLaterAppearWithoutATap() {
        // Opening the chat loads once; opening the picker asks again, then once more after the pause.
        val short = listOf("anthropic/claude-haiku-5-5")
        local.modelLists = listOf(short, short, listOf("vendor/gated") + short)
        openPicker("vendor/gated")
        until { calls().size == 2 && tag("model-anthropic/claude-haiku-5-5") }
        assertTrue(!tag("model-vendor/gated"))
        until(20_000) { tag("model-vendor/gated") }
        assertEquals(3, calls().size)
        assertTrue(calls().none { "refresh" in it.query })
        compose.onNodeWithTag("model-vendor/gated").assertIsSelected(); assertFalse("its row says it", tag("currentModel"))
    }

    @Test fun theModelInTheListIsSaidOnceByItsRow() {
        val longName = "vendor/a-very-long-model-name-that-would-not-fit-on-one-line-of-the-sheet-900k"
        local.modelLists = listOf(listOf(longName, "anthropic/claude-sonnet-5-5", "anthropic/claude-haiku-5-5"))
        openPicker(longName)
        until { tag("model-$longName") && tag("model-anthropic/claude-haiku-5-5") }

        assertFalse("no summary above it", tag("currentModel"))

        // Selection check and selected radio state show on the selected row in the model list only.
        val chosenRow = compose.onNodeWithTag("model-$longName")
        val otherRow = compose.onNodeWithTag("model-anthropic/claude-haiku-5-5")
        chosenRow.assertIsSelected()
        otherRow.assertIsNotSelected()
        assertEquals(Role.RadioButton, chosenRow.fetchSemanticsNode().config[SemanticsProperties.Role])
        assertEquals(Role.RadioButton, otherRow.fetchSemanticsNode().config[SemanticsProperties.Role])
        assertEquals("exactly one radio row selected", 1, selectedModelRadios().size)
        assertEquals(1, compose.onAllNodes(hasTestTag("modelCheck-$longName"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertTrue(compose.onAllNodes(hasTestTag("modelCheck-anthropic/claude-haiku-5-5"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test fun defaultModelIsCheckedInTheModelListWhenChatHasNoExplicitModel() {
        openPicker(null, noLastModel = true)
        until { tag("model-anthropic/claude-sonnet-5-5") }
        assertFalse(tag("currentModel"))
        val chosenRow = compose.onNodeWithTag("model-anthropic/claude-sonnet-5-5")
        chosenRow.assertIsSelected()
        assertEquals(Role.RadioButton, chosenRow.fetchSemanticsNode().config[SemanticsProperties.Role])
        assertEquals("exactly one radio row selected", 1, selectedModelRadios().size)
        assertEquals(1, compose.onAllNodes(hasTestTag("modelCheck-anthropic/claude-sonnet-5-5"), useUnmergedTree = true).fetchSemanticsNodes().size)
        compose.onNodeWithTag("model-anthropic/claude-haiku-5-5").assertIsNotSelected()
    }

    @Test fun doneAndEffortStayReachableWithALongModelListAndTappingAModelKeepsPickerOpen() {
        val many = (1..25).map { "anthropic/claude-model-$it" }
        local.modelLists = listOf(many)
        openPicker("anthropic/claude-model-1")
        until { tag("model-anthropic/claude-model-1") }

        // Done and Thinking are immediately visible on screen without scrolling past 25 models.
        val done = compose.onNodeWithTag("pickerDone")
        done.assertIsDisplayed()
        val doneBounds = done.getBoundsInRoot()
        assertTrue("Done stays within 844dp viewport and >= 48dp tall: $doneBounds",
            doneBounds.bottom.value <= 844.5f && (doneBounds.bottom - doneBounds.top).value >= 48f)
        compose.onNodeWithText("High").assertIsDisplayed()

        // Tapping another model keeps the picker open so reasoning effort can also be chosen.
        compose.onNodeWithTag("model-anthropic/claude-model-2").performClick()
        until { compose.onAllNodes(hasTestTag("modelCheck-anthropic/claude-model-2"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("model-anthropic/claude-model-2").assertIsSelected()
        compose.onNodeWithTag("model-anthropic/claude-model-1").assertIsNotSelected()
        compose.onNodeWithTag("pickerDone").assertIsDisplayed()
        compose.onNodeWithText("High").performClick()
        compose.waitForIdle()
        chosen(compose.onNodeWithText("High"), true)

        // Done closes the picker cleanly after both choices.
        compose.onNodeWithTag("pickerDone").performClick()
        until { !tag("pickerBody") }
        assertTrue(tag("composer"))
    }

    /** SEND-8: with no effort chosen the agent's own setting is used, so that is what shows; and it can be gone back to. */
    @Test fun withNoEffortChosenTheAgentsOwnShowsAndCanBeGoneBackTo() {
        openPicker("anthropic/claude-sonnet-5-5"); until { tag("model-anthropic/claude-sonnet-5-5") }
        chosen(compose.onNodeWithText("Agent's own"), true); chosen(compose.onNodeWithText("Medium"), false)
        compose.onNodeWithText("High").performClick(); compose.waitForIdle(); chosen(compose.onNodeWithText("High"), true)
        compose.onNodeWithText("Agent's own").performClick(); compose.waitForIdle(); chosen(compose.onNodeWithText("Agent's own"), true)
        compose.onNodeWithTag("pickerDone").performClick(); until { !tag("pickerBody") }
        compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        assertFalse("no effort is sent", "model_options" in local.requests("POST", "/v1/runs").single().json())
    }

    /** SEND-16, UX-8: in an existing chat only the chat's own agent is offered, and it says which one that is (WRITE-4: in words, at the bottom). */
    @Test fun anExistingChatStaysWithItsAgentAndTheOthersCanBeAsked() {
        val cloud = FakeHermes()
        try {
            local.newSession("Ops")
            val h = UiHarness("Local" to local, "Cloud" to cloud)
            compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
            until { has("Ops") }; compose.onNodeWithText("Ops").performClick(); until { tag("picker") }
            compose.onNodeWithTag("picker").performClick(); until { tag("pickerBody") }
            assertTrue(has("This chat is with Local.")); assertFalse("nothing to switch it with", tag("agent-agent-0") || tag("agent-agent-1"))
            compose.onNodeWithTag("askOther-agent-1").assertTextEquals("Ask Cloud instead"); assertFalse(tag("askOther-agent-0"))
        } finally { cloud.close() }
    }

    /** SEND-16: "Refresh" is a full-size button, and a provider's heading says whether it is open; one that can't close isn't a button. */
    @Test fun refreshIsLargeEnoughAndProviderHeadingsSayIfTheyAreOpen() {
        fun provider(slug: String, name: String, vararg models: String) = buildJsonObject { put("slug", slug); put("name", name); put("models", buildJsonArray { models.forEach { add(JsonPrimitive(it)) } }) }
        local.customModelOptions = buildJsonObject { put("model", "a/one"); put("provider", "first"); put("providers", buildJsonArray { add(provider("first", "First", "a/one")); add(provider("second", "Second", "b/two")) }) }
        openPicker("a/one"); until { tag("model-a/one") }
        val b = compose.onNodeWithText("Refresh").fetchSemanticsNode()
        assertTrue("${b.size}", b.size.height / 2 >= 48); assertEquals(Role.Button, b.config[SemanticsProperties.Role])
        fun head(t: String) = compose.onNode(hasText(t, substring = true) and !hasTestTag("currentModel"))
        fun heading(t: String) = head(t).performScrollTo().fetchSemanticsNode()
        assertFalse("always open: nothing to tap", androidx.compose.ui.semantics.SemanticsActions.OnClick in heading("First").config)
        assertEquals("Collapsed", heading("Second").config.getOrElseNullable(SemanticsProperties.StateDescription) { null })
        head("Second").performClick(); until { tag("model-b/two") }
        assertEquals("Expanded", heading("Second").config.getOrElseNullable(SemanticsProperties.StateDescription) { null })
    }

    @Test fun withThreeOrMoreAgentsAskAnotherAgentLetsUserChooseAnyOtherAndOpensNewChat() {
        val cloud = FakeHermes()
        val lab = FakeHermes()
        try {
            with(local) {
                newSession("Ops").also {
                    it.addMessage(msg("user", "Check disk health on the cluster"))
                    it.addMessage(msg("assistant", "All disks look healthy."))
                }
            }
            val h = UiHarness("Local" to local, "Cloud" to cloud, "Lab" to lab)
            compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
            until { has("Ops") }
            compose.onNodeWithText("Ops").performClick()
            until { has("All disks look healthy.") }
            compose.onNodeWithTag("picker").performClick()
            until { tag("pickerBody") }

            // Nothing here switches this existing chat's agent; both others can be asked.
            assertTrue(has("This chat is with Local."))
            val cloudChoice = compose.onNodeWithTag("askOther-agent-1")
            val labChoice = compose.onNodeWithTag("askOther-agent-2")
            cloudChoice.assertIsDisplayed()
            labChoice.assertIsDisplayed()
            assertTrue(labChoice.getBoundsInRoot().let { (it.bottom - it.top).value >= 48f })

            // Choosing Lab shows what goes to Lab (KEEP-3), then opens a new chat with Lab prefilled and sends nothing.
            labChoice.performClick()
            until { tag("opinionOpen") }; compose.waitForIdle()
            assertTrue(has("Ask another agent"))
            compose.onNodeWithTag("opinionOpen").performClick()
            until { has("Lab is ready") }
            assertTrue(has("Check disk health on the cluster"))
            assertTrue("nothing auto-sent to Lab", lab.runs.isEmpty())
            assertTrue("nothing auto-sent to Cloud", cloud.runs.isEmpty())
            assertTrue("nothing auto-sent to Local", local.runs.isEmpty())
        } finally {
            cloud.close()
            lab.close()
        }
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi")
    fun narrowLargeTextPickerKeepsDoneAndMultiAgentChoicesWithinBounds() {
        val cloud = FakeHermes()
        val lab = FakeHermes()
        try {
            local.modelLists = listOf((1..20).map { "anthropic/claude-model-$it" })
            local.newSession("Ops")
            val h = UiHarness("Local" to local, "Cloud Production Cluster" to cloud, "Lab Agent" to lab)
            compose.setContent {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, 2f)) {
                    TalariaTheme { TalariaRoot(h.graph) }
                }
            }
            until { has("Ops") }
            compose.onNodeWithText("Ops").performClick()
            until { tag("picker") }
            compose.onNodeWithTag("picker").performClick()
            until { tag("pickerBody") && tag("pickerDone") && tag("model-anthropic/claude-model-1") }

            val doneBounds = compose.onNodeWithTag("pickerDone").getBoundsInRoot()
            assertTrue("Done fits within 320x640 at 2x font: $doneBounds",
                doneBounds.left.value >= 0f && doneBounds.right.value <= 320.5f &&
                    doneBounds.bottom.value <= 640.5f && (doneBounds.bottom - doneBounds.top).value >= 48f)
            val cloudBounds = compose.onNodeWithTag("askOther-agent-1").getBoundsInRoot()
            assertTrue("Long multi-agent choice fits width at 320dp 2x: $cloudBounds",
                cloudBounds.left.value >= 0f && cloudBounds.right.value <= 320.5f && (cloudBounds.bottom - cloudBounds.top).value >= 48f)
            val labBounds = compose.onNodeWithTag("askOther-agent-2").getBoundsInRoot()
            assertTrue("Multi-agent choice fits width at 320dp 2x: $labBounds",
                labBounds.left.value >= 0f && labBounds.right.value <= 320.5f && (labBounds.bottom - labBounds.top).value >= 48f)

            // The model list remains interactive.
            compose.onNodeWithTag("model-anthropic/claude-model-10").performScrollTo().performClick()
            until { compose.onAllNodes(hasTestTag("modelCheck-anthropic/claude-model-10"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("model-anthropic/claude-model-10").assertIsSelected()
        } finally {
            cloud.close()
            lab.close()
        }
    }

    /** #151 B1: short landscape / small window at 2x text collapses to single scroll so models, effort and Done all remain reachable. */
    @Test @Config(qualifiers = "w320dp-h240dp-night-xhdpi")
    fun shortScreenPickerKeepsModelsEffortAndDoneReachable() {
        val many = (1..20).map { "anthropic/claude-model-$it" }
        local.modelLists = listOf(many)
        val sess = local.newSession("Ops").apply { model = "anthropic/claude-model-1" }
        val h = UiHarness("Local" to local)
        val chatModel = app.talaria.chat.ChatModel(
            h.graph, h.graph.scope, app.talaria.ui.common.Toaster(), "agent-0",
            app.talaria.api.SessionDto(id = sess.id, title = "Ops", model = "anthropic/claude-model-1"),
        )
        var dismissed = false
        compose.setContent {
            val d = LocalDensity.current
            var open by remember { mutableStateOf(true) }
            val agents by h.graph.agents.collectAsState()
            val health by h.graph.health.status.collectAsState()
            CompositionLocalProvider(LocalDensity provides Density(d.density, 2f)) {
                TalariaTheme {
                    if (open) app.talaria.ui.chat.PickerSheet(
                        h.graph, chatModel, agents, health,
                        onDismiss = { dismissed = true; open = false },
                        onAskOther = {},
                    )
                }
            }
        }
        until { tag("pickerBody") && tag("model-anthropic/claude-model-15") }

        // Scrolling viewport retains positive usable height instead of collapsing to 0 dp under the effort footer.
        val bodyBounds = compose.onNodeWithTag("pickerBody").getBoundsInRoot()
        assertTrue("short-screen picker viewport has positive usable height: $bodyBounds",
            (bodyBounds.bottom - bodyBounds.top).value >= 120f)

        // User can scroll to a model, select it, change effort, and dismiss with Done.
        compose.onNodeWithTag("model-anthropic/claude-model-15").performScrollTo()
        val rowBounds = compose.onNodeWithTag("model-anthropic/claude-model-15").getBoundsInRoot()
        assertTrue("scrolled model row has positive visible height inside 240dp window: $rowBounds",
            rowBounds.bottom.value > 0f && rowBounds.top.value < 240f && (rowBounds.bottom - rowBounds.top).value >= 48f)
        compose.onNodeWithTag("model-anthropic/claude-model-15").performClick()
        until { compose.onAllNodes(hasTestTag("modelCheck-anthropic/claude-model-15"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("model-anthropic/claude-model-15").assertIsSelected()

        compose.onNodeWithText("High").performScrollTo().performClick()
        compose.waitForIdle()
        chosen(compose.onNodeWithText("High"), true)

        compose.onNodeWithTag("pickerDone").performScrollTo().performClick()
        until { dismissed && !tag("pickerBody") }
        assertTrue("Done dismissed the short-screen picker", dismissed)
    }

    /** #151 B1: landscape window with reduced height (keyboard visible for model search) keeps search, models, effort and Done reachable. */
    @Test @Config(qualifiers = "w640dp-h240dp-night-xhdpi")
    fun landscapePickerWithSearchKeepsModelsEffortAndDoneReachable() {
        val many = (1..20).map { "anthropic/claude-model-$it" }
        local.modelLists = listOf(many)
        val sess = local.newSession("Ops").apply { model = "anthropic/claude-model-1" }
        val h = UiHarness("Local" to local)
        val chatModel = app.talaria.chat.ChatModel(
            h.graph, h.graph.scope, app.talaria.ui.common.Toaster(), "agent-0",
            app.talaria.api.SessionDto(id = sess.id, title = "Ops", model = "anthropic/claude-model-1"),
        )
        var dismissed = false
        compose.setContent {
            var open by remember { mutableStateOf(true) }
            val agents by h.graph.agents.collectAsState()
            val health by h.graph.health.status.collectAsState()
            TalariaTheme {
                if (open) app.talaria.ui.chat.PickerSheet(
                    h.graph, chatModel, agents, health,
                    onDismiss = { dismissed = true; open = false },
                    onAskOther = {},
                )
            }
        }
        until { tag("modelSearch") }

        compose.onNodeWithTag("modelSearch").performScrollTo().performClick()
        compose.onNodeWithTag("modelSearch").performTextInput("model-17")
        until { tag("model-anthropic/claude-model-17") }
        compose.onNodeWithTag("model-anthropic/claude-model-17").performScrollTo().performClick()
        until { compose.onAllNodes(hasTestTag("modelCheck-anthropic/claude-model-17"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("model-anthropic/claude-model-17").assertIsSelected()
        compose.onNodeWithText("High").performScrollTo().performClick()
        compose.waitForIdle()
        chosen(compose.onNodeWithText("High"), true)
        compose.onNodeWithTag("pickerDone").performScrollTo().performClick()
        until { dismissed && !tag("pickerBody") }
        assertTrue("Done dismissed the landscape picker", dismissed)
    }

    /** The picker of a new chat with the first of these agents, by itself. */
    private fun newChatPicker(vararg agents: Pair<String, FakeHermes>): UiHarness {
        val h = UiHarness(*agents); val m = app.talaria.chat.ChatModel(h.graph, h.graph.scope, app.talaria.ui.common.Toaster(), "agent-0", null)
        compose.setContent {
            val all by h.graph.agents.collectAsState(); val health by h.graph.health.status.collectAsState()
            TalariaTheme { app.talaria.ui.chat.PickerSheet(h.graph, m, all, health, onDismiss = {}, onAskOther = {}) }
        }
        return h
    }
    private fun search(words: String) = compose.onNodeWithTag("modelSearch").performScrollTo().performTextInput(words)

    /** The search was for the other agent's models: with fewer of them there is no box to clear it in. */
    @Test fun aModelSearchGoesWithTheAgentItWasFor() {
        val cloud = FakeHermes()
        try {
            local.modelLists = listOf((1..20).map { "vendor/model-$it" }); cloud.modelLists = listOf(listOf("other/a", "other/b", "other/c"))
            val h = newChatPicker("Local" to local, "Cloud" to cloud); until { tag("modelSearch") }
            search("model-7"); until { !tag("model-vendor/model-12") }
            compose.onNodeWithTag("agent-agent-1").performScrollTo().performClick(); until { h.graph.models.options.value["agent-1"] != null }; compose.waitForIdle()
            assertFalse(tag("modelSearch")); assertFalse(has("No model matches"))
            for (m in listOf("a", "b", "c")) assertTrue(m, tag("model-other/$m"))
            compose.onNodeWithTag("agent-agent-0").performScrollTo().performClick(); until { tag("modelSearch") }
            assertTrue("nor is it there on the way back", tag("model-vendor/model-12"))
        } finally { cloud.close() }
    }

    @Test fun aListThatBecameShortIsShownWhole() {
        local.modelLists = listOf((1..20).map { "vendor/model-$it" }); newChatPicker("Local" to local); until { tag("modelSearch") }
        search("model-7"); until { !tag("model-vendor/model-12") }
        local.modelLists = listOf(listOf("vendor/model-1", "vendor/model-2")); compose.onNodeWithText("Refresh").performScrollTo().performClick()
        until { !tag("modelSearch") }; compose.waitForIdle()
        assertTrue(tag("model-vendor/model-1") && tag("model-vendor/model-2")); assertFalse(has("No model matches"))
    }

    /** The old list stays, and it is said that it is the old one. */
    @Test fun aRefreshThatFailedSaysSo() {
        newChatPicker("Local" to local); until { tag("model-anthropic/claude-haiku-5-5") }; assertFalse(has("Couldn't refresh"))
        local.modelsFail = true; compose.onNodeWithText("Refresh").performScrollTo().performClick()
        until { has("Couldn't refresh. This is the last list.") }; assertTrue(tag("model-anthropic/claude-haiku-5-5"))
        local.modelsFail = false; until { has("Refresh") && !has("Refreshing") }; compose.onNodeWithText("Refresh").performScrollTo().performClick()
        until { !has("Refreshing") && !has("Couldn't refresh") }; assertTrue(tag("model-anthropic/claude-haiku-5-5"))
    }

    /** #151 B3: default model offered by two providers with null top-level provider checks only the is_current provider. */
    @Test fun defaultModelSharedAcrossProvidersChecksOnlyCurrentProvider() {
        local.customModelOptions = buildJsonObject {
            put("model", "shared-model")
            put("providers", buildJsonArray {
                add(buildJsonObject {
                    put("slug", "a"); put("name", "Provider A"); put("is_current", true); put("authenticated", true)
                    put("models", buildJsonArray { add(JsonPrimitive("shared-model")); add(JsonPrimitive("only-a")) })
                })
                add(buildJsonObject {
                    put("slug", "b"); put("name", "Provider B"); put("is_current", false); put("authenticated", true)
                    put("models", buildJsonArray { add(JsonPrimitive("shared-model")); add(JsonPrimitive("only-b")) })
                })
            })
        }
        openPicker(null, noLastModel = true)
        until { compose.onAllNodes(hasText("Provider A")).fetchSemanticsNodes().isNotEmpty() && tag("model-shared-model") }

        assertFalse("its row says it", tag("currentModel"))
        // Provider B is collapsed initially (not auto-opened as chosenHere).
        assertFalse("Provider B should stay collapsed when Provider A is current", tag("model-only-b"))

        // Expand Provider B so both shared-model rows are visible at once.
        compose.onNodeWithText("Provider B · 2").performClick()
        until { tag("model-only-b") }

        val rows = compose.onAllNodes(hasTestTag("model-shared-model")).fetchSemanticsNodes()
        assertEquals("both providers' rows for shared-model are visible", 2, rows.size)
        assertTrue("all model rows expose RadioButton role", rows.all { it.config[SemanticsProperties.Role] == Role.RadioButton })
        assertEquals("exactly one radio row selected across providers", 1, selectedModelRadios().size)
        assertEquals("exactly one selection checkmark across providers", 1,
            compose.onAllNodes(hasTestTag("modelCheck-shared-model"), useUnmergedTree = true).fetchSemanticsNodes().size)

        val rowA = compose.onNode(hasAnyAncestor(hasTestTag("provider-a")) and hasTestTag("model-shared-model"))
        val rowB = compose.onNode(hasAnyAncestor(hasTestTag("provider-b")) and hasTestTag("model-shared-model"))
        rowA.assertIsSelected()
        rowB.assertIsNotSelected()

        // Selecting Provider B's row moves the single selection cleanly from A to B.
        rowB.performClick()
        compose.waitForIdle()
        rowB.assertIsSelected()
        rowA.assertIsNotSelected()
        assertEquals("still exactly one radio row selected", 1, selectedModelRadios().size)
        assertEquals("still exactly one checkmark", 1,
            compose.onAllNodes(hasTestTag("modelCheck-shared-model"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    /** #151 B3: when two providers share the default model and neither is_current, neither row is falsely marked selected. */
    @Test fun ambiguousSharedDefaultModelMarksNeitherProviderSelected() {
        local.customModelOptions = buildJsonObject {
            put("model", "shared-model")
            put("providers", buildJsonArray {
                add(buildJsonObject {
                    put("slug", "a"); put("name", "Provider A"); put("is_current", false); put("authenticated", true)
                    put("models", buildJsonArray { add(JsonPrimitive("shared-model")); add(JsonPrimitive("only-a")) })
                })
                add(buildJsonObject {
                    put("slug", "b"); put("name", "Provider B"); put("is_current", false); put("authenticated", true)
                    put("models", buildJsonArray { add(JsonPrimitive("shared-model")); add(JsonPrimitive("only-b")) })
                })
            })
        }
        openPicker(null, noLastModel = true)
        until { tag("model-only-a") }
        compose.onNodeWithText("Provider B · 2").performClick()
        until { tag("model-only-b") }

        assertSummaryNotSelected()
        assertEquals("ambiguous shared default marks zero radio rows selected", 0, selectedModelRadios().size)
        assertEquals("ambiguous shared default draws zero checkmarks", 0,
            compose.onAllNodes(hasTestTag("modelCheck-shared-model"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
