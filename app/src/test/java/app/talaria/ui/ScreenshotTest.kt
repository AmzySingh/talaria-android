package app.talaria.ui

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import app.talaria.fake.FakeHermes
import app.talaria.fake.MockupSeed
import app.talaria.ui.theme.TalariaTheme
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Screens rendered against the fake agents with the mock-up's sample data, saved to
 * docs/screenshots/ (390×844, soft, dark).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ScreenshotTest {
    @get:Rule val compose = createComposeRule()
    private val local = FakeHermes()
    private val cloud = FakeHermes()

    @After fun tearDown() { local.close(); cloud.close() }

    private fun shot(name: String) = compose.onRoot().captureRoboImage("../docs/screenshots/$name.png")

    /** With the sheet that is open over the screen: a window of its own. */
    @OptIn(ExperimentalRoborazziApi::class)
    private fun wholeScreen(name: String) = captureScreenRoboImage("../docs/screenshots/$name.png")

    @Test fun chatList() {
        MockupSeed.seed(local, cloud)
        val h = UiHarness("Local" to local, "Cloud" to cloud)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        compose.waitUntil(8000) { compose.onAllNodes(hasText("Fleet security review")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitUntil(8000) { compose.onAllNodes(hasText("Draft reply to supplier")).fetchSemanticsNodes().isNotEmpty() }
        compose.mainClock.advanceTimeBy(500)
        shot("01-chat-list")
    }

    @Test fun finishedRunWithWorkLog() {
        MockupSeed.seed(local, cloud)
        val h = UiHarness("Local" to local, "Cloud" to cloud)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        compose.waitUntil(8000) { compose.onAllNodes(hasText("Fleet security review")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Fleet security review").performClick()
        compose.waitUntil(8000) { compose.onAllNodes(hasTestTag("logHeader")).fetchSemanticsNodes().isNotEmpty() }
        compose.mainClock.advanceTimeBy(500)
        shot("02-chat-done")
        compose.onNodeWithTag("logHeader").performClick()
        compose.waitUntil(8000) { compose.onAllNodes(hasTestTag("stepsSheet")).fetchSemanticsNodes().isNotEmpty() }
        compose.mainClock.advanceTimeBy(1_000); compose.waitForIdle()
        wholeScreen("03-chat-log-open")
    }

    @Test fun newChatEmptyState() {
        MockupSeed.seed(local, cloud)
        val h = UiHarness("Local" to local, "Cloud" to cloud)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        compose.onNodeWithTag("newChat").performClick()
        compose.waitUntil(10000) { compose.onAllNodes(hasText("What shall we work on?")).fetchSemanticsNodes().isNotEmpty() }
        shot("04-new-chat")
        compose.onNodeWithTag("picker").performClick()
        compose.waitUntil(10000) { compose.onAllNodes(hasText("claude-haiku-5-5")).fetchSemanticsNodes().isNotEmpty() }
        compose.mainClock.advanceTimeBy(800)
        shot("05-picker")
    }

    @Test fun firstRun() {
        val h = UiHarness()
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        shot("06-first-run")
        compose.onNodeWithTag("firstRunStart").performClick()
        compose.mainClock.advanceTimeBy(300)
        shot("07-add-agent")
    }
}
