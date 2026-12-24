package app.talaria.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 1.9.5: a phone on its side with large text: the chat's and the list's menus scroll, and their last action can be reached and works. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w732dp-h360dp-land-night-xhdpi", application = TestApp::class)
class MenusScrollTest : UiTest() {
    @get:Rule override val compose = createComposeRule()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    private fun start(): FakeHermes.Session {
        val s = with(local) { newSession("Web server").also { it.addMessage(msg("user", "Hi")); it.addMessage(msg("assistant", "Hello")) } }
        val h = UiHarness("Local" to local)
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, 2f)) { TalariaTheme { TalariaRoot(h.graph) } } }
        until { compose.onAllNodes(hasTestTag("row-${s.id}")).fetchSemanticsNodes().isNotEmpty() }; compose.waitForIdle()
        return s
    }

    /** "Rename", the first item, and "Delete…", the last: each on screen once scrolled to; Delete… asks. */
    private fun deleteIsReachable() {
        until { has("Delete…") }; compose.waitForIdle()
        // A sheet that can't scroll loses one end off the screen: both ends are looked at.
        val screen = org.robolectric.RuntimeEnvironment.getApplication().resources.displayMetrics.heightPixels.toFloat()
        for (item in listOf("Rename", "Delete…")) {
            runCatching { compose.onNodeWithText(item).performScrollTo() } // a menu that can't scroll fails below, on where it is
            compose.waitForIdle()
            val at = compose.onNodeWithText(item).fetchSemanticsNode().boundsInWindow
            assertTrue("$item is at ${at.top}..${at.bottom} px, the screen 0..$screen", at.top >= 0 && at.bottom <= screen)
        }
        compose.onNodeWithText("Delete…").performClick()
        until { has("Delete this chat?") }
    }

    @Test fun theChatMenuScrolls() {
        val s = start()
        compose.onNodeWithTag("row-${s.id}").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); until { compose.onAllNodes(hasTestTag("composer")).fetchSemanticsNodes().isNotEmpty() } // its messages get no room here (New chat covers the row: the tap is the row's own action)
        compose.onNodeWithContentDescription("Chat options").performClick()
        deleteIsReachable()
    }

    /** The list's menu is shorter (it just fits 360dp): a 320dp-high phone on its side. */
    @Config(qualifiers = "w640dp-h320dp-land-night-xhdpi")
    @Test fun theListMenuScrolls() {
        val s = start()
        compose.onNodeWithTag("row-${s.id}").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
        deleteIsReachable()
    }
}
