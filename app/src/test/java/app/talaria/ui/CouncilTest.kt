package app.talaria.ui

import app.talaria.run.send
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import app.talaria.AppGraph
import app.talaria.api.MessageDto
import app.talaria.api.Prompt
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.history.Transcript
import app.talaria.data.KeptReply
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.ModelChoice
import app.talaria.run.RunError
import app.talaria.run.Timing
import app.talaria.ui.chat.ErrorCard
import app.talaria.ui.chat.QuestionCard
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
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
import org.robolectric.shadows.ShadowLooper

/** What the council of 2026-11-30 found (Fable, Astra, Neon), one test each. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class CouncilTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private val other = FakeHermes()
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(400, 600, 800))
    @After fun tearDown() { local.close(); other.close() }
    private fun hasTag(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun agent() = h.graph.agents.value.first()
    /** A store write (or a task's, which writes) never blocks the main thread: a write of the app's may be waiting for it (runBlocking here hung a full run). */
    private fun <T> apart(f: suspend () -> T): T { var out: Result<T>? = null; val t = Thread { out = runCatching { runBlocking { f() } } }.apply { start() }; val end = System.currentTimeMillis() + 15_000; while (t.isAlive && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(2) }; t.join(100); return (out ?: throw AssertionError("not done after 15 s")).getOrThrow() }
    private fun move(to: FakeHermes) { apart { h.graph.store.updateAgent("agent-0") { it.copy(baseUrl = to.baseUrl) } }; until { agent().baseUrl == to.baseUrl } }
    private fun model(s: FakeHermes.Session, g: UiHarness = h) = ChatModel(g.graph, g.scope, Toaster(), "agent-0", SessionDto(s.id))
    private fun harness() { h = UiHarness("Local" to local, timing = timing); until { h.graph.agents.value.isNotEmpty() } }
    private fun open(s: FakeHermes.Session = local.newSession("Web server")): FakeHermes.Session {
        h = UiHarness("Local" to local, timing = timing); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }; return s
    }
    private fun ask(text: String): FakeHermes.Run {
        val n = local.runs.size; compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick()
        until { local.runs.size > n && hasTag("liveLine") && h.graph.runs.trackers.value.any { it.state.value.let { x -> x.runId != null && x.userText == text } } }; return local.latestRun()
    }

    // ---- Astra 1: a message goes to the machine it was written for, or nowhere ----

    @Test fun aPendingSendNeverGoesToAnotherMachine() {
        harness(); val s = local.newSession("x"); local.reachable = false
        val t = h.graph.runs.send(agent(), s.id, "for local only", ModelChoice(null, null, null)); Thread.sleep(150); move(other)
        until { t.state.value.sendFailed }; assertEquals(RunError.NotSent, t.state.value.error); assertTrue(other.requests.none { it.method == "POST" })
        // after a restart it isn't sent there either, and the text is still there
        val again = UiHarness("Local" to other, restartOf = h, timing = timing); until { again.graph.runs.trackers.value.isNotEmpty() }; Thread.sleep(300); ShadowLooper.idleMainLooper()
        assertTrue(other.requests.none { it.method == "POST" }); assertEquals("for local only", again.graph.runs.trackers.value.single().state.value.userText)
    }
    @Test fun aSendThatWasOnItsWayWhenTheAppDiedIsBoundToo() {
        harness(); val s = local.newSession("x"); local.reachable = false
        val t = h.graph.runs.send(agent(), s.id, "for local only", ModelChoice(null, null, null))
        until { runBlocking { h.graph.store.activeRuns() }.any { it.address == local.baseUrl && !it.failed && it.posted } }; h.graph.runs.release(t); move(other)
        val again = UiHarness("Local" to other, restartOf = h, timing = timing); until { again.graph.runs.trackers.value.singleOrNull()?.state?.value?.sendFailed == true }
        assertTrue(other.requests.none { it.method == "POST" })
        val tr = again.graph.runs.trackers.value.single(); other.newSession("x", s.id); again.graph.runs.retry(tr); Thread.sleep(300); ShadowLooper.idleMainLooper(); assertTrue("it may have arrived at the first one: it never goes elsewhere, not even on a tap", other.runs.isEmpty()); assertTrue(tr.state.value.maybe)
    }
    /** The first task's end is only learned back on its own machine: then the queued words go there, by themselves. */
    @Test fun aQueuedMessageIsBoundToo() {
        harness(); val s = local.newSession("x"); val t = h.graph.runs.send(agent(), s.id, "go", ModelChoice(null, null, null)); until { local.runs.size == 1 && t.state.value.runId != null }
        assertTrue(h.queue(t, "then this")); move(other); local.dropAllConnections(); Thread.sleep(300); local.latestRun().finish(output = "Done.")
        Thread.sleep(1500); ShadowLooper.idleMainLooper(); assertTrue(other.requests.none { "/v1/runs" in it.path }); assertEquals("still waiting", "then this", t.state.value.queued)
        move(local); until(15_000) { local.runs.size == 2 }; assertEquals("then this", local.latestRun().input); assertTrue(other.requests.none { "/v1/runs" in it.path })
    }
    /** The end is learned while the agent points elsewhere: the queued words are "Not sent" there, never sent elsewhere, and a tap sends them where the agent is now. */
    @Test fun aQueuedMessageWhoseEndIsSeenElsewhereWaitsForTheOwner() {
        harness(); val s = local.newSession("x"); val t = h.graph.runs.send(agent(), s.id, "go", ModelChoice(null, null, null)); until { local.runs.size == 1 && t.state.value.runId != null }
        until { local.requests.any { it.path.endsWith("/events") } }; Thread.sleep(200) // its end comes over a connection that is already open
        assertTrue(h.queue(t, "then this")); move(other); local.latestRun().finish(output = "Done.")
        until { h.graph.runs.trackers.value.any { it !== t && it.state.value.userText == "then this" } }
        val next = h.graph.runs.trackers.value.first { it !== t && it.state.value.userText == "then this" }
        until { next.state.value.sendFailed }; assertEquals(RunError.NotSent, next.state.value.error); assertTrue(other.requests.none { "/v1/runs" in it.path })
        move(local); Thread.sleep(1000); ShadowLooper.idleMainLooper(); assertEquals("not by itself", 1, local.runs.size)
        h.graph.runs.retry(next); until(15_000) { local.runs.size == 2 }; assertEquals("then this", local.latestRun().input); assertTrue(other.requests.none { "/v1/runs" in it.path })
    }

    // ---- Astra 2: Stop holds although the app dies before the agent answers ----

    @Test fun stopIsRememberedWhenTheAppDies() {
        harness(); val s = local.newSession("x"); local.runPostDelayMs = 1500
        val t = h.graph.runs.send(agent(), s.id, "go", ModelChoice(null, null, null)); until { local.requests.any { it.path == "/v1/runs" } }
        apart { t.stop() }; until { runBlocking { h.graph.store.activeRuns() }.any { it.stop } }; h.graph.runs.release(t) // killed
        Thread.sleep(1700); local.runPostDelayMs = 0
        assertTrue(local.requests.none { it.path.endsWith("/stop") })
        val again = UiHarness("Local" to local, restartOf = h, timing = timing); until { local.requests.any { it.path.endsWith("/stop") } }
        assertEquals(1, local.runs.size); assertTrue(again.graph.runs.trackers.value.size <= 1)
    }

    /** Never sent for that: a stop of something that hadn't left the phone, or that the agent wouldn't know again. */
    @Test fun aStopNeverStartsAnything() {
        harness(); val s = local.newSession("x"); val now = System.currentTimeMillis()
        fun record(id: String, posted: Boolean, at: Long) = app.talaria.data.ActiveRun(null, s.id, "agent-0", userText = id, startedAtMs = at, localId = id, idempotencyKey = "k-$id", address = local.baseUrl, stop = true, posted = posted)
        apart { h.graph.store.putRun(record("never sent", false, now)); h.graph.store.putRun(record("long ago", true, now - 3_600_000)) }
        val again = UiHarness("Local" to local, restartOf = h, timing = timing); until { again.graph.runs.trackers.value.count { it.state.value.sendFailed } == 2 }; Thread.sleep(300); ShadowLooper.idleMainLooper()
        assertTrue(local.requests.none { it.path == "/v1/runs" })
    }
    /** It plainly never connected: the app knows that the agent can't have it. */
    @Test fun aSendThatNeverConnectedIsNotPosted() {
        harness(); val s = local.newSession("x"); local.close(); val t = h.graph.runs.send(agent(), s.id, "go", ModelChoice(null, null, null))
        until(15_000) { t.state.value.sendFailed }; assertFalse(t.posted); assertFalse(runBlocking { h.graph.store.activeRuns() }.single().posted)
    }
    /** Accepted, stop on its way, and the app dies: the stop is sent when it opens again. */
    @Test fun aStopThatWasOnItsWayIsSentAgain() {
        harness(); val s = local.newSession("x"); val run = h.graph.runs.send(agent(), s.id, "go", ModelChoice(null, null, null)); until { run.state.value.runId != null }
        apart { h.graph.store.putRun(app.talaria.data.ActiveRun(run.state.value.runId, s.id, "agent-0", userText = "go", startedAtMs = System.currentTimeMillis(), localId = run.localId, address = local.baseUrl, stop = true, posted = true)) }; h.graph.runs.release(run)
        UiHarness("Local" to local, restartOf = h, timing = timing); until { local.requests.any { it.path.endsWith("/stop") } }
    }

    // ---- Astra 3, Fable 5: text added to a running task ----

    @Test fun anAdditionOutlivesTheScreen() {
        val s = open(); val run = ask("go"); local.steerDelayMs = 700; run.steerOpen = true
        compose.onNodeWithTag("composer").performTextInput("also this"); compose.onNodeWithTag("send").performClick(); until { local.requests.any { it.path.endsWith("/steer") } }
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { "also this" in local.steers }
        Thread.sleep(200); ShadowLooper.idleMainLooper(); assertEquals("", h.graph.drafts[chatKey("agent-0", s.id)].text)
    }
    /** Nobody knows whether it arrived: it isn't put back as "not sent", and it's still there (docs/SENDING.md). */
    @Test fun anAdditionWhoseAnswerIsLostIsKeptAndSaidSo() {
        val s = open(); ask("go"); local.steerDelayMs = 2500
        compose.onNodeWithTag("composer").performTextInput("also this"); compose.onNodeWithTag("send").performClick(); until { local.requests.any { it.path.endsWith("/steer") } }
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("newChat") && !hasTag("composer") }; Thread.sleep(50); local.dropAllConnections()
        val k = chatKey("agent-0", s.id); until { h.graph.drafts.maybeAdded(k).map { it.words } == listOf("also this") }; assertEquals("", h.graph.drafts[k].text); compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("maybeAdded") && has("This may have been added") }
    }

    // ---- Astra 4: another answer says nothing about a reply whose question isn't loaded ----

    @Test fun anUnrelatedAnswerNeverErasesAKeptReply() {
        harness(); val s = local.newSession("x"); val c = chatKey("agent-0", s.id)
        with(local) { s.addMessage(msg("user", "is it safe?")); repeat(30) { s.addMessage(msg("user", "question $it")); s.addMessage(msg("assistant", "Yes, number $it.")) } }
        val key = runBlocking { h.graph.client("agent-0")!!.messages(s.id, 100).data }.first().key
        h.graph.keptReplies.set(c, "a", KeptReply("is it safe?", 1_000, "Yes.", key)); h.graph.keptReplies.set(c, "b", KeptReply("never saved", System.currentTimeMillis() - 5_000, "Yes", null))
        val m = model(s); until { !m.refreshing && m.history.isNotEmpty() }; Thread.sleep(100); ShadowLooper.idleMainLooper()
        assertEquals(setOf("a", "b"), m.kept.keys)
        var n = 0; while (m.hasOlder && n++ < 5) runBlocking { m.loadOlderNow(30) }
        assertEquals("Yes.", m.shownTurns(emptyList()).first { it.userText == "is it safe?" }.answer)
    }

    /** The same short words under another question, with everything loaded: still not this one's reply. */
    @Test fun lookAlikeWordsNeverRemoveAKeptReply() {
        harness(); val s = local.newSession("x"); with(local) { s.addMessage(msg("user", "other")); s.addMessage(msg("assistant", "Yes")) }
        h.graph.keptReplies.set(chatKey("agent-0", s.id), "a", KeptReply("never saved", System.currentTimeMillis() - 5_000, "Yes", null))
        val m = model(s); until { !m.refreshing && m.history.isNotEmpty() }; Thread.sleep(100); ShadowLooper.idleMainLooper()
        assertEquals(setOf("never saved" to "Yes", "other" to "Yes"), m.shownTurns(emptyList()).map { it.userText to it.answer }.toSet())
    }

    // ---- Fable 4, 3, 8 ----

    /** A failed task: Hermes writes its error down as an ordinary row. It isn't the reply in other words. */
    @Test fun hermesErrorRowNeverReplacesHalfAReply() {
        val s = open(); val run = ask("go"); run.delta("Half of a reply, then"); until { has("Half of a reply, then") }
        run.finish("failed", output = "", usage = null, error = "Hermes hit repeated errors", transcript = listOf(local.msg("assistant", "Hermes hit repeated errors and stopped this turn. Details: usage limit")))
        until { h.graph.runs.trackers.value.isEmpty() }; idle(); assertTrue(has("Half of a reply, then")); assertFalse(has("stopped this turn"))
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("newChat") }; compose.onNodeWithText("Web server").performClick(); until { has("Half of a reply, then") }; idle()
        assertTrue(has("Half of a reply, then")); assertTrue(s.id.isNotEmpty())
    }
    @Test fun aMessageThatWasNeverSavedIsKeptAlthoughTheSameWordsWereSentBefore() {
        val s = local.newSession("Web server"); with(local) { s.addMessage(msg("user", "continue", buildJsonObject { put("timestamp", System.currentTimeMillis() / 1000.0 - 7200) })); s.addMessage(msg("assistant", "Earlier reply.", buildJsonObject { put("timestamp", System.currentTimeMillis() / 1000.0 - 7100) })) }
        h = UiHarness("Local" to local, timing = timing); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }; idle(); local.messagesDelayMs = 1500; compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") } // sent before the history is there
        val run = ask("continue"); s.messages.removeAt(s.messages.size - 1)
        run.finish("failed", output = "", usage = null, error = "Codex auth is missing access_token.", transcript = emptyList()); until { hasTag("errorCard") }
        until { h.graph.keptReplies.of(chatKey("agent-0", s.id)).values.any { it.question == "continue" && it.text.isEmpty() } }; assertTrue(has("Earlier reply."))
        Thread.sleep(300); ShadowLooper.idleMainLooper(); idle(); assertTrue("not merged into the earlier question", h.graph.keptReplies.of(chatKey("agent-0", s.id)).values.any { it.question == "continue" }); assertTrue(hasTag("errorCard"))
    }
    @Test fun aStoppedTasksStatusTextIsNotItsReply() {
        open(); val run = ask("go"); run.delta("Half"); until { has("Half") }; run.streamGone = true; local.dropAllConnections()
        run.finish("cancelled", output = "Operation interrupted: waiting for the provider to recover (cycle 3/5).", usage = null, transcript = emptyList())
        until(15_000) { h.graph.runs.trackers.value.isEmpty() }; idle(); assertFalse(has("Operation interrupted")); assertTrue(has("Half"))
        val second = ask("again"); second.streamGone = true; local.dropAllConnections()
        second.finish("cancelled", output = "Operation interrupted: waiting for the provider to recover (cycle 3/5).", usage = null, transcript = emptyList())
        until(15_000) { h.graph.runs.trackers.value.none { it.state.value.outcome == null } }; idle(); assertFalse(has("Operation interrupted"))
    }

    // ---- Fable 2: a double tap answers one prompt ----

    @Test fun theSecondHalfOfADoubleTapIsNotAnAnswerToTheNextPrompt() {
        open(); val run = ask("go"); run.approval("a1", "rm old.log", "First."); run.approval("a2", "rm -rf /srv", "Second."); until { has("rm old.log") }; idle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("choice-once").performClick(); val end = System.currentTimeMillis() + 5000; while (!has("rm -rf /srv") && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame(); Thread.sleep(5) }
        compose.mainClock.advanceTimeBy(100); compose.onNodeWithTag("choice-once").performClick(); compose.mainClock.advanceTimeBy(100); Thread.sleep(400)
        assertEquals(1, local.requests.count { it.path.endsWith("/approval") }); assertTrue(has("rm -rf /srv"))
        compose.onNodeWithTag("choice-deny").performClick(); compose.mainClock.autoAdvance = true // Deny always works; until { local.requests.count { it.path.endsWith("/approval") } == 2 }
    }

    // ---- Astra 9, Fable 1: the buttons of a long prompt can always be reached ----

    private fun reachable(prompt: (FakeHermes.Run) -> Unit, tag: String) {
        local.newSession("Web server"); h = UiHarness("Local" to local, timing = timing)
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, 2f)) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { has("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }
        val run = ask("go"); prompt(run); until { hasTag(tag) }; idle()
        compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed(); compose.onNodeWithTag("composer").assertIsDisplayed()
        compose.waitForIdle(); compose.mainClock.advanceTimeBy(700) // the scroll moved the card, and it wasn't a finger's: none counts for 0.6 s after that
        compose.onNodeWithTag(tag).performClick(); until { local.requests.any { it.method == "POST" && (it.path.endsWith("/approval") || it.path.endsWith("/clarify")) } }
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun denyIsReachableUnderALongCommand() = reachable({ it.approval("a1", (1..60).joinToString("\n") { n -> "line $n of a rather long script" }, "Deploy.") }, "choice-deny")
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun skipIsReachableUnderALongQuestion() = reachable({ it.clarify("c1", "Which of these? ".repeat(40), (1..8).map { n -> "Choice number $n with many words in it" }) }, "skipQuestion")

    // ---- Astra 11: a question that replaces another starts fresh ----

    @Test fun aReplacementQuestionStartsFresh() {
        val p = mutableStateOf(Prompt(Prompt.Kind.Clarify, "c1", 1, question = "Which?", choices = listOf("a", "b"), multiSelect = true))
        compose.setContent { TalariaTheme { QuestionCard(p.value, "Local", false, { _, _, _ -> }, {}) } }
        fun on() = compose.onNode(hasText("a") and androidx.compose.ui.test.isToggleable()).fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState)
        compose.onNode(hasText("a") and androidx.compose.ui.test.isToggleable()).performClick(); compose.waitForIdle(); assertEquals(ToggleableState.On, on())
        p.value = p.value.copy(generation = 2); compose.waitForIdle(); assertEquals(ToggleableState.Off, on())
    }

    // ---- Astra 6, Fable 6 and 7: deleted and removed ----

    @Test fun aDeletedChatLeavesTheSavedList() {
        harness(); val c = h.graph.cache; val a = SessionDto("s1", title = "Secret"); val b = SessionDto("s2", title = "Other"); val row = MessageDto(id = JsonPrimitive(1), role = "user", content = JsonPrimitive("hi"))
        c.putSessions("agent-0", listOf(a, b)); c.putMessages("agent-0", "s1", listOf(row)); c.forgetChat("agent-0", "s1")
        assertEquals(listOf("s2"), c.sessions("agent-0")!!.map { it.id }); assertNull(c.messages("agent-0", "s1"))
        c.putSessions("agent-0", listOf(a, b)); c.putMessages("agent-0", "s1", listOf(row)) // asked for before it was deleted
        assertEquals(listOf("s2"), c.sessions("agent-0")!!.map { it.id }); assertNull(c.messages("agent-0", "s1"))
    }
    @Test fun aRemovedAgentsChatsLeaveThePhone() {
        val s = local.newSession("Web server"); with(local) { s.addMessage(msg("user", "q")); s.addMessage(msg("assistant", "Private answer.")) }
        h = UiHarness("Local" to local, "Cloud" to other, timing = timing); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { has("Private answer.") && h.graph.cache.messages("agent-0", s.id) != null }
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("newChat") }
        compose.fromListMenu("Agents"); compose.onNodeWithTag("agentRow-agent-0").performClick(); until { hasTag("saveAgent") }
        compose.onNodeWithText("Remove this agent").performScrollTo().performClick(); until { has("Remove Local?") }; compose.onNodeWithText("Remove").performClick()
        until { h.graph.agents.value.size == 1 && h.graph.cache.messages("agent-0", s.id) == null }; idle()
        assertNull(h.graph.cache.sessions("agent-0")); h.graph.cache.putMessages("agent-0", s.id, listOf(MessageDto(id = JsonPrimitive(1), role = "user", content = JsonPrimitive("late")))); assertNull(h.graph.cache.messages("agent-0", s.id))
        until { hasTag("newChat") }; assertFalse(has("Private answer."))
    }

    /** The agent's clock is minutes off: a finished task still finds its own question, and nothing shows twice. */
    @Test fun aClockThatIsMinutesOffChangesNothing() {
        for (off in listOf(-7 * 60_000L, 7 * 60_000L)) {
            val f = FakeHermes().also { it.clockAheadMs = off }; val g = UiHarness("Local" to f, timing = timing); until { g.graph.agents.value.isNotEmpty() }
            val s = f.newSession("x"); val m = model(s, g); until { !m.refreshing }; m.resend("go"); until { f.runs.size == 1 }
            f.latestRun().delta("Done here."); f.latestRun().finish(output = "Done here."); until { g.graph.runs.trackers.value.isEmpty() }
            assertEquals("$off", listOf("go" to "Done here."), m.shownTurns(m.liveRuns(emptyList())).map { it.userText to it.answer }); assertTrue(m.kept.isEmpty()); f.close()
        }
    }

    // ---- Astra 10, 12, 13; Fable 9, 11, 13 ----

    @Test fun theOwnersOwnQuoteIsNeverTakenForHermes() {
        fun row(id: Int, role: String, text: String, finish: String? = null) = MessageDto(id = JsonPrimitive(id), role = role, content = JsonPrimitive(text), finish_reason = finish)
        val quote = "[System: The previous response was cut off by the length limit]: what does that mean?"
        assertEquals(listOf("go" to "Done.", quote to "It means…"), Transcript.turns(listOf(row(1, "user", "go"), row(2, "assistant", "Done.", "stop"), row(3, "user", quote), row(4, "assistant", "It means…"))).map { it.userText to it.answer })
    }
    @Test fun anUnconfirmedSendNeverSaysTheAgentIsWorking() {
        compose.setContent { TalariaTheme { ErrorCard(RunError.Unreachable, "Local", accepted = false) {} } }
        assertFalse(has("keeps working")); assertTrue(has("It may have arrived."))
    }
    @Test fun aSecondTapOnSaveAddsNothing() {
        h = UiHarness(timing = timing); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("firstRunStart") }; compose.onNodeWithTag("firstRunStart").performClick(); until { hasTag("fieldUrl") }
        fun type(tag: String, v: String) = compose.onNode(androidx.compose.ui.test.hasSetTextAction() and (hasTestTag(tag) or androidx.compose.ui.test.hasAnyAncestor(hasTestTag(tag)))).performTextInput(v)
        type("fieldName", "One"); type("fieldUrl", "https://agent.invalid"); type("fieldKey", "made-up-key-0123456789"); idle()
        compose.mainClock.autoAdvance = false
        fun twice() { val save = compose.onNodeWithTag("saveAgent").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action!!; compose.runOnUiThread { save(); save() }; compose.mainClock.autoAdvance = true }
        twice(); until(20_000) { has("Save anyway") }; assertTrue(h.graph.agents.value.isEmpty()) // tested first: nothing answers there
        idle(); compose.mainClock.autoAdvance = false; twice()
        until { h.graph.agents.value.isNotEmpty() }; Thread.sleep(300); ShadowLooper.idleMainLooper(); assertEquals(1, h.graph.agents.value.size)
    }

    // ---- the owner's choices (A for all) ----

    private fun type(text: String) { compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick() }
    @Test fun aFailedSendCanBeTakenBack() {
        val s = open(); local.reachable = false; type("not yet"); until(15_000) { hasTag("takeBack") }
        compose.onNodeWithTag("composer").performTextInput("typing"); compose.onNodeWithTag("takeBack").performScrollTo().performClick(); until { !hasTag("takeBack") }
        val box = h.graph.drafts[chatKey("agent-0", s.id)].text; assertTrue(box, box.startsWith("not yet") && box.endsWith("typing"))
        until { runBlocking { h.graph.store.activeRuns() }.isEmpty() }; local.reachable = true; Thread.sleep(300); ShadowLooper.idleMainLooper(); assertTrue("nothing is sent by itself", local.runs.isEmpty())
    }
    /** "Tap to retry" and then this button before the screen has changed: it is on its way, so it stays there. */
    @Test fun whatIsBeingSentAgainCannotBeTakenBack() {
        val s = open(); local.reachable = false; type("once"); until(15_000) { hasTag("takeBack") }; local.reachable = true
        val t = h.graph.runs.trackers.value.single(); val m = ChatModel(h.graph, h.scope, Toaster(), "agent-0", app.talaria.api.SessionDto(id = s.id)); compose.runOnUiThread { m.retrySend(t); m.takeBack(t) }
        until { local.runs.size == 1 }; assertEquals("", m.draft); assertTrue(h.graph.runs.trackers.value.single() === t)
    }
    @Test fun takenBackOnceAndNotSentAfterwards() {
        val s = open(); local.reachable = false; type("once"); until(15_000) { hasTag("takeBack") }; local.reachable = true
        val t = h.graph.runs.trackers.value.single(); val m = ChatModel(h.graph, h.scope, Toaster(), "agent-0", app.talaria.api.SessionDto(id = s.id)); compose.runOnUiThread { m.takeBack(t); m.takeBack(t); m.retrySend(t) }
        assertEquals("once", m.draft); Thread.sleep(400); ShadowLooper.idleMainLooper(); assertTrue(local.runs.isEmpty()); assertTrue("not started again", t.state.value.sendFailed)
    }
    /** Taken back at the first possible moment and killed: what is in storage must not send itself at the next start. */
    @Test fun aFailedSendIsSavedAsFailedBeforeItIsShown() {
        open(); val seen = java.util.Collections.synchronizedList(mutableListOf<Boolean>()); local.reachable = false
        val job = CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch { h.graph.runs.trackers.first { it.isNotEmpty() }.single().state.first { it.sendFailed }; seen += runBlocking { h.graph.store.activeRuns() }.single().failed }
        type("once"); until(15_000) { hasTag("takeBack") && seen.isNotEmpty() }; job.cancel(); assertEquals(listOf(true), seen.toList())
    }
    /** Killed at any moment, the text is in storage somewhere. */
    @Test fun theSavedMessageGoesOnlyOnceTheBoxIsSaved() {
        val s = open(); local.reachable = false; type("keep me"); until(15_000) { hasTag("takeBack") }
        val lost = java.util.concurrent.atomic.AtomicBoolean(); val done = java.util.concurrent.atomic.AtomicBoolean()
        // Both reads in this order: a message that moved between them is in the box by then.
        val watch = Thread { while (!done.get()) runBlocking { if (h.graph.store.activeRuns().isEmpty() && h.graph.store.drafts()[chatKey("agent-0", s.id)]?.text != "keep me") lost.set(true) } }.apply { start() }
        val m = ChatModel(h.graph, h.scope, Toaster(), "agent-0", app.talaria.api.SessionDto(id = s.id)); compose.runOnUiThread { m.takeBack(h.graph.runs.trackers.value.single()) }
        until { runBlocking { h.graph.store.activeRuns() }.isEmpty() }; done.set(true); watch.join(); assertFalse(lost.get())
        assertEquals("keep me", runBlocking { h.graph.store.drafts() }[chatKey("agent-0", s.id)]?.text)
    }
    /** It may have arrived: sending it again from the box would be a second message, so that is said. */
    @Test fun takingBackWhatMayHaveArrivedSaysSo() {
        open(); local.dropRunPostAfterAdmit.set(1); local.onRunStarted = { local.reachable = false }; type("maybe"); until(15_000) { hasTag("takeBack") }
        compose.onNodeWithTag("takeBack").performScrollTo().performClick(); until { has("may have arrived after all") }; assertEquals(1, local.runs.size)
    }
    @Test fun takingBackWhatNeverLeftSaysNothing() {
        open(); other.close(); move(other); type("no"); until(15_000) { hasTag("takeBack") }; compose.onNodeWithTag("takeBack").performScrollTo().performClick(); until { !hasTag("takeBack") }; idle(); assertFalse(has("may have arrived"))
    }
    private fun newChat() { compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") } }
    private fun list() { local.newSession("Web server"); h = UiHarness("Local" to local, timing = timing); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { hasTag("newChat") }; idle() }
    private fun back() { compose.onNodeWithContentDescription("Back to chats").performClick(); until { hasTag("newChat") } }
    @Test fun aNewChatsFailedFirstMessageIsShownAgain() {
        list(); newChat(); local.reachable = false; type("first words"); until(15_000) { hasTag("takeBack") }
        back(); newChat(); until { has("first words") && hasTag("takeBack") }
        local.reachable = true; assertTrue(has("Not sent")); compose.onNodeWithTag("fix").performScrollTo().performClick(); until { local.runs.size == 1 }; assertEquals("first words", local.latestRun().input)
    }
    /** Another message starts the chat: the failed one isn't in it, and waits in the next new chat. */
    @Test fun aFailedFirstMessageNeverEndsUpInAnotherChat() {
        list(); newChat(); local.reachable = false; type("first words"); until(15_000) { hasTag("takeBack") }; local.reachable = true
        type("other words"); until { local.runs.size == 1 }; until { !has("first words") }; assertEquals("other words", local.latestRun().input)
        local.latestRun().finish(output = "Fine."); back(); newChat(); until { has("first words") && hasTag("takeBack") }; assertFalse(has("other words"))
    }
    /** "Edit agent" and back: the same chat, not an empty new one. */
    @Test fun comingBackToANewChatComesBackToIt() {
        list(); newChat(); local.runPostDelayMs = 0; type("first words"); until { local.runs.size == 1 && has("first words") }; local.latestRun().delta("Working on it."); until { has("Working on it.") }
        val nav = Screen.Chat("agent-0", null); val m = ChatModel(h.graph, h.scope, Toaster(), "agent-0", null); m.onAdopted = { a, x -> nav.opened = a to x }
        m.startRun(agent(), "second chat"); until { nav.opened != null }; assertEquals(h.graph.runs.trackers.value.last().state.value.sessionId, nav.opened!!.second.id)
        val back = ChatModel(h.graph, h.scope, Toaster(), nav.opened!!.first, nav.session ?: nav.opened!!.second); until { back.liveRuns(h.graph.runs.trackers.value).map { it.second.userText } == listOf("second chat") }
    }
    @Test fun thatItMayHaveArrivedIsKnownAfterARestart() {
        harness(); val s = local.newSession("x")
        for (p in listOf(true, false)) apart { h.graph.store.putRun(app.talaria.data.ActiveRun(null, s.id, "agent-0", userText = "$p", startedAtMs = System.currentTimeMillis(), localId = "l$p", idempotencyKey = "k$p", address = local.baseUrl, failed = true, posted = p)) }
        val again = UiHarness("Local" to local, restartOf = h, timing = timing); until { again.graph.runs.trackers.value.size == 2 }
        assertEquals(setOf("true" to true, "false" to false), again.graph.runs.trackers.value.map { it.state.value.userText to it.posted }.toSet())
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun nothingIsClippedAtHugeText() {
        local.newSession("Web server"); h = UiHarness("AtomGPU Agent with a long name" to local, timing = timing)
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, 2f)) { TalariaTheme { TalariaRoot(h.graph) } } }
        fun whole(text: String) { val r = mutableListOf<androidx.compose.ui.text.TextLayoutResult>(); val n = compose.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().first()
            n.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(r); val box = n.boundsInRoot; assertTrue("$text ${r[0].size} in $box", box.height >= r[0].multiParagraph.height - 1 && box.width >= 20) }
        until { has("New chat") && has("Web server") }; idle(); whole("New chat"); compose.onNodeWithText("Web server").performClick(); until { hasTag("picker") && has("sonnet") }; idle() // #191: no model is named before the chat's record is in
        val b = compose.onNodeWithTag("picker").fetchSemanticsNode().boundsInRoot; assertTrue("$b", b.height / 2 >= 44); whole("AtomGPU"); whole("sonnet")
        val bar = compose.onNodeWithTag("picker").fetchSemanticsNode().boundsInRoot; assertTrue(bar.top >= 0)
    }

    // ---- Neon ----

    /** The agent's list doesn't hold the new task at all: earlier tasks' replies aren't its reply. */
    @Test fun earlierTurnsAreNeverTakenForThisTasks() {
        val s = local.newSession("Web server"); val old = System.currentTimeMillis() / 1000.0 - 7200
        with(local) { s.addMessage(msg("user", "Hi", buildJsonObject { put("timestamp", old) })); s.addMessage(msg("assistant", "Hello there. It works.", buildJsonObject { put("timestamp", old + 5) })) }
        open(s); val run = ask("Explain X"); s.messages.removeAt(s.messages.size - 1); run.delta("It works"); until { has("It works") }
        compose.onNodeWithContentDescription("Back to chats").performClick(); run.finish(output = "It works", transcript = emptyList())
        until(15_000) { h.graph.keptReplies.of(chatKey("agent-0", s.id)).values.any { it.text == "It works" } }
        until { hasTag("newChat") }; idle(); compose.onNodeWithText("Web server").performClick(); until { has("Explain X") }; idle(); assertTrue(has("Explain X"))
    }
    @Test fun anUnreadableSettingsFileStaysLocked() {
        harness(); val ds = UiHarness::class.java.getDeclaredField("ds").apply { isAccessible = true }.get(h) as androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>
        apart { ds.updateData { p -> p.toMutablePreferences().apply { this[androidx.datastore.preferences.core.stringPreferencesKey("settings_v1")] = "{broken" } } }
        apart { h.graph.store.updateSettings { it.copy(askedNotifications = true) } }
        assertTrue(runBlocking { h.graph.store.settings.first() }.appLock)
    }
    @Test fun aTableInsideAQuoteIsDrawn() {
        compose.setContent { TalariaTheme { app.talaria.markdown.MarkdownView("> Before\n>\n> | A | B |\n> |---|---|\n> | one | two |\n\nAfter") } }
        compose.waitForIdle(); assertTrue(has("one") && has("After"))
    }
    @Test fun aLinkWithoutALetterInItsNameIsDrawn() {
        assertEquals("example.com", app.talaria.links.WebAddress.parse("https://www.example.com/x")!!.site); assertTrue(app.talaria.links.WebAddress.parse("https://www./x")!!.site.isNotBlank())
        compose.setContent { TalariaTheme { app.talaria.ui.chat.SourcesPill(listOf(app.talaria.links.Source(app.talaria.links.WebAddress.parse("https://www./path")!!, "x"))) {} } }
        compose.waitForIdle()
    }
    /** New rows on the agent push the older ones back: the same page isn't asked for again and again. */
    @Test fun scrollingUpAsksForEachPageOnce() {
        harness(); val s = local.newSession("x"); fun add(n: Int) = with(local) { repeat(n) { s.addMessage(msg("user", "q")); s.addMessage(msg("assistant", "a")) } }
        add(40); val m = model(s); until { !m.refreshing && m.history.size == 30 }; add(40)
        var n = 0; while (m.hasOlder && n++ < 12) runBlocking { m.loadOlderNow(30) }
        val asked = local.requests.filter { it.path.endsWith("/messages") && it.query["offset"] != null }.map { it.query["offset"] }
        assertEquals("$asked", asked.size, asked.toSet().size); assertTrue("$n", n <= 6); assertTrue(m.history.size >= 80)
    }
    @Test fun olderMessagesStayReachableWhenAQuestionIsMissing() {
        val s = local.newSession("Web server"); with(local) { repeat(120) { s.addMessage(msg("user", "q$it")); s.addMessage(msg("assistant", "a$it")) } }
        harness(); val m = model(s); until { !m.refreshing && m.hasOlder }
        m.resend("My only copy"); until { local.runs.isNotEmpty() }; val run = local.latestRun(); s.messages.removeIf { it.toString().contains("My only copy") }
        run.finish("failed", output = "", usage = null, error = "Codex auth is missing access_token.", transcript = emptyList()); until(20_000) { m.liveKept.values.any { it } }
        assertTrue(m.hasOlder)
    }
    @Test fun onePromptGetsOneAnswerFromWhicheverScreen() {
        harness(); val s = local.newSession("x"); val t = h.graph.runs.send(agent(), s.id, "go", ModelChoice(null, null, null)); until { local.runs.size == 1 && t.state.value.runId != null }
        local.latestRun().approval("a1", "ls", "x"); until { t.state.value.prompts.isNotEmpty() }; local.respondDelayMs = 400; val p = t.state.value.prompts.single()
        val r = apart { kotlinx.coroutines.coroutineScope { val a = async { t.approve(p, "once") }; kotlinx.coroutines.delay(100); val b = t.approve(p, "deny"); listOf(a.await(), b) } }
        assertEquals(listOf(app.talaria.run.RunTracker.Result.Ok, app.talaria.run.RunTracker.Result.Busy), r); assertEquals(1, local.requests.count { it.path.endsWith("/approval") })
        assertEquals(app.talaria.run.RunTracker.Result.Gone, apart { t.answer(Prompt(Prompt.Kind.Clarify, "gone", 1), "x") })
    }
    @Test fun anOlderSettleNeverClosesANewerPrompt() {
        val p = Prompt(Prompt.Kind.Clarify, "c1", 2, question = "q", choices = listOf("a")); val s = app.talaria.run.RunUi("l", "a", "s", userText = "go", prompts = listOf(p))
        fun settled(g: Int?) = app.talaria.run.RunReducer.apply(s, null, app.talaria.api.RunEvent.PromptSettled(Prompt.Kind.Clarify, "c1", g), 0).prompts
        assertEquals(listOf(p), settled(1)); assertTrue(settled(2).isEmpty()); assertTrue(settled(null).isEmpty())
        assertEquals(listOf(p), app.talaria.run.RunReducer.removePrompt(s, "c1", 0, generation = 1).prompts)
    }
    @Test fun aJobRefusalIsPlain() {
        assertEquals("$", null, app.talaria.api.HermesClient.errorFor(okhttp3.Response.Builder().request(okhttp3.Request.Builder().url("http://x/").build()).protocol(okhttp3.Protocol.HTTP_1_1).code(500).message("x").build(), """{"error": null}""").said)
    }
    @Test fun nothingIsReadOutOverTheLockScreen() {
        local.newSession("Web server"); h = UiHarness("Local" to local, timing = timing); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { has("Web server") }
        val toaster = Toaster(); compose.runOnIdle { h.graph.locked.value = true }; idle(); assertFalse(hasTag("toast")); assertTrue(toaster.plain == null)
    }
}
