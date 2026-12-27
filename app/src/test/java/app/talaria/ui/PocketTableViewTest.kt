package app.talaria.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import app.talaria.fake.FakeHermes
import app.talaria.markdown.MarkdownView
import app.talaria.ui.theme.T
import app.talaria.ui.theme.TalariaTheme
import com.github.takahirom.roborazzi.captureRoboImage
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

/** #117 Pocket tables: a table wider than the screen can be explored full screen, its values exactly as written. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class PocketTableViewTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private val opened = mutableListOf<String>()
    @After fun tearDown() { local.close() }

    private val handler = object : UriHandler { override fun openUri(uri: String) { opened += uri } }
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    private fun settle() { compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun shot(name: String) = compose.onRoot().captureRoboImage("../docs/screenshots/$name.png")
    private fun view(md: String) = compose.setContent {
        CompositionLocalProvider(LocalUriHandler provides handler) {
            TalariaTheme { Column(Modifier.background(T.bg).verticalScroll(rememberScrollState()).padding(20.dp)) { MarkdownView(md) } }
        }
    }

    /** The table's rows as the explorer shows them, top to bottom, by their place in the table as written. */
    private fun order(): List<Int> = compose.onAllNodes(hasAnyAncestor(hasTestTag("tableExplorer")), useUnmergedTree = true).fetchSemanticsNodes()
        .mapNotNull { n -> n.config.getOrElseNullable(SemanticsProperties.TestTag) { null }?.takeIf { it.startsWith("ptRow-") }?.let { it.removePrefix("ptRow-").toInt() to n.boundsInRoot.top } }
        .sortedBy { it.second }.map { it.first }

    /** The texts shown inside the element tagged [tag], each exactly as it is drawn. */
    private fun textsIn(tag: String): List<String> = compose.onAllNodes(hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).fetchSemanticsNodes()
        .flatMap { n -> n.config.getOrElseNullable(SemanticsProperties.Text) { null }.orEmpty().map { it.text } }

    private val wide = """
        | Host | CPU | Memory used | Disk free | Uptime | Notes that go on for quite a while so this column is wide |
        |---|--:|---|---|---|---|
        | web-1 | 12% | 1.2 GB | 340 GB | 41d | fine |
        | db-1 | 97% | 30.5 GB | **8 GB** | 9d | swap in use, look at this one first please |
        | cache-1 | 5% | 1,024.50 MiB | ≈3 h | 2d | [runbook](https://evil.test/runbook) |
    """.trimIndent()

    /** Eight rows: from there on there is a filter (READ-15). */
    private val eight = wide + "\n" + (1..5).joinToString("\n") { "| mail-$it | 1% | 1 GB | 20 GB | 3d | fine |" }

    private fun explore(md: String = wide) { view(md); settle(); compose.onNodeWithTag("exploreTable").performClick(); settle() }

    /** The table is a window of its own over a reply whose words can be selected: a long press in it ended the app. */
    @Test fun aLongPressInARecordDoesNothing() {
        explore(); compose.onNodeWithTag("ptRow-1").performClick(); settle()
        compose.onNode(hasText("30.5 GB") and hasAnyAncestor(hasTestTag("record-1")), useUnmergedTree = true).performTouchInput { longClick() }; settle()
        assertTrue(hasTag("record-1"))
    }

    @Test fun aTableThatFitsOffersNoExplore() {
        view("| When | Price |\n|---|---|\n| 2023 | £95 |\n| Now | £249–310 |"); settle()
        assertTrue(has("£249–310"))
        assertFalse(hasTag("exploreTable"))
    }

    @Test fun aWideTableOffersExploreWhichOpensTheWholeTable() {
        view(wide); settle()
        assertTrue(hasTag("exploreTable"))
        assertFalse(hasTag("tableExplorer"))
        shot("1110-pocket-explore-offered")
        compose.onNodeWithTag("exploreTable").performClick(); settle()
        assertTrue(hasTag("tableExplorer"))
        val shown = textsIn("tableExplorer")
        // Every heading and value, exactly as written (the bold's marks are formatting, not words).
        listOf("Host", "CPU", "Memory used", "Disk free", "Uptime", "Notes that go on for quite a while so this column is wide",
            "web-1", "12%", "1.2 GB", "340 GB", "41d", "db-1", "97%", "30.5 GB", "8 GB", "swap in use, look at this one first please", "1,024.50 MiB", "≈3 h")
            .forEach { assertTrue("$it as written", it in shown) }
        assertTrue(has("3 rows"))
        assertEquals(listOf(0, 1, 2), order())
        shot("1110-pocket-table")
        compose.onNodeWithTag("exploreDone").performClick(); settle()
        assertFalse(hasTag("tableExplorer"))
        assertTrue(hasTag("exploreTable")) // the chat's table is as it was
    }

    /** Hebrew or Arabic with an English name in it is ordered as in the chat, in the table and in its record. */
    @Test fun aCellInHebrewRunsItsOwnWayAsInTheChat() {
        explore(wide.replace("| fine |", "| שלום web-1 |"))
        fun ways(tag: String) = compose.onAllNodes(hasText("שלום web-1") and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).fetchSemanticsNodes()
            .map { n -> mutableListOf<androidx.compose.ui.text.TextLayoutResult>().also { n.config[SemanticsActions.GetTextLayoutResult].action!!(it) }.single().getParagraphDirection(0) }
        val own = listOf(androidx.compose.ui.text.style.ResolvedTextDirection.Rtl)
        assertEquals(own, ways("tableExplorer"))
        compose.onNodeWithTag("ptRow-0").performClick(); settle()
        assertEquals(own, ways("record-0"))
    }

    @Test fun tappingAHeadingSortsUpThenDownThenBackAsWritten() {
        explore()
        compose.onNodeWithTag("sort-1").performClick(); settle() // CPU
        assertEquals(listOf(2, 0, 1), order())
        compose.onNodeWithTag("sort-1").performClick(); settle()
        assertEquals(listOf(1, 0, 2), order())
        compose.onNodeWithTag("sort-1").performClick(); settle()
        assertEquals(listOf(0, 1, 2), order())
        compose.onNodeWithTag("sort-0").performClick(); settle() // Host, by its words
        assertEquals(listOf(2, 1, 0), order())
        // Sorting moved rows only: every value is still there as written.
        assertTrue(listOf("12%", "97%", "5%", "1,024.50 MiB").all { it in textsIn("tableExplorer") })
    }

    @Test fun theFilterLeavesTheRowsThatHoldItsWords() {
        explore(eight)
        compose.onNodeWithTag("tableFilter").performTextInput("SWAP"); settle()
        assertEquals(listOf(1), order())
        assertTrue(has("1 of 8 rows"))
        compose.onNodeWithTag("tableFilter").performTextClearance(); settle()
        assertEquals((0..7).toList(), order())
        compose.onNodeWithTag("tableFilter").performTextInput("nothing like it"); settle()
        assertEquals(emptyList<Int>(), order())
        assertTrue(has("No rows hold"))
    }

    @Test fun aRowOpensAsARecordWithEveryLabelAndValueAsWritten() {
        explore()
        compose.onNodeWithTag("ptRow-1").performClick(); settle()
        assertTrue(hasTag("record-1"))
        assertTrue(has("2 of 3"))
        val shown = textsIn("record-1")
        listOf("Host", "db-1", "CPU", "97%", "Memory used", "30.5 GB", "Disk free", "8 GB", "Uptime", "9d",
            "Notes that go on for quite a while so this column is wide", "swap in use, look at this one first please")
            .forEach { assertTrue("$it as written", it in shown) }
        shot("1110-pocket-record")
        compose.onNodeWithTag("recordBack").performClick(); settle()
        assertFalse(hasTag("record-1"))
        assertTrue(hasTag("tableExplorer"))
    }

    @Test fun swipingMovesBetweenRecordsInTheOrderShown() {
        explore()
        compose.onNodeWithTag("sort-1").performClick(); settle() // CPU up: cache-1, web-1, db-1
        compose.onNodeWithTag("ptRow-2").performClick(); settle()
        assertTrue(has("1 of 3")); assertTrue("cache-1" in textsIn("record-2"))
        compose.onNodeWithTag("recordPager").performTouchInput { swipeLeft() }; settle()
        assertTrue(has("2 of 3")); assertTrue("web-1" in textsIn("record-0"))
        compose.onNodeWithTag("recordNext").performClick(); settle()
        assertTrue(has("3 of 3")); assertTrue("db-1" in textsIn("record-1"))
        compose.onNodeWithTag("recordPager").performTouchInput { swipeRight() }; settle()
        assertTrue(has("2 of 3"))
        compose.onNodeWithTag("recordPrev").performClick(); settle()
        assertTrue(has("1 of 3"))
    }

    @Test fun backFromARecordReturnsToWhereTheTableWas() {
        // Review r1: 300 rows; opened far down and scrolled sideways, then swiped on: back lands on the row last read, still sideways.
        val md = "| Host | CPU | Memory used | Disk free | Uptime | Notes that go on for quite a while so this column is wide |\n|---|--:|---|---|---|---|\n" +
            (0 until 300).joinToString("\n") { "| host-$it | $it% | 1.2 GB | 340 GB | 41d | far right $it |" }
        view(md); settle()
        compose.onNodeWithTag("exploreTable").performScrollTo().performClick(); settle()
        assertTrue(hasTag("tableExplorer"))
        compose.onNodeWithTag("ptRows").performScrollToKey(250); settle()
        compose.onNode(hasText("far right 250") and hasAnyAncestor(hasTestTag("tableExplorer")), useUnmergedTree = true).performScrollTo(); settle()
        compose.onNodeWithTag("ptRow-250").performClick(); settle()
        compose.onNodeWithTag("recordPager").performTouchInput { swipeLeft() }; settle()
        assertTrue(has("252 of 300"))
        compose.onNodeWithTag("recordBack").performClick(); settle()
        compose.onNodeWithTag("ptRow-251").assertIsDisplayed()
        compose.onNode(hasText("far right 251") and hasAnyAncestor(hasTestTag("tableExplorer")), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun aRecordsHeadingsAreHeadingsForAScreenReader() {
        explore()
        compose.onNodeWithTag("ptRow-0").performClick(); settle()
        val heads = compose.onAllNodes(hasAnyAncestor(hasTestTag("record-0")) and hasText("Memory used"), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue(heads.isNotEmpty() && heads.all { SemanticsProperties.Heading in it.config })
    }

    @Test fun aWideTableWithNoRowsDoesNotSayTheFilterFoundNothing() {
        view("| Host | CPU | Memory used | Disk free | Uptime | Notes that go on for quite a while so this column is wide |\n|---|---|---|---|---|---|"); settle()
        compose.onNodeWithTag("exploreTable").performClick(); settle()
        assertTrue(hasTag("tableExplorer"))
        assertFalse(has("No rows hold"))
    }

    @Test fun aCellIsNeverAnActionInTheTable() {
        explore()
        // A link in a row is shown, but in the table a tap anywhere on the row opens its record, never the site.
        val links = compose.onAllNodes(hasAnyAncestor(hasTestTag("tableExplorer")), useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { n -> n.config.getOrElseNullable(SemanticsProperties.Text) { null }.orEmpty() }
            .flatMap { it.getLinkAnnotations(0, it.length) }
        assertTrue(has("evil.test"))
        assertEquals(emptyList<Any>(), links)
        compose.onNode(hasText("evil.test", substring = true) and hasAnyAncestor(hasTestTag("tableExplorer")), useUnmergedTree = true).performScrollTo().performClick(); settle()
        assertTrue(hasTag("record-2"))
        assertTrue(opened.isEmpty())
    }

    @Test fun exploringInAChatSendsNothingAndLeavesTheBoxAlone() {
        val s = with(local) { newSession("Servers").also { s -> s.addMessage(msg("user", "How are the servers?")); s.addMessage(msg("assistant", eight)) } }
        val h = UiHarness("Local" to local)
        compose.setContent { CompositionLocalProvider(LocalUriHandler provides handler) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { has("Servers") }; compose.onNodeWithText("Servers").performClick(); until { hasTag("answer") }; settle()
        until { hasTag("exploreTable") }
        val before = local.requests.size
        compose.onNodeWithTag("exploreTable").performClick(); settle()
        compose.onNodeWithTag("sort-1").performClick(); settle()
        compose.onNodeWithTag("tableFilter").performTextInput("db"); settle()
        compose.onNodeWithTag("ptRow-1").performClick(); settle()
        compose.onNodeWithTag("recordBack").performClick(); settle()
        compose.onNodeWithTag("exploreDone").performClick(); settle()
        assertTrue(local.requests.drop(before).none { it.method == "POST" })
        assertTrue(local.runs.isEmpty())
        val box = compose.onNodeWithTag("composer").fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.EditableText) { null }?.text.orEmpty()
        assertEquals("", box)
        assertTrue(s.messages.size == 2)
    }

    // ---- second review: the explorer covers the chat ----

    private lateinit var h: UiHarness
    private fun openServers(undo: Boolean = false): FakeHermes.Session {
        val s = with(local) { newSession("Servers").also { s -> s.addMessage(msg("user", "How are the servers?")); s.addMessage(msg("assistant", eight)) } }
        h = UiHarness("Local" to local, timing = app.talaria.run.Timing(undoMs = 1500))
        if (undo) { h.write { updateAgent("agent-0") { it.copy(undoSend = true) } }; until { h.graph.agents.value.single().undoSend } }
        compose.setContent { CompositionLocalProvider(LocalUriHandler provides handler) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { has("Servers") }; compose.onNodeWithText("Servers").performClick(); until { hasTag("answer") }; settle()
        until { hasTag("exploreTable") }
        return s
    }
    private fun passes(ms: Long) { val end = System.currentTimeMillis() + ms; compose.waitUntil(ms + 5000) { org.robolectric.shadows.ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); System.currentTimeMillis() >= end } }

    /** A send waiting (Undo send) then Explore: the table hides Undo, so the message is taken back into the box, not sent unseen. */
    @Test fun aSendWaitingIsTakenBackWhenTheTableIsExplored() {
        val s = openServers(undo = true)
        compose.onNodeWithTag("composer").performTextInput("restart nginx"); compose.waitForIdle()
        compose.onNodeWithTag("send").performClick(); compose.waitForIdle()
        assertTrue("Undo is offered", hasTag("undoSend"))
        compose.onNodeWithTag("exploreTable").performClick(); compose.waitForIdle()
        until { hasTag("tableExplorer") }
        passes(4500) // well past the wait, and the send it would have started
        assertTrue("never sent", local.runs.isEmpty()); assertEquals(2, s.messages.size)
        assertTrue("the table stays open", hasTag("tableExplorer"))
        assertEquals("restart nginx", h.graph.drafts[app.talaria.data.chatKey("agent-0", s.id)].text)
    }

    /** An approval under the table: closing the table puts its buttons under the finger, so for a moment only Deny works. */
    @Test fun anApprovalWaitsAMomentAfterTheTableCloses() {
        openServers()
        compose.onNodeWithTag("composer").performTextInput("Deploy it"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }; settle()
        local.runs.values.last().approval("a1", "sudo systemctl restart nginx", "Restart the web server.", timeoutS = 300)
        until { hasTag("approvalCard") }; settle()
        compose.onNodeWithTag("exploreTable").performScrollTo().performClick(); settle()
        until { hasTag("tableExplorer") }; settle()
        fun press(tag: String) { val n = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode(); compose.runOnUiThread { n.config[SemanticsActions.OnClick].action!!(); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() } }
        fun frames(n: Int) = repeat(n) { compose.mainClock.advanceTimeByFrame(); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
        compose.mainClock.autoAdvance = false
        press("exploreDone"); frames(3) // the table goes; the card is under the finger
        assertFalse(hasTag("tableExplorer")); press("choice-once"); frames(3)
        compose.mainClock.autoAdvance = true; passes(600)
        assertTrue("a tap that came with the table closing is not an answer", local.answers.isEmpty())
        settle(); compose.onNodeWithTag("choice-once").performClick(); until { local.answers.isNotEmpty() }
        assertEquals("once", local.answers.single().third)
    }
}
