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
    private fun gate() = CountDownLatch(1).also { gates += it }
    private val http = HermesClient.defaultHttp().newBuilder().addInterceptor { c ->
        val r = c.request(); if (r.method == "PATCH" || r.url.encodedPath.endsWith("/model")) line?.let { inLine.incrementAndGet(); it.await(20, TimeUnit.SECONDS) }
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

    /** Without a connection the older ones wouldn't get there either: back to the chat's own at once, and said once. */
    @Test fun withoutAConnectionSeveralPicksGoBackAtOnce() {
        harness(); val s = chat("x"); val m = screen(s); recordIn(m); local.reachable = false
        ui { for (p in listOf(haiku, c, d)) m.model.pickModel(p, "openrouter") }; until { said.isNotEmpty() }; until { m.model.unanswered == null }; Quiet.pass(300)
        assertEquals("said once", 1, said.size); assertEquals(claude, m.model.choice.model); assertFalse(m.model.picked); local.reachable = true; shows(m, claude)
    }
    /** The second came with a level, the third kept it, the fourth has its own and is refused: the third again, with the level it showed. */
    @Test fun afterFourPicksTheLevelIsTheOneThatModelHad() {
        harness(); val s = chat("x"); val g = slow(haiku, "vendor/e"); val m = screen(s); recordIn(m)
        ui { m.model.pickModel(haiku, "openrouter"); m.model.pickRecent(ModelChoice(c, "openrouter", "high")); m.model.pickModel(d, "openrouter"); assertEquals("high", m.model.choice.effort); m.model.pickRecent(ModelChoice("vendor/e", "openrouter", "low")) }
        until { haiku in picks() }; g.countDown(); until { said.isNotEmpty() }; until { s.model == d }; until { m.model.unanswered == null }; shows(m, d, level = "high")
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
        until { picks() == listOf(claude, haiku) }; until { m.model.unanswered == null && bodies().size == 1 }; assertEquals(claude, bodies().single().str("model")); val now = if (taken) haiku else claude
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

    /** What the phone keeps of the chat, saved and read again, in an app that knows nothing of before. */
    private fun closedAndBack(s: FakeHermes.Session, back: OpenChat?, pick: ChatModel.() -> Unit = {}): Pair<ChatModel, () -> OpenChat> {
        lateinit var m: ChatModel; val n = Navigator(Screen.List); val row = SessionDto(s.id, model = claude)
        ui { val chat = Screen.Chat("agent-0", row, back = back); n.push(chat); m = n.modelFor(chat) { ChatModel(h.graph, it, messages, "agent-0", row, chosen = back?.choice, chosenPicked = back?.picked != false, unanswered = back?.unanswered) } }
        until { !m.refreshing && m.savedRead }; ui { m.pick() }
        return m to {
            lateinit var kept: OpenChat; ui { val saved = with(Reopen.Saver) { androidx.compose.runtime.saveable.SaverScope { true }.save(Reopen().also { it.nav = n }) }!!; kept = Reopen.Saver.restore(saved)!!.waiting!! }
            val old = h; h = UiHarness("Homelab" to local, restartOf = old, timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50)), http = http); until { h.graph.agents.value.size == 1 }
            old.graph.runScope.cancel(); old.scope.cancel(); kept
        }
    }
    private fun ChatModel.shown() = Shown(this, h.scope)
    /** Refused while the app was closed: the agent's record says so. The chat has its own model and level; nothing is asked again. */
    @Test fun aPickRefusedAfterThePhoneClosedTheAppIsNotTheChats() {
        harness(); val s = chat("x"); slow(haiku, haiku); val (_, close) = closedAndBack(s, null) { pickRecent(ModelChoice(haiku, "openrouter", "high")) }; until { picks().size == 1 }; val back = close()
        assertEquals(haiku, back.choice?.model); assertEquals(true, back.unanswered?.otherModel)
        val (m, _) = closedAndBack(s, back); assertEquals(null, m.unanswered); assertEquals(ModelChoice(claude, "openrouter", null), m.choice); assertFalse(m.keepsModel); shows(m.shown(), claude); assertEquals("not asked again", 1, picks().size)
    }
    /** Taken while the app was closed: the chat has it, with the level it was picked with. */
    @Test fun aPickTakenAfterThePhoneClosedTheAppIsKept() {
        harness(); val s = chat("x"); val g = slow(haiku); val (_, close) = closedAndBack(s, null) { pickRecent(ModelChoice(haiku, "openrouter", "high")) }; until { picks().size == 1 }; val back = close(); g.countDown(); until { s.model == haiku }
        val (m, _) = closedAndBack(s, back); assertEquals(null, m.unanswered); shows(m.shown(), haiku, level = "high"); assertEquals(1, picks().size)
    }
    /** Until the agent has said which model the chat has, none is shown as if it were sure; the phone may close the app again meanwhile. It never arrived: it is let go. */
    @Test fun aPickThatNeverArrivedIsLetGoOnceTheAgentSaysSo() {
        harness(); val s = chat("x"); line = gate(); val (_, close) = closedAndBack(s, null) { pickRecent(ModelChoice(haiku, "openrouter", "high")) }; until { inLine.get() == 1 }; val once = close(); line = null; local.reachable = false
        val (a, again) = closedAndBack(s, once); assertFalse("not sure", a.choiceKnown); assertEquals("the level of before", null, a.choice.effort); val twice = again(); assertEquals(ModelChoice(haiku, "openrouter", "high"), twice.choice); assertEquals(true, twice.unanswered?.otherModel)
        local.reachable = true; val (m, _) = closedAndBack(s, twice); assertEquals(null, m.unanswered); shows(m.shown(), claude); assertEquals(emptyList<String?>(), picks()); assertEquals(emptyList<String>(), said)
    }
    /** Sent before the agent has said it: the message asks for the chat's own model first, and goes with that. */
    @Test fun aMessageSentBeforeTheRecordIsInGoesWithTheChatsOwnModel() {
        harness(); val s = chat("x"); slow(haiku, haiku); val (_, close) = closedAndBack(s, null) { pickRecent(ModelChoice(haiku, "openrouter", "high")) }; until { picks().size == 1 }; val back = close(); s.model = c; records = gate()
        lateinit var m: ChatModel; ui { m = ChatModel(h.graph, h.scope, messages, "agent-0", SessionDto(s.id, model = claude), chosen = back.choice, chosenPicked = back.picked, unanswered = back.unanswered) }
        assertFalse(m.choiceKnown); say(m.shown(), "go"); until { trackers().size == 1 }; Quiet.pass(300); assertEquals("waits for the agent", 0, bodies().size)
        records!!.countDown(); until { bodies().size == 1 }; assertEquals(c, bodies().single().str("model")); assertFalse("high" in bodies().single()["model_options"].toString()); until { m.choiceKnown }; assertEquals(c, m.choice.model); assertEquals(null, m.choice.effort)
    }
    /** The same model at another provider, which can cost money: the record names the model only, so it can't say that this was taken. */
    @Test fun anotherProviderNotAnsweredForIsNotTheChats() {
        harness(); val s = chat("x"); slow(claude, claude); val (_, close) = closedAndBack(s, null) { pickModel(claude, "anthropic") }; until { picks().size == 1 }; val back = close(); assertEquals("anthropic", back.choice?.provider)
        val (m, _) = closedAndBack(s, back); shows(m.shown(), claude, "openrouter")
    }
    /** A level picked while the agent hasn't said the chat's model yet: that is the newest, whatever the model turns out to be. */
    @Test fun aLevelPickedBeforeTheRecordIsInStays() {
        harness(); val s = chat("x"); val g = slow(haiku); val (_, close) = closedAndBack(s, null) { pickRecent(ModelChoice(haiku, "openrouter", "high")) }; until { picks().size == 1 }; val back = close(); g.countDown(); until { s.model == haiku }; local.reachable = false
        val (a, again) = closedAndBack(s, back) { pickEffort("low") }; assertFalse(a.choiceKnown); val twice = again(); local.reachable = true; val (m, _) = closedAndBack(s, twice); shows(m.shown(), haiku, level = "low")
    }
    /** Words queued with it: they go with what the chat turns out to have. */
    @Test fun wordsQueuedWithAPickThatWasRefusedGoWithTheChatsOwn() {
        harness(); val s = chat("x"); val (a, close) = closedAndBack(s, null); say(a.shown(), "go"); until { trackers().singleOrNull()?.state?.value?.runId != null }
        ui { a.mode = ComposeMode.Queue }; say(a.shown(), "then"); until { trackers().single().state.value.queued == "then" }; slow(haiku, haiku); ui { a.pickRecent(ModelChoice(haiku, "openrouter", "high")) }; until { picks().size == 1 }; Quiet.pass(300); val back = close()
        until { trackers().singleOrNull()?.state?.value?.queued == "then" }; val (m, _) = closedAndBack(s, back); assertEquals(claude, m.choice.model); until { h.graph.runs.queuedChoice(trackers().single())?.model == claude }
        local.latestRun().finish(output = "Done."); until(15_000) { bodies().size == 2 }; assertEquals(claude, bodies()[1].str("model")); assertFalse("high" in bodies()[1]["model_options"].toString())
    }
    /** The agent took it after the app's state was saved, and the chat was given another model on another device since: that one stays, and opening the chat asks for nothing. */
    @Test fun oneTakenAndThenChangedElsewhereDoesntComeBack() {
        harness(); val s = chat("x"); val g = slow(haiku); val (_, close) = closedAndBack(s, null) { pickModel(haiku, "openrouter") }; until { picks().size == 1 }
        val back = close(); g.countDown(); until { s.model == haiku }; s.model = c; local.onLock = { true }
        val (m, _) = closedAndBack(s, back); until { m.unanswered == null }; Quiet.pass(400); assertEquals("the newer choice elsewhere stays", c, s.model); assertEquals(1, picks().size); shows(m.shown(), c, null)
    }
    /** ... nor one that never arrived. */
    @Test fun oneThatNeverArrivedDoesntUndoAChangeElsewhere() {
        harness(); val s = chat("x"); line = gate(); val (_, close) = closedAndBack(s, null) { pickModel(haiku, "openrouter") }; until { inLine.get() == 1 }; val back = close(); s.model = c; line = null
        val (m, _) = closedAndBack(s, back); until { m.unanswered == null }; Quiet.pass(400); assertEquals("the newer choice elsewhere stays", c, s.model); assertEquals(emptyList<String?>(), picks()); shows(m.shown(), c, null)
    }
    /** Refused while the app still ran, after its state was saved: said once, and the chat has its own. */
    @Test fun aPickRefusedWhileTheAppStillRanDoesntComeBack() {
        harness(); val s = chat("x"); val g = slow(haiku, haiku); val a = screen(s); recordIn(a); ui { a.model.pickModel(haiku, "openrouter") }; until { picks().size == 1 }; val waits = a.model.unanswered!!; val was = a.model.choice; leave(a); g.countDown(); until { said.size == 1 }
        lateinit var m: ChatModel; ui { m = ChatModel(h.graph, h.scope, messages, "agent-0", SessionDto(s.id, model = claude), chosen = was, unanswered = waits) }; recordIn(m.shown()); assertEquals(claude, m.choice.model); assertEquals(1, picks().size); assertEquals(1, said.size); shows(m.shown(), claude)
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
