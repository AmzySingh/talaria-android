package app.talaria.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.talaria.api.Prompt
import app.talaria.chat.ChatModel
import app.talaria.fake.FakeHermes
import app.talaria.run.Conn
import app.talaria.run.RunError
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.ui.chat.BoxEdge
import app.talaria.ui.chat.Composer
import app.talaria.ui.chat.EdgeOfBox
import app.talaria.ui.chat.atWork
import app.talaria.ui.common.LocalCovered
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.Toaster
import app.talaria.ui.theme.Look
import app.talaria.ui.theme.Palette
import app.talaria.ui.theme.Palettes
import app.talaria.ui.theme.T
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 0.0.3: the light on the message box's edge. It goes round only while an agent works in the chat and somebody can see it; still, it costs nothing. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class BoxEdgeTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private var working by mutableStateOf(true)
    private var stopping by mutableStateOf(false)
    private var sight by mutableStateOf(true)
    private var locked by mutableStateOf(false)
    private var covered by mutableStateOf(false)
    private var laidOut = 0
    @After fun tearDown() { animations(true); T.palette = Palettes.NightGold; local.close() }

    private fun animations(on: Boolean) = android.provider.Settings.Global.putFloat(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, if (on) 1f else 0f)
    /** With the clock held nothing composes by itself: the change is taken in, then drawn. */
    private fun now(change: () -> Unit) { compose.runOnUiThread(change); compose.waitForIdle(); frames() }
    private fun frames(n: Int = 4) = repeat(n) { compose.mainClock.advanceTimeByFrame() }
    /** The box as the chat has it. The clock is this test's: what moves for ever never keeps it waiting. */
    private fun box(): ChatModel {
        h = UiHarness("Local" to local); val model = ChatModel(h.graph, h.scope, Toaster(), "agent-0", null)
        compose.mainClock.autoAdvance = false
        compose.setContent { TalariaTheme { CompositionLocalProvider(LocalLocked provides locked, LocalCovered provides covered) { Box(Modifier.background(T.bg).padding(top = 20.dp).layout { m, c -> laidOut++; val p = m.measure(c); layout(p.width, p.height) { p.place(0, 0) } }) {
            Composer(model, "Local", busy = true, stopping = stopping, focus = remember { FocusRequester() }, onStop = {}, onAttach = {}, onMic = { _: Prompt? -> }, onCommand = {}, taskId = "t1", working = working, sight = sight)
        } } } }
        frames(); return model
    }
    /** The edge alone: Stop's ring or a cursor isn't what is asked about. */
    private fun rim(): List<Int> { val p = compose.onNodeWithTag("boxEdge", useUnmergedTree = true).captureToImage().toPixelMap(); val low = p.height - 2; return (60 until p.width - 60).map { p[it, low].toArgb() } }
    private fun moves(): Boolean { val a = rim(); compose.mainClock.advanceTimeBy(500); return a != rim() }
    private fun asksForFrames() = Recomposer.runningRecomposers.value.any { it.hasPendingWork }

    @Test fun theLightGoesRoundOnlyWhileAnAgentWorksInSight() {
        val model = box(); assertTrue("it works", moves()); assertTrue(asksForFrames())
        fun still(why: String, on: () -> Unit, off: () -> Unit) {
            now(on); assertFalse("still: $why", moves()); assertFalse("no frames are asked for: $why", asksForFrames())
            now(off); assertTrue("and on again after: $why", moves())
        }
        still("nothing works, or something waits for the owner", { working = false }, { working = true })
        still("out of sight", { sight = false }, { sight = true })
        still("under a sheet", { model.covered = true }, { model.covered = false })
        still("locked", { locked = true }, { locked = false })
        still("the lock screen still going", { covered = true }, { covered = false })
    }
    @Test fun whileItStopsItIsStill() { stopping = true; box(); frames(); assertFalse(rim().let { a -> compose.mainClock.advanceTimeBy(500); a != rim() }) }
    @Test fun withAnimationsRemovedItIsBrightAndStill() {
        animations(false); box(); assertFalse(moves()); assertFalse(asksForFrames()); val works = rim()
        now { working = false }; assertNotEquals("still told apart from a quiet box", works, rim())
    }
    /** Each frame only paints: nothing is composed or laid out. */
    @Test fun goingRoundItOnlyPaints() {
        box(); frames(); val composed = Recomposer.runningRecomposers.value.sumOf { it.changeCount }; val laid = laidOut; val before = rim()
        compose.mainClock.advanceTimeBy(1_500)
        assertNotEquals("it did move", before, rim()); assertEquals("composed", composed, Recomposer.runningRecomposers.value.sumOf { it.changeCount }); assertEquals("laid out", laid, laidOut)
    }

    /** Nor inside the edge itself, where a wrapper around the box wouldn't hear of it: whatever lays it out again runs its whole chain. */
    @Test fun norIsTheEdgeLaidOutAgain() {
        var times = 0; compose.mainClock.autoAdvance = false
        compose.setContent { TalariaTheme { Box(Modifier.background(T.bg).padding(20.dp)) { EdgeOfBox(BoxEdge.Working, moves = true, radius = 28.dp, modifier = Modifier.layout { m, c -> times++; val p = m.measure(c); layout(p.width, p.height) { times++; p.place(0, 0) } }.fillMaxWidth().height(60.dp)) } } }
        frames(); val before = times; val was = rim(); compose.mainClock.advanceTimeBy(1_500); assertNotEquals("it did move", was, rim()); assertEquals(before, times)
    }
    /** The halo keeps to the box's own margin, 8 dp at the top: a card right above the box, drawn before it as in the chat, stays as it is. */
    @Test fun theHaloLeavesTheCardAboveAlone() {
        h = UiHarness("Local" to local); val model = ChatModel(h.graph, h.scope, Toaster(), "agent-0", null); compose.mainClock.autoAdvance = false
        compose.setContent { TalariaTheme { Column(Modifier.background(T.bg)) {
            Box(Modifier.zIndex(-1f).testTag("above").fillMaxWidth().height(40.dp).background(T.surface3))
            Composer(model, "Local", busy = true, stopping = false, focus = remember { FocusRequester() }, onStop = {}, onAttach = {}, onMic = { _: Prompt? -> }, onCommand = {}, taskId = "t1", working = true, sight = true)
        } } }
        frames(); val p = compose.onNodeWithTag("above").captureToImage().toPixelMap(); val card = T.surface3.toArgb()
        for (y in p.height - 12 until p.height) for (x in 0 until p.width step 5) assertEquals("at $x, $y", card, p[x, y].toArgb())
        val b = compose.onNodeWithTag("composerContainer").captureToImage().toPixelMap(); assertNotEquals("there is a halo", T.bg.toArgb(), b[b.width / 2, 12].toArgb())
    }

    /** What the chat passes to the box: a sheet of the app's own over it (shared words, the tasks) is over the light too. */
    @Test fun underTheAppsOwnSheetsItIsStill() {
        val s = local.newSession("Web server"); h = UiHarness("Local" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        until { hasTag("row-${s.id}") }; compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }; compose.waitForIdle()
        compose.onNodeWithTag("composer").performTextInput("go"); compose.mainClock.autoAdvance = false; compose.onNodeWithTag("send").performClick()
        fun soon(cond: () -> Boolean) = until { compose.mainClock.advanceTimeByFrame(); cond() }
        soon { local.runs.isNotEmpty() }; local.latestRun().delta("Looking."); soon { moves() }
        for ((what, on, off) in listOf(Triple("Share to Talaria", { h.graph.shared.value = app.talaria.SharedText("Read this") }, { h.graph.shared.value = null }), Triple("the tasks", { h.graph.tasksOpen.value = true }, { h.graph.tasksOpen.value = false }))) {
            now(on); compose.mainClock.advanceTimeBy(600); compose.waitForIdle(); frames(); assertFalse("still under $what", moves())
            now(off); soon { moves() }
        }
    }

    /** What the chat says of a task: all that has to be so for the light to go round. */
    @Test fun workingMeansWorkingNow() {
        val s = RunUi(localId = "1", agentId = "a", sessionId = "s", userText = "go", phase = RunPhase.Running)
        assertTrue(atWork(s)); assertTrue("back on line", atWork(s.copy(conn = Conn.CaughtUp(2)))); assertFalse(atWork(null))
        for ((why, no) in mapOf("an approval" to s.copy(phase = RunPhase.WaitingApproval), "a question" to s.copy(phase = RunPhase.WaitingAnswer), "stopping" to s.copy(stopping = true), "offline" to s.copy(conn = Conn.Reconnecting), "not sent yet" to s.copy(phase = RunPhase.Sending),
            "restarted" to s.copy(restarted = true), "over" to s.copy(phase = RunPhase.Done, outcome = RunPhase.Done), "an error" to s.copy(error = RunError.Unreachable), "given up for now" to s.copy(parked = true))) assertFalse(why, atWork(no))
    }

    /** In the chat itself: bright while the agent works, quiet at an approval, solid at a question. */
    @Test fun inTheChatTheEdgeSaysWhatGoesOn() {
        val s = local.newSession("Web server"); h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        /** The edge at its left and right ends. */
        fun ends(): Pair<androidx.compose.ui.graphics.Color, androidx.compose.ui.graphics.Color> { compose.waitForIdle(); val p = compose.onNodeWithTag("boxEdge", useUnmergedTree = true).captureToImage().toPixelMap(); return p[1, p.height / 2] to p[p.width - 2, p.height / 2] }
        fun light(c: androidx.compose.ui.graphics.Color) = c.red + c.green + c.blue
        until { hasTag("row-${s.id}") }; compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }
        ends().let { (l, r) -> assertTrue("nothing runs: darker on the left", light(l) < light(r)) }
        compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() && hasTag("liveLine") }; val run = local.latestRun(); run.delta("Looking.")
        until { ends().let { (l, r) -> light(l) > light(r) } }
        run.approval("a1", "rm -rf build/old"); until { hasTag("approvalCard") }; ends().let { (l, r) -> assertTrue("at an approval", light(l) < light(r)) }
        compose.mainClock.advanceTimeBy(2_000); until { runCatching { compose.onNodeWithTag("choice-deny").performClick() }; !hasTag("approvalCard") }
        run.clarify("q1", "Which hosts?", listOf("web-1", "db-1")); until { hasTag("questionCard") }; assertEquals("at a question", T.gold to T.gold, ends())
    }

    // ---- the three edges ----

    private fun edges(p: Palette) {
        compose.setContent { TalariaTheme(if (p.light) Look(Look.Mode.Light, light = p) else Look(Look.Mode.Dark, dark = p)) {
            Column(Modifier.background(T.bg)) { for (e in BoxEdge.entries) key(e) { Box(Modifier.testTag(e.name).padding(20.dp)) { EdgeOfBox(e, moves = false, radius = 28.dp, modifier = Modifier.fillMaxWidth().height(60.dp)) } } }
        } }; compose.waitForIdle()
    }
    private fun shot(e: BoxEdge) = compose.onNodeWithTag(e.name).captureToImage().toPixelMap()

    /** DEC-10: a light on every box says nothing, so the box that answers a question has none: its look's own colour, all round, 2 dp, and nothing beside it. */
    @Test fun answeringAQuestionTheEdgeIsPlainAndSolid() {
        edges(Palettes.NightGold); val gold = T.gold.toArgb(); val bg = T.bg.toArgb()
        val a = shot(BoxEdge.Answering); val mid = a.height / 2; val right = a.width - 40
        for (x in listOf(40, 41, 42, 43, right - 1, right - 2, right - 3, right - 4)) assertEquals("2 dp on both sides, at $x", gold, a[x, mid].toArgb())
        assertEquals("and no more", T.surface2.toArgb(), a[45, mid].toArgb()); for (x in listOf(30, 38, right + 1, right + 9)) assertEquals("no halo", bg, a[x, mid].toArgb())
        for (e in listOf(BoxEdge.Quiet, BoxEdge.Working)) { val p = shot(e)
            assertNotEquals("$e has a halo", bg, p[36, mid].toArgb()); assertEquals("$e: gone where the box's margin ends", bg, p[15, mid].toArgb())
            assertNotEquals("$e goes from one shade to another", p[41, mid].toArgb(), p[right - 2, mid].toArgb()) }
        fun far(p: androidx.compose.ui.graphics.PixelMap) = p[60 + 100, 40 - 3].let { it.red + it.green + it.blue }
        assertTrue("brighter while an agent works", far(shot(BoxEdge.Working)) > far(shot(BoxEdge.Quiet)) * 1.1f)
    }
    @Test fun itLooksMeantInTheLight() { edges(Palettes.Marble); val p = shot(BoxEdge.Quiet); val mid = p.height / 2; assertTrue(app.talaria.ui.theme.contrast(p[41, mid], T.bg) >= 3f); assertNotEquals(T.bg.toArgb(), p[36, mid].toArgb()) }
}
