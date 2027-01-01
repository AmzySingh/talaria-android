package app.talaria.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import app.talaria.links.Page
import app.talaria.links.Pages
import app.talaria.links.WebAddress
import app.talaria.markdown.InlineParser
import app.talaria.markdown.MarkdownView
import app.talaria.ui.common.AskItem
import app.talaria.ui.common.LocalAsk
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** 0.0.11: a long reply that comes in, and its end: only what changed is worked out again, and it looks as if it had come all at once. */
@Config(shadows = [NoMagnifier::class])
class ReplyComesInTest : UiTest() {
    private var text by mutableStateOf("")
    private var complete by mutableStateOf(false)
    private var anew by mutableStateOf(0)
    private var pages by mutableStateOf(Pages.None)
    private val menu = FakeTextMenu()
    private var asked: String? = null

    private fun view() = compose.setContent {
        CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides menu, LocalAsk provides { w: String -> asked = w }) {
            TalariaTheme { Column(Modifier.verticalScroll(rememberScrollState())) { key(anew) { MarkdownView(text, pages = pages, complete = complete) } } }
        }
    }
    private fun show(now: String, over: Boolean = false) { compose.runOnUiThread { text = now; complete = over }; idle(100) }

    /** The texts that [f] had read for their bold, links and the like. */
    private fun read(f: () -> Unit): List<String> {
        val l = java.util.Collections.synchronizedList(mutableListOf<String>())
        InlineParser.onRead = { l += it }
        try { f() } finally { InlineParser.onRead = null }
        return l.toList()
    }

    private val prose = "# The disk\n\n" + (1..20).joinToString("\n\n") { "Paragraph $it has **bold** words.\n\n- item $it\n- another" } + "\n\nThe last"

    @Test fun aWordMoreReadsTheLastParagraphOnly() {
        text = prose; view(); idle()
        assertEquals(listOf("The last one"), read { show("$prose one") }.distinct())
        val more = "$prose one.\n\nAnd"
        assertEquals(listOf("The last one.", "And"), read { show(more) }.distinct())
    }

    @Test fun asItEndsOnlyTheLastParagraphIsReadAgain() {
        text = "$prose one."; view(); idle()
        assertEquals(listOf("The last one."), read { show(text, over = true) }.distinct())
    }

    private fun table(rows: Int, end: String = "") = "Hosts:\n\n| Host | CPU | Note |\n|---|---|---|\n" + (1..rows).joinToString("") { "| host-$it | ${it * 7 % 50}% | ${if (it == 58) "a note that is a good deal longer" else "fine"} |\n" } + end

    @Test fun aRowMoreReadsThatRowOnly() {
        text = table(40); view(); idle()
        assertEquals(setOf("host-41", "37%", "fine"), read { show(table(41)) }.toSet())
        assertEquals("nor as it ends", emptySet<String>(), read { show(table(41), over = true) }.toSet())
    }

    /** Where every text stands. */
    private fun drawn(): List<Pair<String, Rect>> = nodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).map { n -> n.config[SemanticsProperties.Text].joinToString { it.text } to Rect(n.positionInRoot, androidx.compose.ui.geometry.Size(n.size.width.toFloat(), n.size.height.toFloat())) }

    @Test fun itLooksAsIfItHadComeAllAtOnce() {
        text = "Hosts"; view(); idle()
        val steps = listOf(table(0, "| ho"), table(1), table(2, "| host-3 | "), table(5), table(57), table(58), table(59), table(62), table(62, "| x | not a number | y |\n"),
            table(62, "\nAfter **it"), table(62, "\nAfter **it**.\n\n```bash\nls\n"), table(62, "\nAfter **it**.\n\n```bash\nls -la\ncat x\ndf\ndu\n```\n\n> quoted\n\n1. one\n1. two"), prose)
        for ((i, s) in steps.withIndex()) {
            show(s); val grown = drawn()
            compose.runOnUiThread { anew++ }; idle(100)
            assertEquals("step $i", drawn(), grown)
        }
        show(prose, over = true); val grown = drawn(); compose.runOnUiThread { anew++ }; idle(100); assertEquals(drawn(), grown)
    }

    /** The pages its steps returned are known only at its end: an address of one is a link from then on, and its column is as wide as that needs. */
    @Test fun itsPagesMakeLinksAsItEnds() {
        val t = "Read notes.internal/disk first.\n\nNothing here.\n\n| Where | CPU | Note |\n|---|---|---|\n| notes.internal/a/very/long/way/to/it | 3% | fine |\n| other | 4% | and/or |\n"
        text = t; view(); idle()
        assertTrue(drawn().any { "notes.internal/disk" in it.first })
        val again = read { compose.runOnUiThread { pages = Pages(listOf("disk", "a/very/long/way/to/it").map { Page(WebAddress.parse("https://notes.internal/$it")!!, null) }) }; show(t, over = true) }
        assertTrue("only what may hold an address: $again", again.all { '/' in it })
        val grown = drawn(); assertFalse(grown.any { "notes.internal/disk" in it.first })
        compose.runOnUiThread { anew++ }; idle(100)
        assertEquals(drawn(), grown)
    }

    /** What the reader chose in a paragraph that is over stays chosen while more comes in, and as the reply ends. */
    @Test fun wordsChosenInItStayChosen() {
        text = prose; view(); idle()
        compose.onNodeWithText("Paragraph 2 has", substring = true).performTouchInput { longClick() }; idle(); until { menu.shown != null }
        for (w in listOf(" one", " one.\n\nAnd", " one.\n\nAnd more.\n\n| a | b |\n|---|---|\n| 1 | 2 |\n")) show(prose + w)
        show("$prose one.\n\nAnd more.\n\n| a | b |\n|---|---|\n| 1 | 2 |\n", over = true)
        until { menu.shown != null }; compose.runOnUiThread { menu.choose(AskItem) }; idle()
        assertTrue("$asked", asked!!.isNotBlank() && asked!! in "Paragraph 2 has bold words.")
    }
}
