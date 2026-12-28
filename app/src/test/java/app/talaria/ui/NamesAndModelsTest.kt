package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import app.talaria.api.HermesClient
import app.talaria.api.SessionDto
import app.talaria.api.str
import app.talaria.chat.ChatModel
import app.talaria.chat.ComposeMode
import app.talaria.chat.Messages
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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** A chat's name, pin and model: changed in one place they are changed in all of them, also when the screen is left before the agent has answered. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class NamesAndModelsTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val claude = "anthropic/claude-sonnet-5-5" // the agent's last-used one (UiHarness)
    private val haiku = "anthropic/claude-haiku-5-5"
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var nav: Navigator
    private val gates = mutableListOf<CountDownLatch>()
    @After fun tearDown() { gates.forEach { it.countDown() }; local.close() }

    /** Changes of a chat wait here, before they leave the phone: one that is cancelled meanwhile never leaves it. */
    @Volatile private var line: CountDownLatch? = null
    private val inLine = AtomicInteger()
    /** So do the questions for a chat's messages (its record has been answered by then), and for the list of chats. */
    @Volatile private var rows: CountDownLatch? = null
    @Volatile private var lists: CountDownLatch? = null
    /** ... and those for one chat's record. */
    @Volatile private var records: CountDownLatch? = null
    private val asked = AtomicInteger()
    /** ... and those for a screen's own page of messages, not a task's. */
    @Volatile private var pageRows: CountDownLatch? = null
    private fun gate() = CountDownLatch(1).also { gates += it }
    private val http = HermesClient.defaultHttp().newBuilder().addInterceptor { c ->
        val r = c.request(); if (r.method == "PATCH" || r.url.encodedPath.endsWith("/model")) line?.let { inLine.incrementAndGet(); it.await(20, TimeUnit.SECONDS) }
        if (r.method == "GET" && r.url.encodedPath.endsWith("/messages") && r.url.queryParameter("limit") == "${ChatModel.PAGE}") pageRows?.await(20, TimeUnit.SECONDS)
        if (r.method == "GET") (if (r.url.encodedPath.endsWith("/messages")) rows else if (r.url.encodedPath == "/api/sessions") lists else if (r.url.encodedPath.startsWith("/api/sessions/")) records else null)?.let { asked.incrementAndGet(); it.await(20, TimeUnit.SECONDS) }
        c.proceed(r)
    }.build()

    private fun settle(ms: Long = 400) { compose.mainClock.advanceTimeBy(800); compose.quiet(ms) }
    private fun ui(f: () -> Unit) = compose.runOnUiThread(f)
    private fun agent() = h.graph.agents.value.single()
    private fun trackers() = h.graph.runs.trackers.value
    private fun bodies() = local.requests.filter { it.method == "POST" && it.path == "/v1/runs" }.map { it.json() }
    private fun chat(title: String, reply: String = "Reply ${local.sessions.size}.", model: String? = claude) = with(local) { newSession(title).also { it.model = model; it.addMessage(msg("user", "hi")); it.addMessage(msg("assistant", reply)) } }

    // ---- the chat's model ----

    private fun harness() {
        h = UiHarness("Homelab" to local, timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50)), http = http)
        until { h.graph.agents.value.size == 1 }; var ok = false; until { if (!ok) h.scope.launch { ok = h.graph.drafts.flush() }; ok }
    }
    private val said = mutableListOf<String>()
    private val messages = object : Messages {
        override fun removed(what: List<app.talaria.chat.Removed>, undo: (List<app.talaria.chat.Removed>) -> Unit) = Unit
        override fun show(text: String, action: String?, onAction: (() -> Unit)?) { said += text }
        override fun explain(text: String) { said += text }
        override val actionShown = false
    }
    private class Shown(val model: ChatModel, val scope: CoroutineScope)
    /** A screen of [s], opened from a row of the list that says [row]. */
    private fun screen(s: FakeHermes.Session, row: String = claude): Shown {
        lateinit var out: Shown
        ui { val own = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate); out = Shown(ChatModel(h.graph, own, messages, "agent-0", SessionDto(s.id, model = row)), own) }; return out
    }
    private fun leave(m: Shown) = ui { m.model.close(); m.scope.cancel() }
    private fun recordIn(m: Shown) { until { !m.model.refreshing && m.model.savedRead }; assertEquals(null, m.model.loadError) }
    private fun say(m: Shown, text: String) = ui { m.model.draft = text; m.model.send() }
    /** What the bar says is what the next message goes with: the model, its provider and the level. */
    private fun shows(m: Shown, model: String, provider: String? = "openrouter", level: String? = null) {
        assertEquals("the bar", ModelChoice(model, provider, level), m.model.choice); val n = bodies().size; say(m, "message $n"); until { bodies().size == n + 1 }
        bodies().last().let { assertEquals(model, it.str("model")); assertEquals(provider, it.str("provider")); assertEquals(level != null, "\"$level\"" in it["model_options"].toString()) }
    }
    private fun picks() = local.requests.filter { it.method == "POST" && it.path.endsWith("/model") }.map { it.json().str("model") }

    @Test fun aModelChangedElsewhereIsWhatTheNextMessageGoesWith() {
        harness(); val m = screen(chat("x", model = haiku)); recordIn(m)
        assertEquals("the bar", haiku, m.model.choice.model); say(m, "go"); until { bodies().size == 1 }; assertEquals(haiku, bodies().single().str("model"))
    }
    @Test fun oneThatWasPickedHereStays() {
        harness(); val s = chat("x", model = haiku); val g = gate(); local.onLock = { g.await(20, TimeUnit.SECONDS) }; local.sessionDelayMs = 600
        val m = screen(s); ui { m.model.pickModel("vendor/c", "openrouter") }; recordIn(m); assertEquals("vendor/c", m.model.choice.model)
    }
    /** What waits goes with what the bar said as it was queued: the bar goes on saying that. */
    @Test fun oneThatQueuedWordsGoWithStays() {
        harness(); val s = chat("x"); val a = screen(s); recordIn(a); say(a, "go"); until { trackers().singleOrNull()?.state?.value?.runId != null }
        ui { a.model.mode = ComposeMode.Queue }; say(a, "then"); until { trackers().single().state.value.queued == "then" }; leave(a)
        s.model = haiku; val b = screen(s); recordIn(b); assertEquals(claude, b.model.choice.model)
        local.latestRun().finish(output = "Done."); until(15_000) { bodies().size == 2 }; assertEquals(claude, bodies()[1].str("model"))
    }

    @Test fun aModelPickedJustBeforeLeavingStillArrives() {
        harness(); val s = chat("x"); line = gate(); val m = screen(s); ui { m.model.pickModel(haiku, "openrouter") }; until { inLine.get() == 1 }; leave(m)
        val b = screen(s); assertEquals("picked is picked, on any screen of the chat", haiku, b.model.choice.model); recordIn(b); assertEquals("its record is older", haiku, b.model.choice.model)
        line!!.countDown(); until { s.model == haiku }; until { agent().lastModel == haiku }; shows(b, haiku)
    }
    /** Opened again, the agent answers with the chat as it was, takes the pick, and only then gives the messages. */
    @Test fun anOlderRecordDoesntUndoAPick() {
        harness(); val s = chat("x"); val a = screen(s); recordIn(a); line = gate(); ui { a.model.pickModel(haiku, "openrouter") }; until { inLine.get() == 1 }; leave(a)
        rows = gate(); val b = screen(s); until { asked.get() == 1 }; line!!.countDown(); until { agent().lastModel == haiku }; rows!!.countDown(); recordIn(b); shows(b, haiku)
    }
    /** The same model, at another provider: that can cost money, so it is a pick like any other. */
    @Test fun anotherProviderPickedJustBeforeLeavingIsTheChatsToo() {
        local.customModelOptions = buildJsonObject { put("model", JsonPrimitive(claude)); put("provider", JsonPrimitive("openrouter")); put("providers", buildJsonArray { listOf("openrouter", "anthropic").forEach { p -> add(buildJsonObject { put("slug", JsonPrimitive(p)); put("name", JsonPrimitive(p)); put("models", buildJsonArray { add(JsonPrimitive(claude)) }) }) } }) }
        harness(); val s = chat("x"); val a = screen(s); recordIn(a); line = gate(); ui { a.model.pickModel(claude, "anthropic") }; until { inLine.get() == 1 }; leave(a)
        val b = screen(s); recordIn(b); line!!.countDown(); until { agent().lastProvider == "anthropic" }; shows(b, claude, "anthropic")
    }
    /** What waits, what the bar says and what goes next: all as before the pick, its level too. */
    @Test fun aRefusalAfterLeavingReachesTheChatOpenedAgain() {
        harness(); local.onLock = { it != haiku }; val s = chat("x"); val a = screen(s); recordIn(a); say(a, "go"); until { trackers().singleOrNull()?.state?.value?.runId != null }
        ui { a.model.mode = ComposeMode.Queue }; say(a, "then"); until { trackers().single().state.value.queued == "then" }
        line = gate(); ui { a.model.pickRecent(ModelChoice(haiku, "openrouter", "high")) }; until { inLine.get() == 1 }; leave(a)
        val b = screen(s); recordIn(b); assertEquals(ModelChoice(haiku, "openrouter", "high"), b.model.choice)
        line!!.countDown(); until { said.isNotEmpty() }; assertEquals(ModelChoice(claude, "openrouter", null), b.model.choice)
        local.latestRun().finish(output = "Done."); until(15_000) { bodies().size == 2 }; assertEquals(claude, bodies()[1].str("model")); assertFalse("high" in bodies()[1]["model_options"].toString())
        local.latestRun().finish(output = "Done."); until(15_000) { trackers().isEmpty() }; shows(b, claude)
    }
    /** Only the level is picked on the new screen: the model picked before it stands. */
    @Test fun aLevelPickedMeanwhileGoesWithThatModel() {
        harness(); val s = chat("x"); val a = screen(s); recordIn(a); line = gate(); ui { a.model.pickModel(haiku, "openrouter") }; until { inLine.get() == 1 }; leave(a)
        val b = screen(s); recordIn(b); ui { b.model.pickEffort("high") }; line!!.countDown(); until { agent().lastModel == haiku }; until { picks().size == 2 }; assertEquals(listOf(haiku, haiku), picks()); shows(b, haiku, level = "high")
    }
    /** The list's row was out of date, and the model picked is refused: the chat's own, not the row's. */
    @Test fun aRefusedPickGoesBackToWhatTheAgentSays() {
        harness(); local.onLock = { false }; val m = screen(chat("x", model = haiku)); ui { m.model.pickModel("vendor/c", "openrouter") }
        until { said.isNotEmpty() }; until { m.model.choice.model == haiku }; recordIn(m); assertEquals(haiku, m.model.choice.model); say(m, "go"); until { bodies().size == 1 }; assertEquals(haiku, bodies().single().str("model"))
    }
    /** The phone closed the app under the chat: only what was picked in it counts more than what the agent says. */
    @Test fun openedAgainByThePhoneItHasTheModelChangedElsewhere() {
        harness(); fun again(s: FakeHermes.Session, picked: Boolean): Shown { lateinit var out: Shown
            ui { val own = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate); out = Shown(ChatModel(h.graph, own, messages, "agent-0", SessionDto(s.id, model = claude), chosen = ModelChoice(claude, "openrouter", null), chosenPicked = picked), own) }; return out }
        val a = again(chat("x", model = haiku), false); recordIn(a); assertEquals(haiku, a.model.choice.model); val b = again(chat("y", model = haiku), true); recordIn(b); assertEquals(claude, b.model.choice.model)
    }
    /** ... and twice, though nothing was picked in between: the pick of before may never have reached the agent. */
    @Test fun closedTwiceByThePhoneAPickIsStillThere() {
        harness(); val s = chat("x"); val row = SessionDto(s.id, model = claude); var back = OpenChat("agent-0", s.id, 1, choice = ModelChoice(haiku, "openrouter", null))
        repeat(2) { ui { val n = Navigator(Screen.List); val chat = Screen.Chat("agent-0", row, back = back); n.push(chat)
            n.modelFor(chat) { ChatModel(h.graph, it, messages, "agent-0", row, chosen = back.choice, chosenPicked = back.picked) }; back = n.openChat()!!; n.closeAll() }; assertTrue("time ${it + 1}", back.picked); assertEquals(haiku, back.choice?.model) }
    }
    /** The agent moves to another machine under an open chat: what the bar and the picker say is from that one's list. */
    @Test fun anOpenChatReadsTheListOfTheNewAddress() {
        val moved = FakeHermes().also { it.modelLists = listOf(listOf("only/there")) }
        try {
            harness(); val m = screen(chat("x")); recordIn(m); fun offered() = ModelCatalog.entries(h.graph.models.options.value["agent-0"]).map { it.model }
            until { haiku in offered() }; h.write { upsertAgent(agent().copy(baseUrl = moved.baseUrl), moved.apiKey) }; until { offered() == listOf("only/there") }
        } finally { moved.close() }
    }
    @Test fun oneThatIsRefusedAfterLeavingIsSaid() {
        harness(); local.onLock = { false }; line = gate(); val m = screen(chat("x")); recordIn(m); ui { m.model.pickModel(haiku, "openrouter") }; until { inLine.get() == 1 }; leave(m)
        assertEquals(emptyList<String>(), said); line!!.countDown(); until { said.isNotEmpty() }; assertEquals(claude, agent().lastModel)
    }
    /** The agent holds its answer about [model] until the gate opens; what [refused] names it refuses. */
    private fun slow(model: String, vararg refused: String): CountDownLatch { val g = gate(); local.onLock = { if (it == model) g.await(20, TimeUnit.SECONDS); it !in refused }; return g }
    private val c = "vendor/c"
    private val d = "vendor/d"

    /** Opened again and another one picked, before the agent takes the first: it hears of them in that order, and the last one stays. */
    @Test fun anOlderPickDoesntCountOverANewerScreens() {
        harness(); val s = chat("x"); val g = slow(haiku); val a = screen(s); ui { a.model.pickModel(haiku, "openrouter") }; until { picks().size == 1 }; leave(a)
        val b = screen(s); ui { b.model.pickModel(c, "openrouter") }; shows(b, c); g.countDown(); until { s.model == c && agent().lastModel == c }; assertEquals(listOf(haiku, c), picks()); assertEquals(c, b.model.choice.model)
    }
    /** ... also when the chat is opened again while the agent still has it on the first one. */
    @Test fun openedAgainBetweenTwoPicksItShowsTheLast() {
        harness(); val s = chat("x"); val one = gate(); val two = gate(); local.onLock = { if (it == haiku) one.await(20, TimeUnit.SECONDS) else if (s.model == haiku) two.await(20, TimeUnit.SECONDS); true }
        val a = screen(s); recordIn(a); ui { a.model.pickModel(haiku, "openrouter"); a.model.pickModel(c, "openrouter") }; until { haiku in picks() }; Quiet.pass(300); leave(a)
        one.countDown(); until { s.model == haiku && picks().last() == c }; rows = gate(); val b = screen(s); until { asked.get() == 1 }
        two.countDown(); until { s.model == c }; until { agent().lastModel == c }; Quiet.pass(400); rows!!.countDown(); recordIn(b); shows(b, c)
    }
    /** Three picks, the last one refused: the one before it, wherever the chat is open, for the agent and for its row in the list. */
    @Test fun theLastOfThreeRefusedItIsTheOneBefore() {
        harness(); val s = chat("x"); val one = gate(); val three = gate(); local.onLock = { if (it == haiku) one.await(20, TimeUnit.SECONDS); if (it == d) three.await(20, TimeUnit.SECONDS); it != d }
        val a = screen(s); val b = screen(s); recordIn(a); recordIn(b); var row = claude; ui { a.model.onModel = { _, _, m -> row = m }; for (m in listOf(haiku, c, d)) a.model.pickModel(m, "openrouter") }; until { haiku in picks() }; assertEquals(d, b.model.choice.model)
        one.countDown(); until { s.model == haiku }; until { d in picks() }; three.countDown(); until { said.isNotEmpty() }; until { s.model == c }; until { row == c && agent().lastModel == c }
        assertEquals("said once", 1, said.size); shows(a, c); assertEquals(c, b.model.choice.model); val again = screen(s, row); recordIn(again); assertEquals(c, again.model.choice.model)
    }
    /** The first is taken and the second refused: the first is the chat's, for its row in the list and for new chats too. */
    @Test fun theFirstTakenAndTheSecondRefusedTheFirstIsKept() {
        harness(); val s = chat("x"); val one = gate(); val two = gate(); local.onLock = { (if (it == haiku) one else two).await(20, TimeUnit.SECONDS); it == haiku }
        val a = screen(s); recordIn(a); var row = claude; ui { a.model.onModel = { _, _, m -> row = m }; a.model.pickModel(haiku, "openrouter"); a.model.pickModel(c, "openrouter") }; until { haiku in picks() }
        one.countDown(); until { s.model == haiku }; Quiet.pass(400); two.countDown(); until { said.isNotEmpty() }; until { row == haiku }; until { agent().lastModel == haiku }; assertEquals(haiku, a.model.choice.model); leave(a)
        local.sessionDelayMs = 20_000; assertEquals("from its row, before the agent says anything", haiku, screen(s, row).model.choice.model)
    }
    /** The level goes with the model of that moment. A model picked after it comes after it. */
    @Test fun aSlowLevelDoesntComeAfterANewerModel() {
        harness(); val s = chat("x"); val g = slow(claude); val a = screen(s); recordIn(a); ui { a.model.pickEffort("high") }; until { picks().size == 1 }; ui { a.model.pickModel(haiku, "openrouter") }; Quiet.pass(400); leave(a)
        g.countDown(); until { picks().size == 2 }; Quiet.pass(600); assertEquals(haiku, s.model); val b = screen(s); recordIn(b); shows(b, haiku, level = "high")
    }
    /** Two screens of a chat whose row was out of date, a pick refused on each: both show what the agent says. [held]: neither has left the phone when the second is made. */
    private fun bothRefused(held: Boolean) {
        harness(); val s = chat("x", model = haiku); val g = gate(); local.onLock = { g.await(20, TimeUnit.SECONDS); false }; val a = screen(s); val b = screen(s)
        if (held) screen(s).let { o -> recordIn(o); ui { o.model.pickEffort("high") }; until { picks().size == 1 } }
        rows = gate(); val e = screen(s); val f = screen(s); ui { e.model.pickModel(c, "openrouter"); f.model.pickModel(d, "openrouter") }; until { picks().isNotEmpty() }; rows!!.countDown(); for (m in listOf(a, b, e, f)) recordIn(m)
        g.countDown(); until { picks().containsAll(listOf(c, d)) }; until { said.isNotEmpty() }; until { e.model.choice.model == haiku && f.model.choice.model == haiku }; Quiet.pass(300)
        for (m in listOf(a, b, e, f)) assertEquals(haiku, m.model.choice.model); assertFalse(e.model.picked); assertFalse(f.model.picked); say(e, "go"); until { bodies().size == 1 }; assertEquals(haiku, bodies().single().str("model"))
    }
    @Test fun bothRefusedTheOlderFirst() = bothRefused(held = false)
    @Test fun bothRefusedTheNewerFirst() = bothRefused(held = true)

    /** The agent has answered every pick of its chat, or none waits any more. */
    private fun settled(m: Shown) = h.graph.picksOf("agent-0", m.model.sessionId!!).waiting.isEmpty()
    /** Without a connection the older ones wouldn't get there either: back to the chat's own at once, and said once. */
    @Test fun withoutAConnectionSeveralPicksGoBackAtOnce() {
        harness(); val s = chat("x"); val m = screen(s); recordIn(m); local.reachable = false
        ui { for (p in listOf(haiku, c, d)) m.model.pickModel(p, "openrouter") }; until { said.isNotEmpty() }; until { settled(m) }; Quiet.pass(300)
        assertEquals("said once", 1, said.size); assertEquals(claude, m.model.choice.model); assertFalse(m.model.picked); local.reachable = true; shows(m, claude)
    }
    /** The second came with a level, the third kept it, the fourth has its own and is refused: the third again, with the level it showed. */
    @Test fun afterFourPicksTheLevelIsTheOneThatModelHad() {
        harness(); val s = chat("x"); val g = slow(haiku, "vendor/e"); val m = screen(s); recordIn(m)
        ui { m.model.pickModel(haiku, "openrouter"); m.model.pickRecent(ModelChoice(c, "openrouter", "high")); m.model.pickModel(d, "openrouter"); assertEquals("high", m.model.choice.effort); m.model.pickRecent(ModelChoice("vendor/e", "openrouter", "low")) }
        until { haiku in picks() }; g.countDown(); until { said.isNotEmpty() }; until { s.model == d }; until { settled(m) }; shows(m, d, level = "high")
    }

    // ---- a new chat's first model ----

    /** The first task ends, so that what is said next is a message of its own. */
    private fun firstOneEnds() { until { trackers().single().state.value.runId != null }; local.latestRun().finish(output = "Done."); until(15_000) { trackers().isEmpty() } }
    private fun newChat(): Shown { lateinit var out: Shown; ui { val own = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate); out = Shown(ChatModel(h.graph, own, messages, "agent-0", null), own) }; return out }
    /** The agent is still being told the first message's model: what is picked then comes after it, and is what the agent has the chat on. */
    @Test fun aModelPickedAsANewChatGetsItsFirstComesAfterIt() {
        harness(); val g = slow(claude); val m = newChat(); say(m, "go"); until { picks() == listOf(claude) && m.model.sessionId != null }
        ui { m.model.pickModel(haiku, "openrouter") }; Quiet.pass(400); assertEquals("one at a time", listOf(claude), picks()); assertEquals(haiku, m.model.choice.model)
        g.countDown(); until { bodies().size == 1 }; assertEquals("as it was sent", claude, bodies().single().str("model"))
        until { picks().size == 2 }; until { agent().lastModel == haiku }; assertEquals(haiku, local.sessions.values.single().model); firstOneEnds(); shows(m, haiku)
    }
    /** The agent doesn't answer the pick: the message is on its way all the same. */
    @Test fun aPickInANewChatDoesntHoldUpItsFirstMessage() {
        harness(); val first = gate(); val g = gate(); local.onLock = { (if (it == haiku) g else first).await(20, TimeUnit.SECONDS); true }; val m = newChat(); say(m, "go"); until { picks() == listOf(claude) && m.model.sessionId != null }
        ui { m.model.pickModel(haiku, "openrouter") }; first.countDown(); until { haiku in picks() && bodies().size == 1 }; until { trackers().single().state.value.runId != null }; assertEquals("the pick still waits", claude, local.sessions.values.single().model)
    }
    /** The agent refuses the first message's model for the chat: the message goes, and so does the next pick. */
    @Test fun aRefusedFirstModelHoldsUpNothing() {
        harness(); local.onLock = { it != claude }; val m = newChat(); say(m, "go"); until { bodies().size == 1 }; ui { m.model.pickModel(haiku, "openrouter") }; until { local.sessions.values.single().model == haiku }
    }
    /** Picked after Send, before there is a chat to pick it for: it is asked for as soon as there is, and goes back if it is refused. */
    private fun pickedBeforeItsChatIsThere(taken: Boolean) {
        harness(); local.onLock = { it != haiku || taken }; val g = gate(); local.newSessionGate = g; val m = newChat(); var row: String? = null; ui { m.model.onAdopted = { _, r -> row = r.model }; m.model.onModel = { _, _, n -> row = n } }
        say(m, "go"); until { local.requests.any { it.method == "POST" && it.path == "/api/sessions" } }; ui { m.model.pickRecent(ModelChoice(haiku, "openrouter", "high")) }; g.countDown()
        until { picks() == listOf(claude, haiku) }; until { settled(m) && bodies().size == 1 }; assertEquals(claude, bodies().single().str("model")); val now = if (taken) haiku else claude
        assertEquals("its row", now, row); assertEquals(now, local.sessions.values.single().model); firstOneEnds(); shows(m, now, level = "high".takeIf { taken })
    }
    @Test fun aModelPickedBeforeTheNewChatIsThereArrives() = pickedBeforeItsChatIsThere(taken = true)
    @Test fun oneRefusedThenGoesBackToTheMessages() = pickedBeforeItsChatIsThere(taken = false)
    /** Its answer was lost, the chat was opened from the list meanwhile, and another model picked there: the first one is out of date. */
    @Test fun aNewChatsFirstModelDoesntUndoANewerPick() {
        harness(); local.dropSessionPostAfterCreate.set(1); records = gate(); val m = newChat(); say(m, "go"); until { asked.get() == 1 }
        val s = local.sessions.values.single(); val b = screen(s); ui { b.model.pickModel(haiku, "openrouter") }; until { agent().lastModel == haiku }; assertEquals(haiku, s.model)
        records!!.countDown(); until { bodies().size == 1 }; assertEquals(listOf(haiku), picks()); assertEquals(haiku, s.model)
    }

    // ---- the phone closes the app before the agent has answered a pick ----

    /** A screen of the chat; and the phone closing the app under it: what is kept of the chat, saved and read again, in an app that knows nothing else of before. */
    private fun closedAndBack(s: FakeHermes.Session, back: OpenChat? = null, row: String? = claude, loaded: Boolean = true, pick: ChatModel.() -> Unit = {}): Pair<ChatModel, () -> OpenChat> {
        val n = Navigator(Screen.List); val chat = Screen.Chat("agent-0", SessionDto(s.id, model = row), back = back); lateinit var m: ChatModel; ui { n.push(chat); m = n.modelFor(chat) { opened(it, chat.session!!, back) } }
        if (loaded) until { !m.refreshing && m.savedRead }; ui { m.pick() }; return m to { closed(n) }
    }
    /** As TalariaRoot makes it. */
    private fun opened(scope: CoroutineScope, row: SessionDto?, back: OpenChat?) = ChatModel(h.graph, scope, messages, "agent-0", row, chosen = back?.choice, chosenPicked = back?.picked != false, unanswered = back?.unanswered == true)
    private fun closed(n: Navigator): OpenChat {
        lateinit var kept: OpenChat; ui { val saved = with(Reopen.Saver) { androidx.compose.runtime.saveable.SaverScope { true }.save(Reopen().also { it.nav = n }) }!!; kept = Reopen.Saver.restore(saved)!!.waiting!! }
        val old = h; h = UiHarness("Local" to local, restartOf = old, timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50)), http = http); until { h.graph.agents.value.size == 1 }
        old.graph.runScope.cancel(); old.scope.cancel(); return kept
    }
    private fun ChatModel.shown() = Shown(this, h.scope)
    private fun unknown(m: ChatModel) = assertFalse("shown as sure: ${m.choice}", m.choiceKnown)
    /** Message [n] went with what the bar says: model, provider and level. */
    private fun agrees(m: ChatModel, n: Int) = bodies()[n].let { b -> assertTrue(m.choiceKnown); assertEquals("sent (left) against the bar (right)", listOf(b.str("model"), b.str("provider"), listOf("high", "low").firstOrNull { "\"$it\"" in b["model_options"].toString() }), listOf(m.sendChoice().model, m.sendChoice().provider, m.sendChoice().effort)) }
    private val recent get() = ModelChoice(haiku, "openrouter", "high")
    /** Picked, and the phone closes the app before the agent answers. [taken]: it takes it after that. */
    private fun closedOnAPick(s: FakeHermes.Session, taken: Boolean, pick: ModelChoice = recent): OpenChat {
        val g = if (taken) slow(pick.model!!) else slow(pick.model!!, pick.model!!); val (_, close) = closedAndBack(s) { pickRecent(pick) }; until { picks().size == 1 }; val back = close()
        assertTrue(back.unanswered); assertEquals(null, back.choice); if (taken) { g.countDown(); until { s.model == pick.model } }; return back
    }

    /** Refused: the agent's record says so. The chat has its own model, provider and level; nothing is asked again. */
    @Test fun aPickRefusedAfterThePhoneClosedTheAppIsNotTheChats() {
        harness(); val s = chat("x"); val (m, close) = closedAndBack(s, closedOnAPick(s, taken = false)); assertEquals(ModelChoice(claude, "openrouter", null), m.choice); assertFalse(m.waitsForAgent || m.keepsModel)
        shows(m.shown(), claude); assertEquals("not asked again", 1, picks().size); val back = close(); assertFalse(back.unanswered); assertEquals(claude, back.choice?.model)
    }
    /** Taken: the chat has it. Its level the agent's record doesn't say: the one the chat had. */
    @Test fun aPickTakenAfterThePhoneClosedTheAppIsKept() {
        harness(); val s = chat("x"); val (m, _) = closedAndBack(s, closedOnAPick(s, taken = true)); assertEquals(haiku, m.choice.model); assertEquals(null, m.choice.effort); say(m.shown(), "go"); until { bodies().size == 1 }; agrees(m, 0); assertEquals(1, picks().size)
    }
    /** The usual case: left at once, answered while the app still ran, closed much later. The level and the provider it was picked with are the chat's. */
    @Test fun onePutAwayUnansweredAndTakenBeforeTheAppWasClosedIsWhole() {
        harness(); val s = chat("x"); val g = slow(haiku); val n = Navigator(Screen.List); val chat = Screen.Chat("agent-0", SessionDto(s.id, model = claude)); lateinit var a: ChatModel; ui { n.push(chat); a = n.modelFor(chat) { opened(it, chat.session!!, null) } }; recordIn(a.shown())
        ui { a.pickRecent(recent) }; until { picks().size == 1 }; lateinit var back: OpenChat; ui { back = n.openChat()!! }; assertTrue(back.unanswered); assertEquals("not saved before it is answered", null, agent().levelOf(s.id, null))
        g.countDown(); until { agent().levels[s.id] == "high" }; closed(n); val (m, _) = closedAndBack(s, back); shows(m.shown(), haiku, level = "high")
    }
    /** Only the screen was built again (a new text size), the answer in between: known at once, taken or refused. */
    private fun builtAgain(taken: Boolean) {
        harness(); val s = chat("x"); val g = if (taken) slow(haiku) else slow(haiku, haiku); val a = screen(s); recordIn(a); ui { a.model.pickRecent(recent) }; until { picks().size == 1 }; assertTrue(a.model.waitsForAgent); leave(a); g.countDown(); until { !a.model.waitsForAgent }; until { agent().levels[s.id].orEmpty() == if (taken) "high" else "" }
        records = gate(); lateinit var m: ChatModel; ui { m = opened(h.scope, SessionDto(s.id, model = claude), OpenChat("agent-0", s.id, 1, unanswered = true)) }; assertTrue(m.choiceKnown); shows(m.shown(), if (taken) haiku else claude, level = "high".takeIf { taken }); assertEquals(1, picks().size)
    }
    @Test fun builtAgainAfterItWasTakenItIsKnownAtOnce() = builtAgain(true)
    @Test fun builtAgainAfterItWasRefusedItsOwnIsKnownAtOnce() = builtAgain(false)
    /** Offline until the agent has said it, none is shown as sure; the phone may close the app again meanwhile. It never arrived: it is let go. */
    @Test fun aPickThatNeverArrivedIsLetGoOnceTheAgentSaysSo() {
        harness(); val s = chat("x"); line = gate(); val (_, close) = closedAndBack(s) { pickRecent(recent) }; until { inLine.get() == 1 }; val once = close(); line = null; local.reachable = false
        val (a, again) = closedAndBack(s, once); unknown(a); assertEquals("the level of before", null, a.choice.effort); val twice = again(); assertTrue(twice.unanswered); assertEquals(null, twice.choice)
        local.reachable = true; val (m, _) = closedAndBack(s, twice); shows(m.shown(), claude); assertEquals(emptyList<String?>(), picks()); assertEquals(emptyList<String>(), said)
    }
    /** Sent before the agent has said it: the message asks first, and goes with that and the level the bar had. In any order of the two answers. */
    private fun sentBeforeTheRecord(taken: Boolean, barFirst: Boolean) {
        harness(); val s = chat("x"); val back = closedOnAPick(s, taken); val one = gate(); val two = gate(); asked.set(0); records = one; val (m, _) = closedAndBack(s, back, loaded = false); until { asked.get() == 1 }; records = two; unknown(m)
        say(m.shown(), "go"); until { asked.get() == 2 }; assertEquals("waits for the agent", 0, bodies().size)
        if (barFirst) { one.countDown(); until { m.choiceKnown }; Quiet.pass(300); assertEquals(0, bodies().size); two.countDown() } else { two.countDown(); until { bodies().size == 1 && m.choiceKnown }; one.countDown() }
        until { bodies().size == 1 }; recordIn(m.shown()); Quiet.pass(400); assertEquals(if (taken) haiku else claude, m.choice.model); agrees(m, 0); assertEquals(1, picks().size)
    }
    @Test fun sentBeforeTheRecordOfATakenPick() = sentBeforeTheRecord(taken = true, barFirst = true)
    @Test fun sentBeforeTheRecordOfATakenPickTheMessagesAnswerFirst() = sentBeforeTheRecord(taken = true, barFirst = false)
    @Test fun sentBeforeTheRecordOfARefusedPick() = sentBeforeTheRecord(taken = false, barFirst = true)
    @Test fun sentBeforeTheRecordOfARefusedPickTheMessagesAnswerFirst() = sentBeforeTheRecord(taken = false, barFirst = false)
    /** The agent takes it between its two answers: the bar has heard of the old one, the message goes with the new one. The bar follows; unless another was picked since. */
    private fun takenBetweenTheAnswers(since: Boolean) {
        harness(); val s = chat("x"); val g = slow(haiku); val (_, close) = closedAndBack(s) { pickRecent(recent) }; until { picks().size == 1 }; val back = close(); val one = gate(); val two = gate(); asked.set(0); records = one; val (m, _) = closedAndBack(s, back, loaded = false); until { asked.get() == 1 }; records = two
        say(m.shown(), "go"); until { asked.get() == 2 }; one.countDown(); until { m.choiceKnown }; assertEquals(claude, m.choice.model); if (since) { ui { m.pickModel(d, "openrouter") } }; g.countDown(); until { s.model == if (since) d else haiku }; if (since) { until { !m.waitsForAgent }; s.model = haiku }
        two.countDown(); until { bodies().size == 1 }; Quiet.pass(400); assertEquals(haiku, bodies()[0].str("model")); if (since) assertEquals(d, m.choice.model) else agrees(m, 0)
    }
    @Test fun oneTakenBetweenTheTwoAnswersIsShown() = takenBetweenTheAnswers(since = false)
    @Test fun oneTakenBetweenTheTwoAnswersDoesntUndoANewerPick() = takenBetweenTheAnswers(since = true)
    /** Changed on another device since: that one stays, and opening the chat asks for nothing. */
    @Test fun oneTakenAndThenChangedElsewhereDoesntComeBack() {
        harness(); val s = chat("x"); val back = closedOnAPick(s, taken = true); s.model = c; val (m, _) = closedAndBack(s, back); Quiet.pass(400); assertEquals("the newer choice elsewhere stays", c, s.model); assertEquals(1, picks().size); shows(m.shown(), c, null)
    }
    /** The same model at another provider, which can cost money: the record names the model only, so it can't say that this was taken. Also in a chat whose model wasn't known at the pick. */
    private fun anotherProvider(row: String?) {
        harness(); val s = chat("x"); if (row == null) records = gate(); slow(claude, claude); val (_, close) = closedAndBack(s, row = row, loaded = row != null) { pickModel(claude, "anthropic") }; until { picks().size == 1 }; val back = close(); records = null
        val (m, _) = closedAndBack(s, back, row); shows(m.shown(), claude, "openrouter")
    }
    @Test fun anotherProviderNotAnsweredForIsNotTheChats() = anotherProvider(claude)
    @Test fun norWhenItsModelWasntKnownAtThePick() = anotherProvider(null)
    /** A chat with Fast on, of which the phone keeps what was chosen last: another model that was refused isn't the chat's there either. */
    @Test fun norAModelInAChatWithFast() {
        harness(); val s = chat("x"); h.write { updateAgent("agent-0") { it.withChosen(s.id, ModelChoice(claude, "openrouter", null, fast = true)) } }; until { s.id in agent().fastChats }
        slow(haiku, haiku); val (_, close) = closedAndBack(s) { pickRecent(recent) }; until { picks().size == 1 }; until { agent().fastChats[s.id]?.model == haiku }; val (m, _) = closedAndBack(s, close()); shows(m.shown(), claude)
    }
    /** A level picked while the agent hasn't said the chat's model yet: that is the newest, whatever the model turns out to be. */
    @Test fun aLevelPickedBeforeTheRecordIsInStays() {
        harness(); val s = chat("x"); val back = closedOnAPick(s, taken = true); local.reachable = false
        val (a, again) = closedAndBack(s, back) { pickEffort("low") }; unknown(a); until { agent().levels[s.id] == "low" }; val twice = again(); local.reachable = true; val (m, _) = closedAndBack(s, twice); assertEquals(haiku to "low", m.choice.model to m.choice.effort); say(m.shown(), "go"); until { bodies().size == 1 }; agrees(m, 0)
    }
    /** Picked on return before the record is in: that wins, shown and sent. */
    @Test fun aPickMadeOnReturnWins() {
        harness(); val s = chat("x"); val back = closedOnAPick(s, taken = true); val one = gate(); asked.set(0); records = one; val (m, _) = closedAndBack(s, back, loaded = false); until { asked.get() == 1 }; ui { m.pickModel(d, "openrouter") }; until { s.model == d }
        one.countDown(); recordIn(m.shown()); Quiet.pass(400); assertEquals(d, m.choice.model); records = null; say(m.shown(), "go"); until { bodies().size == 1 }; agrees(m, 0)
    }
    /** ... and one that fails there: still not sure of what the list's old row says. */
    @Test fun aPickThatFailsOnReturnLeavesItUnknown() {
        harness(); val s = chat("x"); val back = closedOnAPick(s, taken = true); local.reachable = false; val (m, close) = closedAndBack(s, back) { pickModel(d, "openrouter") }; until { said.isNotEmpty() }; until { h.graph.picksOf("agent-0", s.id).waiting.isEmpty() }; Quiet.pass(300)
        unknown(m); val twice = close(); assertTrue(twice.unanswered); local.reachable = true; assertEquals(haiku, closedAndBack(s, twice).first.choice.model)
    }
    /** Two screens of the chat on return: a pick on one is on both; refused, neither is sure of more than the agent has said. */
    @Test fun twoScreensOnReturn() {
        harness(); val s = chat("x"); val back = closedOnAPick(s, taken = false); records = gate(); val (a, _) = closedAndBack(s, back, loaded = false); val (b, _) = closedAndBack(s, back, loaded = false); val g = slow(d, d); ui { b.pickModel(d, "openrouter") }; until { d in picks() }
        assertEquals(d, a.choice.model); assertTrue(a.choiceKnown); g.countDown(); until { said.size == 1 }; until { !a.choiceKnown && !b.choiceKnown }; records!!.countDown(); for (m in listOf(a, b)) { recordIn(m.shown()); assertEquals(ModelChoice(claude, "openrouter", null), m.choice) }; shows(a.shown(), claude)
    }
    /** A message that surely never left, written while the pick showed, and tried again before the record is in: it asks first, as a new one would. [again]: with the record in, it goes with what the bar says. */
    private fun triedAgain(waits: Boolean) {
        harness(); val s = chat("x"); line = gate(); val (a, close) = closedAndBack(s) { pickRecent(recent) }; until { inLine.get() == 1 }; local.refuseAll = 401; say(a.shown(), "go"); until(20_000) { trackers().singleOrNull()?.state?.value?.sendFailed == true }; Quiet.pass(300)
        val back = close(); local.refuseAll = null; line = null; until { trackers().singleOrNull()?.state?.value?.sendFailed == true }; assertFalse(trackers().single().posted); bodies().size.let { n ->
            val one = gate(); if (!waits) one.countDown(); records = one; asked.set(0); val (m, _) = closedAndBack(s, back, loaded = !waits); until { asked.get() == 1 }; if (waits) unknown(m)
            ui { m.retrySend(trackers().single()) }; Quiet.pass(400); if (waits) assertEquals("asks first", n, bodies().size); one.countDown(); until { bodies().size == n + 1 }; recordIn(m.shown()); Quiet.pass(400); assertEquals(claude, m.choice.model); agrees(m, n); Quiet.pass(300); assertEquals("once", n + 1, bodies().size) }
    }
    @Test fun aFailedMessageTriedAgainBeforeTheRecordAsksFirst() = triedAgain(waits = true)
    @Test fun aFailedMessageTriedAgainAfterItGoesWithTheChatsOwn() = triedAgain(waits = false)
    /** A first message that failed has no chat the agent could be asked about: it comes back, and goes, with what was picked in the new chat, as ever. */
    @Test fun aFailedFirstMessageGoesWithWhatWasPicked() {
        harness(); local.refuseAll = 401; val n = Navigator(Screen.List); val chat = Screen.Chat("agent-0", null); lateinit var a: ChatModel; ui { n.push(chat); a = n.modelFor(chat) { opened(it, null, null) } }; say(a.shown(), "go"); until(20_000) { trackers().singleOrNull()?.state?.value?.sendFailed == true }
        ui { a.pickRecent(recent) }; Quiet.pass(300); val back = closed(n); assertFalse(back.unanswered); assertEquals(recent, back.choice); local.refuseAll = null; until { trackers().singleOrNull()?.state?.value?.sendFailed == true }; val k = bodies().size
        lateinit var m: ChatModel; ui { m = opened(h.scope, null, back) }; assertEquals(recent, m.choice); until { trackers().isNotEmpty() }; Quiet.pass(300); ui { m.retrySend(trackers().single()) }; until { bodies().size == k + 1 }; agrees(m, k)
    }
    /** Words queued with it go with what the chat turns out to have: with its screen open again, and without. */
    private fun queued(open: Boolean) {
        harness(); val s = chat("x"); val (a, close) = closedAndBack(s); say(a.shown(), "go"); until { trackers().singleOrNull()?.state?.value?.runId != null }
        ui { a.mode = ComposeMode.Queue }; say(a.shown(), "then"); until { trackers().single().state.value.queued == "then" }; slow(haiku, haiku); ui { a.pickRecent(recent) }; until { picks().size == 1 }; assertEquals("while it is open, as the bar", haiku, h.graph.runs.queuedChoice(trackers().single())?.model); Quiet.pass(300); val back = close()
        until { trackers().singleOrNull()?.state?.value?.queued == "then" }; val m = if (open) closedAndBack(s, back).first else null; m?.let { assertEquals(claude, it.choice.model) }
        local.latestRun().finish(output = "Done."); until(15_000) { bodies().size == 2 }; assertEquals(claude, bodies()[1].str("model")); assertFalse("high" in bodies()[1]["model_options"].toString()); m?.let { agrees(it, 1) }
    }
    @Test fun wordsQueuedWithAPickThatWasRefusedGoWithTheChatsOwn() = queued(open = true)
    @Test fun alsoWhenTheChatIsntOpenedAgain() = queued(open = false)
    /** The agent takes the pick only after its record was read: the bar can't know, and what is queued goes with the bar. */
    @Test fun wordsQueuedGoWithTheBarThoughThePickIsTakenLater() {
        harness(); val s = chat("x"); val (a, close) = closedAndBack(s); say(a.shown(), "go"); until { trackers().singleOrNull()?.state?.value?.runId != null }; ui { a.mode = ComposeMode.Queue }; say(a.shown(), "then"); until { trackers().single().state.value.queued == "then" }
        slow(haiku); ui { a.pickRecent(recent) }; until { picks().size == 1 }; Quiet.pass(300); val back = close(); until { trackers().singleOrNull()?.state?.value?.queued == "then" }; val (m, _) = closedAndBack(s, back); assertEquals(claude, m.choice.model); s.model = haiku
        local.latestRun().finish(output = "Done."); until(15_000) { bodies().size == 2 }; Quiet.pass(300); agrees(m, 1)
    }
    /** ... and with a pick the agent took before the phone closed the app, they are saved with that and its level. */
    @Test fun wordsQueuedWithAPickThatWasTakenGoWithIt() {
        harness(); val s = chat("x"); val (a, close) = closedAndBack(s); say(a.shown(), "go"); until { trackers().singleOrNull()?.state?.value?.runId != null }
        ui { a.mode = ComposeMode.Queue }; say(a.shown(), "then"); until { trackers().single().state.value.queued == "then" }; ui { a.pickRecent(recent) }; until { !a.waitsForAgent }; Quiet.pass(400); close(); until { trackers().singleOrNull()?.state?.value?.queued == "then" }
        local.latestRun().finish(output = "Done."); until(15_000) { bodies().size == 2 }; bodies()[1].let { assertEquals(haiku to "openrouter", it.str("model") to it.str("provider")); assertTrue("\"high\"" in it["model_options"].toString()) }
    }
    /** Queued behind a message that still asks, then a pick, then closed; that message's answer comes first. The pick isn't shown as sure, and isn't what they go with. */
    @Test fun wordsQueuedBehindOneThatStillAsks() {
        harness(); val s = chat("x"); records = gate(); val (a, close) = closedAndBack(s, row = null, loaded = false); until { a.savedRead }; unknown(a); say(a.shown(), "go"); until { trackers().size == 1 && asked.get() >= 2 }; ui { a.mode = ComposeMode.Queue }; say(a.shown(), "then"); until { trackers().single().state.value.queued == "then" }
        line = gate(); ui { a.pickModel(haiku, "openrouter") }; until { inLine.get() == 1 }; Quiet.pass(500); val one = gate(); val two = gate(); asked.set(0); records = one; line = null; val back = close(); assertTrue(back.unanswered)
        until { trackers().singleOrNull()?.asksModel == true }; until { asked.get() == 1 }; records = two; val (m, _) = closedAndBack(s, back, row = null, loaded = false); until { asked.get() >= 2 }; one.countDown(); until { bodies().isNotEmpty() }; until { m.choiceKnown }; Quiet.pass(400); assertEquals(claude, m.choice.model); agrees(m, 0)
        two.countDown(); recordIn(m.shown()); until { trackers().single().state.value.runId != null }; local.latestRun().finish(output = "Done."); until(15_000) { bodies().size == 2 }; agrees(m, 1)
    }
    /** Words queued, a pick, the app closed before its answer; the chat is then opened from the list or a notice, whose row (the phone's own copy) still says the old model: the agent's record decides, for the bar and the words. */
    private fun queuedThenFromItsRow(taken: Boolean, withFast: Boolean = false, row: String? = claude) {
        harness(); val s = chat("x"); if (withFast) { h.write { updateAgent("agent-0") { it.withChosen(s.id, ModelChoice(claude, "openrouter", null, fast = true)) } }; until { s.id in agent().fastChats } }; val (a, close) = closedAndBack(s); say(a.shown(), "go"); until { trackers().singleOrNull()?.state?.value?.runId != null }
        ui { a.mode = ComposeMode.Queue }; say(a.shown(), "then"); until { trackers().single().state.value.queued == "then" }; val g = if (taken) slow(haiku) else slow(haiku, haiku); ui { a.pickRecent(recent) }; until { picks().size == 1 }; Quiet.pass(400); close(); if (taken) { g.countDown(); until { s.model == haiku } }; until { trackers().singleOrNull()?.state?.value?.queued == "then" }
        val one = gate(); records = one; asked.set(0); val (m, _) = closedAndBack(s, row = row, loaded = false); until { asked.get() == 1 }; Quiet.pass(300); unknown(m); records = null; one.countDown(); recordIn(m.shown()); until { m.choiceKnown }; val bar = m.sendChoice(); assertEquals(if (taken) haiku else claude, bar.model); assertEquals("the level of before", null, bar.effort)
        local.latestRun().finish(output = "Done."); until(15_000) { bodies().size == 2 }; Quiet.pass(400); agrees(m, 1); assertEquals("as the bar said before they went", bar, m.sendChoice())
    }
    @Test fun wordsQueuedAndTheChatOpenedFromItsRow() = queuedThenFromItsRow(taken = true)
    @Test fun wordsQueuedAndTheChatOpenedFromItsRowRefused() = queuedThenFromItsRow(taken = false)
    @Test fun wordsQueuedAndTheChatOpenedByItsId() = queuedThenFromItsRow(taken = true, row = null)
    @Test fun wordsQueuedInAChatWithFastOpenedFromItsRow() = queuedThenFromItsRow(taken = true, withFast = true)
    @Test fun wordsQueuedInAChatWithFastOpenedFromItsRowRefused() = queuedThenFromItsRow(taken = false, withFast = true)
    /** The agent takes the pick only after the record was read: the words go with what the bar says. */
    @Test fun openedFromItsRowAndThePickTakenLater() {
        harness(); val s = chat("x"); val (a, close) = closedAndBack(s); say(a.shown(), "go"); until { trackers().singleOrNull()?.state?.value?.runId != null }; ui { a.mode = ComposeMode.Queue }; say(a.shown(), "then"); until { trackers().single().state.value.queued == "then" }
        val g = slow(haiku); ui { a.pickRecent(recent) }; until { picks().size == 1 }; Quiet.pass(300); close(); until { trackers().singleOrNull()?.state?.value?.queued == "then" }; val (m, _) = closedAndBack(s); g.countDown(); until { s.model == haiku }
        local.latestRun().finish(output = "Done."); until(15_000) { bodies().size == 2 }; Quiet.pass(400); agrees(m, 1)
    }
    /** Opened from its row when the words are on their way already and ask: no surer than they are, and the bar follows their answer. */
    @Test fun openedFromItsRowWhileTheWordsAsk() {
        harness(); val s = chat("x"); val (a, close) = closedAndBack(s); say(a.shown(), "go"); until { trackers().singleOrNull()?.state?.value?.runId != null }; ui { a.mode = ComposeMode.Queue }; say(a.shown(), "then"); until { trackers().single().state.value.queued == "then" }
        val g = slow(haiku); ui { a.pickRecent(recent) }; until { picks().size == 1 }; Quiet.pass(300); close(); until { trackers().singleOrNull()?.state?.value?.queued == "then" }; val words = gate(); records = words; asked.set(0); local.latestRun().finish(output = "Done."); until(15_000) { trackers().any { it.asksModel } && asked.get() >= 1 }
        val own = gate(); records = own; val n = asked.get(); val (m, _) = closedAndBack(s, loaded = false); until { asked.get() > n }; Quiet.pass(300); unknown(m); own.countDown(); until { m.choiceKnown }; assertEquals(claude, m.choice.model)
        g.countDown(); until { s.model == haiku }; words.countDown(); until { bodies().size == 2 }; Quiet.pass(400); assertEquals(haiku, bodies()[1].str("model")); agrees(m, 1)
    }
    /** Its record is read before the agent takes the pick, its messages come late, and the queued words are told the pick in between: that is the newer, also after another pick there fails. */
    @Test fun aRecordOlderThanWhatTheWordsWereToldDoesntCount() {
        harness(); val s = chat("x"); val (a, close) = closedAndBack(s); say(a.shown(), "go"); until { trackers().singleOrNull()?.state?.value?.runId != null }; ui { a.mode = ComposeMode.Queue }; say(a.shown(), "then"); until { trackers().single().state.value.queued == "then" }
        val g = slow(haiku); ui { a.pickRecent(recent) }; until { picks().size == 1 }; Quiet.pass(300); val back = close(); until { trackers().singleOrNull()?.state?.value?.queued == "then" }
        val page = gate(); pageRows = page; val n = local.requests.size; val (m, _) = closedAndBack(s, back, loaded = false); until { local.requests.drop(n).any { it.method == "GET" && it.path == "/api/sessions/${s.id}" } }; Quiet.pass(300); unknown(m); g.countDown(); until { s.model == haiku }
        local.latestRun().finish(output = "Done."); until(15_000) { bodies().size == 2 }; Quiet.pass(400); assertEquals(haiku, bodies()[1].str("model")); pageRows = null; page.countDown(); recordIn(m.shown()); Quiet.pass(400); agrees(m, 1)
        slow(d, d); gates.last().countDown(); ui { m.pickModel(d, "openrouter") }; until { said.isNotEmpty() }; until { !m.waitsForAgent }; Quiet.pass(300); agrees(m, 1)
    }
    /** A message still asks; another model is picked and taken; a second screen, by its id: the older answer doesn't undo the newer pick there. [late]: it comes before that screen's own record. */
    private fun secondScreen(late: Boolean) {
        harness(); val s = chat("x"); val old = gate(); records = old; asked.set(0); val (a, _) = closedAndBack(s, row = null, loaded = false); until { asked.get() == 1 }; say(a.shown(), "go"); until { asked.get() == 2 }
        ui { a.pickModel(d, "openrouter") }; until { s.model == d && !a.waitsForAgent }; val own = gate(); if (!late) own.countDown(); records = own; val (b, _) = closedAndBack(s, row = null, loaded = false); until { asked.get() >= 3 }; if (!late) { until { b.choiceKnown }; Quiet.pass(300); assertEquals(d, b.choice.model) }
        s.model = haiku; old.countDown(); until { bodies().size == 1 }; Quiet.pass(500); assertEquals(haiku, bodies()[0].str("model")); assertEquals(d, a.choice.model); if (late) { unknown(b); s.model = d; own.countDown(); recordIn(b.shown()); until { b.choiceKnown } }; assertEquals("the second screen", d, b.choice.model)
    }
    @Test fun anOlderAnswerDoesntUndoANewerPickOnASecondScreen() = secondScreen(late = false)
    @Test fun norBeforeThatScreensOwnRecord() = secondScreen(late = true)
    /** One message has been told already, another asks: that still moves the bar of a new screen that doesn't know. */
    @Test fun aSecondMessagesAnswerStillMovesANewScreen() {
        harness(); val s = chat("x"); val one = gate(); records = one; asked.set(0); val (a, _) = closedAndBack(s, row = null, loaded = false); until { asked.get() == 1 }; say(a.shown(), "go"); until { asked.get() == 2 }; one.countDown(); until { bodies().size == 1 }; recordIn(a.shown()); agrees(a, 0); firstOneEnds(); Quiet.pass(300)
        val two = gate(); records = two; asked.set(0); val (b, _) = closedAndBack(s, row = null, loaded = false); until { asked.get() == 1 }; unknown(b); val three = gate(); records = three; say(b.shown(), "again"); until { asked.get() == 2 }
        records = two; val (e, _) = closedAndBack(s, row = null, loaded = false); until { asked.get() == 3 }; two.countDown(); until { b.choiceKnown && e.choiceKnown }; assertEquals(claude, e.choice.model); s.model = haiku; three.countDown(); until { bodies().size == 2 }; Quiet.pass(400); assertEquals(haiku, bodies()[1].str("model")); agrees(b, 1); agrees(e, 1)
    }
    /** The model picked again with another level while it waits, refused after the phone closed the app: queued words go with the level of before. */
    @Test fun wordsQueuedWithAnotherLevelOfAPickThatWasRefused() {
        harness(); val s = chat("x"); val (a, close) = closedAndBack(s); say(a.shown(), "go"); until { trackers().singleOrNull()?.state?.value?.runId != null }; ui { a.mode = ComposeMode.Queue }; say(a.shown(), "then"); until { trackers().single().state.value.queued == "then" }
        slow(haiku, haiku); ui { a.pickRecent(recent) }; until { picks().size == 1 }; ui { a.pickRecent(recent.copy(effort = "low")) }; Quiet.pass(400); close(); until { trackers().singleOrNull()?.state?.value?.queued == "then" }; assertEquals(null, agent().levelOf(s.id, null))
        local.latestRun().finish(output = "Done."); until(15_000) { bodies().size == 2 }; bodies()[1].let { assertEquals(claude, it.str("model")); assertFalse("low" in it["model_options"].toString() || "high" in it["model_options"].toString()) }
    }
    /** Fast, or a level, picked for the model the bar says: what an older message is told after that doesn't take its place. */
    private fun changedWhileItAsks(change: ChatModel.() -> Unit) {
        local.fastModels = setOf(claude); harness(); val s = chat("x"); val back = closedOnAPick(s, taken = false); val one = gate(); val two = gate(); asked.set(0); records = one; val (m, _) = closedAndBack(s, back, loaded = false); until { asked.get() == 1 }; records = two
        say(m.shown(), "go"); until { asked.get() == 2 }; one.countDown(); until { m.choiceKnown }; until { h.graph.models.options.value["agent-0"] != null }; ui { m.change() }; until { picks().size == 2 }; Quiet.pass(300); val bar = m.choice; s.model = haiku; two.countDown(); until { bodies().size == 1 }; Quiet.pass(400); assertEquals(haiku, bodies()[0].str("model")); assertEquals(claude, bar.model); assertEquals(bar, m.choice)
    }
    @Test fun fastTurnedOnWhileAMessageAsksStays() = changedWhileItAsks { pickFast(true); assertTrue(choice.fast) }
    @Test fun aLevelPickedWhileAMessageAsksStays() = changedWhileItAsks { pickEffort("low") }
    /** The agent's record names no model: a message isn't held up, and nothing asks for the pick again. */
    @Test fun aRecordWithoutAModelHoldsUpNothing() {
        harness(); val s = chat("x"); val back = closedOnAPick(s, taken = false); s.model = null; val (m, _) = closedAndBack(s, back); Quiet.pass(300); say(m.shown(), "go"); until { bodies().size == 1 }; Quiet.pass(400); agrees(m, 0); assertEquals(1, picks().size)
    }

    @Test fun leftRightAfterSendTheModelIsRemembered() {
        harness(); val s = chat("x", model = haiku); val m = screen(s, haiku); recordIn(m); assertEquals(claude, agent().lastModel)
        ui { m.model.draft = "go"; m.model.send(); m.model.close(); m.scope.cancel() }
        until { bodies().size == 1 }; until { agent().lastModel == haiku }
    }

    // ---- the chat's name and pin ----

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun show() {
        h = UiHarness("Homelab" to local, http = http); nav = Navigator(Screen.List)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, nav = nav) } }; until { local.sessions.keys.all { hasTag("row-$it") } }; settle()
    }
    private fun open(s: FakeHermes.Session) { compose.onNodeWithTag("row-${s.id}").performClick(); until { has(s.messages.last().str("content")!!) }; settle() }
    /** In a sheet Robolectric doesn't deliver a touch; what the touch would do is asked for directly. */
    private fun tap(text: String) { compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick); settle(100) }
    private fun rowMenu(s: FakeHermes.Session) { compose.onNodeWithTag("row-${s.id}").performTouchInput { longClick() }; until { has("Delete…") } }
    private fun chatMenu() { compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Delete…") } }
    private fun typeName(name: String) {
        tap("Rename"); val field = hasSetTextAction() and hasContentDescription("Rename chat"); until { compose.onAllNodes(field).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(field).performSemanticsAction(SemanticsActions.SetText) { it(AnnotatedString(name)) }; tap("Save")
    }
    /** Exactly: "Pinned" is also said in a toast. */
    private fun offers(item: String) = compose.onAllNodes(hasText(item)).fetchSemanticsNodes().isNotEmpty()
    private fun times(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().size

    @Test fun aNameGivenInTheListStillArrivesWhenAChatIsOpenedAtOnce() {
        val s = chat("Web server"); val o = chat("Backups"); show(); line = gate(); rowMenu(s); typeName("Nginx"); until { inLine.get() == 1 }
        open(o); line!!.countDown(); until { s.title == "Nginx" }
    }
    @Test fun aNameGivenInAChatStillArrivesWhenItIsLeftAtOnce() {
        val s = chat("Web server"); show(); open(s); line = gate(); chatMenu(); typeName("Nginx"); until { inLine.get() == 1 }
        compose.onNodeWithContentDescription("Back to chats").performClick(); until { !hasTag("composer") }; line!!.countDown(); until { s.title == "Nginx" && has("Nginx") }
    }
    @Test fun soDoesAPin() {
        val s = chat("Web server"); val o = chat("Backups"); show(); line = gate(); rowMenu(s); tap("Pin"); until { inLine.get() == 1 }
        open(o); chatMenu(); tap("Pin"); until { inLine.get() == 2 }; compose.onNodeWithContentDescription("Back to chats").performClick(); until { !hasTag("composer") }
        line!!.countDown(); until { s.pinned && o.pinned }
    }

    /** The second is asked for only once the first is answered: they can't pass each other on the way. */
    @Test fun twoNamesAndAPinArriveInTheOrderTheyWereGiven() {
        harness(); val s = chat("Web server"); val row = SessionDto(s.id, title = "Web server"); val actions = ChatActions(h.graph, Toaster()); line = gate()
        ui { h.scope.launch { actions.rename(agent(), row, "First") }; h.scope.launch { actions.rename(agent(), row, "Second") }; h.scope.launch { actions.setPinned(agent(), row, true) } }
        until { inLine.get() >= 1 }; Quiet.pass(400); assertEquals("one at a time", 1, inLine.get()); line!!.countDown(); until { s.pinned }; assertEquals("Second", s.title)
        assertEquals(listOf("First", "Second", null), local.requests.filter { it.method == "PATCH" }.map { it.json().str("title") })
    }
    /** Some versions of Hermes say when a chat was last used only in the list: named anew, its row stays where it is. */
    @Test fun aRenamedRowKeepsItsPlace() {
        val now = System.currentTimeMillis() / 1000.0; local.activityOnlyInLists = true
        val s = FakeHermes.Session("old", "Web server", model = claude, startedAt = now - 9 * 86_400).also { it.lastActive = now - 60 }; val o = FakeHermes.Session("new", "Backups", model = claude, startedAt = now - 7_200).also { it.lastActive = now - 3_600 }
        for (c in listOf(s, o)) { local.sessions[c.id] = c; with(local) { c.messages += msg("user", "hi") } }
        fun first() = listOf(s, o).minByOrNull { compose.onNodeWithTag("row-${it.id}").fetchSemanticsNode().positionInRoot.y }!!.id
        show(); assertEquals("old", first()); rowMenu(s); typeName("Nginx"); until { has("Nginx") }; settle(); assertEquals("old", first())
    }
    /** The chat was given another name elsewhere, and the list that says so is on its way as the agent takes a model picked here: only the model changes. */
    @Test fun aPickedModelDoesntBringAnOldNameBack() {
        val s = chat("Web server"); show(); open(s); line = gate(); ui { (h.graph.runs.shownBy(chatKey("agent-0", s.id)).single() as ChatModel).pickModel(haiku, "openrouter") }; until { inLine.get() == 1 }
        lists = gate(); compose.onNodeWithContentDescription("Back to chats").performClick(); until { asked.get() >= 1 }; line!!.countDown(); until { agent().lastModel == haiku }
        s.title = "Nginx"; lists!!.countDown(); until { has("Nginx") }; settle(); assertTrue(has("Nginx")); assertFalse(has("Web server"))
    }

    @Config(qualifiers = "w1100dp-h800dp-land-night-xhdpi")
    @Test fun sideBySideTheListAndTheChatHaveTheSameName() {
        val s = chat("Web server"); chat("Backups"); show(); open(s); until { times("Web server") >= 2 }
        rowMenu(s); typeName("Nginx"); until { s.title == "Nginx" }; until { !has("Web server") }; assertTrue("in the list and over the chat", times("Nginx") >= 2)
        chatMenu(); typeName("Proxy"); until { s.title == "Proxy" }; until { !has("Nginx") }; assertTrue(times("Proxy") >= 2)
    }
    @Config(qualifiers = "w1100dp-h800dp-land-night-xhdpi")
    @Test fun andTheSamePin() {
        val s = chat("Web server"); chat("Backups"); show(); open(s)
        rowMenu(s); tap("Pin"); until { s.pinned }; settle(); chatMenu(); assertTrue("the chat's menu knows", offers("Unpin")); tap("Unpin"); until { !s.pinned }; settle()
        rowMenu(s); assertFalse("and the list's", offers("Unpin")); assertTrue(offers("Pin"))
    }
    /** The agent's record of the chat takes its time: the row it is opened from has the model already. */
    @Config(qualifiers = "w1100dp-h800dp-land-night-xhdpi")
    @Test fun aChatOpenedAgainFromTheListBesideItHasTheModelPickedInIt() {
        val s = chat("Web server"); val o = chat("Backups"); show(); open(s)
        ui { (h.graph.runs.shownBy(chatKey("agent-0", s.id)).single() as ChatModel).pickModel(haiku, "openrouter") }; until { agent().lastModel == haiku }
        open(o); local.sessionDelayMs = 20_000; open(s)
        assertTrue("the bar", compose.onAllNodes(hasTestTag("picker") and hasText("claude-haiku-5-5", substring = true)).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick(); until { bodies().size == 1 }; assertEquals(haiku, bodies().single().str("model"))
    }

    @Test fun theWayBackHasTheChatsNewName() {
        val s = chat("Web server"); val o = chat("Backups"); show(); open(s)
        h.scope.launch { ChatActions(h.graph, Toaster()).titleTyped(agent(), SessionDto(s.id, title = "Web server"), "Nginx", "/title Nginx") }; until { has("Nginx") }
        ui { nav.push(Screen.Chat("agent-0", SessionDto(o.id, title = "Backups"), jumped = true)) }; until { hasTag("returnTo") }; settle()
        assertTrue("the name it has now", has("Return to “Nginx”"))
    }
}
