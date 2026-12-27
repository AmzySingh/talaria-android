package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import app.talaria.data.AgentConfig
import app.talaria.fake.FakeHermes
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

/** The top of a chat: its name first, then who answers and with which model. What the second line makes of the model: [ChatUsabilityTest]. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h844dp-night-xhdpi", application = TestApp::class)
class TopLineTest {
    @get:Rule val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    @After fun tearDown() { local.close() }

    private fun has(t: String) = compose.onAllNodes(hasText(t, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun until(ms: Long = 10_000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
    private fun box(tag: String): Rect = node(tag).fetchSemanticsNode().boundsInRoot
    private fun icon(label: String): Rect = compose.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot
    private fun laid(tag: String): TextLayoutResult = mutableListOf<TextLayoutResult>().also { node(tag).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(it) }.single()
    private fun words(tag: String) = laid(tag).layoutInput.text.text
    private fun heard() = compose.onNodeWithTag("picker").fetchSemanticsNode().config[SemanticsProperties.Text].map { it.text }
    private fun marks() = compose.onNodeWithTag("picker", useUnmergedTree = true).fetchSemanticsNode().let { all(it) }.filter { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("mark-") == true }
    private fun all(n: androidx.compose.ui.semantics.SemanticsNode): List<androidx.compose.ui.semantics.SemanticsNode> = listOf(n) + n.children.flatMap(::all)

    private fun open(title: String?, agent: String = "Kitchen", model: String = "anthropic/claude-sonnet-5-5", level: String? = "high", scale: Float = 1f, turns: Int = 1) {
        val s = local.newSession(title); s.model = model
        repeat(turns) { i -> with(local) { s.addMessage(msg("user", "Question $i")); s.addMessage(msg("assistant", "Answer $i")) } }
        h = UiHarness(agent to local); val set: (AgentConfig) -> AgentConfig = { it.copy(lastEffort = level) }
        h.write { updateAgent("agent-0", set) }; until { h.graph.agents.value.singleOrNull()?.lastEffort == level }
        val nav = Navigator(Screen.List)
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) { TalariaTheme { TalariaRoot(h.graph, nav = nav) } } }
        until { hasTag("row-${s.id}") }; idle(); compose.onNodeWithTag("row-${s.id}").performClick()
        until { hasTag("composer") && has("Answer ${turns - 1}") && heard().none { "This chat" in it } }; idle()
    }
    /** All of the bar is on screen, nothing over anything else, and no line cut through. */
    private fun whole(named: Boolean = true) {
        val bar = box("picker"); val back = icon("Back to chats"); val saved = icon("Find in this chat"); val dots = icon("Chat options")
        assertTrue("$back $bar $saved $dots", back.left >= 0 && back.right <= bar.left && bar.right <= saved.left && saved.right <= dots.left && dots.right <= compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot.right)
        assertTrue("at least 48 dp: $bar", bar.height >= 96 && bar.width >= 96)
        assertEquals("the name is shown", named, hasTag("chatTitle"))
        for (t in listOfNotNull("chatTitle".takeIf { named }, "pickerModel")) { val b = box(t); val l = laid(t); assertTrue("$t $b in $bar", b.top >= bar.top && b.bottom <= bar.bottom && b.left >= bar.left && b.right <= bar.right); assertTrue("$t ${l.size} in $b", b.height >= l.multiParagraph.height - 1); assertEquals(1, l.lineCount) }
        if (named) assertTrue("the lines don't touch", box("chatTitle").bottom <= box("pickerModel").top + 1)
        assertTrue("the conversation is below", box("conversation").top >= bar.bottom)
        marks().single().let { assertEquals("the mark is whole", if (named) 16f else 18f, it.boundsInRoot.width, 1f) }
    }

    @Test fun theNameComesFirstThenTheAgentTheModelAndTheLevel() {
        open("Restart the web server")
        assertEquals("Restart the web server", words("chatTitle")); laid("chatTitle").layoutInput.style.let { assertEquals(FontWeight.Medium, it.fontWeight); assertEquals(15.5f, it.fontSize.value) }; assertEquals(12f, laid("pickerModel").layoutInput.style.fontSize.value)
        whole(); assertTrue(words("pickerModel") == "sonnet-5-5 · High")
        assertEquals("one left edge", box("chatTitle").left, marks().single().boundsInRoot.left, 1f)
        assertTrue("right after the arrow", box("chatTitle").left - icon("Back to chats").right <= 16)
        assertTrue("larger than the line under it", laid("chatTitle").layoutInput.style.fontSize.value > laid("pickerModel").layoutInput.style.fontSize.value)
    }

    @Test fun aScreenReaderHearsTheNameAsAHeadingThenTheRestAndWhatATapDoes() {
        open("Restart the web server")
        val n = compose.onNodeWithTag("picker").fetchSemanticsNode().config
        assertEquals(listOf("Restart the web server", "Kitchen"), heard().take(2)); assertTrue("${heard()}", "claude-sonnet-5-5, High thinking" in heard())
        assertTrue(SemanticsProperties.Heading in n); assertEquals(Role.Button, n[SemanticsProperties.Role]); assertEquals("Change agent or model", n[SemanticsActions.OnClick].label)
    }

    @Test fun aTapOnTheNameOpensThePicker() {
        open("Restart the web server"); node("chatTitle").performTouchInput { click() }; until { hasTag("pickerDone") }
    }
    @Test fun aTapOnTheSecondLineOpensThePicker() {
        open("Restart the web server"); node("pickerModel").performTouchInput { click() }; until { hasTag("pickerDone") }
    }

    /** Also with room to spare: "claude-" is in the picker, and read out. */
    @Test fun claudeIsLeftOutHoweverMuchRoomThereIs() {
        open("Fleet security review", agent = "Desk"); assertEquals("sonnet-5-5 · High", words("pickerModel")); assertTrue("${heard()}", "claude-sonnet-5-5, High thinking" in heard())
    }
    /** A narrow phone: the level is in the picker, and still read out. */
    @Test @Config(qualifiers = "w320dp-h740dp-night-xhdpi") fun withoutRoomTheLevelGoesFirst() {
        open("Fleet security review"); whole()
        assertEquals("sonnet-5-5", words("pickerModel")); assertFalse(compose.onAllNodes(hasText("Kitchen"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        assertTrue("${heard()}", heard().any { "High thinking" in it })
    }
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi") fun thenTheModelLosesItsMiddleAndTheAgentStaysWhole() {
        open("Move the photo backup to the new network drive", agent = "Raspberry", model = "google/gemini-3.5-pro-preview"); whole()
        assertTrue("ends in dots", laid("chatTitle").isLineEllipsized(0))
        words("pickerModel").let { assertTrue(it, it.startsWith("gemi") && it.endsWith("view") && '…' in it) }; assertTrue("gemini-3.5-pro-preview, High thinking" in heard())
        assertFalse("the agent's name is whole", agentCut("Raspberry"))
    }
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi") fun atLastTheAgentsNameEndsInDotsAndTheMarkStays() {
        val long = "The agent in the cupboard under the stairs"; open("Fleet security review", agent = long, model = "google/gemini-3.5-pro-preview"); whole()
        assertTrue(agentCut(long)); words("pickerModel").let { assertTrue(it, it.length >= 7 && it.endsWith("w")) }
    }
    private fun agentCut(name: String) = mutableListOf<TextLayoutResult>().also { l -> all(node("picker").fetchSemanticsNode()).single { n -> n.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == name }.config[SemanticsActions.GetTextLayoutResult].action!!(l) }.single().isLineEllipsized(0)

    @Test @Config(qualifiers = "w320dp-h1000dp-night-xhdpi") fun atTwiceTheTextSizeTheBarGrows() {
        open("Move the photo backup to the new network drive", scale = 2f); whole(); assertTrue("${box("picker")}", box("picker").height > 140); underEachOther()
    }
    private fun underEachOther() {
        assertTrue("both can be read: ${words("pickerModel")}", words("pickerModel").length >= 7 && !agentCut("Kitchen"))
        val agent = compose.onAllNodes(hasText("Kitchen"), useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot
        assertTrue("the model under the agent", agent.bottom <= box("pickerModel").top + 1); marks().single().boundsInRoot.center.y.let { assertTrue("the mark beside the agent", it > agent.top && it < agent.bottom) }
    }
    @Test @Config(qualifiers = "w740dp-h360dp-land-night-xhdpi") fun sidewaysAtTwiceTheTextSizeTheChatKeepsItsRoom() {
        open("Move the photo backup to the new network drive", scale = 2f); hiddenButHeard("Move the photo backup to the new network drive")
        assertTrue("the bar: ${box("picker").height / 2} dp of 360", box("picker").height / 2 <= 60); assertTrue("the chat: ${box("conversation").height / 2} dp", box("conversation").height / 2 >= 120)
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun onAScreenTooShortForItsTextOnlyTheNameIsNotShown() {
        open("Fleet security review", scale = 2f); hiddenButHeard("Fleet security review"); underEachOther(); assertTrue("${box("picker").height / 2} dp", box("picker").height / 2 <= 90)
        node("pickerModel").performTouchInput { click() }; until { hasTag("pickerDone") }
    }
    private fun hiddenButHeard(name: String) { whole(named = false); assertEquals(listOf(name, "Kitchen"), heard().take(2)); assertTrue(SemanticsProperties.Heading in compose.onNodeWithTag("picker").fetchSemanticsNode().config) }

    /** Nothing is made up for it: the second line alone, still a finger high. Named, the name is there at once and the conversation stays where it was. */
    @Test fun aNameThatComesLaterIsThereAtOnceAndNothingJumps() = named(1f)
    /** Here the bar does grow by the name's line: what is read stays put all the same. */
    @Test fun atLargeTextNothingJumpsEither() = named(1.5f)
    private fun named(scale: Float) {
        open(null, turns = 30, scale = scale); assertFalse(hasTag("chatTitle")); assertFalse(SemanticsProperties.Heading in compose.onNodeWithTag("picker").fetchSemanticsNode().config)
        assertTrue(box("picker").height >= 96); val bar = box("picker")
        fun newest() = compose.onNode(hasText("Answer 29"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val end = newest(); typed("House"); assertEquals("at the end of the chat", end, newest()); val first = box("picker").height
        if (scale > 1f) assertTrue("the bar grew", first > bar.height + 20) else assertEquals("the bar is as high as before", bar, box("picker"))
        compose.onNodeWithTag("conversation").performTouchInput { swipeDown(startY = height * 0.3f, endY = height * 0.7f) }; idle()
        val shown = (0 until 30).map { "Answer $it" }.first { a -> compose.onAllNodes(hasText(a), useUnmergedTree = true).fetchSemanticsNodes().any { it.boundsInRoot.top > bar.bottom + 100 && it.boundsInRoot.height > 0 } }
        fun at() = compose.onAllNodes(hasText(shown), useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot.top
        val before = at()
        for (name in listOf("Moving house", "Moving house, second try")) {
            typed(name); assertEquals("further up", before, at(), 1f); assertEquals(first, box("picker").height)
        }
        assertTrue("nothing was sent to the agent", local.runs.isEmpty())
    }
    private fun typed(name: String) { compose.onNodeWithTag("composer").performTextInput("/title $name"); compose.onNodeWithTag("send").performClick(); until { hasTag("chatTitle") && words("chatTitle") == name }; idle() }

    @Test fun namesOfEveryKindStayOnOneLine() {
        open("Two\nlines  and\ta tab"); assertEquals("Two lines and a tab", words("chatTitle")); whole()
    }
    @Test fun aNameWrittenFromTheRightStartsAfterTheArrowToo() {
        open("نقل النسخ الاحتياطية"); whole(); assertFalse(laid("chatTitle").isLineEllipsized(0)); assertTrue(box("chatTitle").left - icon("Back to chats").right <= 16)
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun aLongOneWithPicturesInItEndsInDots() {
        open("🏠📦 Moving house 👩‍👩‍👧‍👦 and everything that has to be packed before the van comes 🚚"); whole(); assertTrue(laid("chatTitle").isLineEllipsized(0))
    }

    @Test @Config(qualifiers = "w840dp-h900dp-night-xhdpi") fun besideTheListItKeepsToItsOwnSide() {
        val s = local.newSession("Move the photo backup to the new network drive and then check it"); with(local) { s.addMessage(msg("user", "hi")); s.addMessage(msg("assistant", "Done.")) }
        h = UiHarness("Kitchen" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("row-${s.id}") }; idle(); compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("chatTitle") && has("Done.") }; idle()
        assertTrue(hasTag("listPane")); whole(); assertTrue(box("listPane").right <= box("picker").left)
    }
}
