package app.talaria.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.printToString
import app.talaria.fake.FakeHermes
import app.talaria.run.Timing
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** Waits in milliseconds instead of seconds; a test that needs others takes a copy. */
val QUICK = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(50, 50))

/**
 * The base of every screen test: a phone of 390 x 844 dp at night on Android 14, a fake agent or two, and what the tests ask
 * again and again. A class that needs another phone adds its own @Config with only what differs.
 * Agents and harnesses are closed by [TestApp.onTerminate]: a test needs no @After for them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
abstract class UiTest {
    @get:Rule open val compose: ComposeContentTestRule = mainThreadComposeRule()

    /** The agents, started when first used, and the app over them. */
    protected open val local by lazy { FakeHermes() }
    protected val cloud by lazy { FakeHermes() }
    protected lateinit var h: UiHarness
    protected val started get() = ::h.isInitialized
    protected open val timing = QUICK

    /** Everything on screen that matches, also what is merged into a row or a button. */
    protected fun nodes(m: SemanticsMatcher) = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes()
    protected fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
    protected fun hasTag(tag: String) = nodes(hasTestTag(tag)).isNotEmpty()
    /** Some text on screen holds [text]. */
    protected fun has(text: String) = nodes(hasText(text, substring = true)).isNotEmpty()
    protected fun texts() = compose.onAllNodes(isRoot(), useUnmergedTree = true).printToString(maxDepth = 60).lines().filter { "Text = " in it }.joinToString(" | ") { it.trim() }

    /** Waits (at most [ms]) until [cond] holds, letting the main thread run meanwhile; says what was on screen if it never did. */
    protected open fun until(ms: Long = 15_000, cond: () -> Boolean) = try {
        compose.waitUntil(ms) { ShadowLooper.idleMainLooper(20, TimeUnit.MILLISECONDS); cond() }
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("not in $ms ms; on screen: ${runCatching { texts() }.getOrNull()}", e)
    }

    protected fun waitFor(text: String) = until { has(text) }
    protected fun waitTag(tag: String) = until { hasTag(tag) }
    protected fun waitGone(tag: String) = until { !hasTag(tag) }

    /** Lets [ms] of animation pass. */
    protected fun idle(ms: Long = 800) { compose.waitForIdle(); compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }

    /** Draws docs/screenshots/[name].png (only under recordRoborazziDebug). */
    protected fun shot(name: String) = compose.onRoot().captureRoboImage("../docs/screenshots/$name.png")

    /** 1.9.5: a choice says whether it is the one chosen, and that it is one of a group (screen readers say "1 of 3"). */
    protected fun chosen(node: SemanticsNodeInteraction, yes: Boolean) {
        val n = node.fetchSemanticsNode()
        assertEquals("selected", yes, n.config.getOrElseNullable(SemanticsProperties.Selected) { null })
        assertTrue("in a group", generateSequence(n.parent) { it.parent }.any { SemanticsProperties.SelectableGroup in it.config })
    }

    /** Two taps that both arrive before the screen is drawn again. */
    protected fun twoTapsAtOnce(node: SemanticsNodeInteraction) {
        val tap = node.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread { tap(); tap() }; compose.waitForIdle()
    }

    /** Waits until what is tagged [tag] stops moving (a card growing into a reply moves what is in it): a tap while it moves can miss. */
    protected fun steady(tag: String) {
        var last: Rect? = null
        until { compose.onNode(hasTestTag(tag)).fetchSemanticsNode().boundsInRoot.let { b -> (b == last).also { last = b } } }
    }
}

/** #193: what the chat list's menu offers. In its own window Robolectric doesn't deliver a touch; what the touch would do is asked for directly. */
fun ComposeContentTestRule.fromListMenu(item: String) {
    waitUntil(10_000) { ShadowLooper.idleMainLooper(); onAllNodes(hasTestTag("listMenu")).fetchSemanticsNodes().isNotEmpty() }
    onNode(hasTestTag("listMenu")).performClick(); waitForIdle()
    onNode(hasTestTag("menu-$item"), useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick); waitForIdle()
}

/** #193: the search box, across the top line once its button is tapped. */
fun ComposeContentTestRule.openListSearch() { onNode(hasTestTag("openSearch")).performClick(); waitForIdle() }

/** 0.0.5 (READ-7): the one screen of Find and the outline, by the magnifying glass in the chat's top line. Its action is asked for: a sheet or a toast may just be going. */
fun ComposeContentTestRule.openFindScreen() {
    waitUntil(10_000) { ShadowLooper.idleMainLooper(); onAllNodes(hasTestTag("openFind") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    onNode(hasTestTag("openFind")).performSemanticsAction(SemanticsActions.OnClick)
    waitUntil(10_000) { ShadowLooper.idleMainLooper(); onAllNodes(hasTestTag("chatFind")).fetchSemanticsNodes().isNotEmpty() }; waitForIdle()
}
/** ... with [words] typed there: the list of what matches. */
fun ComposeContentTestRule.typeInFind(words: String) {
    openFindScreen(); onNode(hasTestTag("chatFind")).performTextReplacement(words)
    waitUntil(10_000) { ShadowLooper.idleMainLooper(); onAllNodes(hasTestTag("foundWords"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }; waitForIdle()
}
/** ... and the first match tapped: Find's bar is over the chat. */
fun ComposeContentTestRule.openFindBar(words: String) {
    typeInFind(words); onAllNodes(hasTestTag("foundMatch"))[0].performSemanticsAction(SemanticsActions.OnClick)
    waitUntil(10_000) { ShadowLooper.idleMainLooper(); onAllNodes(hasTestTag("findText")).fetchSemanticsNodes().isNotEmpty() }; waitForIdle()
}
/** 0.0.5: Saved answers is in the chat's menu only. */
fun ComposeContentTestRule.openSavedAnswers() {
    onNode(hasContentDescription("Chat options")).performSemanticsAction(SemanticsActions.OnClick)
    waitUntil(10_000) { ShadowLooper.idleMainLooper(); onAllNodes(hasText("Saved answers")).fetchSemanticsNodes().isNotEmpty() }; waitForIdle()
    onNode(hasText("Saved answers")).performSemanticsAction(SemanticsActions.OnClick); waitForIdle()
}

/** 1.12.3 (OUT-3): a job is a row of two lines; its buttons and the rest are under it after a tap. A paused or finished one is in the closed group. */
fun ComposeContentTestRule.openJob(id: String) {
    fun there(t: String) = onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes()
    fun reach(t: String) = there("jobList").isNotEmpty() && runCatching { onNode(hasTestTag("jobList")).performScrollToNode(hasTestTag(t)) }.isSuccess
    waitUntil(10_000) {
        ShadowLooper.idleMainLooper()
        reach("open-$id") || (reach("pausedGroup") && there("pausedGroup").single().config[SemanticsProperties.StateDescription] == "Collapsed" && run { onNode(hasTestTag("pausedGroup")).performClick(); waitForIdle(); reach("open-$id") })
    }
    if (there("details-$id").isEmpty()) onAllNodes(hasTestTag("open-$id"))[0].performClick()
    waitForIdle()
}
