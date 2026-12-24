package app.talaria.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.talaria.run.*
import app.talaria.ui.chat.LatestNavigation
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Stable state-by-state notice checks alongside LongTaskJumpTest's real chat flows. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h900dp-mdpi", application = TestApp::class)
class LongTaskNavigationTest {
    @get:Rule val compose = createComposeRule()
    private val conn = mutableStateOf<Conn>(Conn.Live)
    private val saved = mutableStateOf(false)
    private val away = mutableStateOf(true)
    private val owner = mutableStateOf(false)
    private val find = mutableStateOf(false)
    private val run = mutableStateOf<RunUi?>(RunUi("r", "a", "s", userText = "Check", phase = RunPhase.Running))
    private val outline = mutableStateOf(false)
    private var outlines = 0
    private var jumps = 0
    private var refreshes = 0
    private fun show() {
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) { TalariaTheme {
            Box(Modifier.fillMaxSize()) {
                LatestNavigation(away.value, run.value, owner.value, find.value, conn.value, saved.value, false, { refreshes++ }, { jumps++ }, onOutline = if (outline.value) ({ outlines++ }) else null)
            }
        } } }
    }
    private fun jump(words: String) = compose.onNode(hasTestTag("jumpLatest") and hasText(words))
    @Test fun backOnlineAndSavedNoticesSuppressTheExtraStatusAndKeepTheirActions() {
        show(); jump("Working…").assertExists()
        conn.value = Conn.CaughtUp(2)
        compose.onNodeWithTag("connPill", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("jumpLatest").assertTextEquals("Jump to latest")
        // A disappearing back-online notice must not briefly turn into a second reconnect notice.
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            conn.value = Conn.Live; saved.value = true
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        compose.mainClock.advanceTimeBy(32)
        compose.onNodeWithTag("connPill", useUnmergedTree = true).assertDoesNotExist()
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("savedPill").assertIsDisplayed()
        compose.onNodeWithTag("jumpLatest").assertTextEquals("Jump to latest")
        compose.onNodeWithTag("savedRetry", useUnmergedTree = true).performClick()
        assertEquals(1, refreshes)
        saved.value = false
        jump("Working…").performClick(); assertEquals(1, jumps)
    }
    @Test fun reconnectNoticeReturnsToItsPlaceWhenJumpIsHidden() {
        conn.value = Conn.Reconnecting
        show(); jump("Reconnecting…").assertExists()
        compose.onNodeWithTag("connPill", useUnmergedTree = true).assertDoesNotExist()
        for (hide in listOf(away, owner, find)) {
            hide.value = hide !== away
            compose.onNodeWithTag("jumpLatest").assertDoesNotExist()
            compose.onNodeWithTag("connPill", useUnmergedTree = true).assertIsDisplayed()
            hide.value = hide === away
            jump("Reconnecting…").assertExists()
            compose.onNodeWithTag("connPill", useUnmergedTree = true).assertDoesNotExist()
        }
    }
    @Test fun theBriefWordsFollowExistingTaskStateAndDisappearOnCompletion() {
        show(); jump("Working…").assertExists()
        val base = run.value!!
        run.value = base.copy(phase = RunPhase.Sending); jump("Sending…").assertExists()
        run.value = base.copy(stopping = true); jump("Stopping…").assertExists()
        run.value = base.copy(error = RunError.Compressing(123)); jump("Shortening this chat…").assertExists()
        run.value = base.copy(outcome = RunPhase.Done); compose.onNodeWithTag("jumpLatest").assertTextEquals("Jump to latest")
        run.value = null; compose.onNodeWithTag("jumpLatest").assertTextEquals("Jump to latest")
    }
    /** HAND-6: at 320 dp and twice the text the two halves are one above the other, whole, and each its own button. */
    @Test fun theOutlineHalfFitsAtTwiceTheTextInEveryState() {
        outline.value = true; show()
        for (state in listOf("Working…", "Shortening this chat…", "Reconnecting…")) {
            run.value = run.value!!.copy(error = if (state.startsWith("Short")) RunError.Compressing(123) else null); conn.value = if (state.startsWith("Rec")) Conn.Reconnecting else Conn.Live
            jump(state).assertExists()
            val (o, j) = listOf("jumpOutline", "jumpLatest").map { compose.onNodeWithTag(it).assertHasClickAction().assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot }
            assertTrue("$state: $o over $j", o.bottom <= j.top + 1 && j.left >= 0 && j.right <= 320)
            for (words in listOf("Outline", "Jump to latest", state)) {
                val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                compose.onNode(hasText(words) and (hasAnyAncestor(hasTestTag("jumpLatest")) or hasAnyAncestor(hasTestTag("jumpOutline"))), useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { it(layouts) }
                // (Words that don't fill their line are always told as wider than it: the lines themselves are looked at.)
                layouts.single().let { l -> assertFalse(words, l.didOverflowHeight); for (i in 0 until l.lineCount) assertTrue("$words: line $i", l.getLineRight(i) - l.getLineLeft(i) <= l.size.width + 1) }
            }
        }
        compose.onNodeWithTag("jumpOutline").performClick(); assertEquals(1 to 0, outlines to jumps)
        compose.onNodeWithTag("jumpLatest").performClick(); assertEquals(1 to 1, outlines to jumps)
        for (hide in listOf(owner, find)) { hide.value = true; compose.onNodeWithTag("jumpOutline").assertDoesNotExist(); hide.value = false }
    }
}
