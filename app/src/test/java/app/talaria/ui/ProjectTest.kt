package app.talaria.ui

import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.ui.test.*
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.fake.str
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class, shadows = [NoMagnifier::class])
class ProjectTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val other = FakeHermes()
    private val menu = FakeTextMenu()
    private lateinit var h: UiHarness
    private val shown = mutableStateOf<UiHarness?>(null)
    private lateinit var a: FakeHermes.Session
    private lateinit var b: FakeHermes.Session
    @After fun close() { local.close(); other.close() }
    private fun tag(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    private fun tap(t: String) { compose.onNodeWithText(t).performClick(); compose.waitForIdle() }
    private fun openProjects() { compose.fromListMenu("Projects"); listed() }
    /** The saved projects are opened off the main thread: on screen a moment after the screen itself. */
    private fun listed(vararg names: String) { until { has("New project") && !has("Loading projects…") && names.all { has(it) } }; compose.waitForIdle() }
    private fun posts() = (local.requests + other.requests).count { it.method == "POST" }
    private lateinit var held: HeldStore
    private lateinit var backs: androidx.activity.OnBackPressedDispatcher
    private var stored: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>? = null
    private fun start(wrapCipher: (app.talaria.data.SecretCipher) -> app.talaria.data.SecretCipher = { it }, seed: () -> Unit = {}) {
        a = with(local) { newSession("Storage check").also { it.addMessage(msg("user", "Inspect bays")); it.addMessage(msg("assistant", "Private finding about the disks.")) } }
        b = with(other) { newSession("Drive quotes").also { it.addMessage(msg("user", "Compare prices")); it.addMessage(msg("assistant", "The quoted price is 400.")) } }
        seed()
        h = UiHarness("Homelab" to local, "AtomGPU" to other, wrap = { stored = it; HeldStore(it).also { s -> held = s } }, wrapCipher = wrapCipher)
        until { h.graph.agents.value.size == 2 }
        shown.value = h
        compose.setContent { backs = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher; shown.value?.let { host -> key(host.graph) { CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides menu) { TalariaTheme { TalariaRoot(host.graph) } } } } }
        until { has("Storage check") && has("Drive quotes") }
        openProjects(); tap("New project")
        compose.onNodeWithTag("projectName").performTextInput("Replace the NAS")
        tap("Homelab · Storage check"); tap("AtomGPU · Drive quotes"); tap("Create project")
        until { tag("projectHeader") && has("Private finding") }
        assertEquals("Linking existing chats never writes to either agent", 0, posts())
    }
    @Test fun linkedChatsSwipeUnderOneHeaderAndDecisionsStayOnThePhone() {
        start()
        val n = posts()
        tap("Owner decisions")
        compose.onNodeWithTag("projectDecisionEdit").performTextInput("Keep the old disks until Friday")
        tap("Save decisions")
        until { !tag("projectDecisionEdit") && has("Keep the old disks until Friday") }
        compose.onNodeWithTag("projectPager").performTouchInput { swipeLeft() }
        until { has("The quoted price is 400.") }
        compose.onNodeWithTag("projectHeader").assertTextEquals("Replace the NAS")
        chosen(compose.onNodeWithTag("projectTab-1"), true)
        assertTrue(has("Keep the old disks until Friday"))
        assertEquals(n, posts())
        // Reopen from the saved list: links and owner decisions survive leaving the room.
        compose.onNodeWithText("Projects", substring = false).performClick()
        listed("Replace the NAS"); tap("Replace the NAS")
        until { has("Keep the old disks until Friday") }
        assertEquals(n, posts())
    }
    /** The agent took a model picked in the project's chat: opened from its row in the list, before anything new is read, the chat has it. */
    @Test fun aModelPickedInAProjectIsInTheChatsRow() {
        start(); val haiku = "anthropic/claude-haiku-5-5"
        fun model() = h.graph.runs.shownBy(app.talaria.data.chatKey("agent-0", a.id)).single() as app.talaria.chat.ChatModel
        until { !model().refreshing }; compose.runOnUiThread { model().pickModel(haiku, "openrouter") }; until { a.model == haiku && h.graph.agents.value.first { it.id == "agent-0" }.lastModel == haiku }; until { h.graph.picksOf("agent-0", a.id).waiting.isEmpty() }
        // Another chat had another model since: what the row says counts, not the last one used.
        h.write { updateAgent("agent-0") { it.copy(lastModel = "anthropic/claude-sonnet-5-5") } }; until { h.graph.agents.value.first { it.id == "agent-0" }.lastModel != haiku }
        local.sessionDelayMs = 20_000; local.listDelayMs = 20_000
        compose.runOnUiThread { backs.onBackPressed() }; listed("Replace the NAS"); compose.runOnUiThread { backs.onBackPressed() }; until { has("Storage check") && !tag("projectHeader") }; compose.waitForIdle()
        tap("Storage check"); until { h.graph.runs.shownBy(app.talaria.data.chatKey("agent-0", a.id)).size == 1 && tag("composer") }
        assertEquals(haiku, model().choice.model)
    }
    @Test fun passAcrossRequiresAnEditablePreviewAndNeverSendsFromTheProject() {
        start()
        val n = posts()
        val target = chatKey("agent-1", b.id)
        compose.runOnUiThread { h.graph.drafts.setText(target, "My existing draft") }
        tap("Send to AtomGPU…")
        assertTrue(has("AtomGPU") && has("Drive quotes"))
        compose.onNodeWithTag("projectPassEdit").performTextInput("Private details")
        tap("Cancel"); tap("Discard")
        assertEquals("My existing draft", h.graph.drafts[target].text)
        tap("Send to AtomGPU…")
        compose.onNodeWithTag("projectPassEdit").performTextInput("Approved excerpt only")
        tap("Add to other chat")
        until { h.graph.drafts[target].text.contains("Approved excerpt only") }
        assertEquals("My existing draft\n\nApproved excerpt only", h.graph.drafts[target].text)
        assertFalse(h.graph.drafts[target].text.contains("Private"))
        assertEquals(n, posts())
    }
    @Test fun selectedWordsOpenTheGateWithoutTouchingTheOtherDraft() {
        start()
        val n = posts()
        compose.onNodeWithText("Private finding", substring = true).performTouchInput { longClick() }
        until { menu.shown != null }
        compose.runOnUiThread {
            val item = menu.shown!!.data().components.filterIsInstance<TextContextMenuItem>().single { it.label == "Send to AtomGPU…" }
            menu.choose(item.key)
        }
        until { tag("projectPassEdit") }
        val preview = compose.onNodeWithTag("projectPassEdit").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
        assertTrue(preview, preview.isNotBlank() && preview in "Private finding about the disks.")
        assertEquals("", h.graph.drafts[chatKey("agent-1", b.id)].text)
        assertEquals(n, posts())
        tap("Cancel")
        // Review r1 (with #154 Pinboard): in a project, "Send to …" comes right after Ask, ahead of Save and Find in steps.
        compose.onNodeWithText("Private finding", substring = true).performTouchInput { longClick() }
        until { menu.shown != null }
        val keys = compose.runOnUiThread { menu.shown!!.data().components.filterIsInstance<TextContextMenuItem>().map { it.key } }
        assertEquals(keys.toString(), keys.indexOf(app.talaria.ui.common.AskItem) + 1, keys.indexOf(app.talaria.ui.common.PassAcrossItem))
    }
    @Test fun projectsAndDecisionsSurviveRestartEncrypted() {
        start()
        tap("Owner decisions")
        compose.onNodeWithTag("projectDecisionEdit").performTextInput("Wait for the private discount")
        tap("Save decisions")
        until { !tag("projectDecisionEdit") && has("Wait for the private discount") }
        val raw = java.io.File(h.folder, "prefs.preferences_pb").readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(raw.contains("Replace the NAS"))
        assertFalse(raw.contains("Wait for the private discount"))
        assertFalse(raw.contains("Drive quotes"))
        val fresh = UiHarness(restartOf = h)
        until { fresh.graph.agents.value.size == 2 }
        compose.runOnIdle { shown.value = fresh }
        until { tag("listMenu") && has("Storage check") }
        openProjects(); until { has("Replace the NAS") }; tap("Replace the NAS")
        until { has("Wait for the private discount") }
        assertTrue(local.runs.isEmpty() && other.runs.isEmpty())
    }
    @Test fun removingEitherAgentRemovesItsProjectsAndDecisions() {
        start()
        var removed = false
        h.scope.launch { removed = h.graph.removeAgent("agent-1") }
        until { removed && has("This project is no longer available.") }
        tap("Projects"); until { has("New project") }
        assertFalse(has("Replace the NAS"))
        assertTrue(local.runs.isEmpty() && other.runs.isEmpty())
    }
    @Test fun aChangedDestinationCannotReceiveAnOlderPreview() {
        start()
        tap("Send to AtomGPU…")
        compose.onNodeWithTag("projectPassEdit").performTextInput("Allowed for the original address")
        var changed = false
        h.scope.launch { h.graph.store.updateAgent("agent-1") { it.copy(baseUrl = local.baseUrl) }; changed = true }
        until { changed && has("The destination changed.") }
        compose.onNodeWithText("Add to other chat").assertIsNotEnabled()
        assertEquals("", h.graph.drafts[chatKey("agent-1", b.id)].text)
        assertTrue(local.runs.isEmpty() && other.runs.isEmpty())
    }
    @Test fun theAppLockHidesTheProjectAndItsPassPreview() {
        start()
        tap("Send to AtomGPU…")
        compose.onNodeWithTag("projectPassEdit").performTextInput("Private excerpt")
        compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }
        until { !tag("projectPassEdit") && !has("Replace the NAS") }
        assertEquals("", h.graph.drafts[chatKey("agent-1", b.id)].text)
        assertTrue(local.runs.isEmpty() && other.runs.isEmpty())
    }

    @Test fun deletingALinkedChatOnThePhoneRemovesTheProject() {
        start()
        var deleted = false
        h.scope.launch { h.graph.store.dropChat(chatKey("agent-0", a.id)); deleted = true }
        until { deleted && has("This project is no longer available.") }
        assertTrue(local.runs.isEmpty() && other.runs.isEmpty())
    }
    @Test fun removingAProjectAsksFirstAndLeavesBothChatsAlone() {
        start()
        val n = posts()
        tap("Remove project"); tap("Cancel")
        compose.onNodeWithTag("projectHeader").assertTextEquals("Replace the NAS")
        tap("Remove project"); tap("Remove")
        until { has("New project") && !has("Replace the NAS") }
        assertTrue(local.sessions.containsKey(a.id) && other.sessions.containsKey(b.id))
        assertEquals(n, posts())
    }
    @Test fun selectedReferencesAreNeutralisedInPassAcrossPreview() {
        a = with(local) { newSession("Storage check").also { it.addMessage(msg("user", "Inspect")); it.addMessage(msg("assistant", "Check @file:/etc/passwd and @diff")) } }
        b = with(other) { newSession("Drive quotes").also { it.addMessage(msg("user", "Quote")); it.addMessage(msg("assistant", "400.")) } }
        h = UiHarness("Homelab" to local, "AtomGPU" to other)
        until { h.graph.agents.value.size == 2 }
        shown.value = h
        compose.setContent { shown.value?.let { host -> key(host.graph) { CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides menu) { TalariaTheme { TalariaRoot(host.graph) } } } } }
        until { has("Storage check") && has("Drive quotes") }
        openProjects(); tap("New project")
        compose.onNodeWithTag("projectName").performTextInput("Replace the NAS")
        tap("Homelab · Storage check"); tap("AtomGPU · Drive quotes"); tap("Create project")
        until { tag("projectHeader") && has("Check @file:/etc/passwd") }
        compose.onNodeWithText("Check @file:/etc/passwd", substring = true).performTouchInput { longClick() }
        until { menu.shown != null }
        compose.runOnUiThread {
            val all = menu.shown!!.data().components.filterIsInstance<TextContextMenuItem>()
            menu.choose(all.single { it.label == "Select all" }.key)
        }
        compose.waitForIdle()
        compose.runOnUiThread {
            val all = menu.shown!!.data().components.filterIsInstance<TextContextMenuItem>()
            menu.choose(all.single { it.label == "Send to AtomGPU…" }.key)
        }
        until { tag("projectPassEdit") }
        val preview = compose.onNodeWithTag("projectPassEdit").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
        assertTrue(preview, preview.contains("＠file:/etc/passwd") && preview.contains("＠diff"))
        assertFalse(preview, preview.contains("@file:") || preview.contains("@diff"))
        assertEquals("", h.graph.drafts[chatKey("agent-1", b.id)].text)
        tap("Cancel")
    }
    @Test fun twoChatsOnTheSameAgentCannotFormAProject() {
        a = with(local) { newSession("Storage check").also { it.addMessage(msg("user", "A")); it.addMessage(msg("assistant", "B")) } }
        val a2 = with(local) { newSession("Second local chat").also { it.addMessage(msg("user", "C")); it.addMessage(msg("assistant", "D")) } }
        b = with(other) { newSession("Drive quotes").also { it.addMessage(msg("user", "E")); it.addMessage(msg("assistant", "F")) } }
        h = UiHarness("Homelab" to local, "AtomGPU" to other)
        until { h.graph.agents.value.size == 2 }
        shown.value = h
        compose.setContent { shown.value?.let { host -> key(host.graph) { CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides menu) { TalariaTheme { TalariaRoot(host.graph) } } } } }
        until { has("Storage check") && has("Second local chat") && has("Drive quotes") }
        openProjects(); tap("New project")
        compose.onNodeWithTag("projectName").performTextInput("Same agent test")
        tap("Homelab · Storage check"); tap("Homelab · Second local chat")
        compose.onNodeWithText("Create project").assertIsNotEnabled()
        assertNotNull(a2)
        assertEquals(0, posts())
    }

    // ---- Review r1 ----

    private fun pickerShows(model: String) = compose.onAllNodes(hasTestTag("picker") and hasText(model, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun runPosts(f: FakeHermes) = f.requests.filter { it.method == "POST" && it.path == "/v1/runs" }
    private fun sendHere(text: String) {
        compose.onNodeWithTag("composer").performTextInput(text)
        compose.onNodeWithTag("send").performClick()
    }

    /** Blocker 2: a project chat sends with its own saved model, not the agent's last-used one, on both pages and after reopening. */
    @Test fun eachLinkedChatKeepsItsOwnModelOnBothPagesAndAfterReopening() {
        val own = "anthropic/claude-haiku-5-5" // the agents' last-used model is claude-sonnet-5-5 (UiHarness)
        start(seed = { a.model = own; b.model = own })
        until { pickerShows("claude-haiku-5-5") }
        assertFalse(pickerShows("claude-sonnet-5-5"))
        sendHere("Recheck bay 2")
        until { runPosts(local).isNotEmpty() }
        assertEquals(own, runPosts(local).last().json()["model"].str())
        compose.onNodeWithTag("projectTab-1").performClick()
        until { has("The quoted price is 400.") && pickerShows("claude-haiku-5-5") }
        assertFalse(pickerShows("claude-sonnet-5-5"))
        // Reopened from the saved list: still the chat's own model.
        compose.onNodeWithText("Projects", substring = false).performClick()
        listed("Replace the NAS"); tap("Replace the NAS")
        until { tag("projectHeader") }
        compose.onNodeWithTag("projectTab-1").performClick()
        until { has("The quoted price is 400.") && pickerShows("claude-haiku-5-5") }
        sendHere("Any cheaper drives?")
        until { runPosts(other).isNotEmpty() }
        assertEquals(own, runPosts(other).last().json()["model"].str())
    }

    /** Should-fix 3: one project that can't be read hides nothing else; it is counted, removable, and healthy edits still save. */
    @Test fun oneUnreadableProjectHidesNothingElse() {
        start()
        var done = false
        h.scope.launch {
            h.graph.store.saveProject(app.talaria.data.LocalProject("broken", "Broken one", listOf(app.talaria.data.ProjectChat("agent-0", a.id, ""), app.talaria.data.ProjectChat("agent-1", b.id, ""))))
            stored!!.updateData { p -> p.toMutablePreferences().also { m ->
                val k = androidx.datastore.preferences.core.stringPreferencesKey("local_projects_v1")
                val ser = kotlinx.serialization.builtins.ListSerializer(app.talaria.data.ProjectRecord.serializer())
                m[k] = app.talaria.api.HermesJson.encodeToString(ser, app.talaria.api.HermesJson.decodeFromString(ser, m[k]!!).map { if (it.id == "broken") it.copy(sealed = "garbage") else it })
            } }
            done = true
        }
        until { done }
        compose.onNodeWithText("Projects", substring = false).performClick()
        until { has("1 project couldn't be read.") && has("Replace the NAS") }
        compose.onNodeWithText("New project").assertIsEnabled()
        tap("Replace the NAS"); until { has("Owner decisions") }; compose.waitForIdle()
        tap("Owner decisions")
        compose.onNodeWithTag("projectDecisionEdit").performTextInput("Keep the old disks until Friday")
        tap("Save decisions")
        until { !tag("projectDecisionEdit") && has("Keep the old disks until Friday") }
        compose.onNodeWithText("Projects", substring = false).performClick()
        until { has("1 project couldn't be read.") }
        compose.onNodeWithTag("projectsUnreadableRemove").performClick(); until { has("Remove this project?") }
        assertTrue("asked first", has("1 project couldn't be read.")); compose.onAllNodesWithText("Remove").onLast().performClick()
        until { !has("couldn't be read") }
        assertTrue(has("Replace the NAS"))
        assertTrue(local.runs.isEmpty() && other.runs.isEmpty())
    }

    /** Should-fix 3: a Keystore that refuses to seal is a save error to retry; the old record and the typed text stay. */
    @Test fun aRefusedSealIsARetryableErrorThatKeepsTheTyping() {
        var cipher: app.talaria.data.RefusingCipher? = null
        start(wrapCipher = { app.talaria.data.RefusingCipher(it).also { c -> cipher = c } })
        tap("Owner decisions")
        compose.onNodeWithTag("projectDecisionEdit").performTextInput("Keep the old disks until Friday")
        cipher!!.refuse = true
        tap("Save decisions")
        until { has("Couldn't save your decisions") }
        compose.onNodeWithTag("projectDecisionEdit").assertTextEquals("Keep the old disks until Friday")
        cipher!!.refuse = false
        tap("Save decisions")
        until { !tag("projectDecisionEdit") && has("Keep the old disks until Friday") }
        // Creating: the name and choices stay for a retry, and nothing is linked meanwhile.
        compose.onNodeWithText("Projects", substring = false).performClick()
        listed(); tap("New project")
        compose.onNodeWithTag("projectName").performTextInput("Second try")
        tap("Homelab · Storage check"); tap("AtomGPU · Drive quotes")
        cipher!!.refuse = true
        tap("Create project")
        until { has("Couldn't save the project. Nothing was linked.") }
        compose.onNodeWithTag("projectName").assertTextEquals("Second try")
        cipher!!.refuse = false
        tap("Create project")
        until { tag("projectHeader") }
        compose.onNodeWithTag("projectHeader").assertTextEquals("Second try")
        assertEquals(0, posts())
    }

    /** Should-fix 4: while the keyboard is open the decisions strip steps aside, so the message box sits on the keyboard. */
    @Test fun theKeyboardTakesTheDecisionsStripsPlace() {
        start()
        assertTrue(tag("projectStrip"))
        assertTrue(tag("projectHeader"))
        assertTrue(tag("projectTab-0"))
        val view = (compose.onRoot().fetchSemanticsNode().root as androidx.compose.ui.platform.ViewRootForTest).view
        fun ime(bottom: Int) = compose.runOnUiThread {
            val insets = androidx.core.view.WindowInsetsCompat.Builder()
                .setInsets(androidx.core.view.WindowInsetsCompat.Type.ime(), androidx.core.graphics.Insets.of(0, 0, 0, bottom))
                .setVisible(androidx.core.view.WindowInsetsCompat.Type.ime(), bottom > 0).build()
            androidx.core.view.ViewCompat.dispatchApplyWindowInsets(view, insets)
        }
        ime(900)
        until { !tag("projectStrip") }
        // Portrait stays tall enough: header and tabs stay visible while only the bottom strip steps aside.
        assertTrue(tag("projectHeader"))
        assertTrue(tag("projectTab-0"))
        assertTrue(tag("projectTab-1"))
        compose.onNodeWithTag("composer").assertIsDisplayed()
        val box = compose.onNodeWithTag("composer").fetchSemanticsNode().boundsInRoot
        assertTrue("portrait composer bounds=$box", box.height > 0f && box.bottom <= view.height - 900 + 1f)
        ime(0)
        until { tag("projectStrip") }
        assertTrue(tag("projectHeader"))
        assertTrue(tag("projectTab-0"))
    }

    /** Short landscape viewport while typing: header and tabs step aside so the composer stays visible above the keyboard. */
    @Test @Config(qualifiers = "w844dp-h411dp-land-night-xhdpi")
    fun landscapeKeyboardStepsHeaderAndTabsAsideSoComposerStaysVisible() {
        a = with(local) { newSession("Storage check").also { it.addMessage(msg("user", "Inspect bays")); it.addMessage(msg("assistant", "Private finding about the disks.")) } }
        b = with(other) { newSession("Drive quotes").also { it.addMessage(msg("user", "Compare prices")); it.addMessage(msg("assistant", "The quoted price is 400.")) } }
        h = UiHarness("Homelab" to local, "AtomGPU" to other)
        until { h.graph.agents.value.size == 2 }
        var saved = false
        h.scope.launch {
            h.graph.store.saveProject(app.talaria.data.LocalProject("land-p1", "Replace the NAS", listOf(
                app.talaria.data.ProjectChat("agent-0", a.id, "Storage check"),
                app.talaria.data.ProjectChat("agent-1", b.id, "Drive quotes"),
            )))
            saved = true
        }
        until { saved }
        shown.value = h
        compose.setContent { shown.value?.let { host -> key(host.graph) { CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides menu) { TalariaTheme { TalariaRoot(host.graph) } } } } }
        until { has("Storage check") }
        openProjects()
        until { has("Replace the NAS") }
        tap("Replace the NAS")
        until { tag("projectHeader") && has("Private finding") }
        assertTrue(tag("projectStrip"))
        assertTrue(tag("projectTab-0"))
        val view = (compose.onRoot().fetchSemanticsNode().root as androidx.compose.ui.platform.ViewRootForTest).view
        fun ime(bottom: Int) = compose.runOnUiThread {
            val insets = androidx.core.view.WindowInsetsCompat.Builder()
                .setInsets(androidx.core.view.WindowInsetsCompat.Type.ime(), androidx.core.graphics.Insets.of(0, 0, 0, bottom))
                .setVisible(androidx.core.view.WindowInsetsCompat.Type.ime(), bottom > 0).build()
            androidx.core.view.ViewCompat.dispatchApplyWindowInsets(view, insets)
        }
        val imeHeight = 500 // 250dp keyboard on 411dp xhdpi landscape -> 161dp above keyboard
        ime(imeHeight)
        until { !tag("projectStrip") && !tag("projectHeader") && !tag("projectTab-0") && !tag("projectTab-1") }
        assertFalse("#191: the chat's own bar steps aside too", tag("picker"))
        compose.onNodeWithTag("composer").assertIsDisplayed()
        val box = compose.onNodeWithTag("composer").fetchSemanticsNode().boundsInRoot
        assertTrue("landscape composer bounds=$box viewHeight=${view.height}", box.height >= 24f && box.top >= 0f && box.bottom <= view.height - imeHeight + 1f)
        ime(0)
        until { tag("projectStrip") && tag("projectHeader") && tag("projectTab-0") && tag("projectTab-1") && tag("picker") }
    }

    /**
     * Should-fix 5: what reaches the other agent after "Send to …" and Send is exactly the approved text: no project name,
     * owner decisions, the first chat's agent name or address, or its title.
     */
    @Test fun onlyTheApprovedTextReachesTheOtherAgent() {
        start()
        tap("Owner decisions")
        compose.onNodeWithTag("projectDecisionEdit").performTextInput("Keep the old disks until Friday")
        tap("Save decisions")
        until { !tag("projectDecisionEdit") && has("Keep the old disks until Friday") }
        val target = chatKey("agent-1", b.id)
        compose.runOnUiThread { h.graph.drafts.setText(target, "My existing draft") }
        val before = other.requests.size
        tap("Send to AtomGPU…")
        compose.onNodeWithTag("projectPassEdit").performTextInput("Approved excerpt only")
        tap("Add to other chat")
        until { h.graph.drafts[target].text == "My existing draft\n\nApproved excerpt only" }
        until { has("The quoted price is 400.") }
        chosen(compose.onNodeWithTag("projectTab-1"), true)
        compose.onNodeWithTag("send").performClick()
        until { other.runs.isNotEmpty() }
        assertEquals("My existing draft\n\nApproved excerpt only", other.runs.values.single().input)
        val sent = other.requests.drop(before).joinToString("\n") { it.path + " " + it.body }
        for (secret in listOf("Replace the NAS", "Keep the old disks", "Homelab", local.baseUrl, "Storage check", "Private finding")) assertFalse(secret, sent.contains(secret))
        assertTrue(local.runs.isEmpty())
    }

    // ---- 21 Dec review ----

    private fun typed(t: String) = compose.onNodeWithTag(t).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
    private fun besideTheBox() { compose.onRoot().performTouchInput { click(androidx.compose.ui.geometry.Offset(5f, 5f)) }; compose.waitForIdle() }
    private fun picked(t: String) = compose.onNodeWithText(t).fetchSemanticsNode().config.let { c ->
        c.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.ToggleableState) { null }?.let { it == androidx.compose.ui.state.ToggleableState.On } ?: c.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Selected) { null } }

    /** SCR-10: what was typed isn't thrown away by a tap beside the box, nor by Cancel without a question. */
    @Test fun aTapBesideTheBoxKeepsWhatWasTyped() {
        start()
        tap("Owner decisions"); besideTheBox()
        assertFalse("nothing typed: it closes", tag("projectDecisionEdit"))
        tap("Owner decisions")
        compose.onNodeWithTag("projectDecisionEdit").performTextInput("Keep the old disks until Friday")
        besideTheBox()
        assertTrue(tag("projectDecisionEdit")); assertEquals("Keep the old disks until Friday", typed("projectDecisionEdit"))
        tap("Cancel"); assertTrue(has("Discard your changes?")); tap("Keep writing")
        assertEquals("Keep the old disks until Friday", typed("projectDecisionEdit"))
        tap("Cancel"); tap("Discard"); assertFalse(tag("projectDecisionEdit")); assertFalse(has("Keep the old disks"))
        tap("Send to AtomGPU…"); compose.onNodeWithTag("projectPassEdit").performTextInput("An excerpt"); besideTheBox()
        assertEquals("An excerpt", typed("projectPassEdit"))
    }
    /** SCR-10: a paste over the limit says why it isn't there. */
    @Test fun aPasteOverTheLimitSaysSo() {
        start()
        tap("Owner decisions")
        compose.onNodeWithTag("projectDecisionEdit").performTextInput("x".repeat(4_001)); compose.waitForIdle()
        assertTrue(has("That would go over 4,000 characters, so it wasn't added.")); assertEquals("", typed("projectDecisionEdit"))
        compose.onNodeWithTag("projectDecisionEdit").performTextInput("short"); compose.waitForIdle()
        assertFalse(has("so it wasn't added"))
    }
    /** UX-2, UX-3: nothing to tap without a name, and the box has one. */
    @Test fun theEditorIsReadOutPlainly() {
        start(); tap("Owner decisions")
        compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { n ->
            val c = n.config
            assertTrue("a button without a name: $c", listOf(androidx.compose.ui.semantics.SemanticsProperties.Text, androidx.compose.ui.semantics.SemanticsProperties.ContentDescription, androidx.compose.ui.semantics.SemanticsProperties.EditableText).any { it in c })
        }
        compose.onNode(hasSetTextAction() and hasContentDescription("Your decisions")).assertExists()
    }

    private fun picker(vararg agents: Pair<String, FakeHermes>, ready: () -> Boolean) {
        h = UiHarness(*agents); until { h.graph.agents.value.size == agents.size }
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until(cond = ready); compose.waitForIdle(); openProjects(); tap("New project")
    }
    /** SCR-17, UX-4: another chat of the same agent takes the first one's place; what is still missing is said. */
    @Test fun anotherChatOfTheSameAgentTakesItsPlace() {
        with(local) { newSession("Storage check").addMessage(msg("user", "A")); newSession("Second local chat").addMessage(msg("user", "C")) }
        with(other) { newSession("Drive quotes").addMessage(msg("user", "E")) }
        val third = FakeHermes(); with(third) { newSession("Cloud chat").addMessage(msg("user", "F")) }
        try {
            picker("Homelab" to local, "AtomGPU" to other, "Cloud" to third) { has("Storage check") && has("Second local chat") && has("Drive quotes") && has("Cloud chat") }
            tap("Homelab · Storage check"); assertEquals(true, picked("Homelab · Storage check"))
            tap("Homelab · Second local chat")
            assertEquals("the new choice", true, picked("Homelab · Second local chat")); assertEquals("instead of the first", false, picked("Homelab · Storage check"))
            assertTrue(has("Choose one more chat, on another agent"))
            assertEquals(androidx.compose.ui.semantics.Role.Checkbox, compose.onNodeWithText("Homelab · Storage check").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Role])
            tap("AtomGPU · Drive quotes"); assertEquals(true, picked("AtomGPU · Drive quotes"))
            tap("Cloud · Cloud chat"); assertEquals(false, picked("Cloud · Cloud chat")); assertTrue(has("Two chats at most"))
            tap("AtomGPU · Drive quotes"); assertFalse(has("Two chats at most"))
            tap("Cloud · Cloud chat"); assertEquals(true, picked("Cloud · Cloud chat"))
            compose.onNodeWithTag("projectName").performTextInput("Three"); compose.waitForIdle()
            compose.onNodeWithText("Create project").assertIsEnabled()
        } finally { third.close() }
    }
    /** SCR-17: the second agent's chats aren't under a long list of the first's, and an untitled chat shows its first words. */
    @Test fun theSecondAgentsChatsAreNearTheTop() {
        with(local) { repeat(25) { newSession("Chat number $it").addMessage(msg("user", "A")) } }
        with(other) { newSession(null).addMessage(msg("user", "Compare prices of drives")) }
        picker("Homelab" to local, "AtomGPU" to other) { has("Chat number ") }
        until { tag("projectAgent-agent-1") }
        compose.onNodeWithTag("projectAgent-agent-1").assertIsDisplayed()
        compose.onNodeWithText("AtomGPU · Compare prices of drives").assertIsDisplayed()
        tap("Show all 25 chats")
        // By finger, and slowly (a fling can pass it): "scroll to this row" never comes to rest with this rule. Its place varies: the fake's chats are all from the same moment.
        var n = 0; while (!has("Homelab · Chat number 0") && n++ < 60) { compose.onNode(hasScrollToNodeAction()).performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.4f, durationMillis = 1_000) }; compose.waitForIdle() }
        assertTrue("the whole list is there", has("Homelab · Chat number 0"))
    }
    /** SCR-17: the project changed last comes first. */
    @Test fun theProjectChangedLastComesFirst() {
        start()
        fun link(id: String, name: String) = app.talaria.data.LocalProject(id, name, listOf(app.talaria.data.ProjectChat("agent-0", a.id, ""), app.talaria.data.ProjectChat("agent-1", b.id, "")))
        var saved = false
        h.scope.launch { h.graph.store.saveProject(link("x", "Older")); h.graph.store.saveProject(link("y", "Newer")); h.graph.store.setProjectDecisions("x", "touched"); saved = true }
        until { saved }
        compose.onNodeWithText("Projects", substring = false).performClick(); until { has("Older") && has("Newer") }; compose.waitForIdle()
        fun top(t: String) = compose.onNode(hasText(t) and hasClickAction()).fetchSemanticsNode().boundsInRoot.top
        assertTrue("${top("Older")} ${top("Newer")}", top("Older") < top("Newer") && top("Newer") < top("Replace the NAS"))
    }

    /** SCR-14: deleting a chat says which project goes with it; another chat's question says nothing of one. */
    @Test fun deletingALinkedChatNamesItsProject() {
        val free = with(local) { newSession("Free chat").also { it.addMessage(msg("user", "Hi")) } }
        start()
        compose.onNodeWithText("Projects", substring = false).performClick(); until { has("Back to chats") }; tap("Back to chats")
        fun ask(s: FakeHermes.Session) {
            until { tag("row-${s.id}") }; compose.waitForIdle() // both agents count their chats alike: the same id, so by its title too
            compose.onNode(hasTestTag("row-${s.id}") and hasText(s.title!!)).performTouchInput { longClick() }; until { has("Delete…") }
            compose.onNodeWithText("Delete…").performClick(); until { has("Delete this chat?") }
        }
        ask(a); until(3_000) { has("The project “Replace the NAS” and its decisions go too.") }; tap("Cancel")
        ask(free); repeat(10) { Thread.sleep(20); compose.waitForIdle() }; assertFalse(has("Replace the NAS")); tap("Cancel")
        compose.onNode(hasTestTag("row-${a.id}") and hasText(a.title!!)).performClick(); until { tag("composer") }; compose.waitForIdle()
        compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Delete…") }
        compose.onNodeWithText("Delete…").performClick(); until(3_000) { has("The project “Replace the NAS” and its decisions go too.") }
        assertEquals(0, posts())
    }
    /** UX-11, UX-15: the title and each agent's name are headings; the project's tabs are tabs. */
    @Test fun projectTabsAreTabsAndTitlesAreHeadings() {
        start()
        assertEquals(androidx.compose.ui.semantics.Role.Tab, compose.onNodeWithTag("projectTab-0").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Role])
        compose.onNodeWithText("Projects", substring = false).performClick(); listed(); tap("New project")
        compose.onNode(hasText("New project") and SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Heading)).assertExists()
        compose.onNode(hasSetTextAction() and hasContentDescription("Project name")).assertExists()
    }

    /** A key store that refuses while [on]: nothing can be sealed or opened, and it may work a moment later. */
    private class Refusing(private val inner: app.talaria.data.SecretCipher) : app.talaria.data.SecretCipher {
        @Volatile var on = false
        override fun encrypt(plain: String): String { if (on) throw app.talaria.data.KeyRefused(java.security.ProviderException("refused")); return inner.encrypt(plain) }
        override fun decrypt(blob: String): String? = if (on) null else inner.decrypt(blob)
    }
    private lateinit var keys: Refusing
    private fun startRefusable() = start(wrapCipher = { Refusing(it).also { r -> keys = r } })
    private fun backToProjects() { compose.onNodeWithText("Projects", substring = false).performClick() }

    /** 5.6 #1: a brief refusal removes nothing, and the screen comes right by itself. */
    @Test fun aBriefKeyStoreRefusalRemovesNoProjectAndHeals() {
        startRefusable(); keys.on = true
        backToProjects(); until { has("1 project couldn't be read.") }
        compose.onNodeWithTag("projectsUnreadableRemove").performClick(); compose.waitForIdle()
        assertTrue("asked first", has("Remove this project?")); compose.onAllNodesWithText("Remove").onLast().performClick()
        until { has("Nothing was removed.") }
        keys.on = false
        until(15_000) { has("Replace the NAS") && !has("couldn't be read") }
        assertFalse("nor what went wrong before", has("Nothing was removed."))
        assertEquals(0, posts())
    }
    /** 5.6 #1: the question says that a project goes too, also when its name can't be read just now. */
    @Test fun deletingAChatOfAnUnreadableProjectSaysSo() {
        startRefusable(); backToProjects(); listed("Replace the NAS"); keys.on = true
        tap("Back to chats"); until { tag("row-${a.id}") }; compose.waitForIdle()
        compose.onNode(hasTestTag("row-${a.id}") and hasText(a.title!!)).performTouchInput { longClick() }; until { has("Delete…") }
        compose.onNodeWithText("Delete…").performClick()
        until(5_000) { has("A project your phone can't read just now goes too, with its decisions.") }
        keys.on = false
        until(20_000) { has("The project “Replace the NAS” and its decisions go too.") }
    }
    /** 5.6 #3: what is typed over a project is still there after another screen came over it, or the activity was made again (text size). */
    @Test fun whatIsTypedOverAProjectSurvivesAnotherScreen() {
        start()
        fun away() { compose.runOnUiThread { h.graph.captureRequest.value = Any() }; until { tag("captureNote") }; compose.waitForIdle(); compose.onNodeWithContentDescription("Back").performClick(); until { !tag("captureNote") } }
        fun again() {
            compose.runOnIdle { shown.value = null }; compose.waitForIdle(); compose.runOnIdle { shown.value = h }
            until { tag("listMenu") && has("Storage check") }; openProjects(); listed("Replace the NAS"); tap("Replace the NAS"); until { !has("New project") }
        }
        tap("Owner decisions"); compose.onNodeWithTag("projectDecisionEdit").performTextInput("Keep the old disks")
        away(); until(3_000) { tag("projectDecisionEdit") }; assertEquals("Keep the old disks", typed("projectDecisionEdit"))
        again(); until(3_000) { tag("projectDecisionEdit") }; assertEquals("Keep the old disks", typed("projectDecisionEdit"))
        tap("Cancel"); assertTrue(has("Discard your changes?")); tap("Discard")
        tap("Send to AtomGPU…"); compose.onNodeWithTag("projectPassEdit").performTextInput("An excerpt")
        away(); until(3_000) { tag("projectPassEdit") }; assertEquals("An excerpt", typed("projectPassEdit"))
        assertTrue("still to the same chat", has("To AtomGPU · Drive quotes"))
        tap("Cancel"); tap("Discard"); again(); until { tag("projectHeader") }; compose.waitForIdle()
        assertFalse("discarded is gone", tag("projectPassEdit") || tag("projectDecisionEdit")); assertEquals(0, posts())
    }
    /** 5.6 #4: a new project's name and chats go only once the owner says so, on every way out. */
    @Test fun aNewProjectAsksBeforeDroppingWhatWasChosen() {
        start(); backToProjects(); listed("Replace the NAS")
        tap("New project"); tap("Cancel"); listed("Replace the NAS"); assertFalse("nothing typed: straight out", has("Discard your changes?"))
        tap("New project"); compose.onNodeWithTag("projectName").performTextInput("Move the rack"); compose.waitForIdle()
        compose.runOnUiThread { backs.onBackPressed() }; compose.waitForIdle()
        assertTrue(has("Discard your changes?")); tap("Keep them"); assertEquals("Move the rack", typed("projectName"))
        tap("Homelab · Storage check"); tap("Cancel"); assertTrue(has("Discard your changes?")); tap("Keep them")
        tap("Back to chats"); assertTrue(has("Discard your changes?")); assertFalse(tag("listMenu")); tap("Discard")
        until { tag("listMenu") }
    }
    @Test fun twoQuickTapsMakeOneProject() {
        startRefusable(); backToProjects(); listed("Replace the NAS"); tap("New project")
        compose.onNodeWithTag("projectName").performTextInput("Move the rack"); tap("Homelab · Storage check"); tap("AtomGPU · Drive quotes")
        twoTapsAtOnce(compose.onNodeWithText("Create project"))
        until { tag("projectHeader") }; repeat(20) { Thread.sleep(25); compose.waitForIdle() }
        var names = listOf<String>(); var read = false
        h.scope.launch { names = h.graph.store.projects.first().map { it.name }; read = true }; until { read }
        assertEquals(listOf("Replace the NAS", "Move the rack"), names)
    }
    /** Words typed while the earlier ones are being saved stay in the box, not saved yet. */
    @Test fun wordsTypedDuringASaveStay() {
        startRefusable(); tap("Owner decisions"); compose.onNodeWithTag("projectDecisionEdit").performTextInput("Keep the disks"); compose.waitForIdle()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>(); held.gate = gate; tap("Save decisions"); until { held.held > 0 }
        compose.onNodeWithTag("projectDecisionEdit").performTextReplacement("Keep the disks until Friday"); compose.waitForIdle(); gate.complete(Unit)
        // The first save has ended: the box can be saved again, or is gone with the words in it.
        until { !tag("projectDecisionEdit") || compose.onAllNodes(hasText("Save decisions") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }; compose.waitForIdle()
        assertTrue("still open", tag("projectDecisionEdit")); assertEquals("Keep the disks until Friday", typed("projectDecisionEdit"))
        tap("Save decisions"); until { !tag("projectDecisionEdit") && has("Keep the disks until Friday") }
    }
}
