package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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
import org.robolectric.shadows.ShadowLooper

/** #117: press New chat and slide up to choose the agent; an ordinary tap is as before. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class PullToChooseTest {
    @get:Rule val compose = createComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()
    private lateinit var h: UiHarness
    /** What the app asked the phone's haptics for (Compose's own haptics, which follow the phone's setting). */
    private val ticks = mutableListOf<HapticFeedbackType>()
    private val haptics = object : HapticFeedback { override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { ticks += hapticFeedbackType } }
    @After fun tearDown() { local.close(); cloud.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun until(ms: Long = 10_000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(500); compose.waitForIdle() }
    private fun center(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center
    private fun touch(block: androidx.compose.ui.test.TouchInjectionScope.() -> Unit) { compose.onRoot().performTouchInput(block); idle() }

    private fun start(vararg agents: Pair<String, FakeHermes> = arrayOf("Homelab" to local, "GPU" to cloud)) {
        h = UiHarness(*agents)
        compose.setContent { CompositionLocalProvider(LocalHapticFeedback provides haptics) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { hasTag("newChat") && h.graph.health.status.value.size == agents.size }; idle()
    }
    /** Press New chat and slide a little way up (past the point where it counts as a slide). */
    private fun pressAndSlideUp() { val b = center("newChat"); touch { down(b); moveTo(b - Offset(0f, 100f)) } }
    private fun stillOnTheList() = hasTag("newChat") && !hasTag("composer")

    @Test fun aTapOpensANewChatExactlyAsBefore() {
        start()
        compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; idle()
        compose.onNodeWithTag("choose-agent-0").assertIsSelected() // the agent used last, as before
        assertTrue(ticks.isEmpty())
        assertFalse(hasTag("pullChoices"))
    }

    @Test fun aWobblyTapIsStillATap() {
        start()
        val b = center("newChat")
        touch { down(b); moveTo(b - Offset(0f, 4f)); up() }
        until { hasTag("composer") }
        assertFalse("never opened the choices", hasTag("pullChoices"))
        assertTrue(ticks.isEmpty())
    }

    @Test fun slidingUpShowsTheAgentsWithATickForEachAndLettingGoOpensThatOne() {
        start()
        pressAndSlideUp()
        assertTrue("the agents above the thumb", hasTag("pullChoices") && hasTag("pull-agent-0") && hasTag("pull-agent-1"))
        assertTrue("each with its mark", hasTag("pull-agent-0") && compose.onAllNodes(androidx.compose.ui.test.hasAnyAncestor(hasTestTag("pull-agent-1")) and hasTestTag("mark-Triangle"), useUnmergedTree = true).fetchSemanticsNodes().size == 1)
        assertTrue("above the button", center("pull-agent-0").y < center("newChat").y && center("pull-agent-1").y < center("newChat").y)
        assertTrue("no tick before one is passed over", ticks.isEmpty())
        val homelab = center("pull-agent-0"); val gpu = center("pull-agent-1")
        touch { moveTo(homelab) }; assertEquals(1, ticks.size)
        touch { moveTo(homelab + Offset(6f, 2f)) }; assertEquals("still the same one: no second tick", 1, ticks.size)
        touch { moveTo(gpu) }; assertEquals(2, ticks.size)
        assertTrue("a light tick", ticks.all { it == HapticFeedbackType.SegmentTick })
        touch { up() }
        until { hasTag("composer") }; idle()
        compose.onNodeWithTag("choose-agent-1").assertIsSelected() // GPU, not the agent used last
        assertFalse(hasTag("pullChoices"))
        assertTrue("nothing was sent", local.runs.isEmpty() && cloud.runs.isEmpty())
    }

    @Test fun slidingBackDownOrLettingGoElsewhereCancels() {
        start()
        val button = center("newChat")
        pressAndSlideUp(); touch { moveTo(center("pull-agent-1")) }
        touch { moveTo(button) }; touch { up() }
        assertTrue("back down onto the button: nothing opens, not even as a tap", stillOnTheList())
        assertFalse(hasTag("pullChoices"))
        pressAndSlideUp(); touch { moveTo(center("pull-agent-1")) }
        touch { moveTo(Offset(10f, 200f)) }; touch { up() }
        assertTrue("let go elsewhere: nothing opens", stillOnTheList())
        assertFalse(hasTag("pullChoices"))
        assertEquals("a tick only for each agent passed over", 2, ticks.size)
        // Slid up only a little, still on the button: the choices open, and letting go there is no tap either.
        val edge = compose.onNodeWithTag("newChat", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val low = Offset(edge.center.x, edge.bottom - 10f)
        touch { down(low); moveTo(low - Offset(0f, 50f)) }
        assertTrue("open, finger still on the button", hasTag("pullChoices") && edge.contains(low - Offset(0f, 50f)))
        touch { up() }
        assertTrue("letting go on the button opens nothing", stillOnTheList())
        // And the ordinary tap still works after.
        compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }
    }

    /** Review r1: one quick slide straight onto an agent, then letting go without moving again, opens that agent. */
    @Test fun oneQuickSlideStraightOntoAnAgentOpensIt() {
        start()
        val b = center("newChat")
        pressAndSlideUp(); val gpu = center("pull-agent-1"); touch { moveTo(b) }; touch { up() } // where GPU's row will be
        assertTrue(stillOnTheList())
        touch { down(b); moveTo(gpu) } // one step: the choices aren't laid out yet when it crosses the slop
        touch { up() }
        until { hasTag("composer") }; idle()
        compose.onNodeWithTag("choose-agent-1").assertIsSelected()
        assertTrue("nothing was sent", local.runs.isEmpty() && cloud.runs.isEmpty())
    }

    /** Review r1: the phone taking the touch away (a call, the screen going off) is not letting go: nothing opens. */
    @Test fun aTouchTheSystemCancelsOpensNothing() {
        start()
        pressAndSlideUp(); touch { moveTo(center("pull-agent-1")) }
        assertTrue(hasTag("pullChoices"))
        touch { cancel() }
        assertTrue("cancelled over GPU: nothing opens", stillOnTheList())
        assertFalse(hasTag("pullChoices"))
        assertTrue("nothing was sent", local.runs.isEmpty() && cloud.runs.isEmpty())
        compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") } // and the tap still works after
    }

    @Test fun withOneAgentThereIsNothingToChoose() {
        start("Homelab" to local)
        pressAndSlideUp()
        assertFalse(hasTag("pullChoices"))
        touch { up() }
        assertTrue(ticks.isEmpty())
        // The tap is the way in, for a screen reader too.
        compose.onNodeWithTag("newChat").fetchSemanticsNode().config.let { assertTrue(SemanticsActions.OnClick in it) }
        compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }
    }
}
