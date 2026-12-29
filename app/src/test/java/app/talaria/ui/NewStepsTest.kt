package app.talaria.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.lifecycle.Lifecycle
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** #64: back in the app, "N new steps since you looked" under a task that was working when it was left. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class NewStepsTest : UiTest() {
    @get:Rule override val compose = createAndroidComposeRule<ComponentActivity>()
    private val local = FakeHermes()
    @After fun tearDown() { local.close() }

    private fun hasTag(t: String) = compose.onAllNodes(hasTestTag(t)).fetchSemanticsNodes().isNotEmpty()
    private fun away() { compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED) }
    private fun back() { compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED) }

    private lateinit var h: UiHarness

    /** A chat with a task working, and the task. */
    private fun working(): FakeHermes.Run {
        local.newSession("Long task")
        var run: FakeHermes.Run? = null
        local.onRunStarted = { run = it }
        h = UiHarness("Local" to local)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Long task") }; compose.onNodeWithText("Long task").performClick(); until { hasTag("composer") }
        compose.onNodeWithTag("composer").performTextInput("go"); compose.onNodeWithTag("send").performClick()
        until { run != null && hasTag("logHeader") }
        run!!.toolStart("c0", "terminal", "uptime"); until { has("1 step") }
        return run!!
    }

    @Test fun backItSaysHowManyStepsCameAndThenGoes() {
        val run = working()
        away()
        run.toolStart("c1", "terminal", "ls"); run.toolStart("c2", "terminal", "pwd"); Thread.sleep(800)
        back()
        until { has("2 new steps since you looked") }
        until(12_000) { !hasTag("newSince") } // a few seconds after, it goes
    }

    /** Steps still catching up when the owner is back are counted as they land; the "Back online" pill doesn't show as well. */
    @Test fun aLateReplayAddsToItAndThePillStaysAway() {
        val run = working()
        away()
        local.reachable = false; local.dropAllConnections()
        run.toolStart("c1", "terminal", "ls"); run.toolStart("c2", "terminal", "pwd"); run.toolStart("c3", "terminal", "df")
        back(); Thread.sleep(1_000)
        assertFalse("nothing new on screen yet", hasTag("newSince"))
        local.reachable = true
        until { has("3 new steps since you looked") }
        val end = System.currentTimeMillis() + 1_500 // the pill would come a moment after the steps land
        while (System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); assertFalse("one of them only", has("Back online")); Thread.sleep(50) }
    }

    @Test fun finishedWhileAwayItStillSays() {
        val run = working()
        away()
        run.toolStart("c1", "terminal", "ls"); run.finish(output = "All done."); Thread.sleep(800)
        back()
        until { has("1 new step in “go” since you looked") } // named, once it's no longer the task shown working
    }

    /** Behind the app lock nobody sees it: it waits for the unlock, and leaving again while locked keeps what was seen before. */
    @Test fun itWaitsBehindTheLock() {
        val run = working()
        away()
        run.toolStart("c1", "terminal", "ls"); run.toolStart("c2", "terminal", "pwd"); Thread.sleep(800)
        h.graph.locked.value = true
        back(); compose.mainClock.advanceTimeBy(6_000); ShadowLooper.idleMainLooper() // longer than the hold, on the screen's clock
        away(); Thread.sleep(300); back(); compose.mainClock.advanceTimeBy(1_000) // away and back again, still locked
        h.graph.locked.value = false
        until { has("2 new steps since you looked") }
    }

    /** Scrolled away from the line, it isn't seen: it stays until it has been on screen. */
    @Test fun itStaysUntilItHasBeenOnScreen() {
        val run = working()
        away()
        run.toolStart("c1", "terminal", "ls"); run.toolStart("c2", "terminal", "pwd")
        run.delta((1..120).joinToString("\n") { "line $it of a long answer" }); Thread.sleep(800)
        back(); until { has("2 new steps since you looked") }
        repeat(6) { compose.onNodeWithTag("conversation").performTouchInput { swipeDown() } } // up, to the start of the answer
        compose.mainClock.advanceTimeBy(6_000); ShadowLooper.idleMainLooper()
        assertTrue("still waiting to be seen", has("2 new steps since you looked"))
    }

    /** Behind the chat's menu nobody sees it either: it waits until the menu is closed. */
    @Test fun itWaitsBehindTheMenu() {
        val run = working()
        compose.onNodeWithContentDescription("Chat options").performClick(); until { has("Copy whole chat") }
        away()
        run.toolStart("c1", "terminal", "ls"); run.toolStart("c2", "terminal", "pwd"); Thread.sleep(800)
        back(); compose.mainClock.advanceTimeBy(6_000); ShadowLooper.idleMainLooper() // longer than the hold, menu open
        compose.onNodeWithText("Copy whole chat").performClick()
        until { has("2 new steps since you looked") }
    }

    /** Under the full writing space nobody sees it: what comes after is still new, though nothing was as the owner came back. */
    @Test fun itWaitsUnderTheFullWritingSpace() {
        val run = working(); compose.onNodeWithTag("composer").performTextInput("half typed")
        fun grip() { compose.onNodeWithTag("deskGrip", useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.waitForIdle() }
        grip(); grip(); assertFalse(hasTag("conversation"))
        away(); Thread.sleep(300); back(); repeat(3) { compose.mainClock.advanceTimeBy(2_000); ShadowLooper.idleMainLooper(6, java.util.concurrent.TimeUnit.SECONDS); compose.waitForIdle() } // longer than the hold
        run.toolStart("c1", "terminal", "ls"); run.toolStart("c2", "terminal", "pwd"); Thread.sleep(800)
        compose.onNodeWithTag("writingHalf", useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        until { has("2 new steps since you looked") }
    }

    /** A screen that never saw the task go off screen (as after the app was killed) says nothing. */
    @Test fun withoutALookAwayNothingIsSaid() {
        val run = working()
        run.toolStart("c1", "terminal", "ls"); run.toolStart("c2", "terminal", "pwd"); until { has("3 steps") }
        Thread.sleep(500); ShadowLooper.idleMainLooper()
        assertFalse(hasTag("newSince"))
    }
}
