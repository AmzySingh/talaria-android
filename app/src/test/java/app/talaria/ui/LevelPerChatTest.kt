package app.talaria.ui

import androidx.compose.ui.test.junit4.createComposeRule
import app.talaria.api.HermesJson
import app.talaria.api.SessionDto
import app.talaria.chat.ChatModel
import app.talaria.chat.ComposeMode
import app.talaria.data.AgentConfig
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.Timing
import app.talaria.ui.common.Toaster
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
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
import java.util.concurrent.TimeUnit

/** #196, WRITE-3: a thinking level belongs to the chat it was picked in, and what the chat shows is what it sends. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class LevelPerChatTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val claude = "anthropic/claude-sonnet-5-5"
    private val haiku = "anthropic/claude-haiku-5-5"
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50))
    @After fun tearDown() { local.runRepliesHeld = false; local.close() }

    private fun settle(ms: Long = 400) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); Thread.sleep(10) } }
    private fun harness(before: String? = null) { h = UiHarness("Homelab" to local, timing = timing); until { h.graph.agents.value.size == 1 }; if (before != null) edit { it.copy(lastEffort = before) } }
    private fun restart() { settle(800); trackers().forEach { h.graph.runs.release(it) }; h.graph.runScope.let { s -> s.coroutineContext[kotlinx.coroutines.Job]?.cancel() }; settle(100); h = UiHarness("Homelab" to local, restartOf = h, timing = timing); until { h.graph.agents.value.size == 1 } }
    private fun agent() = h.graph.agents.value.single()
    private fun trackers() = h.graph.runs.trackers.value
    private fun edit(change: (AgentConfig) -> AgentConfig) { h.scope.launch { h.graph.store.updateAgent("agent-0", change) }; until { change(agent()) == agent() } }
    private fun ui(f: () -> Unit) = compose.runOnUiThread(f)
    private fun screen(s: SessionDto?): ChatModel { lateinit var m: ChatModel; ui { m = ChatModel(h.graph, h.scope, Toaster(), "agent-0", s) }; until { h.graph.models.options.value["agent-0"] != null }; return m }
    /** As the list opens it. */
    private fun screen(s: FakeHermes.Session) = screen(SessionDto(s.id, model = s.model, started_at = s.startedAt))
    private fun chat(title: String = "x") = local.newSession(title).also { it.model = claude }
    private fun say(m: ChatModel, text: String) = ui { m.draft = text; m.send() }
    private fun bodies(): List<JsonObject> = local.requests.filter { it.method == "POST" && it.path == "/v1/runs" }.map { it.json() }
    private fun level(b: JsonObject) = ((b["model_options"] as? JsonObject)?.get("reasoning")?.jsonObject?.get("effort") as? JsonPrimitive)?.content
    private fun sent(n: Int): JsonObject { until(15_000) { local.runs.size == n }; until { trackers().lastOrNull()?.state?.value?.runId != null }; return bodies().last() }
    private fun over() { local.latestRun().finish(output = "Done."); until(15_000) { trackers().all { it.state.value.synced || it.state.value.sendFailed } }; settle(200) }

    @Test fun highInOneChatStaysThere() {
        harness(); val a = chat("A"); val b = chat("B"); val one = screen(a); ui { one.pickEffort("high") }; until { agent().levels[a.id] == "high" }
        val other = screen(b); assertNull(other.choice.effort); assertNull(screen(null).choice.effort); say(other, "hello"); assertNull(level(sent(1))); over()
        ui { other.pickEffort("low") }; until { agent().levels[b.id] == "low" }; val again = screen(a); settle(); assertEquals("high", again.choice.effort); say(again, "go"); assertEquals("high", level(sent(2)))
        over(); restart(); val later = screen(b); settle(); assertEquals("low", later.choice.effort); say(later, "more"); assertEquals("low", level(sent(3)))
    }
    /** Also after a new chat's first message, whatever counted for all of them until 1.12.4. */
    @Test fun aNewChatStartsFromTheAgentsOwn() {
        harness("high"); val m = screen(null); assertNull(m.choice.effort); say(m, "go"); assertNull(level(sent(1))); until { m.sessionId != null }; val sid = m.sessionId!!
        until { agent().levels[sid] == "" }; ui { m.close() }; over()
        val again = screen(SessionDto(sid, model = claude)); settle(); assertNull("nor when it is opened again", again.choice.effort); say(again, "more"); assertNull(level(sent(2)))
    }
    /** A level picked before the first message belongs to the chat that message makes. */
    @Test fun oneSetInANewChatStaysWithIt() {
        harness(); val m = screen(null); ui { m.pickEffort("high") }; assertNull(screen(null).choice.effort); say(m, "go"); assertEquals("high", level(sent(1))); until { m.sessionId?.let { agent().levels[it] } == "high" }; assertNull(screen(null).choice.effort)
    }

    // ---- chats from before the update ----

    @Test fun aChatFromBeforeTheUpdateKeepsWhatItShowed() {
        val old = chat("old"); harness("low"); val m = screen(old); until { agent().levelsFromMs != null }; settle(); assertEquals("low", m.choice.effort); say(m, "go"); assertEquals("low", level(sent(1))); over()
        ui { m.pickEffort(null) }; until { agent().levels[old.id] == "" }; val again = screen(old); settle(); assertNull("chosen since", again.choice.effort)
        edit { it.copy(levelsFromMs = 1_000) }; val new = screen(chat("new")); settle(); assertNull("one started since", new.choice.effort)
    }
    /** Opened by its id alone nobody knows since when it is there, until the agent's record is in. */
    @Test fun theAgentsRecordSaysWhenAChatBegan() {
        harness("high"); edit { it.copy(levelsFromMs = 1_000) }; val s = chat(); val m = screen(SessionDto(s.id)); until { m.choiceKnown }; settle(); assertNull(m.choice.effort); assertEquals(claude, m.choice.model); say(m, "go"); assertNull(level(sent(1)))
    }
    @Test fun whatIsPickedBeforeTheRecordIsInStays() {
        harness("high"); edit { it.copy(levelsFromMs = 1_000) }; val s = chat(); local.sessionDelayMs = 600; val m = screen(SessionDto(s.id)); ui { m.pickEffort("low") }; until { m.choiceKnown }; settle(); assertEquals("low", m.choice.effort); until { agent().levels[s.id] == "low" }
    }
    /** What 1.12.4 wrote down is read, and the agent's form doesn't bring an old state back. */
    @Test fun storage() {
        val a = HermesJson.decodeFromString(AgentConfig.serializer(), """{"id":"agent-0","name":"Homelab","baseUrl":"http://x","color":1,"lastModel":"m","lastProvider":"p","lastEffort":"high","fastChats":{"s1":{"model":"m","provider":"p","effort":null,"fast":true}}}""")
        assertEquals("high", a.levelOf("s1", 5.0)); assertEquals("high", a.choiceOf("s1", "m", 5.0).effort); assertTrue(a.choiceOf("s1", "m", 5.0).fast); assertNull(a.choiceOf(null, null).effort)
        var many = a; for (n in 1..1_005) many = many.withLevel("c$n", "low"); assertEquals(1_000, many.levels.size); assertEquals("low", many.levelOf("c1005", null))
        assertTrue("nothing to say, nothing kept", a.copy(lastEffort = null).withLevel("c", null).levels.isEmpty())
        harness(); val s = chat(); val m = screen(s); val opened = agent(); ui { m.pickEffort("high") }; until { agent().levels[s.id] == "high" }
        h.scope.launch { h.graph.store.upsertAgent(opened.copy(name = "Renamed"), null) }; until { agent().name == "Renamed" }; assertEquals("high", agent().levels[s.id])
        h.scope.launch { h.graph.store.dropChat(chatKey("agent-0", s.id)) }; until { s.id !in agent().levels }
    }

    // ---- what the bar shows is what is sent ----

    /** Another screen of the chat (a notice over it) picks a level: what waits goes with it, and the chat opened again shows it. */
    @Test fun aQueuedMessageGoesWithTheLevelPickedSince() {
        harness(); val s = chat(); val m = screen(s); ui { m.pickEffort("high") }; say(m, "go"); assertEquals("high", level(sent(1)))
        ui { m.mode = ComposeMode.Queue; m.draft = "then"; m.send() }; until { trackers().single().state.value.queued == "then" }
        val other = screen(s); until { other.liveRuns(trackers()).isNotEmpty() }; assertEquals("high", other.choice.effort); ui { other.pickEffort("low") }; until { agent().levels[s.id] == "low" }
        restart(); until { trackers().singleOrNull()?.state?.value?.queued == "then" }; val again = screen(SessionDto(s.id)); until { again.choiceKnown }; settle(); assertEquals("low", again.choice.effort)
        local.latestRun().finish(output = "Done."); assertEquals("low", level(sent(2)))
    }
    /** Picked while its task runs, the chat left and opened by its id alone: the pick is newer than what the task was sent with. */
    @Test fun aPickDuringATaskIsWhatTheChatShowsAfterwards() {
        harness(); val s = chat(); val m = screen(s); ui { m.pickEffort("high") }; say(m, "go"); sent(1); ui { m.pickEffort(null); m.close() }; until { agent().levels[s.id] == "" }
        val again = screen(SessionDto(s.id)); until { again.choiceKnown }; settle(); assertNull(again.choice.effort); over(); say(again, "more"); assertNull(level(sent(2)))
    }
    /** Refused by the agent, so it surely isn't there. */
    @Test fun aMessageThatWasRefusedGoesAsTheChatShows() {
        harness(); val m = screen(chat()); ui { m.pickEffort("high") }; settle(); local.refuseAll = 401; say(m, "go"); until(20_000) { trackers().singleOrNull()?.state?.value?.sendFailed == true }; assertFalse(trackers().single().state.value.maybe)
        local.refuseAll = null; ui { m.pickModel(haiku, "openrouter"); m.pickEffort("low"); m.retrySend(trackers().single()) }; sent(1).let { assertEquals("low", level(it)); assertEquals(JsonPrimitive(haiku), it["model"]) }; assertEquals(haiku, trackers().single().state.value.requestedModel)
    }
    /** It has no chat yet, so it is shown in the next new chat: that one shows its model and level, and it goes with those, also after a restart. */
    @Test fun aFailedFirstMessageKeepsItsModelAndLevel() {
        for (killed in listOf(false, true)) {
            if (!killed) harness(); val before = local.runs.size; val m = screen(null as SessionDto?); ui { m.pickModel(haiku, "openrouter"); m.pickEffort("high") }; local.refuseAll = 401; say(m, "go"); until(20_000) { trackers().lastOrNull()?.state?.value?.sendFailed == true }; settle()
            assertFalse(trackers().last().posted); ui { m.close() }; local.refuseAll = null; edit { it.copy(lastModel = claude, lastProvider = "openrouter") } // as another chat's send leaves it
            if (killed) { restart(); until { trackers().lastOrNull()?.state?.value?.sendFailed == true } }
            val again = screen(null as SessionDto?); assertEquals("what is shown", listOf(haiku, "openrouter", "high"), again.choice.let { listOf(it.model, it.provider, it.effort) }); ui { again.retrySend(trackers().last()) }; val b = sent(before + 1)
            assertEquals("and sent", listOf(haiku, "openrouter", "high"), listOf((b["model"] as? JsonPrimitive)?.content, (b["provider"] as? JsonPrimitive)?.content, level(b))); until { again.sessionId?.let { agent().levels[it] } == "high" }; over(); ui { again.close() }
        }
    }
    /** Two of them, each with its own: the one tried again goes as written, and the bar and the chat it makes have that. */
    @Test fun ofTwoFailedFirstMessagesTheBarShowsTheOneTriedAgain() {
        harness(); fun fails(text: String, model: String, level: String, n: Int) { local.refuseAll = null; val own = kotlinx.coroutines.CoroutineScope(h.scope.coroutineContext + kotlinx.coroutines.Job()) // over with its screen, as in the app
            lateinit var m: ChatModel; ui { m = ChatModel(h.graph, own, Toaster(), "agent-0", null) }; until { h.graph.models.options.value["agent-0"] != null }; ui { m.pickModel(model, "openrouter"); m.pickEffort(level) }; local.refuseAll = 401; say(m, text); until(20_000) { trackers().size == n && trackers().all { it.state.value.sendFailed } }; settle(); ui { m.close() }; own.coroutineContext[kotlinx.coroutines.Job]!!.cancel() }
        fails("one", haiku, "high", 1); fails("two", claude, "low", 2); local.refuseAll = null
        val c = screen(null as SessionDto?); assertEquals("low", c.choice.effort); ui { c.retrySend(trackers().first { it.state.value.userText == "one" }) }; until(15_000) { trackers().any { it.state.value.runId != null } }; val b = bodies().last(); assertEquals(listOf(haiku, "high"), listOf((b["model"] as? JsonPrimitive)?.content, level(b)))
        until { c.sessionId != null }; settle(); assertEquals("the bar", listOf(haiku, "high"), listOf(c.choice.model, c.choice.effort)); assertEquals("high", agent().levels[c.sessionId])
    }
    /** Another model picked in the new chat that shows one, and the phone closes the app behind the camera: the pick is still there. */
    @Test fun whatWasPickedBesideAFailedFirstMessageComesBack() {
        harness(); val a = screen(null as SessionDto?); ui { a.pickModel(haiku, "openrouter"); a.pickEffort("high") }; local.refuseAll = 401; say(a, "one"); until(20_000) { trackers().singleOrNull()?.state?.value?.sendFailed == true }; settle(); ui { a.close() }; local.refuseAll = null
        val b = screen(null as SessionDto?); assertEquals("high", b.choice.effort); ui { b.pickModel(claude, "openrouter"); b.pickEffort("low") }; val kept = b.choice; ui { b.close() }
        lateinit var c: ChatModel; ui { c = ChatModel(h.graph, h.scope, Toaster(), "agent-0", null, chosen = kept) }; assertEquals(listOf(claude, "low"), listOf(c.choice.model, c.choice.effort))
        ui { c.retrySend(trackers().single()) }; assertEquals("and it is what goes", "low", level(sent(1)))
    }
    /** Something picked in that new chat counts for it, and the chat it makes keeps that. */
    @Test fun aFailedFirstMessageGoesWithWhatIsPickedSince() {
        harness(); val m = screen(null as SessionDto?); ui { m.pickEffort("high") }; local.refuseAll = 401; say(m, "go"); until(20_000) { trackers().singleOrNull()?.state?.value?.sendFailed == true }; ui { m.close() }; local.refuseAll = null
        val again = screen(null as SessionDto?); ui { again.pickEffort("low"); again.retrySend(trackers().single()) }; assertEquals("low", level(sent(1))); until { again.sessionId?.let { agent().levels[it] } == "low" }
    }
    /** The chat, opened again after another model was used elsewhere, doesn't know whose its model is: the message does. */
    @Test fun triedAgainItKeepsItsProviderWhileTheModelIsTheSame() {
        fun row(slug: String) = kotlinx.serialization.json.buildJsonObject { put("slug", JsonPrimitive(slug)); put("name", JsonPrimitive(slug)); put("authenticated", JsonPrimitive(true)); put("models", kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive(claude)))) }
        local.customModelOptions = kotlinx.serialization.json.buildJsonObject { put("model", JsonPrimitive(claude)); put("provider", JsonPrimitive("first")); put("providers", kotlinx.serialization.json.JsonArray(listOf(row("first"), row("second")))) } // two have it: the list can't tell
        harness(); edit { it.copy(lastModel = claude, lastProvider = "second") }; val s = chat(); val m = screen(s); settle(); local.refuseAll = 401; say(m, "go"); until(20_000) { trackers().singleOrNull()?.state?.value?.sendFailed == true }; ui { m.close() }; local.refuseAll = null
        edit { it.copy(lastModel = haiku, lastProvider = "other") }; val again = screen(s); assertNull(again.choice.provider); ui { again.retrySend(trackers().single()) }; assertEquals(JsonPrimitive("second"), sent(1)["provider"])
    }
    /** Put aside on High, "Agent's own" picked in it on another screen since: that is something chosen, not nothing known. */
    @Test fun agentsOwnPickedSinceIsWhatAChatPutAsideHas() {
        harness("high"); val s = chat(); edit { it.copy(levels = mapOf(s.id to "")) }; local.sessionDelayMs = 3_000
        lateinit var m: ChatModel; ui { m = ChatModel(h.graph, h.scope, Toaster(), "agent-0", SessionDto(s.id, model = claude), chosen = app.talaria.run.ModelChoice(claude, "openrouter", "high")) }
        assertNull(m.choice.effort); say(m, "go"); assertNull(level(sent(1))); assertEquals("", agent().levels[s.id])
    }
    /** Begun elsewhere since the update and written in before the agent's record of it is in: the level of before the update doesn't become the chat's own. */
    @Test fun anOldLevelIsNotKeptForAChatNothingIsKnownOf() {
        harness("high"); edit { it.copy(levelsFromMs = 1_000) }; val s = chat(); local.sessionDelayMs = 1_500; val m = screen(SessionDto(s.id)); say(m, "go"); sent(1); settle(2_000)
        assertNull("the record is in", m.choice.effort); assertNull(agent().levels[s.id]?.ifEmpty { null }); over(); say(m, "more"); assertNull(level(sent(2))); until { agent().levels[s.id] == "" }
    }
    /** One that may have arrived is asked for again word for word: another content under its key could be a second task. */
    @Test fun aMessageThatMayHaveArrivedStaysAsItWas() {
        harness(); val m = screen(chat()); ui { m.pickEffort("high") }; settle(); local.runRepliesHeld = true; say(m, "go"); until { bodies().size == 1 }; local.reachable = false; local.dropAllConnections(); until(20_000) { trackers().singleOrNull()?.state?.value?.sendFailed == true }; assertTrue(trackers().single().state.value.maybe)
        local.runRepliesHeld = false; local.reachable = true; ui { m.pickEffort("low"); m.retrySend(trackers().single()) }; until(15_000) { trackers().single().state.value.runId != null }
        assertEquals(1, bodies().map { it.toString() }.distinct().size); assertEquals("high", level(bodies().last())); assertEquals(1, local.runs.size); assertEquals("the next one goes as the chat shows", "low", m.choice.effort)
    }
}
