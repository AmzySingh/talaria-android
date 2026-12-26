package app.talaria.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import app.talaria.ui.chat.WorkLog
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** "Last update 42s ago" comes and goes in the live line, and what is read under it stays where it is. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class LastUpdateLineTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()
    private var line by mutableStateOf("Writing the answer…")
    private var quiet by mutableStateOf<String?>(null)
    private var clock by mutableStateOf<String?>(null)
    private var running by mutableStateOf(true)

    private fun show(font: Float) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) { TalariaTheme { Column(Modifier.fillMaxWidth().padding(horizontal = app.talaria.ui.chat.chatEdge())) {
            WorkLog(listOf(LogItem.Tool("c1", "terminal", "df -h", StepStatus.Ok)), running = running, title = "Working · 1 step · 0:42", liveLine = line, elapsed = clock, open = false, onToggle = {}, isStepOpen = { false }, onToggleStep = {}, quiet = quiet)
            Text("The reply being read", Modifier.testTag("read"))
        } } }
    }
    private fun box(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
    private fun read(): Float { compose.waitForIdle(); compose.mainClock.advanceTimeBy(1_000); compose.waitForIdle(); return box("read").top }
    /** The words are all there, on one line, inside the box, and over nothing else. */
    private fun whole() {
        val node = compose.onAllNodes(hasTestTag("lastUpdate"), useUnmergedTree = true).fetchSemanticsNodes().single()
        val drawn = mutableListOf<TextLayoutResult>(); node.config[SemanticsActions.GetTextLayoutResult].action!!(drawn)
        assertFalse("cut", drawn.single().let { it.isLineEllipsized(0) || it.getLineRight(0) > it.size.width + 1f }); assertEquals("lines", 1, drawn.single().lineCount)
        val q = node.boundsInRoot; val b = box("liveLine"); val l = compose.onAllNodes(androidx.compose.ui.test.hasText(line), useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
        assertTrue("$q in $b", q.left >= b.left && q.right <= b.right && q.top >= b.top && q.bottom <= b.bottom)
        assertTrue("$q beside or under $l", q.left >= l.right || q.top >= l.bottom - 1f)
    }

    /** From a step with its clock to the last word of a quiet task: all one height. Once it is over nothing of the line is left. */
    private fun staysPut(font: Float) {
        show(font); val was = read()
        for (q in listOf("Last update 15s ago", "Last update 59m ago") + if (font < 2f) listOf("Last update 9h 59m ago") else emptyList()) { quiet = q; assertEquals(q, was, read(), 0.5f); whole() }
        if (font >= 2f) { quiet = "Last update 9h 59m ago"; read(); val b = box("liveLine"); val q = box("lastUpdate"); assertTrue("too wide for one line, and still whole: $q in $b", q.bottom <= b.bottom && q.right <= b.right && q.left >= b.left) }
        quiet = null; assertEquals("gone again", was, read(), 0.5f)
        line = "Running ./gradlew assembleDebug --stacktrace --info"; clock = "1:02"; assertEquals("a step", was, read(), 0.5f)
        clock = null; line = "Thinking…"; quiet = "Last update 42s ago"; assertEquals("thinking", was, read(), 0.5f); whole()
        val live = box("liveLine"); quiet = null; running = false; assertTrue("no gap in a finished reply", read() <= was - live.height)
    }
    /** Where there is room for both, they share the one line the box has: no empty one is kept. */
    private fun onTheLiveLine() {
        show(1f); read(); quiet = "Last update 42s ago"; read(); whole()
        val b = box("liveLine"); val q = box("lastUpdate"); val l = compose.onAllNodes(androidx.compose.ui.test.hasText(line), useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
        assertTrue("$q on the line of $l", q.top < l.bottom && q.bottom > l.top && q.left >= l.right); assertTrue("one line high: $b, its words $l", b.height < l.height * 1.5f)
    }
    @Test fun itStandsOnTheLiveLine() = onTheLiveLine()
    @Test @Config(qualifiers = "w1100dp-h800dp-land-night-xhdpi") fun alsoOnAWideScreen() = onTheLiveLine()

    @Test fun nothingMovesWhenItComesAndGoes() = staysPut(1f)
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi") fun norOnASmallPhone() = staysPut(1f)
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun norOnTheNarrowestOne() = staysPut(1f)
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun norWithTextTwiceAsLarge() = staysPut(2f)
    @Test fun norWithLargeTextOnAnOrdinaryPhone() = staysPut(1.3f)
    @Test @Config(qualifiers = "w1100dp-h800dp-land-night-xhdpi") fun norOnAWideScreen() = staysPut(1f)

    /** A model's name is anything: then the words take a line of their own rather than cut it, or be cut. */
    @Test fun aLongModelNameIsNotCutForIt() {
        show(1f); line = "Loading a-model-with-quite-a-long-name…"; read(); quiet = "Last update 42s ago"; read(); whole()
        val l = mutableListOf<TextLayoutResult>(); compose.onAllNodes(androidx.compose.ui.test.hasText(line), useUnmergedTree = true).fetchSemanticsNodes().single().config[SemanticsActions.GetTextLayoutResult].action!!(l)
        assertFalse("its name is cut", l.single().isLineEllipsized(0))
    }
}
