package app.talaria.ui

import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import app.talaria.fake.FakeHermes
import app.talaria.history.ReplyQuote
import app.talaria.markdown.MarkdownView
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import app.talaria.ui.chat.WorkLog
import app.talaria.ui.common.AskItem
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

/** A reply as it is read, searched, selected and copied on the screen. How its text is read is ReplyReadingTest's. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class, shadows = [NoMagnifier::class])
class ReadingUiTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val local = FakeHermes()
    private val menu = FakeTextMenu()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close() }

    override fun until(ms: Long, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun settle(ms: Long = 500) { compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
    private fun tag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private val clip get() = h.graph.context.getSystemService(android.content.ClipboardManager::class.java)

    private fun open(reply: String, shown: String) {
        with(local) { newSession("Web server").also { it.addMessage(msg("user", "Why is it down?")); it.addMessage(msg("assistant", reply)) } }
        h = UiHarness("Local" to local)
        compose.setContent { CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides menu) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { has("Web server") }; compose.onNodeWithText("Web server").performClick(); until { has(shown) }; settle()
    }
    private fun select(words: String) { compose.onNodeWithText(words, substring = true).performTouchInput { longClick(Offset(12f, 20f)) }; settle(); until { menu.shown != null } }
    private fun choose(key: Any) { until { menu.shown != null }; compose.runOnUiThread { menu.choose(key) }; settle() }
    private fun find(words: String) {
        compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Find in chat") }
        compose.onNodeWithText("Find in chat").performClick(); until { tag("findText") }
        compose.onNodeWithTag("findText").performTextInput(words); until { tag("findWords") }; settle()
    }
    private fun found() = compose.onNodeWithTag("findWords", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }

    /** FMT-3: a Makefile's tab is part of it. It is drawn as four spaces. */
    @Test fun copyCodeKeepsItsTabs() {
        open("Save this:\n\n```make\nall:\n\tgo build\n```", "all:")
        compose.onNodeWithContentDescription("Copy code").performClick(); settle()
        assertEquals("all:\n\tgo build", clip.primaryClip!!.getItemAt(0).text.toString())
        compose.onNode(hasTestTag("codeText") and hasText("all:\n    go build"), useUnmergedTree = true).assertExists()
    }

    /** CHAT-2: words chosen in a paragraph that is done stay chosen as the next ones come. */
    @Test fun aSelectionSurvivesTheNextWords() {
        open("Fine.", "Fine.")
        compose.onNodeWithTag("composer").performTextInput("and now?"); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() }
        val run = local.latestRun()
        run.delta("Look at [the manual](https://example.com/x) first.\n\nThen"); until { has("Then") }; settle()
        select("Look at")
        run.delta(" restart it"); until { has("Then restart it") }; settle()
        assertTrue("still selected, its menu still open", menu.shown != null)
    }

    /** CHAT-9: the bullets aren't words, nor are spaces drawn around code. */
    @Test fun copyingAListLeavesItsMarksOut() {
        open("Do this:\n\n- run `df -h` now\n- restart nginx", "restart nginx")
        select("restart nginx"); choose(TextContextMenuKeys.SelectAllKey); choose(TextContextMenuKeys.CopyKey)
        assertEquals("Do this:\nrun df -h now\nrestart nginx", clip.primaryClip!!.getItemAt(0).text.toString())
        select("restart nginx"); choose(TextContextMenuKeys.SelectAllKey); choose(AskItem)
        val quote = ReplyQuote.split(h.graph.drafts[app.talaria.data.chatKey("agent-0", local.sessions.keys.single())].text).first!!
        assertTrue(quote, "run df -h now" in quote && "restart nginx" in quote && "•" !in quote)
    }

    /** Review r1: selected code keeps the spaces it starts with. */
    @Test fun pinnedCodeKeepsItsIndentation() {
        open("Set this:\n\n```yaml\n  replicas: 3\n  image: x\n```\n\nSee [the docs](https://example.com/x) then.", "replicas: 3")
        select("Set this"); choose(TextContextMenuKeys.SelectAllKey); choose(app.talaria.ui.chat.PinItem)
        until { has("Add details") }; settle() // 1.12.1: saved at once
        val pinned = kotlinx.coroutines.runBlocking { h.graph.pins.cards("agent-0") }.single().text
        assertTrue(pinned, "Set this:\n  replicas: 3\n  image: x\n" in pinned)
        assertFalse("a site's label still has plain spaces: $pinned", '\u00A0' in pinned)
    }

    /** CHAT-4: Find looks for the words as they are shown, and marks them. */
    @Test fun findSeesTheWordsAsShown() {
        open("Restart **nginx** with `systemctl` first. See [the manual](https://example.com/hidden-page).", "Restart nginx")
        find("restart nginx with systemctl first")
        until { found() == "1 of 1 in all 2 messages." }
        until {
            compose.onAllNodes(hasText("Restart nginx", substring = true), useUnmergedTree = true).fetchSemanticsNodes().any { n ->
                n.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.spanStyles.any { it.item.background != Color.Unspecified && t.text.substring(it.start, it.end) == "Restart nginx with systemctl first" } } == true
            }
        }
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.onNodeWithTag("findText").performTextInput("hidden-page"); settle()
        until { found() == "No match in all 2 messages." } // only in a link's address: nothing on the screen says it
    }

    /** UX-9: the whole reply, without a long press. */
    @Test fun moreAsksAboutTheWholeReply() {
        open("The logs grew.\n\nRestart nginx.", "Restart nginx")
        compose.onNodeWithTag("answerMore").performClick(); until { has("More reply actions") }; settle()
        compose.onNodeWithText("Ask about this reply").performClick(); settle()
        until { !tag("askReply") }
        val box = h.graph.drafts[app.talaria.data.chatKey("agent-0", local.sessions.keys.single())].text
        assertTrue(box, box.startsWith("[Replying to your previous message: \""))
        assertTrue(box, "The logs grew." in box && "Restart nginx." in box)
        assertTrue("nothing is sent", local.runs.isEmpty())
    }

    /** UX-9: with Find open there is no box to put it in. */
    @Test fun moreDoesntAskWhileFinding() {
        open("The logs grew.", "The logs grew")
        find("logs")
        compose.onNodeWithTag("answerMore").performClick(); until { has("More reply actions") }; settle()
        assertTrue(has("Share answer")); assertFalse(has("Ask about this reply"))
    }

    /** FMT-11: "[2]" in the reply can be matched with its page. */
    @Test fun theSourcesSheetSaysWhichNumberEachPageIs() {
        open("It grew [1]. Then it stopped [2].\n\nSources:\n[1] One thing — https://one.com/a\n[2] Another — https://two.com/b", "It grew [1]")
        compose.onNodeWithTag("sources").performClick(); until { tag("sourceList") }; settle()
        assertTrue("[1]", has("[1] One thing")); assertTrue("[2]", has("[2] Another"))
    }

    /** FMT-6: a cell of two lines is as wide as the longer one. */
    @Test fun aCellsSecondLineCountsForItsWidth() {
        compose.setContent { TalariaTheme { MarkdownView("| Disk | Use |\n|---|---|\n| a<br>the backup volume | 9 |") } }
        settle()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText("a\nthe backup volume"), useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(2, layouts.single().lineCount)
    }

    /** UX-10: a step says how it went in words, how long it took, and whether its output shows. */
    @Test fun stepsAreReadOutInWords() {
        val open = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()
        fun step(id: String, status: StepStatus, dur: Double? = null, out: String = "") = LogItem.Tool(id, "read_file", "$id.kt", status, dur, out)
        val items = listOf(step("a", StepStatus.Ok, 0.4, "fun main() {}"), step("b", StepStatus.Fail), step("c", StepStatus.Running), step("d", StepStatus.Waiting),
            LogItem.Thought("t1", "Let me see", 3), LogItem.Thought("t2", "Hm"))
        compose.setContent { TalariaTheme { WorkLog(items, false, "Worked", null, null, true, {}, { open[it] == true }, { open[it] = open[it] != true }) } }
        settle()
        for (words in listOf("Read b.kt, failed", "Reading c.kt, running", "Reading d.kt, waiting for you", "Thought for 3s", "Thought")) compose.onNodeWithContentDescription(words).assertExists()
        val a = hasContentDescription("Read a.kt, done, 0.4s")
        fun state() = compose.onNode(a).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)
        assertEquals("Collapsed", state())
        compose.onNode(a).performClick(); settle()
        assertEquals("Expanded", state())
        assertEquals("nothing to open", null, compose.onNodeWithContentDescription("Read b.kt, failed").fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
    }
}
