package app.talaria.ui

import app.talaria.run.send
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.talaria.fake.FakeHermes
import app.talaria.links.SampleReply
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** 1.2: how replies look, where their links go, and the sources sheet. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ReplyFormatTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    private val opened = mutableListOf<String>()
    private var openFails = false
    @After fun tearDown() { local.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    private fun settle() { compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun shot(name: String) = compose.onRoot().captureRoboImage("../docs/screenshots/$name.png")
    private val handler = object : UriHandler { override fun openUri(uri: String) { if (openFails) throw IllegalArgumentException("no browser"); opened += uri } }

    private lateinit var h: UiHarness
    private fun chat(reply: String, steps: Boolean = true): FakeHermes.Session {
        val s = with(local) {
            newSession("Prices").also { s ->
                s.addMessage(msg("user", "How has the price of a 2TB SSD changed, and why?"))
                if (steps) {
                    s.addMessage(toolCallMsg("c1", "web_search", "{\"query\":\"2TB SSD price history\"}"))
                    s.addMessage(toolResultMsg("c1", "web_search", SampleReply.wrapped("web_search", SampleReply.searchJson)))
                    s.addMessage(toolCallMsg("c2", "web_extract", "{\"urls\":[\"${SampleReply.U4}\"]}"))
                    s.addMessage(toolResultMsg("c2", "web_extract", SampleReply.wrapped("web_extract", SampleReply.extractJson)))
                }
                s.addMessage(msg("assistant", reply))
            }
        }
        h = UiHarness("Cloud" to local)
        compose.setContent { CompositionLocalProvider(LocalUriHandler provides handler) { TalariaTheme { TalariaRoot(h.graph) } } }
        open()
        return s
    }
    private fun open() { until { has("Prices") }; compose.onNodeWithText("Prices").performClick(); until { hasTag("answer") }; settle() }

    @Test fun theSampleRepliesSourcesBecomeAButtonAndASheet() {
        chat(SampleReply.REPLY)
        until { hasTag("sources") }
        assertFalse(has("hardwaredesk.com/ssd")); assertFalse(has("Sources:"))
        shot("24-reply-sources")
        compose.onNodeWithContentDescription("5 sources").performClick()
        settle()
        assertTrue(has("SSD Price Breaks 5X Barrier In Austria") && has("chipnotes.co.uk"))
        assertTrue(has("Also mentioned without a link: TechForum, Reddit"))
        assertFalse(has("Uncited page nobody mentions"))
        shot("25-sources-sheet")
        compose.onNodeWithTag("source-0").performClick()
        assertEquals(listOf(SampleReply.U1), opened) // what the step returned
    }

    @Test fun copyAndShareKeepTheWholeOriginal() {
        chat(SampleReply.REPLY)
        compose.onNodeWithContentDescription("Copy answer").performClick()
        val clip = h.context.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
        assertEquals(SampleReply.REPLY, clip)
        compose.onNodeWithTag("answerMore").performClick(); settle()
        compose.onNodeWithContentDescription("Share answer").performClick()
        @Suppress("DEPRECATION") val sent = Shadows.shadowOf(h.context).nextStartedActivity.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
        assertEquals(SampleReply.REPLY, sent.getStringExtra(android.content.Intent.EXTRA_TEXT))
    }

    @Test fun offlineFromThePhonesCopyTheTitlesAreStillThere() {
        val s = chat(SampleReply.REPLY)
        // Long step results are shortened on the phone; their pages must survive that.
        with(local) { s.messages[2] = kotlinx.serialization.json.JsonObject(s.messages[2] + ("content" to kotlinx.serialization.json.JsonPrimitive(SampleReply.wrapped("web_search", SampleReply.searchJson + " ".repeat(5000))))) }
        compose.onNodeWithContentDescription("Back to chats").performClick(); open()
        until { h.graph.cache.messages("agent-0", s.id).orEmpty().any { it.talaria_cut != null && it.talaria_pages?.size == 4 } }
        compose.onNodeWithContentDescription("Back to chats").performClick()
        local.messagesFail = true
        open()
        compose.onNodeWithContentDescription("5 sources").performClick(); settle()
        assertTrue(has("SSD Price Breaks 5X Barrier In Austria"))
    }

    @Test fun whileStreamingNothingCollapsesAndThenItDoes() {
        val s = local.newSession("Prices")
        h = UiHarness("Cloud" to local)
        compose.setContent { CompositionLocalProvider(LocalUriHandler provides handler) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { has("Prices") }; compose.onNodeWithText("Prices").performClick(); until { hasTag("composer") }
        h.graph.runs.send(h.graph.agents.value.single(), s.id, "prices?", app.talaria.run.ModelChoice(null, null, null))
        until { local.runs.isNotEmpty() }
        val run = local.runs.values.single()
        run.delta(SampleReply.REPLY)
        until { has("Sources: HardwareDesk") }
        assertFalse(hasTag("sources"))
        run.finish(output = SampleReply.REPLY, transcript = with(local) { listOf(toolCallMsg("c1", "web_search", "{}"), toolResultMsg("c1", "web_search", SampleReply.wrapped("web_search", SampleReply.searchJson)), msg("assistant", SampleReply.REPLY)) })
        until(12000) { hasTag("sources") }
        assertFalse(has("Sources: HardwareDesk"))
    }

    private fun tapFirstLink(n: androidx.compose.ui.test.SemanticsNodeInteraction) {
        val text = n.fetchSemanticsNode().config[SemanticsProperties.Text].first()
        val link = text.getLinkAnnotations(0, text.length).first().item as androidx.compose.ui.text.LinkAnnotation.Clickable
        compose.runOnUiThread { link.linkInteractionListener!!.onClick(link) }
    }

    private fun view(md: String, fontScale: Float = 1f, pages: app.talaria.links.Pages = app.talaria.links.Pages.None) = compose.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalUriHandler provides handler, LocalDensity provides Density(d.density, fontScale)) {
            TalariaTheme { Column(Modifier.background(T.bg).verticalScroll(rememberScrollState()).padding(20.dp)) { MarkdownView(md, pages = pages) } }
        }
    }

    private val rich = """
        > A 2TB drive has gone from about **£95** to **£249–310** in three years.

        ## Price over time

        | When | 2TB drive |
        |---|---|
        | 2023, the cheap era | £95 |
        | Mid-2025 | £110–120 |
        | Late 2025 | £180–210 |
        | **Now, UK** | **£249–310** |

        ## What's happening now

        Austria's index is at **512% of its July 2025 level** [HardwareDesk](${SampleReply.U2}), and makers have cut output [the full analysis](${SampleReply.U4}).

        - The low point was mid-2025, when a long sentence like this one has to wrap onto a second line.
          - A nested point that is also long enough to wrap onto a second line of its own.
        - Relief isn't expected before 2027.

        1. First step
        2. Second step

        ### Check it yourself

        ```bash
        curl -s https://whereismyssd.com/api | jq '.uk["2tb"].lowest_price, .uk["2tb"].updated_at'
        ```

        ---

        Plain text to finish, with `inline code` and a bare site: whereismyssd.com/uk/ssd-2tb-price-history.
    """.trimIndent()

    @Test fun everythingTogether() { view(rich, pages = SampleReply.pages); settle(); shot("26-reply-formatting") }

    @Test fun largeTextStillFits() { view(rich, fontScale = 1.8f, pages = SampleReply.pages); settle(); shot("27-reply-large-text") }

    @Test fun aWideTableScrollsAndNumbersLineUp() {
        view("| Host | CPU | Memory used | Disk free | Uptime | Notes that go on for quite a while so this column is wide |\n|---|--:|---|---|---|---|\n| web-1 | 12% | 1.2 GB | 340 GB | 41d | fine |\n| db-1 | 97% | 30.5 GB | 8 GB | 9d | swap in use, look at this one first please |")
        settle(); shot("28-wide-table")
        assertTrue(has("swap in use, look at this one first please"))
    }

    @Test fun aLinkOpensItsTrueSiteAndSaysSo() {
        view("Pay at [paypal.com](https://evil.test/login) now")
        assertTrue(has("evil.test"))
        compose.onNodeWithText("evil.test", substring = true).let(::tapFirstLink)
        assertEquals(listOf("https://evil.test/login"), opened)
    }

    @Test fun aPhoneWithoutABrowserDoesNotCrash() {
        openFails = true
        view("See https://one.com/a ok")
        compose.onNodeWithText("one.com", substring = true).let(::tapFirstLink)
        settle()
    }

    @Test fun headingsAreHeadingsForAScreenReader() {
        view("## Price over time\n\nText")
        val node = compose.onNodeWithText("Price over time").fetchSemanticsNode()
        assertTrue(SemanticsProperties.Heading in node.config)
    }

    @Test fun nothingIsFetched() {
        chat(SampleReply.REPLY)
        compose.onNodeWithTag("sources").performClick(); settle()
        assertTrue(local.requests.all { it.path.startsWith("/api/") || it.path.startsWith("/v1/") || it.path == "/health" })
        assertTrue(opened.isEmpty())
        assertTrue(compose.onAllNodes(hasContentDescription("5 sources")).fetchSemanticsNodes().isNotEmpty())
    }
}
