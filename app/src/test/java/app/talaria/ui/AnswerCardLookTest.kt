package app.talaria.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.talaria.history.AnswerCard
import app.talaria.ui.chat.CardState
import app.talaria.ui.chat.CardView
import app.talaria.ui.chat.Reply
import app.talaria.ui.theme.Look
import app.talaria.ui.theme.T
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** An answer card's look: all of its words, at every size, and targets of 48 dp. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h1600dp-night-mdpi", application = TestApp::class)
class AnswerCardLookTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private val long = "Remove the old images and keep the newest three of each one" // 59 characters
    private val card = AnswerCard("Disk on ci-1", listOf("Used" to "94% of 200 GB", "The last clean-up of old images on it" to "12 October, and before that nothing for as long as the logs go back"), listOf(long, "Leave it"))
    private fun shown(state: CardState, scale: Float, look: Look = Look()) {
        RuntimeEnvironment.setFontScale(scale)
        compose.setContent { TalariaTheme(look) { Column(Modifier.fillMaxWidth().background(T.bg).verticalScroll(rememberScrollState()).padding(10.dp)) { Reply("The disk is 94% full.", 0, {}) { CardView(card, state, { 3_400 }, {}, {}) } } } }
        compose.waitForIdle()
    }
    private fun rect(m: androidx.compose.ui.test.SemanticsMatcher) = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot
    private fun whole() {
        for (n in compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("text") { androidx.compose.ui.semantics.SemanticsProperties.Text in it.config }, useUnmergedTree = true).fetchSemanticsNodes()) {
            val l = mutableListOf<TextLayoutResult>(); n.config.getOrElseNullable(SemanticsActions.GetTextLayoutResult) { null }?.action?.invoke(l)
            l.forEach { assertTrue("cut: ${it.layoutInput.text}", !it.didOverflowHeight && !(it.didOverflowWidth && it.size.width >= it.layoutInput.constraints.maxWidth) && !it.isLineEllipsized(it.lineCount - 1))}
        }
        val c = rect(hasTestTag("replyCard")); for (t in listOf("cardButton0", "cardButton1", "cardRest0", "cardRest1", "cardGoing", "cardUndo")) compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().forEach {
            val b = it.boundsInRoot; assertTrue("$t is ${b.width} x ${b.height}", b.height >= 48f && b.width >= 48f && b.left >= c.left && b.right <= c.right) }
    }

    @Test fun ordinaryTextHasTheValueBesideItsName() { shown(CardState(live = true), 1f); whole(); assertTrue(rect(hasText("94% of 200 GB")).left > rect(hasText("Used")).left + 50) }
    @Test fun from150PercentTheNameStandsOverIt() { shown(CardState(live = true), 1.5f); whole(); val v = rect(hasText("94% of 200 GB")); val n = rect(hasText("Used")); assertEquals(n.left, v.left, 0.5f); assertTrue(v.top >= n.bottom) }
    @Test fun at200PercentNothingIsCut() { shown(CardState(live = true), 2f); whole() }
    @Test fun norWhileItWaits() { shown(CardState(waits = long), 2f); whole() }
    @Test fun norWhileItWaitsAtTheOrdinarySize() { shown(CardState(waits = long), 1f); whole(); assertTrue(has("Leave it") || compose.onAllNodes(hasTestTag("cardButton1")).fetchSemanticsNodes().isNotEmpty())}
    /** At rest, then live, then with one on its way: the same height, unless that one's own words need another line for "Undo". */
    private fun height(state: CardState) {
        fun there(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        compose.runOnIdle { now.value = state }
        until { listOf(there("cardRest0"), there("cardButton0"), there("cardGoing")) == listOf(state.rests, !state.rests, state.waits != null) } // it is drawn
        compose.waitForIdle(); whole(); heights += rect(hasTestTag("answerCard")).height
    }
    private val now = androidx.compose.runtime.mutableStateOf(CardState(rests = true)); private val heights = mutableListOf<Float>()
    private fun sameHeight(scale: Float) {
        RuntimeEnvironment.setFontScale(scale)
        compose.setContent { TalariaTheme(Look()) { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(10.dp)) { Reply("The disk is 94% full.", 0, {}) { CardView(card, now.value, { 3_400 }, {}, {}) } } } }
        height(CardState(rests = true)); height(CardState(live = true)); assertEquals(heights[0], heights[1], 0.01f)
        if (scale == 1f) { height(CardState(waits = "Leave it")); assertEquals(heights[0], heights[2], 0.01f) }
    }
    @Test fun atRestItIsAsLargeAsLive() = sameHeight(1f)
    @Test fun alsoInLargeText() = sameHeight(1.5f)
    @Test fun andInTheLargest() = sameHeight(2f)

    // ---- what the layout moves under a finger ----

    private val above = androidx.compose.runtime.mutableStateOf(0); private val below = androidx.compose.runtime.mutableStateOf(0)
    private val screen = androidx.compose.runtime.mutableStateOf(1200); private val atTop = androidx.compose.runtime.mutableStateOf(false)
    private val names = androidx.compose.runtime.mutableStateOf(listOf("One", "Two", "Three", "Four")); private val said = mutableListOf<String>()
    /** Four buttons, 56 dp from one to the next, at the end of a chat (or at its top) with something above and under them. */
    private fun four(state: CardState) {
        now.value = state; compose.setContent { TalariaTheme(Look()) { Box(Modifier.fillMaxWidth().height(1500.dp).testTag("all")) { Box(Modifier.fillMaxWidth().height(screen.value.dp), contentAlignment = if (atTop.value) Alignment.TopStart else Alignment.BottomStart) { Column {
            Spacer(Modifier.height(above.value.dp)); CardView(AnswerCard(null, listOf("Used" to "94%"), names.value), now.value, { 3_400 }, { said += it }, { said += "undone" }); Spacer(Modifier.height(below.value.dp))
        } } } } }
        stands()
    }
    /** The phone's clock goes on, by as much as [ms] and no more. */
    private fun stands(ms: Long = 700) { compose.waitForIdle(); org.robolectric.shadows.ShadowLooper.idleMainLooper(ms, java.util.concurrent.TimeUnit.MILLISECONDS); compose.waitForIdle() }
    private fun finger(what: androidx.compose.ui.test.TouchInjectionScope.() -> Unit) { compose.onNode(hasTestTag("all")).performTouchInput(what); compose.waitForIdle() }
    private fun under(at: androidx.compose.ui.geometry.Offset) = names.value.indices.single { rect(hasTestTag("cardButton$it")).contains(at) }
    /** Every way it can be moved by one button's height: room under it, the keyboard, a row above it. */
    private val moves = listOf<Pair<String, () -> Unit>>("room under it grows" to { below.value += 56 }, "the keyboard comes" to { screen.value -= 56 }, "a row comes above it" to { above.value += 56 })
    private fun move(why: String, how: () -> Unit) { atTop.value = why.startsWith("a row"); stands(); val was = rect(hasTestTag("answerCard")).top; compose.runOnIdle(how); until { rect(hasTestTag("answerCard")).top != was } }

    @Test fun aButtonTheLayoutMovesTakesNoTapMeantForAnother() {
        four(CardState(live = true))
        for ((why, how) in moves) {
            atTop.value = why.startsWith("a row"); stands(); val at = rect(hasTestTag("cardButton1")).center
            move(why, how); val other = under(at); assertTrue("$why: another one is there", other != 1)
            finger { down(at); advanceEventTime(40); up() }; assertEquals("$why: it was meant for Two", emptyList<String>(), said)
            stands(); finger { down(at); advanceEventTime(40); up() }; assertEquals("$why, a moment later", listOf(names.value[other]), said); said.clear(); stands()
            val then = rect(hasTestTag("cardButton1")).center; finger { down(then) }; move(why, how); finger { advanceEventTime(40); up() }
            assertEquals("$why, the finger down already", emptyList<String>(), said - "Two"); said.clear()
        }
    }
    /** The same place and size, but other words: a tap in the first moment was for the ones before. */
    @Test fun otherWordsInItsPlaceTakeNoTapEither() {
        four(CardState(live = true)); val at = rect(hasTestTag("cardButton1")).center; compose.runOnIdle { names.value = listOf("Five", "Six", "Seven", "Eight") }; until { compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Send: Six")).fetchSemanticsNodes().isNotEmpty() }
        finger { down(at); advanceEventTime(40); up() }; assertEquals(emptyList<String>(), said); stands(); finger { down(at); advanceEventTime(40); up() }; assertEquals(listOf("Six"), said)
    }
    @Test fun butUndoWorksAtOnceWhateverMovedIt() {
        four(CardState(waits = "Two"))
        for ((why, how) in moves) { move(why, how); val at = rect(hasTestTag("cardUndo")).center; finger { down(at) }; assertTrue(why, "undone" in said); finger { up() }; said.clear() }
    }

    /** A reply that is a card and nothing else: no empty strip above a line. */
    @Test fun aCardAloneHasNoLine() {
        compose.setContent { TalariaTheme(Look()) { Reply("", 0, {}) { CardView(card, CardState(live = true), { 0 }, {}, {}) } } }; compose.waitForIdle()
        val c = rect(hasTestTag("replyCard")); assertTrue(rect(hasTestTag("answerCard")).top - c.top <= 14.5f)
    }
    @Test fun anOldCardHasNothingToTap() {
        shown(CardState(chosen = long), 1f); whole(); assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasClickAction() and androidx.compose.ui.test.hasAnyAncestor(hasTestTag("answerCard"))).fetchSemanticsNodes().size)
        val n = compose.onNode(hasTestTag("cardChosen")).fetchSemanticsNode(); assertEquals("You chose this", n.config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription])
    }
}
