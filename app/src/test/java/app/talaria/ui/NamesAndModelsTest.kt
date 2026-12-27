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
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.Timing
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.TalariaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
    private fun gate() = CountDownLatch(1).also { gates += it }
    private val http = HermesClient.defaultHttp().newBuilder().addInterceptor { c ->
        val r = c.request(); if (r.method == "PATCH" || r.url.encodedPath.endsWith("/model")) line?.let { inLine.incrementAndGet(); it.await(20, TimeUnit.SECONDS) }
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
        val b = screen(s); recordIn(b); assertEquals("the agent hasn't taken it yet", claude, b.model.choice.model)
        line!!.countDown(); until { s.model == haiku }; until { agent().lastModel == haiku }
        until { b.model.choice.model == haiku }; say(b, "go"); until { bodies().size == 1 }; assertEquals(haiku, bodies().single().str("model"))
    }
    @Test fun oneThatIsRefusedAfterLeavingIsSaid() {
        harness(); local.onLock = { false }; line = gate(); val m = screen(chat("x")); recordIn(m); ui { m.model.pickModel(haiku, "openrouter") }; until { inLine.get() == 1 }; leave(m)
        assertEquals(emptyList<String>(), said); line!!.countDown(); until { said.isNotEmpty() }; assertEquals(claude, agent().lastModel)
    }
    /** Opened again and another one picked, before the agent takes the first: that changes nothing any more. */
    @Test fun anOlderPickDoesntCountOverANewerScreens() {
        harness(); val s = chat("x"); val g = gate(); local.onLock = { if (it == haiku) g.await(20, TimeUnit.SECONDS); true }
        val a = screen(s); var told = 0; ui { a.model.onModel = { _, _, _ -> told++ }; a.model.pickModel(haiku, "openrouter") }; until { local.requests.any { it.path.endsWith("/model") } }; leave(a)
        val b = screen(s); ui { b.model.pickModel("vendor/c", "openrouter") }; until { agent().lastModel == "vendor/c" }
        g.countDown(); until { s.model == haiku }; Quiet.pass(400); assertEquals("vendor/c", agent().lastModel); assertEquals("vendor/c", b.model.choice.model); assertEquals(0, told)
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
