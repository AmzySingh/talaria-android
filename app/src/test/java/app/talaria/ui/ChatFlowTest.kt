package app.talaria.ui

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.hasSetTextAction
import app.talaria.fake.FakeHermes
import app.talaria.fake.MockupSeed
import app.talaria.fake.str
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import kotlinx.coroutines.launch

/** Stage 1 flows through the real UI against the fake agent. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ChatFlowTest {
    @get:Rule val compose = createComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()

    @After fun tearDown() { local.close(); cloud.close() }

    private fun waitFor(text: String, ms: Long = 8000) = try {
        compose.waitUntil(ms) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    } catch (e: Throwable) {
        System.err.println("SCREEN while waiting for '$text': " + compose.onRoot(useUnmergedTree = true).printToString(maxDepth = 40).lines().filter { "Text = " in it }.joinToString(" | ") { it.trim() })
        throw e
    }

    private fun waitTag(tag: String, ms: Long = 8000) =
        compose.waitUntil(ms) { compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    /** #56 "Little wings": while it's only thinking, a word of ours; a real step, a question, a lost connection or sending shows as before. */
    @Test fun theWordIsOnlyForThinking() {
        val base = app.talaria.run.RunUi("l", "a", "s", runId = "r", userText = "go", phase = app.talaria.run.RunPhase.Running)
        assertEquals(app.talaria.ui.chat.THINKING_WORDS[1], app.talaria.ui.chat.leadWord(base, 3_000, still = false))
        for (s in listOf(base.copy(phase = app.talaria.run.RunPhase.Sending), base.copy(phase = app.talaria.run.RunPhase.WaitingApproval), base.copy(phase = app.talaria.run.RunPhase.WaitingAnswer),
                base.copy(conn = app.talaria.run.Conn.Reconnecting), base.copy(answer = "Writing"), base.copy(stopping = true), base.copy(phase = app.talaria.run.RunPhase.Done, outcome = app.talaria.run.RunPhase.Done),
                base.copy(polling = true, progressAt = 1.0), base.copy(polling = true, statusTool = "terminal")))
            assertEquals(s.toString().take(80), null, app.talaria.ui.chat.leadWord(s, 3_000, still = false))
    }
    /** The header: gold wings while working, the word with the rest of the line after it; nothing of the kind once done. */
    @Test fun theHeaderShowsTheWingsAndTheWord() {
        val runningState = androidx.compose.runtime.mutableStateOf(true)
        compose.setContent { val running = runningState.value; TalariaTheme { app.talaria.ui.chat.WorkLog(emptyList(), running, if (running) "Taking flight · 0 steps · 0:05" else "Worked for 5s", null, null, false, {}, { false }, {}, lead = if (running) "Taking flight" else null) } }
        compose.waitUntil(5000) { compose.onAllNodes(hasTestTag("wings"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodes(hasText("Taking flight"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodes(hasText(" · 0 steps · 0:05"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        // TalkBack reads the header's own words, the count and the clock with them: the wings are only a picture.
        val header = compose.onAllNodes(hasTestTag("logHeader")).fetchSemanticsNodes().single().config
        assertEquals(null, header.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription))
        assertTrue(header[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("").contains("0 steps"))
        runningState.value = false
        compose.waitUntil(5000) { compose.onAllNodes(hasTestTag("wings"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
    }
    @Test fun theWordChangesEveryThreeSecondsAndStaysWithoutAnimations() {
        val w = app.talaria.ui.chat.THINKING_WORDS
        assertEquals(w[0], app.talaria.ui.chat.thinkingWord(2_999, still = false))
        assertEquals(w[1], app.talaria.ui.chat.thinkingWord(3_000, still = false))
        assertEquals("wraps", w[0], app.talaria.ui.chat.thinkingWord(3_000L * w.size, still = false))
        assertEquals("one word without animations", w[0], app.talaria.ui.chat.thinkingWord(9_000, still = true))
    }

    private fun copyLiveMessage(failed: Boolean) {
        if (failed) local.runPost429.set(9)
        val h = UiHarness("Local" to local)
        val toaster = app.talaria.ui.common.Toaster()
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, toaster = toaster) } }
        compose.onNodeWithTag("newChat").performClick(); waitFor("What shall we work on?")
        compose.onNodeWithTag("composer").performTextInput("Check backups")
        compose.onNodeWithTag("send").performClick()
        compose.waitUntil(8000) {
            ShadowLooper.idleMainLooper()
            h.graph.runs.trackers.value.singleOrNull()?.state?.value?.let { if (failed) it.sendFailed else it.runId != null && it.outcome == null } == true
        }
        waitTag("userBubble")
        val copy = compose.onNodeWithTag("userBubble").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.CustomActions]
            .single { it.label == "Copy message" }
        compose.runOnUiThread { assertTrue(copy.action()) }
        assertEquals("Copied", toaster.plain?.text)
        val clipboard = h.graph.context.getSystemService(android.content.ClipboardManager::class.java)
        assertEquals("Check backups", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test fun copyingAnInFlightMessageConfirmsItWasCopied() = copyLiveMessage(failed = false)
    @Test fun copyingAFailedMessageConfirmsItWasCopied() = copyLiveMessage(failed = true)

    @Test fun newChatSendStreamsAnswerAndClearsComposer() {
        MockupSeed.seed(local, cloud)
        local.onRunStarted = { run ->
            Thread {
                Thread.sleep(300)
                run.toolStart("c1", "terminal", "df -h"); run.toolDone("c1", "terminal")
                run.delta("All disks are **under 80%**.")
                Thread.sleep(300)
                run.finish(output = "All disks are **under 80%**.")
            }.start()
        }
        val h = UiHarness("Local" to local, "Cloud" to cloud)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        compose.onNodeWithTag("newChat").performClick()
        waitFor("What shall we work on?")
        compose.onNodeWithTag("composer").performTextInput("Check disk space")
        compose.onNodeWithTag("send").performClick()
        compose.onNodeWithTag("composer").assertTextEquals("") // cleared right away (Conduit #1298)
        waitTag("liveLine")
        waitFor("All disks are under 80%.")
        compose.waitUntil(8000) { ShadowLooper.idleMainLooper(); h.graph.runs.trackers.value.isEmpty() } // merged into history, overlay released
        try { waitFor("Worked for") } catch (e: Throwable) {
            System.err.println("DEBUG tree=" + compose.onRoot(useUnmergedTree = true).printToString(maxDepth = 30).lines().filter { "Text" in it }.take(40))
            throw e
        }
        // The session was created lazily on send and locked to the picked model.
        assertEquals(1, local.requests.count { it.method == "POST" && it.path == "/api/sessions" })
        val lock = local.requests.first { it.path.endsWith("/model") }.json()
        assertEquals("anthropic/claude-sonnet-5-5", lock["model"].str())
        assertTrue(cloud.requests("POST", "/v1/runs").isEmpty())
    }

    @Test fun editingAgentAddressNeverSendsTheNewKeyToTheOldHost() {
        val newHost = FakeHermes(apiKey = "new-key-0123456789abcdef")
        try {
            val h = UiHarness("Local" to local)
            val oldClient = h.graph.client("agent-0")!!
            kotlinx.coroutines.runBlocking {
                h.graph.store.upsertAgent(h.graph.agents.value.first().copy(baseUrl = newHost.baseUrl), newHost.apiKey)
                h.graph.forgetKey("agent-0")
                runCatching { oldClient.capabilities() }
            }
            val sent = local.requests.filter { it.path == "/v1/capabilities" }.map { it.header("authorization") }
            assertTrue(sent.isNotEmpty() && sent.none { it?.contains(newHost.apiKey) == true })
            compose.waitUntil(5000) { ShadowLooper.idleMainLooper(); h.graph.agents.value.first().baseUrl == newHost.baseUrl }
            kotlinx.coroutines.runBlocking { h.graph.client("agent-0")!!.capabilities() }
            assertEquals("Bearer ${newHost.apiKey}", newHost.requests.last { it.path == "/v1/capabilities" }.header("authorization"))
        } finally { newHost.close() }
    }

    @Test fun secondMessageWhileFirstIsBeingAcceptedWaitsInTheSameChat() {
        local.runPostDelayMs = 1500
        local.onRunStarted = { run -> Thread { Thread.sleep(200); run.delta("ok ${run.input}"); run.finish(output = "ok ${run.input}") }.start() }
        val h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        compose.onNodeWithTag("newChat").performClick()
        waitFor("What shall we work on?")
        compose.onNodeWithTag("composer").performTextInput("first")
        compose.onNodeWithTag("send").performClick()
        compose.onNodeWithTag("composer").performTextInput("second")
        compose.waitForIdle(); compose.mainClock.advanceTimeBy(900); compose.waitForIdle() // accepted just now, Send waits 0.8 s (1.12.5)
        compose.onNodeWithTag("send").performClick()
        waitFor("ok second", 15000)
        assertEquals(1, local.sessions.size) // one chat, not two
        assertEquals(listOf("first", "second"), local.runs.values.sortedBy { it.id }.map { it.input })
        waitFor("ok first")
    }

    @Test fun longFirstTaskKeepsItsQuestionAfterTheTranscriptMerge() {
        local.onRunStarted = { run ->
            Thread {
                Thread.sleep(200)
                val rows = mutableListOf<kotlinx.serialization.json.JsonObject>()
                repeat(70) { i -> rows += local.toolCallMsg("c$i", "terminal", "{\"command\":\"step $i\"}"); rows += local.toolResultMsg("c$i", "terminal", "ok") }
                rows += local.msg("assistant", "All 70 steps done.")
                run.delta("All 70 steps done.")
                run.finish(output = "All 70 steps done.", transcript = rows)
            }.start()
        }
        val h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        compose.onNodeWithTag("newChat").performClick()
        waitFor("What shall we work on?")
        compose.onNodeWithTag("composer").performTextInput("Big task")
        compose.onNodeWithTag("send").performClick()
        waitFor("All 70 steps done.", 10000)
        compose.waitUntil(10000) { ShadowLooper.idleMainLooper(); h.graph.runs.trackers.value.isEmpty() }
        waitFor("Worked for")
        compose.onNodeWithText("Big task").assertExists() // the question survived though it was >100 rows back
        waitFor("70 steps")
    }

    @Test fun testConnectionNeverSendsTheSavedKeyToANewAddress() {
        val other = FakeHermes(apiKey = "whatever-0123456789abcdef")
        try {
            val h = UiHarness("Local" to local)
            val r = kotlinx.coroutines.runBlocking { app.talaria.ui.agents.testConnection(h.graph, other.baseUrl, "", "agent-0") }
            assertTrue(!r.ok && r.text.contains("Type the API key again"))
            assertTrue(other.requests.none { it.header("authorization") != null })
            val same = kotlinx.coroutines.runBlocking { app.talaria.ui.agents.testConnection(h.graph, local.baseUrl, "", "agent-0") }
            assertTrue(same.text, same.ok)
        } finally { other.close() }
    }

    @Test fun overlappingHistoryPagesNeverSkipRows() {
        val s = with(local) { newSession("Long chat").also { ss -> repeat(120) { i -> ss.addMessage(msg(if (i % 2 == 0) "user" else "assistant", "m$i")) } } }
        val h = UiHarness("Local" to local)
        val m = app.talaria.chat.ChatModel(h.graph, h.scope, app.talaria.ui.common.Toaster(), "agent-0", app.talaria.api.SessionDto(s.id))
        compose.waitUntil(5000) { ShadowLooper.idleMainLooper(); m.history.size == 30 }
        local.messagesDelayMs = 300
        val a = h.scope.launch { m.loadOlderNow(30) }
        val b = h.scope.launch { m.loadOlderNow(30) }
        compose.waitUntil(8000) { ShadowLooper.idleMainLooper(); a.isCompleted && b.isCompleted }
        assertEquals(90, m.history.size)
        assertEquals((30 until 120).map { "m$it" }, m.history.map { it.text })
    }

    @Test fun searchAndFilterTheList() {
        MockupSeed.seed(local, cloud)
        val h = UiHarness("Local" to local, "Cloud" to cloud)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        waitFor("Draft reply to supplier")
        compose.openListSearch(); compose.onNodeWithTag("search").performTextInput("disk")
        compose.waitUntil(3000) { compose.onAllNodes(hasText("Fleet security review")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Disk space on ci-1").assertExists()
    }

    @Test fun renamePinCloseUndoAndDelete() {
        val s = with(local) { newSession("Old title").also { it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", "hello")) } }
        val h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        waitFor("Old title")
        fun menu() { compose.onNodeWithTag("row-${s.id}").performTouchInput { longClick() }; waitFor("Delete…") }

        // Rename goes through the same ChatActions call; Robolectric can't idle the dialog's text cursor.
        kotlinx.coroutines.runBlocking {
            app.talaria.ui.ChatActions(h.graph, app.talaria.ui.common.Toaster()).rename(h.graph.agents.value.first(), app.talaria.api.SessionDto(s.id), "New title")
        }
        assertEquals("New title", s.title)
        compose.openListSearch(); compose.onNodeWithTag("search").performTextInput("x"); compose.onNodeWithTag("search").performTextReplacement("")
        h.graph.agents.value // list refresh below

        waitFor("Old title") // the list keeps its loaded row until refreshed
        menu(); compose.onNodeWithText("Pin").performClick()
        waitFor("Pinned")
        assertTrue(s.pinned)

        menu(); compose.onNodeWithText("Archive").performClick()
        waitFor("Chat archived")
        assertTrue(s.archived)
        compose.onNodeWithText("Undo").performClick()
        compose.waitUntil(5000) { !s.archived }
        compose.waitUntil(5000) { compose.onAllNodes(hasTestTag("row-${s.id}")).fetchSemanticsNodes().isNotEmpty() }
        compose.mainClock.advanceTimeBy(600)

        menu(); compose.onNodeWithText("Delete…").performClick()
        waitFor("Delete this chat?")
        compose.onNodeWithText("Delete").performClick()
        compose.waitUntil(5000) { !local.sessions.containsKey(s.id) }
        compose.waitUntil(5000) { compose.onAllNodes(hasTestTag("row-${s.id}")).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun deleteWhileRunningSaysStopFirst() {
        val s = local.newSession("Busy chat")
        val h = UiHarness("Local" to local)
        local.runs["run_busy"] = local.Run("run_busy", s.id, "x")
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        waitFor("Busy chat")
        compose.onNodeWithTag("row-${s.id}").performTouchInput { longClick() }
        waitFor("Delete…")
        compose.onNodeWithText("Delete…").performClick()
        compose.onNodeWithText("Delete").performClick()
        waitFor("Stop the task first")
        assertTrue(local.sessions.containsKey(s.id))
    }

    /** #64: back online with nothing new: just that, never "caught up 0 steps". */
    @Test fun backOnlineWithNothingNewSaysJustThat() {
        val s = local.newSession("Long task")
        local.onRunStarted = { run ->
            Thread { Thread.sleep(600); local.dropAllConnections(); Thread.sleep(2500); run.finish(output = "Done.") }.start()
        }
        val h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        waitFor("Long task")
        compose.onNodeWithText("Long task").performClick()
        compose.onNodeWithTag("composer").performTextInput("go")
        compose.onNodeWithTag("send").performClick()
        compose.waitUntil(8000) { compose.onAllNodes(hasText("Back online")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodes(hasText("caught up", substring = true)).fetchSemanticsNodes().isEmpty())
    }
    @Test fun reconnectPillThenCaughtUp() {
        val s = local.newSession("Long task")
        local.onRunStarted = { run ->
            Thread {
                Thread.sleep(300); run.toolStart("c1", "terminal", "sleep 30")
                Thread.sleep(300); local.dropAllConnections()
                run.toolDone("c1", "terminal"); run.toolStart("c2", "terminal", "uptime")
                Thread.sleep(2500); run.finish(output = "Done.")
            }.start()
        }
        val h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        waitFor("Long task")
        compose.onNodeWithText("Long task").performClick()
        compose.onNodeWithTag("composer").performTextInput("go")
        compose.onNodeWithTag("send").performClick()
        compose.waitUntil(8000) { compose.onAllNodes(hasText("Back online", substring = true)).fetchSemanticsNodes().isNotEmpty() || compose.onAllNodes(hasText("Reconnecting", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        waitFor("Done.", 10000)
        assertTrue(compose.onAllNodes(hasTestTag("errorCard")).fetchSemanticsNodes().isEmpty())
    }
}
