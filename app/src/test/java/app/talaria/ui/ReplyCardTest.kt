package app.talaria.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import app.talaria.fake.FakeHermes
import app.talaria.fake.FakeHelpers
import app.talaria.run.Timing
import app.talaria.ui.chat.Reply
import app.talaria.ui.theme.Look
import app.talaria.ui.theme.Palette
import app.talaria.ui.theme.Palettes
import app.talaria.ui.theme.T
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 0.0.3: a reply stands in one soft card, the same one while it is written, when it has ended and in the history. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ReplyCardTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { T.palette = Palettes.NightGold; local.close() }

    private fun cards(): List<SemanticsNode> = compose.onAllNodes(hasTestTag("replyCard"), useUnmergedTree = true).fetchSemanticsNodes()
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun rect(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(1000); compose.waitForIdle() }
    private fun open(s: FakeHermes.Session) {
        h = UiHarness("Local" to local, timing = Timing(answerGapsMs = listOf(200, 400, 800, 1500), endedGapsMs = listOf(100), reconnectBackoffMs = listOf(100, 200)))
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("row-${s.id}") }; idle(); compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }; idle()
    }
    private fun ask(): FakeHermes.Run { compose.onNodeWithTag("composer").performTextInput("How full is it?"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() && hasTag("liveLine") }; return local.latestRun() }

    @Test fun writtenEndedAndInTheHistoryItIsTheSameCard() {
        val words = "It is **94%** full.\n\n### Old images\n\nThey take 61 GB:\n\n```\ndu -sh /var\n```\n\n| Folder | Size |\n|---|---:|\n| images | 61 GB |\n\nNothing uses them."
        open(local.newSession("Web server")); local.finalRowDelayMs = 900
        val run = ask(); run.delta(words); until { has("Nothing uses them.") }; idle()
        val written = cards().single(); val at = written.boundsInRoot
        run.finish(output = words); until { hasTag("copyAnswer") }; compose.waitForIdle()
        assertTrue("not in the history yet", h.graph.runs.trackers.value.isNotEmpty())
        val ended = cards().single(); assertEquals("not made anew", written.id, ended.id); assertEquals(at.size, ended.boundsInRoot.size); assertEquals(at.left, ended.boundsInRoot.left, 0f)
        idle(); val rested = cards().single().boundsInRoot
        until(15_000) { h.graph.runs.trackers.value.isEmpty() }; idle()
        assertEquals("in the history", rested, cards().single().boundsInRoot)
    }
    /** Said on the way, and the last thing it said when the task ends without a reply. */
    @Test fun theLastWordsWithoutAReplyKeepTheirCard() {
        open(local.newSession("Web server")); val run = ask()
        run.delta("Let me look at the disk first, and then at the logs of the last week."); run.toolStart("c1", "terminal", "df -h"); until { hasTag("commentary") }; idle()
        val said = cards().single().boundsInRoot
        run.finish("cancelled", output = "", usage = null, transcript = listOf(local.toolCallMsg("c1", "terminal", "{}", content = "Let me look at the disk first, and then at the logs of the last week.")))
        until(15_000) { hasTag("lastNote") }; idle(); val left = cards().single().boundsInRoot
        assertEquals(said.size, left.size); assertEquals(said.left, left.left, 0f)
    }
    @Test fun itStandsAsDrawnAndWhatIsBesideItWhereItWas() {
        val s = local.newSession("Web server"); with(local) { s.addMessage(msg("user", "Is it up?")); s.addMessage(msg("assistant", "Yes, since noon.")) }
        open(s); until { hasTag("copyAnswer") }; idle(); val card = rect("replyCard"); val words = rect("answer")
        assertEquals("14 dp from the edges", 28f to 780f - 28f, card.left to card.right); assertEquals("16 dp inside", 32f, words.left - card.left, 0.5f); assertEquals("16 dp inside", 32f, card.right - words.right, 0.5f)
        assertEquals("its first word 20 dp from the edge, as before", 40f - 24f, rect("copyAnswer").left, 0.5f)
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun aNarrowPhoneKeepsMoreRoomForTheWords() {
        val s = local.newSession("Web server"); with(local) { s.addMessage(msg("user", "Is it up?")); s.addMessage(msg("assistant", "Yes, since noon.")) }
        open(s); until { hasTag("copyAnswer") }; idle(); assertEquals(20f to 620f, rect("replyCard").let { it.left to it.right }); assertEquals(28f, rect("answer").left - rect("replyCard").left, 0.5f)
    }
    @Test fun nothingSaidIsNoCard() {
        val s = local.newSession("Web server"); with(local) { s.addMessage(msg("user", "go")); s.addMessage(toolCallMsg("c1", "terminal", "{}")); s.addMessage(toolResultMsg("c1", "terminal", "ok")); s.addMessage(msg("assistant", " \n ")) }
        open(s); until { hasTag("logHeader") }; idle(); assertEquals(0, cards().size)
        val run = ask(); run.delta("\n\n"); idle(); assertEquals("nor while only blank lines have come", 0, cards().size)
        run.delta("Done."); until { has("Done.") }; assertEquals(1, cards().size)
    }
    @Test fun aHelpersReportHasOnlyItsOwn() {
        val c = with(local) { newSession("Photo backup").also { it.addMessage(msg("user", "Copy the photos")) } }
        val f = FakeHelpers(local, c, listOf("Watch the copy"), at = 60.0); f.finishes(f.one, "The photos are copied: 4,212 files."); f.reports(); open(c); until { hasTag("helperResult") && has("4,212 files") }; idle()
        assertEquals(0, compose.onAllNodes(hasTestTag("replyCard") and hasAnyAncestor(hasTestTag("helperResult")), useUnmergedTree = true).fetchSemanticsNodes().size); assertTrue(hasTag("answer"))
    }

    // ---- its look ----

    private fun drawn(p: Palette): Pair<Color, Color> {
        compose.setContent { TalariaTheme(Look(Look.Mode.Dark, dark = p)) { Box(Modifier.background(T.bg).padding(20.dp)) { Reply("Yes.", 0, {}) } } }; compose.waitForIdle()
        val b = compose.onNodeWithTag("replyCard").captureToImage().toPixelMap(); return b[b.width / 2, 0] to b[b.width / 2, 8]
    }
    @Test fun onTrueBlackItIsOnlyAnOutline() { val (edge, inside) = drawn(Palettes.Obsidian); assertEquals(Color.Black, inside); assertEquals(Palettes.Obsidian.lineSoft, edge); assertNotEquals(edge, inside) }
    @Test fun elsewhereItIsALittleLighterThanThePage() { val (edge, inside) = drawn(Palettes.Lilac); assertEquals(Palettes.Lilac.surface, inside); assertEquals(Palettes.Lilac.lineSoft, edge) }
}
