package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.printToString
import app.talaria.api.Prompt
import app.talaria.api.RunEvent
import app.talaria.api.RunStatus
import app.talaria.fake.FakeHermes
import app.talaria.jobs.Job
import app.talaria.run.Conn
import app.talaria.run.LogItem
import app.talaria.run.RunPhase
import app.talaria.run.RunReducer
import app.talaria.run.RunUi
import app.talaria.run.StepStatus
import app.talaria.ui.agents.Readiness
import app.talaria.ui.chat.WorkLog
import app.talaria.ui.chat.doneTitle
import app.talaria.ui.chat.lastUpdateText
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.coroutines.launch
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
import java.time.Instant

/** 1.10.0 (#106): failed steps, code wrap, last update, health warnings, job receipts, taking a queued message back. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text widths: whether a code block is wider than the screen is measured
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class OneTenTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule() // the agent sheet's answers come on network threads otherwise, and one written while the sheet is first drawn was lost
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun texts() = compose.onAllNodes(androidx.compose.ui.test.isRoot(), useUnmergedTree = true).printToString(maxDepth = 60).lines().filter { "Text = " in it }.joinToString(" | ") { it.trim() }
    override fun until(ms: Long, cond: () -> Boolean) = try { super.until(ms, cond) } catch (e: androidx.compose.ui.test.ComposeTimeoutException) { throw AssertionError("SCREEN " + texts(), e) }
    /** In a sheet Robolectric doesn't deliver a touch; what the touch would do is asked for directly. */
    private fun press(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle() }
    private fun <T> apart(f: suspend () -> T): T { var out: Result<T>? = null; val t = Thread { out = runCatching { kotlinx.coroutines.runBlocking { f() } } }.apply { start() }; until(15_000) { !t.isAlive }; return out!!.getOrThrow() }
    private fun clip(): String = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()

    /** Opens "Web server" on the fake, sends [text], and returns once its run has started. */
    private fun startRun(text: String = "Check the disks"): FakeHermes.Run {
        val s = local.newSession("Web server")
        h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }
        compose.onNodeWithText("Web server").performClick()
        until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput(text)
        compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() && hasTag("liveLine") }
        return local.runs.values.single().also { check(it.sessionId == s.id) }
    }

    // ---- 1. failed steps ----

    private val steps = listOf(
        LogItem.Tool("a", "terminal", "ls /srv", StepStatus.Ok),
        LogItem.Tool("b", "terminal", "make build", StepStatus.Fail, output = "exit 2"),
        LogItem.Tool("c", "read_file", "notes.txt", StepStatus.Ok),
        LogItem.Tool("d", "terminal", "rm cache", StepStatus.Fail),
    )

    @Test fun theFailedCountOpensOnlyTheFailedSteps() {
        var open by mutableStateOf(false); var only by mutableStateOf(false)
        compose.setContent { TalariaTheme { WorkLog(steps, false, doneTitle(61_000, 4, 2, false), null, null, open, { open = !open }, { false }, {}, failedOnly = only, onFailedOnly = { only = it }) } }
        assertTrue(texts(), has("Worked for 1m 1s · 4 steps")); assertTrue(hasTag("failedSteps"))
        // Review: a button of its own beside the header, not inside it, and big enough for a finger.
        compose.onNodeWithTag("logHeader", useUnmergedTree = true).assert(androidx.compose.ui.test.hasAnyDescendant(hasTestTag("failedSteps")).not())
        compose.onNodeWithTag("failedSteps", useUnmergedTree = true).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        compose.onNodeWithTag("failedSteps", useUnmergedTree = true).performClick(); compose.waitForIdle()
        assertTrue("opened", open); assertTrue(has("make build") && has("rm cache")); assertFalse("only failed ones", has("ls /srv") || has("notes.txt"))
        assertTrue("said what it is", has("Only the 2 failed steps"))
        compose.onNodeWithTag("allSteps").performClick(); compose.waitForIdle()
        assertTrue(has("ls /srv") && has("notes.txt") && has("make build")); assertFalse(hasTag("allSteps"))
        // Closed and opened from the header: every step again.
        compose.onNodeWithTag("failedSteps", useUnmergedTree = true).performClick(); compose.waitForIdle(); assertFalse(has("ls /srv"))
        compose.onNodeWithTag("logHeader").performClick(); compose.waitForIdle(); assertFalse(open)
        compose.onNodeWithTag("logHeader").performClick(); compose.waitForIdle(); assertTrue(has("ls /srv"))
    }

    @Test fun withNothingFailedThereIsNoButton() {
        compose.setContent { TalariaTheme { WorkLog(steps.filter { it.status == StepStatus.Ok }, false, doneTitle(1_000, 2, 0, false), null, null, false, {}, { false }, {}, onFailedOnly = {}) } }
        assertFalse(hasTag("failedSteps")); assertTrue(has("2 steps"))
    }

    /** In a chat: a finished task's failed steps, from the real log. */
    @Test fun aFinishedTaskOffersItsFailedSteps() {
        val run = startRun()
        run.toolStart("c1", "terminal", "df -h"); run.toolDone("c1", "terminal")
        run.toolStart("c2", "terminal", "smartctl -a /dev/sdz"); run.toolDone("c2", "terminal", error = true, preview = "no such device")
        local.messagesDelayMs = 2_000 // the history is slow: the tap lands on the finished task, before it is the history's
        run.finish(output = "One disk is missing.")
        until { hasTag("steps") }; assertTrue(has("2 steps · 1 failed")) // READ-2: under the reply, not in the line above it
        for (t in listOf("steps", "failedSteps")) { until { hasTag(t) }; compose.onNodeWithTag(t, useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.waitForIdle() }
        until { has("Only the failed step") }; assertTrue(has("smartctl -a /dev/sdz")); assertFalse(has("df -h"))
        assertTrue("still the live turn", h.graph.runs.trackers.value.isNotEmpty())
        // Review: and once the finished turn is the history's, it is still only the failed one.
        local.messagesDelayMs = 0
        until(15_000) { h.graph.runs.trackers.value.isEmpty() }; compose.waitForIdle()
        assertTrue(has("Only the failed step")); assertFalse(has("df -h"))
    }

    // ---- 2. wrapping code ----

    private val long = "docker run --rm -v /srv/data:/data -e TZ=Europe/London ghcr.io/example/backup:latest --verbose --target /data/archive"

    private fun code(text: String) {
        compose.setContent { CompositionLocalProvider(LocalToaster provides Toaster()) { TalariaTheme { app.talaria.markdown.MarkdownView(text) } } }
        compose.waitForIdle()
    }

    private fun height(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().size.height

    /** Review: a reply that streams into the block (its text grows) doesn't undo Wrap. */
    @Test fun wrapHoldsWhileTheBlockGrows() {
        var text by mutableStateOf("```sh\n$long\n```")
        compose.setContent { CompositionLocalProvider(LocalToaster provides Toaster()) { TalariaTheme { app.talaria.markdown.MarkdownView(text) } } }
        compose.onNodeWithTag("wrapCode", useUnmergedTree = true).performClick(); compose.waitForIdle()
        assertTrue(hasTag("codeWrapped"))
        text = "```sh\n$long\necho more\n```"; compose.waitForIdle()
        assertTrue("still wrapped", hasTag("codeWrapped"))
    }

    /** Review: plain ASCII is measured on its longest line; a tab or a double-width character isn't one character wide, so then the whole block. */
    @Test fun whatTheWidthIsMeasuredOn() {
        assertEquals("a longer line", app.talaria.markdown.widthSample("short\na longer line\nmid"))
        for (odd in listOf("a longer line\n中文中文中文", "a longer line\n\t\tx", "a longer line\n🙂🙂🙂")) assertEquals(odd, app.talaria.markdown.widthSample(odd))
    }

    /** Review: Wrap set on the finished reply stays on when the turn moves into the history. */
    @Test fun wrapFollowsTheTurnIntoTheHistory() {
        val run = startRun()
        local.messagesDelayMs = 2_000 // the history is slow: Wrap is set on the finished task, before it is the history's
        run.finish(output = "Run this:\n\n```sh\n$long\necho done\n```")
        until { hasTag("wrapCode") }
        compose.onNodeWithTag("wrapCode", useUnmergedTree = true).performClick(); until { hasTag("codeWrapped") }
        assertTrue("still the live turn", h.graph.runs.trackers.value.isNotEmpty())
        local.messagesDelayMs = 0
        until(15_000) { h.graph.runs.trackers.value.isEmpty() }; compose.waitForIdle()
        assertTrue("still wrapped in the history", hasTag("codeWrapped"))
    }

    /** A table open full screen stays open, as it was sorted, while its reply comes in, ends and joins the history. */
    @Test fun anExploredTableOutlivesTheEndOfItsReply() {
        val run = startRun()
        val table = "| Host | CPU | Memory used | Disk free | Uptime | Notes that go on for quite a while so this column is wide |\n|---|--:|---|---|---|---|\n| web-1 | 12% | 1.2 GB | 340 GB | 41d | fine |\n| db-1 | 97% | 30.5 GB | 8 GB | 9d | fine |\n"
        val more = "| cache-1 | 5% | 1 GB | 20 GB | 2d | fine |\n"
        fun sorted() = compose.onNodeWithTag("sort-1", useUnmergedTree = true).fetchSemanticsNode().config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.StateDescription) { null }
        run.delta(table); until { hasTag("exploreTable") }; press("exploreTable"); until { hasTag("tableExplorer") && has("2 rows") }
        press("sort-1"); until { sorted() == "Sorted up" }
        run.delta(more); until { has("3 rows") }
        run.finish(output = table + more); until(15_000) { h.graph.runs.trackers.value.isEmpty() }; compose.waitForIdle()
        assertTrue("still open", hasTag("tableExplorer")); assertTrue(has("3 rows")); assertEquals("Sorted up", sorted())
        press("exploreDone"); until { !hasTag("tableExplorer") }; assertTrue(hasTag("exploreTable"))
    }

    /** Review: a note that takes another's place is another text: its code starts unwrapped. */
    @Test fun anotherNoteStartsUnwrapped() {
        val run = startRun()
        run.delta("```sh\n$long\n```"); run.toolStart("c1", "terminal", "ls")
        until { hasTag("commentary") && hasTag("wrapCode") }
        compose.onNodeWithTag("wrapCode", useUnmergedTree = true).performClick(); until { hasTag("codeWrapped") }
        run.toolDone("c1", "terminal"); run.delta("```sh\n$long --again\n```"); run.toolStart("c2", "terminal", "pwd")
        until { h.graph.runs.trackers.value.single().state.value.let { it.commentary.contains("--again") && it.answer.isEmpty() } }
        until { has("--again") } // the screen draws it on a later frame
        assertFalse(hasTag("codeWrapped"))
    }

    @Test fun aWideBlockWrapsAndCopyKeepsTheOriginal() {
        code("```sh\n$long\necho done\n```")
        assertTrue(hasTag("wrapCode")); assertFalse(hasTag("codeWrapped"))
        val oneLineEach = height("codeText")
        compose.onNodeWithTag("wrapCode", useUnmergedTree = true).performClick(); compose.waitForIdle()
        assertTrue("wrapped", hasTag("codeWrapped"))
        assertTrue("the long line really is on more lines: ${height("codeWrapped")} > $oneLineEach", height("codeWrapped") > oneLineEach)
        compose.onNodeWithContentDescription("Copy code").performClick(); compose.waitForIdle()
        assertEquals("$long\necho done", clip())
        compose.onNodeWithTag("wrapCode", useUnmergedTree = true).performClick(); compose.waitForIdle(); assertFalse(hasTag("codeWrapped"))
    }

    @Test fun aNarrowBlockHasNoWrap() { code("```\nls -la\n```"); assertFalse(hasTag("wrapCode")) }

    // ---- 3. last update ----

    private val running = RunUi("l", "a", "s", runId = "r", userText = "hi", phase = RunPhase.Running, startedAtMs = 0, polling = true)

    @Test fun progressAtIsKeptAndOnlyAMoveIsNews() {
        val a = RunReducer.applyStatus(running, RunStatus(status = "running", tool = "terminal", progress_at = 1_700_000_000.0), 10_000)
        assertEquals(1_700_000_000.0, a.progressAt!!, 0.0); assertTrue(a.statusProgress); assertEquals(10_000L, a.lastSignMs)
        val same = RunReducer.applyStatus(a, RunStatus(status = "running", tool = "terminal", progress_at = 1_700_000_000.0), 52_000)
        assertEquals("read again, nothing new", 10_000L, same.lastSignMs)
        assertNull("the poll names a tool: a step runs (READ-10)", lastUpdateText(same, 52_000)); assertEquals("Last update 42s ago", lastUpdateText(same.copy(statusTool = null), 52_000))
        val moved = RunReducer.applyStatus(same, RunStatus(status = "running", progress_at = 1_700_000_003.0), 60_000)
        assertEquals(60_000L, moved.lastSignMs); assertNull(lastUpdateText(moved, 61_000))
        // An event is news too.
        val event = RunReducer.apply(same, 4, RunEvent.ToolStarted("terminal", "ls", "x"), 70_000)
        assertEquals(70_000L, event.lastSignMs)
    }

    /** The agent's clock is never set against the phone's: an agent hours ahead or behind changes nothing. */
    @Test fun aClockThatIsOffChangesNothing() {
        for (at in listOf(1.0, 9_999_999_999.0)) {
            val a = RunReducer.applyStatus(running, RunStatus(status = "running", progress_at = at), 5_000)
            assertNull(lastUpdateText(a, 6_000)); assertEquals("Last update 20s ago", lastUpdateText(a, 25_000))
        }
    }

    @Test fun itIsNeverSaidWhileWaitingStoppingOrReconnectingNorCalledStuck() {
        val quiet = running.copy(lastSignMs = 0)
        assertEquals("Last update 1h 2m ago", lastUpdateText(quiet, 3_720_000))
        assertNull("no sign yet", lastUpdateText(running, 100_000))
        assertNull(lastUpdateText(quiet.copy(phase = RunPhase.WaitingApproval, prompts = listOf(Prompt(Prompt.Kind.Approval, "p", 1))), 100_000))
        assertNull(lastUpdateText(quiet.copy(conn = Conn.Reconnecting), 100_000))
        assertNull(lastUpdateText(quiet.copy(stopping = true), 100_000))
        assertNull(lastUpdateText(quiet.copy(outcome = RunPhase.Done), 100_000))
    }

    /** Review: polled without `progress_at`, the live line still changes with the tool the poll names, and that is news too. */
    @Test fun anotherToolFromAPollIsNews() {
        val a = RunReducer.applyStatus(running, RunStatus(status = "running", tool = "terminal"), 10_000)
        assertEquals("the same tool again: nothing new", 10_000L, RunReducer.applyStatus(a, RunStatus(status = "running", tool = "terminal"), 40_000).lastSignMs)
        val other = RunReducer.applyStatus(a, RunStatus(status = "running", tool = "read_file"), 50_000)
        assertEquals(50_000L, other.lastSignMs); assertNull(lastUpdateText(other, 55_000))
        assertEquals("a tool and then none is news too", 60_000L, RunReducer.applyStatus(other, RunStatus(status = "running"), 60_000).lastSignMs)
    }

    /** Review: once answered the task works again from then. The wait for the owner isn't counted as a quiet spell. */
    @Test fun afterAnAnswerItCountsFromTheAnswer() {
        val asking = running.copy(lastSignMs = 0, phase = RunPhase.WaitingApproval, prompts = listOf(Prompt(Prompt.Kind.Approval, "p", 1)))
        val back = RunReducer.removePrompt(asking, "p", 120_000)
        assertEquals(RunPhase.Running, back.phase); assertNull(lastUpdateText(back, 125_000))
        assertEquals("Last update 15s ago", lastUpdateText(back, 135_000))
    }

    /** In a chat: a task that is quiet between its steps says when the last update came, in neutral words. A step has its own clock instead (READ-10). */
    @Test fun aQuietTaskSaysWhenItLastMoved() {
        val run = startRun()
        run.toolStart("c1", "terminal", "make world")
        until { has("Running make world") }
        run.toolDone("c1", "terminal"); until { !has("Running make world") }
        assertFalse(hasTag("lastUpdate"))
        until(25_000) { has("Last update 1") }
        assertFalse("never called stuck", has("stuck"))
        run.delta("Built.")
        until { !hasTag("lastUpdate") }
    }

    // ---- 4. health warnings ----

    private fun detailed(json: String) = Readiness.of(app.talaria.api.HermesJson.decodeFromString(app.talaria.api.HealthDetailed.serializer(), json))

    @Test fun healthChecksBecomePlainWarnings() {
        val ok = detailed("""{"readiness":{"status":"ok","checks":{"disk":{"status":"ok","used_percent":41.0},"state_db":{"status":"ok"},"background_queues":{"status":"ok","active_api_runs":3}}}}""")
        assertEquals(emptyList<String>(), ok.warnings); assertEquals(3, ok.running)
        assertEquals(listOf("Storage almost full"), detailed("""{"readiness":{"checks":{"disk":{"status":"ok","used_percent":93.5}}}}""").warnings)
        assertEquals(listOf("Storage almost full"), detailed("""{"readiness":{"checks":{"disk":{"status":"degraded"}}}}""").warnings)
        assertEquals(listOf("Chat history temporarily unavailable"), detailed("""{"readiness":{"checks":{"state_db":{"status":"error","error":"database is locked at /home/x/state.db"}}}}""").warnings)
        assertEquals(listOf("Agent restarting"), detailed("""{"gateway_state":"draining","readiness":{"checks":{}}}""").warnings)
        val odd = detailed("""{"readiness":{"checks":{"mcp":{"status":"failed","detail":"secret path"}}}}""")
        assertEquals("its own words never shown", listOf("The agent reports a problem"), odd.warnings)
        val old = detailed("""{"active_agents":4}""")
        assertEquals(emptyList<String>(), old.warnings); assertNull("a Hermes without readiness: no number, not the stale one", old.running)
    }

    private fun withFullDisk() {
        local.healthChecks = buildJsonObject { put("disk", buildJsonObject { put("status", "ok"); put("used_percent", 96.0) }) }
        h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("newChat") }
    }

    @Test fun theAgentSheetShowsTheWarningsAndTheLiveCount() {
        local.otherApiRuns = 2; local.activeAgents = 0 // the live count, not the status file's
        withFullDisk()
        until { !has("Checking…") }; compose.waitForIdle() // the list has settled: the pill no longer moves under the tap
        assertEquals("nothing read before it opens", 0, local.requests.count { it.path == "/health/detailed" })
        compose.onNodeWithTag("status-Local").performClick()
        until { hasTag("agentWarning") && has("2 tasks running") }
        assertTrue(has("Storage almost full")); assertFalse("raw numbers stay hidden", has("96"))
    }

    @Test fun thePickerShowsTheWarnings() {
        withFullDisk()
        compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("picker").performClick()
        until { hasTag("agentWarning-agent-0") }
        assertTrue(has("Storage almost full"))
        assertEquals("read as it opens, once", 1, local.requests.count { it.path == "/health/detailed" })
    }

    /** Review: the picker shows only what it reads as it opens. A warning read earlier doesn't show first, while the agent is slow to answer. */
    @Test fun thePickerShowsNoEarlierWarning() {
        withFullDisk()
        assertEquals("Storage almost full", apart { h.graph.health.readDetailed("agent-0") }!!.warnings.single()) // read earlier, elsewhere
        local.healthChecks = kotlinx.serialization.json.JsonObject(emptyMap()); local.detailedDelayMs = 1_500
        compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("picker").performClick(); until { local.requests.count { it.path == "/health/detailed" } == 2 } // asked; the answer is still on its way
        compose.waitForIdle(); assertFalse("nothing old first", hasTag("agentWarning-agent-0"))
        Thread.sleep(2_000); compose.waitForIdle(); assertFalse(hasTag("agentWarning-agent-0"))
    }

    // ---- 5. job receipts ----

    private fun job(extra: String) = Job.parse(Json.parseToJsonElement("""{"id":"0123456789ab","name":"Backups",$extra}""").jsonObject)

    @Test fun aReceiptSaysHowTheRunWentAndItsDeliveryApart() {
        val done = job(""""latest_execution":{"id":"e1","status":"completed","started_at":"2030-01-01T09:00:00Z","finished_at":"2030-01-01T09:02:14Z","delivery_outcome":"queued"}""")
        assertEquals("Finished in 2m 14s · Delivery queued", done.receipt!!.words())
        assertEquals("Failed after 40s · Delivery failed", job(""""latest_execution":{"status":"failed","started_at":"2030-01-01T09:00:00Z","finished_at":"2030-01-01T09:00:40Z","delivery_outcome":"failed"}""").receipt!!.words())
        assertEquals("held back on purpose isn't a failure", "Finished · Not delivered, on purpose", job(""""latest_execution":{"status":"completed","delivery_outcome":"suppressed"}""").receipt!!.words())
        assertEquals("a word Hermes may add later isn't guessed at", "Finished", job(""""latest_execution":{"status":"completed","delivery_outcome":"carrier_pigeon"}""").receipt!!.words())
        val live = job(""""live_execution":{"status":"running","started_at":"2030-01-01T09:00:00Z"},"latest_execution":{"status":"completed"}""")
        assertEquals("Running for 1m 5s", live.receipt!!.words(Instant.parse("2030-01-01T09:01:05Z")))
        assertNull("nothing to say", job(""""latest_execution":{"id":"x","status":"unknown"}""").receipt!!.words())
        assertNull(job(""""latest_execution":null""").receipt)
    }

    @Test fun theJobCardOpensItsLastRun() {
        local.addJob("aaaaaaaaaaa1", "Backups", extra = buildJsonObject {
            put("last_run_at", "2030-01-01T09:02:14+00:00"); put("last_status", "ok")
            put("latest_execution", buildJsonObject { put("id", "e1"); put("status", "completed"); put("started_at", "2030-01-01T09:00:00+00:00"); put("finished_at", "2030-01-01T09:02:14+00:00"); put("delivery_outcome", "delivered") })
        })
        local.addJob("aaaaaaaaaaa2", "Never ran")
        h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("newChat") }
        compose.fromListMenu("Agents")
        compose.onNodeWithTag("jobs-agent-0").performClick()
        compose.openJob("aaaaaaaaaaa1"); compose.openJob("aaaaaaaaaaa2"); until { hasTag("lastRun-aaaaaaaaaaa1") }
        assertFalse("nothing recorded, nothing offered", hasTag("lastRun-aaaaaaaaaaa2"))
        assertFalse(hasTag("receipt-aaaaaaaaaaa1"))
        compose.onNodeWithTag("lastRun-aaaaaaaaaaa1").performScrollTo().performClick()
        until { hasTag("receipt-aaaaaaaaaaa1") }
        assertTrue(has("Finished in 2m 14s · Delivered")); assertTrue(has("Started "))
    }

    // ---- 6. taking a queued message back ----

    private fun queue(run: FakeHermes.Run, text: String) {
        run.toolStart("c1", "terminal", "df -h"); until { has("Running df -h") }
        compose.onNodeWithTag("composer").performTextInput(text)
        until { has("When it's done") }
        compose.onNodeWithText("When it's done").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("send").performClick()
        until { hasTag("queuedChip") }
    }

    @Test fun theQueuedMessageIsReadInFullAndTakenBack() {
        val run = startRun()
        val words = "then summarise it all in a table, with the free space per disk and what to delete first"
        queue(run, words)
        compose.onNodeWithTag("queuedOpen", useUnmergedTree = true).performClick()
        until { hasTag("queuedText") }; assertTrue(has(words))
        press("queuedTakeBack")
        until { !hasTag("queuedChip") }
        compose.onNodeWithTag("composer").assertTextEquals(words)
        val tracker = h.graph.runs.trackers.value.single()
        assertNull(tracker.state.value.queued)
        assertTrue("saved too", apart { h.rawStore.activeRuns().none { it.queued != null } })
        run.finish(output = "Disks ok."); until { has("Disks ok.") }; Thread.sleep(800)
        assertEquals("nothing sent by itself", 1, local.runs.size)
    }

    @Test fun withTextInTheBoxItAsksFirst() {
        val run = startRun()
        queue(run, "then summarise")
        compose.onNodeWithTag("composer").performTextInput("and also")
        compose.onNodeWithTag("queuedOpen", useUnmergedTree = true).performClick(); until { hasTag("queuedText") }
        press("queuedTakeBack")
        until { has("Add it to your message?") }
        assertTrue("not yet", hasTag("queuedChip"))
        compose.onNodeWithText("Add it").performClick()
        until { !hasTag("queuedChip") }
        compose.onNodeWithTag("composer").assertTextEquals("and also\n\nthen summarise")
    }

    @Test fun ifItAlreadyLeftItSaysSo() {
        val run = startRun()
        queue(run, "then summarise")
        compose.onNodeWithTag("queuedOpen", useUnmergedTree = true).performClick(); until { hasTag("queuedText") }
        run.finish(output = "Disks ok.")
        until { local.runs.size == 2 }
        press("queuedTakeBack")
        until { has("It had already been sent.") }
        compose.onNodeWithTag("composer").assertTextEquals("")
        assertEquals("then summarise", local.runs.values.maxByOrNull { it.id }!!.input)
    }

    /** Review: the screen that asked may go while it is written. Once the words are in the box they leave the queue all the same, or they would be sent too. */
    @Test fun aTakeBackCutShortStillLeavesTheQueue() {
        val run = startRun(); queue(run, "then summarise")
        val t = h.graph.runs.trackers.value.single(); val key = app.talaria.data.chatKey(t.state.value.agentId, run.sessionId)
        lateinit var job: kotlinx.coroutines.Job
        job = h.scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            // Written, and then the screen's scope ends before the queue is cleared.
            t.withdrawQueue { w -> val ok = h.graph.drafts.move(key) { it.copy(text = w) } == app.talaria.data.Drafts.Moved.Yes; job.cancel(); kotlinx.coroutines.yield(); ok }
        }
        job.start(); until { job.isCompleted }
        assertEquals("then summarise", h.graph.drafts[key].text); assertNull("not sent as well", t.state.value.queued)
    }

    /** Review: a new chat's box moves to the chat once it has its id. The words go to the box of the task's own chat, not to the box the screen named before. */
    @Test fun itGoesToTheBoxOfTheTasksOwnChat() {
        val run = startRun(); queue(run, "then summarise")
        val t = h.graph.runs.trackers.value.single()
        val stale = app.talaria.chat.ChatModel(h.graph, h.scope, Toaster(), t.state.value.agentId, null) // still names the new chat's box
        assertEquals(app.talaria.chat.ChatModel.TakenBack.Yes, apart { stale.takeQueuedBack(t) })
        assertEquals("then summarise", h.graph.drafts[app.talaria.data.chatKey(t.state.value.agentId, run.sessionId)].text)
        assertEquals("", h.graph.drafts[app.talaria.data.Drafts.newChat(t.state.value.agentId, false)].text)
    }

}
