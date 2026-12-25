package app.talaria.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.talaria.R
import app.talaria.run.ModelChoice
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.ui.chat.Wings
import app.talaria.ui.theme.T
import app.talaria.ui.theme.TalariaTheme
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
import org.robolectric.shadows.ShadowLooper

/** VIS-14: one wing everywhere. Open: an agent works or something waits; folded: nothing new, or locked. A ring is the phone fetching something. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class WingTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { animations(true); local.close() }

    private fun animations(on: Boolean) = android.provider.Settings.Global.putFloat(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, if (on) 1f else 0f)
    private fun nodes(m: SemanticsMatcher) = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes()
    private fun hasTag(t: String) = nodes(hasTestTag(t)).isNotEmpty()
    /** As a screen reader has it: without what lies under the lock. */
    private fun told(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes()
    private fun list(locked: Boolean = false, onUnlock: () -> Unit = {}) {
        h = UiHarness("Homelab" to local); if (locked) h.graph.locked.value = true
        compose.setContent { TalariaTheme { TalariaRoot(h.graph, onUnlock = onUnlock) } }
        until { hasTag(if (locked) "unlock" else "newChat") }; compose.waitForIdle()
    }
    private fun task(s: FakeHermes.Session): FakeHermes.Run {
        compose.runOnUiThread { h.graph.runs.begin(h.graph.runs.prepare(h.graph.agents.value[0], s.id, "do it", ModelChoice(null, null, null))) }
        until { local.runs.isNotEmpty() && h.graph.runs.states.value.any { it.runId != null } }; return local.latestRun()
    }
    /** The mark beside "Chats": its tag. */
    private fun mark(): String {
        val title = nodes(hasText("Chats")).minBy { it.boundsInRoot.top }.boundsInRoot
        return nodes(hasTestTag("wings") or hasTestTag("wingsFolded")).single { it.boundsInRoot.center.y in title.top..title.bottom && it.boundsInRoot.right <= title.left }.config[androidx.compose.ui.semantics.SemanticsProperties.TestTag]
    }
    private fun within(row: String, tag: String) = nodes(hasTestTag(tag) and hasAnyAncestor(hasTestTag(row))).size
    private fun picture(): PixelMap = compose.onRoot().captureToImage().toPixelMap()
    private fun PixelMap.gold(b: Rect): List<Offset> = (b.top.toInt() until b.bottom.toInt()).flatMap { y -> (b.left.toInt() until b.right.toInt()).filter { this[it, y].toArgb() == T.gold.toArgb() }.map { Offset(it.toFloat(), y.toFloat()) } }

    @Test fun besideChatsItIsOpenWhileSomethingIsGoingOnAndFoldedOtherwise() {
        val s = local.newSession("Web server"); local.newSession("Notes"); list(); until { hasTag("row-${s.id}") }
        assertEquals("nothing new", "wingsFolded", mark()); assertFalse("no sign of the phone's own font", has("☤"))
        val run = task(s); until { mark() == "wings" }
        run.approval("a1", "ls", "List."); until { has("Needs your approval") }; assertEquals("it waits", "wings", mark())
        run.settle("a1"); run.finish("completed", output = "Done."); until { h.graph.news.value.unread.contains(chatKey("agent-0", s.id)) && has("Finished") }; assertEquals("to read", "wings", mark())
        compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }
        until { h.graph.news.value.unread.isEmpty() && h.graph.runs.justEnded.value.isEmpty() }
        compose.onAllNodes(hasContentDescription("Back to chats"))[0].performClick(); until { hasTag("newChat") }
        until { mark() == "wingsFolded" }
    }
    @Test fun aRowSaysWithAWingThatItsAgentWorksAndWithARingThatThePhoneTries() {
        val s = local.newSession("Web server"); list(); until { hasTag("row-${s.id}") }; val row = "row-${s.id}"
        val run = task(s); run.toolStart("c1", "terminal", "tailscale status"); until { has("Working · Running tailscale status") }
        assertEquals(1, within(row, "wings"))
        val said = nodes(hasTestTag("doing-${s.id}")).single(); val laid = mutableListOf<TextLayoutResult>(); said.config[SemanticsActions.GetTextLayoutResult].action!!(laid)
        assertEquals("quiet words", setOf(T.text3), laid.single().layoutInput.let { i -> i.text.spanStyles.map { it.item.color }.filter { it != Color.Unspecified }.toSet() + i.style.color })
        run.approval("a1", "ls", "List."); until { has("Needs your approval") }; assertEquals("it waits: no wing", 0, within(row, "wings"))
        run.settle("a1"); until { within(row, "wings") == 1 }
        local.reachable = false; local.dropAllConnections(); until { has("Reconnecting…") }; assertEquals("a ring", 0, within(row, "wings"))
        local.reachable = true; until(20_000) { within(row, "wings") == 1 }
    }
    /** Its middle is the middle of the letters beside it. */
    @Test fun inTheChatItIsLevelWithItsWords() {
        animations(false); val s = local.newSession("Web server"); list(); until { hasTag("row-${s.id}") }; val run = task(s); run.toolStart("c1", "terminal", "ls")
        compose.onNodeWithTag("row-${s.id}").performClick(); until { has("Working · 1 step") && hasTag("wings") && hasTag("composer") }; compose.waitForIdle()
        val p = picture(); val wing = p.gold(nodes(hasTestTag("wings")).single().boundsInRoot).map { it.y }
        val words = nodes(hasText("Working · 1 step", substring = true) and hasAnyAncestor(hasTestTag("logHeader"))).single().boundsInRoot
        val ground = p[2, words.center.y.toInt()] // the W alone: no letter that hangs under the line
        val w = (words.top.toInt() until words.bottom.toInt()).filter { y -> (words.left.toInt() until words.left.toInt() + 20).any { x -> p[x, y] != ground } }
        assertTrue("both are drawn", wing.size > 100 && w.size > 10)
        assertEquals("in pixels, two to a dp", (w.first() + w.last()) / 2f, (wing.min() + wing.max()) / 2f, 2f)
    }
    /** The same two shapes on the home screen as in the app, in one flat gold. */
    @Test fun theWidgetHasTheSameWing() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        compose.setContent { TalariaTheme { Column(Modifier.background(Color.Black)) { Box(Modifier.testTag("o")) { Wings(130.dp, quiet = true) }; Box(Modifier.testTag("f")) { Wings(130.dp, folded = true) } } } }; compose.waitForIdle()
        for ((tag, id) in listOf("o" to R.drawable.widget_wings_open, "f" to R.drawable.widget_wings_folded)) {
            val app = compose.onNodeWithTag(tag).captureToImage().toPixelMap()
            val b = android.graphics.Bitmap.createBitmap(260, 220, android.graphics.Bitmap.Config.ARGB_8888); val c = android.graphics.Canvas(b); c.drawColor(android.graphics.Color.BLACK)
            ctx.getDrawable(id)!!.apply { setBounds(0, 0, 260, 220); draw(c) }
            var other = 0; var gold = 0
            for (y in 0 until 220) for (x in 0 until 260) { val w = b.getPixel(x, y); if (w == 0xFFFFD700.toInt()) gold++; val a = app[x, y].toArgb(); if (kotlin.math.abs((a shr 8 and 255) - (w shr 8 and 255)) > 60) other++ }
            assertTrue("$tag: $gold gold", gold > 12_000); assertTrue("$tag: $other differ", other < 250)
        }
    }

    // ---- the lock screen ----

    /** As it unlocks the wing opens once, over the app, for about 220 ms: nothing on it works any more, and nothing under it yet. */
    @Test fun itOpensOnceAsTheAppUnlocks() {
        var asked = 0; list(locked = true) { asked++ }; assertTrue(told("wings").isEmpty()); until { asked == 1 }
        val wing = told("wingsFolded").single().boundsInRoot; val button = told("unlock").single().boundsInRoot.center
        val under = Offset(195f * 2, 844f * 2 - 90f) // New chat is there
        compose.mainClock.autoAdvance = false; val folded = picture().gold(wing).toSet(); assertTrue(folded.size > 500)
        compose.runOnUiThread { h.graph.locked.value = false }; compose.mainClock.advanceTimeByFrame(); compose.mainClock.advanceTimeBy(130)
        val now = picture(); val half = now.gold(wing).toSet(); assertTrue("it opens: ${(half - folded).size}", half.size > 500 && (half - folded).size > 100)
        assertEquals("the lock screen still covers all of it", T.gold.toArgb(), now[button.x.toInt() - 100, button.y.toInt()].toArgb()); assertTrue("a screen reader is past it", told("unlock").isEmpty() && told("newChat").isNotEmpty())
        compose.onRoot().performTouchInput { click(button) }; compose.onRoot().performTouchInput { click(under) }; compose.mainClock.advanceTimeByFrame(); ShadowLooper.idleMainLooper()
        assertEquals("not asked again", 1, asked); assertTrue("and nothing opened under it", hasTag("newChat") && !hasTag("composer"))
        compose.mainClock.advanceTimeBy(130); assertTrue("gone", picture().gold(wing).size < 50); compose.mainClock.autoAdvance = true
        compose.waitForIdle(); compose.onRoot().performTouchInput { click(under) }; until { hasTag("composer") }
    }
    /** Locked again before it had opened: it is the lock screen, and stays. */
    @Test fun lockedAgainMeanwhileItStaysLocked() {
        var asked = 0; list(locked = true) { asked++ }; until { asked == 1 }; compose.mainClock.autoAdvance = false; compose.runOnUiThread { h.graph.locked.value = false }; repeat(4) { compose.mainClock.advanceTimeByFrame() }
        compose.runOnUiThread { h.graph.locked.value = true }; compose.mainClock.advanceTimeBy(1_000); compose.mainClock.autoAdvance = true; compose.waitForIdle()
        assertTrue(told("unlock").size == 1 && told("wingsFolded").size == 1 && told("newChat").isEmpty()); until { asked > 1 }; compose.waitForIdle(); assertEquals("asked for the fingerprint again, once", 2, asked)
    }
    @Test fun withAnimationsTurnedOffTheLockScreenGoesAtOnce() { animations(false); goesAtOnce { } }
    /** ... also when that was switched on while the app runs. */
    @Test fun alsoTurnedOffMeanwhile() = goesAtOnce { animations(false) }
    private fun goesAtOnce(before: () -> Unit) {
        list(locked = true); before(); val wing = told("wingsFolded").single().boundsInRoot
        compose.mainClock.autoAdvance = false; compose.runOnUiThread { h.graph.locked.value = false }; repeat(2) { compose.mainClock.advanceTimeByFrame() }; assertTrue(picture().gold(wing).size < 50); compose.mainClock.autoAdvance = true
    }
    /** Beating, its tip stays in its box: nothing is drawn beside it. */
    @Test fun itsTipStaysInItsBox() {
        compose.mainClock.autoAdvance = false
        compose.setContent { TalariaTheme { Box(Modifier.background(Color.Black).testTag("around").padding(20.dp)) { Wings(104.dp, Modifier.testTag("wing")) } } }; repeat(3) { compose.mainClock.advanceTimeByFrame() }
        val at = IntSize(40, 40); val size = IntSize(208, 176); var drawn = 0
        repeat(45) { compose.mainClock.advanceTimeBy(32); val p = compose.onNodeWithTag("around").captureToImage().toPixelMap()
            for (y in 0 until p.height) for (x in 0 until p.width) if (p[x, y] != Color.Black) { drawn++; assertTrue("$x,$y", x in at.width - 1..at.width + size.width && y in at.height - 1..at.height + size.height) } }
        assertTrue(drawn > 10_000); compose.mainClock.autoAdvance = true
    }
    /** It beats only while an agent works: never folded, as a mark, or with animations turned off. */
    @Test fun itMovesOnlyWhereItShould() {
        fun moves(tag: String): Boolean { val a = compose.onNodeWithTag(tag).captureToImage().toPixelMap().buffer.toList(); compose.mainClock.advanceTimeBy(400); return a != compose.onNodeWithTag(tag).captureToImage().toPixelMap().buffer.toList() }
        compose.mainClock.autoAdvance = false
        compose.setContent { TalariaTheme { Column(Modifier.background(Color.Black)) { Box(Modifier.testTag("works")) { Wings(26.dp) }; Box(Modifier.testTag("quiet")) { Wings(26.dp, quiet = true) }; Box(Modifier.testTag("folded")) { Wings(26.dp, folded = true) } } } }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }; assertTrue(moves("works")); assertFalse(moves("quiet")); assertFalse(moves("folded")); compose.mainClock.autoAdvance = true
    }
}
