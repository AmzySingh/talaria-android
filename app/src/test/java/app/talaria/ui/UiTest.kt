package app.talaria.ui

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import org.robolectric.shadows.ShadowLooper

/** What screen tests ask again and again, said once. A test's own [compose] rule is the one these look at. */
abstract class UiTest {
    abstract val compose: ComposeContentTestRule

    /** Some text on screen holds [text]. */
    protected open fun has(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    /** Waits (at most [ms]) until [cond] holds, letting the main thread run meanwhile. */
    protected open fun until(ms: Long = 10_000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(); cond() }

    /** 1.9.5: a choice says whether it is the one chosen, and that it is one of a group (screen readers say "1 of 3"). */
    protected fun chosen(node: androidx.compose.ui.test.SemanticsNodeInteraction, yes: Boolean) {
        val n = node.fetchSemanticsNode()
        org.junit.Assert.assertEquals("selected", yes, n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Selected) { null })
        org.junit.Assert.assertTrue("in a group", generateSequence(n.parent) { it.parent }.any { androidx.compose.ui.semantics.SemanticsProperties.SelectableGroup in it.config })
    }

    /** Two taps that both arrive before the screen is drawn again. */
    protected fun twoTapsAtOnce(node: androidx.compose.ui.test.SemanticsNodeInteraction) {
        val tap = node.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action!!
        compose.runOnUiThread { tap(); tap() }; compose.waitForIdle()
    }

    /** Waits until what is tagged [tag] stops moving (a card growing into a reply moves what is in it): a tap while it moves can miss. */
    protected fun steady(tag: String) {
        var last: androidx.compose.ui.geometry.Rect? = null
        until { compose.onNode(hasTestTag(tag)).fetchSemanticsNode().boundsInRoot.let { b -> (b == last).also { last = b } } }
    }
}

/** #193: what the chat list's menu offers. In its own window Robolectric doesn't deliver a touch; what the touch would do is asked for directly. */
fun ComposeContentTestRule.fromListMenu(item: String) {
    waitUntil(10_000) { ShadowLooper.idleMainLooper(); onAllNodes(hasTestTag("listMenu")).fetchSemanticsNodes().isNotEmpty() }
    onNode(hasTestTag("listMenu")).performClick(); waitForIdle()
    onNode(hasTestTag("menu-$item"), useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); waitForIdle()
}

/** #193: the search box, across the top line once its button is tapped. */
fun ComposeContentTestRule.openListSearch() { onNode(hasTestTag("openSearch")).performClick(); waitForIdle() }

/** 0.0.5 (READ-7): the one screen of Find and the outline, by the magnifying glass in the chat's top line. Its action is asked for: a sheet or a toast may just be going. */
fun ComposeContentTestRule.openFindScreen() {
    waitUntil(10_000) { ShadowLooper.idleMainLooper(); onAllNodes(hasTestTag("openFind") and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    onNode(hasTestTag("openFind")).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
    waitUntil(10_000) { ShadowLooper.idleMainLooper(); onAllNodes(hasTestTag("chatFind")).fetchSemanticsNodes().isNotEmpty() }; waitForIdle()
}
/** ... with [words] typed there: the list of what matches. */
fun ComposeContentTestRule.typeInFind(words: String) {
    openFindScreen(); onNode(hasTestTag("chatFind")).performTextReplacement(words)
    waitUntil(10_000) { ShadowLooper.idleMainLooper(); onAllNodes(hasTestTag("foundWords"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }; waitForIdle()
}
/** ... and the first match tapped: Find's bar is over the chat. */
fun ComposeContentTestRule.openFindBar(words: String) {
    typeInFind(words); onAllNodes(hasTestTag("foundMatch"))[0].performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
    waitUntil(10_000) { ShadowLooper.idleMainLooper(); onAllNodes(hasTestTag("findText")).fetchSemanticsNodes().isNotEmpty() }; waitForIdle()
}
/** 0.0.5: Saved answers is in the chat's menu only. */
fun ComposeContentTestRule.openSavedAnswers() {
    onNode(androidx.compose.ui.test.hasContentDescription("Chat options")).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
    waitUntil(10_000) { ShadowLooper.idleMainLooper(); onAllNodes(hasText("Saved answers")).fetchSemanticsNodes().isNotEmpty() }; waitForIdle()
    onNode(hasText("Saved answers")).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); waitForIdle()
}

/** 1.12.3 (OUT-3): a job is a row of two lines; its buttons and the rest are under it after a tap. A paused or finished one is in the closed group. */
fun ComposeContentTestRule.openJob(id: String) {
    fun there(t: String) = onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes()
    fun reach(t: String) = there("jobList").isNotEmpty() && runCatching { onNode(hasTestTag("jobList")).performScrollToNode(hasTestTag(t)) }.isSuccess
    waitUntil(10_000) {
        ShadowLooper.idleMainLooper()
        reach("open-$id") || (reach("pausedGroup") && there("pausedGroup").single().config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription] == "Collapsed" && run { onNode(hasTestTag("pausedGroup")).performClick(); waitForIdle(); reach("open-$id") })
    }
    if (there("details-$id").isEmpty()) onAllNodes(hasTestTag("open-$id"))[0].performClick()
    waitForIdle()
}
