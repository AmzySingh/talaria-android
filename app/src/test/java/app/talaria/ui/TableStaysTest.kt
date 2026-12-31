package app.talaria.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.shadows.ShadowDialog

/** A table read full screen while its reply comes in: it stays, with the reader's place in it, as the reply ends and the saved one takes its place. */
class TableStaysTest : UiTest() {

    private fun settle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun table(name: String, rows: IntRange) = "| Host | CPU | Memory used | Disk free | Uptime | Notes that go on for quite a while so this column is wide |\n|---|--:|---|---|---|---|\n" +
        rows.joinToString("\n") { "| $name-$it | ${it * 7 % 50}% | 1.2 GB | 340 GB | 41d | fine |" }
    /** The rows on the screen, from the top. */
    private fun rows() = compose.onAllNodes(hasAnyAncestor(hasTestTag("tableExplorer")), useUnmergedTree = true).fetchSemanticsNodes()
        .mapNotNull { n -> n.config.getOrNull(SemanticsProperties.TestTag)?.takeIf { it.startsWith("ptRow-") }?.let { it to n.boundsInRoot } }.sortedBy { it.second.top }.map { it.first to it.second.top }
    private fun left(text: String) = compose.onAllNodes(androidx.compose.ui.test.hasText(text) and hasAnyAncestor(hasTestTag("tableExplorer")), useUnmergedTree = true).fetchSemanticsNodes().first().positionInRoot.x
    private fun inTable(text: String) = compose.onAllNodes(androidx.compose.ui.test.hasText(text, substring = true) and hasAnyAncestor(hasTestTag("tableExplorer")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** A reply that has come in as far as [text], still being written. */
    private fun arriving(text: String, before: String = "Hi there."): FakeHermes.Run {
        with(local) { newSession("Servers").also { s -> s.addMessage(msg("user", "Hello")); s.addMessage(msg("assistant", before)) } }
        h = UiHarness("Local" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Servers") }; compose.onNodeWithText("Servers").performClick(); until { hasTag("answer") }; settle()
        compose.onNodeWithTag("composer").performTextInput("How are they?"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        return local.runs.values.last().also { it.delta(text) }
    }
    private fun explore(n: Int = 0, of: Int = 1) {
        val all = compose.onAllNodes(hasTestTag("exploreTable")); until { all.fetchSemanticsNodes().size == of }; settle()
        all[n].performSemanticsAction(SemanticsActions.OnClick); until { hasTag("tableExplorer") }; settle()
    }
    private fun saved() { until(20_000) { h.graph.runs.trackers.value.isEmpty() }; settle() }

    @Test fun itStaysWithTheReadersPlaceInIt() {
        val text = "Here they are.\n\n${table("web", 1..60)}\n\nAll fine."
        // Opened while it is short, and most of it comes in under the reader's eyes.
        val soFar = text.substringBefore("| web-10 "); val run = arriving(soFar); explore(); run.delta(text.removePrefix(soFar)); until { has("60 rows") }; settle()
        compose.onNodeWithTag("sort-1").performClick(); compose.onNodeWithTag("tableFilter").performTextInput("web"); settle()
        compose.onNodeWithTag("ptRows").performScrollToIndex(30); compose.onNodeWithTag("ptRows").performTouchInput { swipeLeft() }; settle()
        val rows = rows(); val side = left("1.2 GB"); val window = ShadowDialog.getLatestDialog()
        assertFalse("not at its start", rows.any { it.first == "ptRow-49" })
        run.finish(output = text); saved()
        assertTrue("still open", hasTag("tableExplorer")); assertEquals(rows, rows()); assertEquals(side, left("1.2 GB"), 1f)
        assertEquals("web", compose.onNodeWithTag("tableFilter").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
        assertSame("the same window: nothing blinks", window, ShadowDialog.getLatestDialog()); assertTrue(window.isShowing)
        compose.onNodeWithTag("exploreDone").performClick(); settle(); assertFalse("and closes when asked", hasTag("tableExplorer"))
        explore(); assertNotEquals("from its start again", rows.first().first, rows().first().first)
    }

    /** The finger is on Explore in the moment the reply ends: the button isn't made again under it, and the tap counts. */
    @Test fun aTapAsTheReplyEndsOpensIt() {
        val text = "Here they are.\n\n${table("web", 1..9)}\n\nAll fine."
        val run = arriving(text); until { hasTag("exploreTable") }; settle()
        compose.onNodeWithTag("exploreTable").performScrollTo(); settle()
        compose.onNodeWithTag("exploreTable").performTouchInput { down(center) }
        run.finish(output = text); saved()
        compose.onNodeWithTag("exploreTable").performTouchInput { up() }; settle()
        assertTrue(hasTag("tableExplorer")); assertTrue(has("9 rows"))
    }

    @Test fun aRowBeingReadStays() {
        val text = table("web", 1..9); val run = arriving(text); explore()
        compose.onNodeWithTag("ptRow-3").performClick(); settle(); compose.onNodeWithTag("recordNext").performClick(); settle(); assertTrue(has("5 of 9"))
        run.finish(output = text); saved()
        assertTrue(hasTag("record-4")); assertTrue(has("5 of 9"))
        compose.onNodeWithTag("recordBack").performClick(); settle(); assertTrue(hasTag("tableExplorer"))
    }

    /** The end came with the last of its rows: it is the same table. */
    @Test fun theRestOfItComesAsTheReplyEnds() {
        val whole = table("web", 1..12); val run = arriving(whole.substringBefore("| web-9 ") + "| web-9 | 1"); explore(); assertTrue(has("9 rows"))
        run.finish(output = whole); saved()
        until { !hasTag("tableExplorer") || has("12 rows") } // its last rows are read off the main thread
        assertTrue("still open", hasTag("tableExplorer")); assertTrue(has("12 rows"))
    }

    /** The same, with the ended reply on screen for a while before the saved one is there. */
    @Test fun theRestOfItComesAfterTheReplyEnded() {
        val whole = table("web", 1..12); val run = arriving(whole.substringBefore("| web-9 ") + "| web-9 | 1"); explore()
        local.finalRowDelayMs = 1_500; run.finish(output = whole); until { has("12 rows") || !hasTag("tableExplorer") }; saved()
        assertTrue("still open", hasTag("tableExplorer")); assertTrue(has("12 rows"))
    }

    @Test fun theSecondOfTwoStaysTheSecond() {
        val text = table("web", 1..3) + "\n\nAnd the others:\n\n> " + table("mail", 1..4).replace("\n", "\n> ")
        val run = arriving(text); explore(1, of = 2); assertTrue(inTable("mail-1"))
        run.finish(output = text); saved()
        assertTrue(inTable("mail-1")); assertFalse(inTable("web-1"))
    }

    /** The saved reply has another table in its place: that one was never opened. */
    @Test fun anotherTableInItsPlaceIsNotShown() {
        val run = arriving(table("web", 1..9)); explore()
        run.finish(output = table("mail", 1..9)); saved()
        assertTrue(hasTag("exploreTable")); assertFalse(hasTag("tableExplorer"))
        explore(); assertTrue(inTable("mail-1"))
    }

    /** What came in was whole, but the agent's history says otherwise. */
    @Test fun norOneThatOnlyTheHistoryHas() {
        val text = table("web", 1..9); val run = arriving(text); explore()
        run.finish(output = text, transcript = listOf(local.msg("assistant", table("web", 1..8) + "\n| web-9 | 99% | 1.2 GB | 340 GB | 41d | down |"))); saved()
        assertFalse(hasTag("tableExplorer")); assertTrue(hasTag("exploreTable"))
    }

    @Test fun withNoTableLeftItCloses() {
        val run = arriving(table("web", 1..9)); explore()
        run.finish(output = "I couldn't reach them."); saved()
        assertTrue(has("I couldn't reach them.")); assertFalse(hasTag("tableExplorer"))
    }

    /** An older reply's table is read while another reply with a table of its own ends. */
    @Test fun anOlderTableStaysToo() {
        val run = arriving("Looking.", before = table("old", 1..9)); explore(); assertTrue(inTable("old-1"))
        run.delta("\n\n" + table("web", 1..9)); run.finish(output = "Looking.\n\n" + table("web", 1..9)); saved()
        assertTrue(inTable("old-1")); assertFalse(inTable("web-1"))
    }
}
