package app.talaria.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import app.talaria.fake.FakeHermes
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.T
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

/** 0.0.2 (EYES-10): an icon without words, held, says its name, and letting go doesn't press it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class IconNamesTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }
    private var presses by mutableIntStateOf(0)
    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun icon() = compose.setContent { TalariaTheme { IconTap({ presses++ }, "Choose the model") { StrokeIcon(Ico.back, T.text, 20.dp()) } } }
    private fun Int.dp() = androidx.compose.ui.unit.Dp(toFloat())
    private fun node() = compose.onNodeWithContentDescription("Choose the model")

    @Test fun heldItSaysItsNameAndIsNotPressed() {
        icon(); node().performTouchInput { down(center) }; compose.mainClock.advanceTimeBy(700); compose.waitForIdle()
        assertTrue(hasTag("iconName")); assertTrue(has("Choose the model"))
        node().performTouchInput { up() }; compose.mainClock.advanceTimeBy(300)
        assertEquals("letting go is no press", 0, presses)
        compose.mainClock.advanceTimeBy(3_000); compose.waitForIdle(); assertFalse("gone by itself", hasTag("iconName"))
        node().performTouchInput { click() }; compose.waitForIdle(); assertEquals("and the next tap is a tap", 1, presses)
    }
    @Test fun aTapPressesAndShowsNoName() { icon(); node().performTouchInput { click() }; compose.waitForIdle(); assertEquals(1, presses); assertFalse(hasTag("iconName")) }
    /** Its name is read already: a "hold" action would only be one more thing to hear. */
    @Test fun screenReadersHearWhatTheyHeard() {
        icon(); val c = node().fetchSemanticsNode().config
        assertFalse(SemanticsActions.OnLongClick in c); assertTrue(SemanticsActions.OnClick in c); assertEquals(listOf("Choose the model"), c[SemanticsProperties.ContentDescription])
    }
    /** Send has to send, however slowly it is pressed. */
    @Test fun aSlowPressOnSendSendsOnce() {
        val h = UiHarness("Local" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("newChat") }; compose.onNodeWithTag("newChat").performTouchInput { click() }; until { hasTag("composer") }; compose.waitForIdle()
        compose.onNodeWithTag("composer").performTextInput("Hello"); until { hasTag("send") }
        compose.onNodeWithTag("send").performTouchInput { down(center) }; compose.mainClock.advanceTimeBy(900); assertFalse(hasTag("iconName"))
        compose.onNodeWithTag("send").performTouchInput { up() }; until { local.runs.size == 1 }
    }
    /** Stop has to stop. Once: a slow press is one press. */
    @Test fun aSlowPressOnStopStopsOnce() {
        val h = UiHarness("Local" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { hasTag("newChat") }; compose.onNodeWithTag("newChat").performTouchInput { click() }; until { hasTag("composer") }; compose.waitForIdle()
        compose.onNodeWithTag("composer").performTextInput("Hello"); until { hasTag("send") }; compose.onNodeWithTag("send").performTouchInput { click() }
        until { local.runs.size == 1 && hasTag("stop") }; compose.mainClock.advanceTimeBy(1_000) // just after Send a tap there may be its double tap
        fun stops() = local.requests.count { it.method == "POST" && it.path.endsWith("/stop") }
        compose.onNodeWithTag("stop").performTouchInput { down(center) }; compose.mainClock.advanceTimeBy(900); assertFalse(hasTag("iconName")); assertEquals(0, stops())
        compose.onNodeWithTag("stop").performTouchInput { up() }; until { stops() > 0 && !hasTag("stop") }; assertEquals(1, stops())
    }
    /** For a moment it lies over other things: a tap there is theirs. */
    @Test fun aTapUnderTheNameGoesThrough() {
        icon(); node().performTouchInput { down(center) }; compose.mainClock.advanceTimeBy(700); compose.waitForIdle(); assertTrue(hasTag("iconName"))
        val views = Class.forName("android.view.WindowManagerGlobal").let { c -> c.getMethod("getInstance").invoke(null)!!.let { g -> c.getDeclaredField("mViews").apply { isAccessible = true }.get(g) as List<*> } }.map { it as android.view.View }
        val flags = views.filter { it.javaClass.simpleName == "PopupLayout" }.map { (it.layoutParams as android.view.WindowManager.LayoutParams).flags }
        assertEquals(1, flags.size); assertTrue(flags.single() and android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
        node().performTouchInput { up() }
    }
    /** In the app itself: the list's menu button. */
    @Test fun theListsMenuButtonSaysItsNameAndStaysClosed() {
        val h = UiHarness("Local" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }; until { hasTag("listMenu") }; compose.waitForIdle()
        val name = compose.onNodeWithTag("listMenu").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single()
        compose.onNodeWithTag("listMenu").performTouchInput { down(center) }; compose.mainClock.advanceTimeBy(700); compose.waitForIdle()
        assertTrue(hasTag("iconName")); assertTrue(has(name)); compose.onNodeWithTag("listMenu").performTouchInput { up() }; compose.waitForIdle(); assertFalse(hasTag("menu-Saved"))
        assertTrue(compose.onAllNodes(hasContentDescription(name)).fetchSemanticsNodes().isNotEmpty())
    }
}
