package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import app.talaria.data.ChatDraft
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.run.Timing
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.robolectric.shadows.ShadowLooper

/** #196: what the tests of the message box share: a chat "Web server" on a fake agent "Homelab", and the app over it, also started again. */
abstract class WriteBoxTest {
    @get:Rule val compose = createComposeRule()
    protected val local = FakeHermes()
    protected lateinit var h: UiHarness
    protected lateinit var sid: String
    protected val shown = mutableStateOf<UiHarness?>(null)
    /** Set before the app is shown. */
    protected var undoMs = 1_500L
    protected open val timing get() = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(400, 600, 800), undoMs = undoMs)
    @After fun closeFake() { local.close() }

    protected fun nodes(m: SemanticsMatcher) = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes()
    protected fun has(t: String) = nodes(hasText(t, substring = true)).isNotEmpty()
    protected fun hasTag(t: String) = nodes(hasTestTag(t)).isNotEmpty()
    protected fun until(ms: Long = 15_000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    protected fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(900); compose.waitForIdle() }
    protected fun settle(ms: Long = 700) { val end = System.currentTimeMillis() + ms; until(ms + 5_000) { System.currentTimeMillis() >= end }; idle() }
    protected fun action(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
    protected fun tap(tag: String) { compose.onNodeWithTag(tag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); idle() }
    protected fun type(t: String) { compose.onNodeWithTag("composer").performTextInput(t); idle() }
    protected fun send() { compose.onNodeWithTag("send").performClick(); compose.waitForIdle() }
    protected fun box() = compose.onNodeWithTag("composer").fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    protected fun draft(): ChatDraft = h.graph.drafts[chatKey("agent-0", sid)]
    protected fun trackers() = h.graph.runs.trackers.value
    protected fun live() = trackers().lastOrNull { it.state.value.outcome == null && !it.state.value.sendFailed }?.state?.value
    protected fun posts(what: String) = local.requests.count { it.method == "POST" && it.path.endsWith(what) }
    /** What Send says besides its name. */
    protected fun sendSays(): String? = compose.onNodeWithTag("send").fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)
    protected fun allTexts(n: SemanticsNode): List<String> = n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + n.children.flatMap(::allTexts)
    /** The choices over the box, in order, and the one that is on. */
    protected fun chips(): List<String> = nodes(hasTestTag("queueWhen")).singleOrNull()?.children.orEmpty().flatMap(::allTexts)
    protected fun chosen(): String? = nodes(hasTestTag("queueWhen")).singleOrNull()?.children.orEmpty().singleOrNull { it.config.getOrNull(SemanticsProperties.Selected) == true }?.let { allTexts(it).single() }
    protected fun pick(chip: String) { until { chip in chips() }; compose.onNodeWithText(chip).performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle(); assertEquals(chip, chosen()) }

    protected fun show(scale: Float = 1f) {
        shown.value = h
        compose.setContent { shown.value?.let { now -> key(now) { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) { TalariaTheme { TalariaRoot(now.graph) } } } } }
    }
    protected fun openChat(title: String = "Web server") { until { has(title) }; idle(); compose.onNodeWithText(title).performClick(); until { hasTag("composer") }; idle() }
    /** The chat, open, with nothing running. */
    protected fun chat(scale: Float = 1f, prepare: (FakeHermes.Session) -> Unit = {}) { local.newSession("Web server").let { sid = it.id; prepare(it) }; if (!this::h.isInitialized) h = UiHarness("Homelab" to local, timing = timing); show(scale); openChat() }
    /** The same with a task at work. */
    protected fun working(scale: Float = 1f, said: String = "Move the photos"): FakeHermes.Run {
        chat(scale); val before = local.runs.size; type(said); send()
        until { local.runs.size > before && hasTag("liveLine") && live()?.runId != null }; idle()
        return local.latestRun()
    }
    /** The app is killed and opened again, in the same chat. */
    protected fun killed() {
        trackers().forEach { h.graph.runs.release(it) }
        h = UiHarness("Homelab" to local, restartOf = h, timing = timing); shown.value = h; compose.waitForIdle()
        until { has("Web server") || hasTag("composer") }; if (!hasTag("composer")) openChat(); idle()
    }
    protected fun undoOn() { h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }; until { h.graph.agents.value.first().undoSend } }
    /** A tap on what is drawn, just after [change] and before the screen has been drawn again. */
    protected fun late(tag: String = "send", change: () -> Unit, there: () -> Boolean) {
        val tapped = action(tag); compose.mainClock.autoAdvance = false; change()
        val end = System.currentTimeMillis() + 10_000; while (!there() && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(5) }; assertTrue(there())
        compose.runOnUiThread { tapped() }; compose.mainClock.autoAdvance = true
    }
}
