package app.talaria.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import app.talaria.fake.MockupSeed
import app.talaria.ui.theme.TalariaTheme
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test

/**
 * Screens rendered against the fake agents with the mock-up's sample data, saved to
 * docs/screenshots/ (390×844, soft, dark).
 */
class ScreenshotTest : UiTest() {
    @get:Rule override val compose = createComposeRule()



    /** With the sheet that is open over the screen: a window of its own. */
    @OptIn(ExperimentalRoborazziApi::class)
    private fun wholeScreen(name: String) = captureScreenRoboImage("../docs/screenshots/$name.png")

    private fun seeded(): UiHarness {
        MockupSeed.seed(local, cloud)
        return UiHarness("Local" to local, "Cloud" to cloud).also { h = it; compose.setContent { TalariaTheme { TalariaRoot(it.graph) } } }
    }
    private fun seen(text: String) = compose.waitUntil(8000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    @Test fun chatList() {
        seeded(); seen("Fleet security review"); seen("Draft reply to supplier")
        compose.mainClock.advanceTimeBy(500)
        shot("01-chat-list")
    }

    @Test fun finishedRunWithWorkLog() {
        seeded(); seen("Fleet security review")
        compose.onNodeWithText("Fleet security review").performClick()
        compose.waitUntil(8000) { compose.onAllNodes(hasTestTag("logHeader")).fetchSemanticsNodes().isNotEmpty() }
        compose.mainClock.advanceTimeBy(500)
        shot("02-chat-done")
        compose.onNodeWithTag("logHeader").performScrollTo().performClick() // just after midnight the reply is of yesterday: its longer date takes a line more, and the header is off the screen
        compose.waitUntil(8000) { compose.onAllNodes(hasTestTag("stepsSheet")).fetchSemanticsNodes().isNotEmpty() }
        compose.mainClock.advanceTimeBy(1_000); compose.waitForIdle()
        wholeScreen("03-chat-log-open")
    }

    @Test fun newChatEmptyState() {
        seeded()
        compose.onNodeWithTag("newChat").performClick()
        compose.waitUntil(10000) { compose.onAllNodes(hasText("What shall we work on?")).fetchSemanticsNodes().isNotEmpty() }
        shot("04-new-chat")
        compose.onNodeWithTag("picker").performClick()
        compose.waitUntil(10000) { compose.onAllNodes(hasText("claude-haiku-5-5")).fetchSemanticsNodes().isNotEmpty() }
        compose.mainClock.advanceTimeBy(800)
        shot("05-picker")
    }

    @Test fun firstRun() {
        h = UiHarness()
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        shot("06-first-run")
        compose.onNodeWithTag("firstRunStart").performClick()
        compose.mainClock.advanceTimeBy(300)
        shot("07-add-agent")
    }
}
