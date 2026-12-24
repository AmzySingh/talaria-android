package app.talaria.ui.chat

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A reply coming in word by word doesn't move what you read. The test steps the screen one frame at a time and reads where the
 * reply's first line is after every frame, and keeps every place the list put it, layout by layout, not only where it settles.
 * Before, each new line pushed the reply up and the list moved it back a frame later (the text jumped).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class GrowsInPlaceTest {
    @get:Rule val compose = createComposeRule()

    private val words = mutableIntStateOf(100) // the reply's height, in dp
    private val finished = mutableStateOf(0) // > 0: the finished reply took the live one's place, this much taller (px); -1: the live one was taken away
    private val placed = ArrayList<Float>() // every place the list put the reply's first line, layout by layout
    private var onLaidOut: (() -> Unit)? = null // once, right after the next layout of the live reply (before anything else runs)
    private lateinit var list: LazyListState
    private lateinit var bottom: MutableState<Boolean>
    private lateinit var scope: CoroutineScope
    private var spaced = false // the chat's own spacing between rows

    private fun show() = compose.setContent {
        list = rememberLazyListState()
        bottom = rememberAtBottom(list)
        scope = rememberCoroutineScope()
        val held = KeepPlace(list, bottom)
        LazyColumn(Modifier.height(400.dp).fillMaxWidth().testTag("list"), state = list, reverseLayout = true, contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
            verticalArrangement = if (spaced) Arrangement.spacedBy(18.dp, Alignment.Bottom) else Arrangement.Bottom) {
            if (finished.value == 0) item(key = "live-1") {
                Box(Modifier.growsInPlace(list, "live-1", bottom, held).onGloballyPositioned { onLaidOut?.let { onLaidOut = null; it() } }) { Reply(0) }
            } else if (finished.value > 0) item(key = "turn-1") { Box { Reply(finished.value) } }
            item(key = "turn-a") { Box(Modifier.fillMaxWidth().height(900.dp).testTag("older")) }
        }
    }

    @Composable private fun Reply(extraPx: Int) = Column {
        Text("Your question", Modifier.testTag("question").onGloballyPositioned { placed += it.positionInRoot().y })
        Box(Modifier.fillMaxWidth().height(words.intValue.dp + (extraPx / 2).dp).testTag("words"))
    }

    private fun top() = compose.onNodeWithTag("question").fetchSemanticsNode().positionInRoot.y
    private fun tall() = compose.onNodeWithTag("words").fetchSemanticsNode().size.height

    /** One frame, then where the reply's first line was put and how tall its words were measured. */
    private fun frame(): Pair<Float, Int> { compose.waitForIdle(); compose.mainClock.advanceTimeByFrame(); compose.waitForIdle(); return top() to tall() }

    /** Grows the reply [times] steps of [by] dp, a frame each, and every place its first line was put meanwhile. */
    private fun grow(times: Int, by: Int = 7): List<Pair<Float, Int>> = List(times) { words.intValue += by; frame() }

    /** Each step was measured: [by] dp taller (2 px a dp here) than the step before. */
    private fun measuredEachStep(seen: List<Pair<Float, Int>>, from: Int, by: Int = 7) =
        assertEquals("the words' heights, frame by frame", List(seen.size) { from + (it + 1) * by * 2 }, seen.map { it.second })

    /** Every layout during the growth put the first line at [start] (or [also]), and there was one at least each step: not passed by none. */
    private fun neverPlacedElsewhere(start: Float, steps: Int, vararg also: Float) {
        assertTrue("placed at least once a step: ${placed.size} for $steps", placed.size >= steps)
        assertEquals("placed only there, layout by layout", setOf(start, *also.toTypedArray()), placed.toSet() + setOf(start, *also.toTypedArray()))
    }

    private fun holdAtItsStart(): Float {
        show(); compose.waitForIdle()
        repeat(60) { words.intValue += 7; compose.waitForIdle() } // outgrows the list: held at its start
        assertTrue("held, not followed", !bottom.value)
        val start = top()
        assertTrue("its start near the top: $start", start < 8 * 2f + 4f)
        compose.mainClock.autoAdvance = false
        return start
    }

    @Test fun heldAtItsStartTheReplyGrowsBelowWithoutMoving() {
        val start = holdAtItsStart()
        val from = tall()
        placed.clear()
        val seen = grow(40)
        measuredEachStep(seen, from)
        assertEquals("never moved, frame by frame", List(seen.size) { start }, seen.map { it.first })
        neverPlacedElsewhere(start, seen.size)
    }

    @Test fun scrolledUpTheReplyGrowsBelowWithoutMoving() {
        words.intValue = 900
        show(); compose.waitForIdle()
        compose.onNodeWithTag("list").performTouchInput { swipeDown(startY = centerY - 100f, endY = centerY + 100f, durationMillis = 300) }
        compose.waitForIdle()
        assertTrue("away from the bottom", !bottom.value)
        compose.mainClock.autoAdvance = false
        val start = top()
        val from = tall()
        placed.clear()
        val seen = grow(40)
        measuredEachStep(seen, from)
        assertEquals("never moved, frame by frame", List(seen.size) { start }, seen.map { it.first })
        neverPlacedElsewhere(start, seen.size)
    }

    @Test fun atTheBottomAShortReplyIsFollowed() {
        show(); compose.waitForIdle()
        val start = top()
        repeat(10) { words.intValue += 7; compose.waitForIdle() }
        assertEquals("its start moves up as it grows, its end in view", start - 70 * 2f, top(), 1f)
        assertTrue(bottom.value)
    }

    /**
     * Review r1 (1): a new line is measured and right after that layout, before anything else runs, a finger starts scrolling. The
     * line isn't lost: the text moves only as far as the scroll moves it, frame by frame and after the scroll ends, and the scroll
     * isn't stopped. Lines coming in while it scrolls wait below the reply's edge and are given when it ends.
     */
    @Test fun aScrollStartingWhileALineWaitsNeitherJumpsNorStops() {
        val start = holdAtItsStart()
        val from = tall()
        val go = CompletableDeferred<Unit>()
        var drag: Job? = null
        placed.clear()
        onLaidOut = { drag = scope.launch(start = CoroutineStart.UNDISPATCHED) { list.scroll { scrollBy(20f); go.await(); scrollBy(20f) } } }
        val seen = grow(1) + List(3) { frame() } + grow(2) // the scroll goes on; more words meanwhile
        go.complete(Unit)
        val after = List(4) { frame() }
        assertTrue("the scroll ran to its end, not stopped", drag!!.isCompleted && !drag!!.isCancelled)
        assertEquals("the words' heights", listOf(from + 14, from + 14, from + 14, from + 14, from + 28, from + 42), seen.map { it.second })
        assertEquals("moved only by the scroll, frame by frame", List(seen.size) { start + 20 }, seen.map { it.first })
        assertEquals("then by the rest of it, and stays", List(after.size) { start + 40 }, after.map { it.first })
        assertEquals(from + 42, after.last().second)
        neverPlacedElsewhere(start + 20, 3, start, start + 40) // 3 growths: frames where nothing changed place nothing
        assertTrue("placed where the scroll took it: $placed", start + 20 in placed && start + 40 in placed)
    }

    /**
     * Review r1 (2): the last words come in, and right after that layout the finished reply takes the live one's place (no frame for
     * the list to settle in between). What you read stays where it is: the last words aren't counted twice.
     */
    @Test fun theFinishedReplyTakingItsPlaceRightAfterTheLastWordsDoesntMoveIt() {
        val start = holdAtItsStart()
        val from = tall()
        placed.clear()
        onLaidOut = { finished.value = 1 } // right after the last words' layout: a finished reply of the same height (1 px: 0 dp)
        val seen = grow(1) // the last words
        assertEquals(listOf(from + 14), seen.map { it.second })
        val after = List(4) { frame() }
        assertEquals("never moved, frame by frame", List(seen.size + after.size) { start }, (seen + after).map { it.first })
        neverPlacedElsewhere(start, 2)
    }

    @Test fun aTallerFinishedReplyRightAfterTheLastWordsKeepsItsStartWhereItWas() {
        val start = holdAtItsStart()
        onLaidOut = { finished.value = 60 } // right after the last words' layout: 30 dp taller than the live one
        grow(1)
        val after = List(4) { frame() }
        assertEquals("settles where it was", start, after.last().first, 0.5f)
    }

    /** CHAT-8: a reply already longer than the screen when the chat was opened, scrolled up in: it was never held at its start. */
    @Test fun aTallerFinishedReplyKeepsThePlaceOfOneScrolledUpIn() {
        words.intValue = 900
        show(); compose.waitForIdle()
        compose.onNodeWithTag("list").performTouchInput { swipeDown(startY = centerY - 100f, endY = centerY + 100f, durationMillis = 300) }
        compose.waitForIdle()
        assertTrue("away from the bottom", !bottom.value)
        compose.mainClock.autoAdvance = false
        val start = top()
        finished.value = 60
        val after = List(4) { frame() }
        assertEquals("stays where it was", start, after.last().first, 0.5f)
    }

    /** Review r1: "Put it back in the box" takes the live row away. The older turn is no finished reply in its place: the list isn't moved by how much taller it is. */
    @Test fun takingTheLiveRowAwayDoesntMoveTheListByTheOlderRowsHeight() {
        show(); compose.waitForIdle()
        compose.onNodeWithTag("list").performTouchInput { swipeDown(startY = centerY - 100f, endY = centerY + 50f, durationMillis = 300) }
        compose.waitForIdle()
        assertTrue("away from the bottom", !bottom.value)
        assertEquals("the live row is still the lowest", 0, list.firstVisibleItemIndex)
        val scrolled = list.firstVisibleItemScrollOffset
        finished.value = -1; compose.waitForIdle()
        assertEquals("as far from the bottom as before", 0 to scrolled, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
    }

    private val heights = List(12) { mutableIntStateOf(100 + 10 * it) } // finished turns, in dp
    private lateinit var holds: Held

    private fun showTurns() {
        compose.setContent {
            list = rememberLazyListState()
            bottom = rememberAtBottom(list)
            scope = rememberCoroutineScope()
            holds = KeepPlace(list, bottom)
            LazyColumn(Modifier.height(400.dp).fillMaxWidth(), state = list, reverseLayout = true) {
                for (i in heights.indices) item(key = "turn-$i") { Box(Modifier.holdsItsTop(list, "turn-$i", bottom, holds)) { Box(Modifier.fillMaxWidth().height(heights[i].intValue.dp)) } }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }
    private fun rows() = list.layoutInfo.visibleItemsInfo.associate { it.key to it.size }
    private fun place() = list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset

    /** Review r1: a log opens while a scroll goes on for longer than the opening lasts. As the scroll ends the list moves by the log's height once, not twice. */
    @Test fun aLogThatOpensDuringALongScrollMovesTheListOnce() {
        showTurns()
        val go = CompletableDeferred<Unit>()
        compose.runOnIdle { scope.launch(start = CoroutineStart.UNDISPATCHED) { list.scroll { scrollBy(100f); go.await() } } }
        step()
        compose.runOnIdle { scope.holdTop(holds, "turn-0"); heights[0].intValue = 900 }
        step(); compose.mainClock.advanceTimeBy(3000); step()
        assertEquals("kept back while it scrolls", 200, rows()["turn-0"])
        assertEquals(0 to 100, place())
        go.complete(Unit); repeat(4) { step() }
        assertEquals("its own height now", 1800, rows()["turn-0"])
        assertEquals("moved by what it grew", 0 to 1700, place())
        compose.mainClock.advanceTimeBy(2000); step()
        assertEquals("and the hold has ended", null, holds.opening)
    }

    /** The same, its row off the screen before the scroll ends: the rows that come in keep their own heights, and the hold ends. */
    @Test fun aRowThatLeavesWhileItsChangeWaitsLeavesNothingToTheNext() {
        showTurns()
        val go = List(2) { CompletableDeferred<Unit>() }
        compose.runOnIdle { scope.launch(start = CoroutineStart.UNDISPATCHED) { list.scroll { scrollBy(10f); go[0].await(); repeat(8) { scrollBy(150f) }; go[1].await() } } }
        step()
        compose.runOnIdle { scope.holdTop(holds, "turn-0"); heights[0].intValue = 900 }
        step()
        assertEquals("kept back while it scrolls", 200, rows()["turn-0"])
        go[0].complete(Unit); repeat(4) { step() }
        fun real() = rows().keys.associateWith { heights[(it as String).removePrefix("turn-").toInt()].intValue * 2 }
        assertTrue("it left the screen: ${rows()}", "turn-0" !in rows())
        assertEquals("each its own height", real(), rows())
        val at = place()
        go[1].complete(Unit); repeat(4) { step() }; compose.mainClock.advanceTimeBy(2000); step()
        assertEquals("nothing moves as the scroll ends", at, place())
        assertEquals(real(), rows())
        assertEquals("and the hold has ended", null, holds.opening)
    }
    private fun step() { compose.waitForIdle(); compose.mainClock.advanceTimeByFrame(); compose.waitForIdle() }

    /** Where the older row above the reply is; NaN when it has gone out of view (the list jumped). */
    private fun older() = compose.onAllNodesWithTag("older").fetchSemanticsNodes().firstOrNull()?.positionInRoot?.y ?: Float.NaN

    /** Scrolled up so far that the live reply shows only in the bottom padding (the list's first row is the older one above it). */
    private fun replyInThePaddingOnly() {
        spaced = true
        words.intValue = 480 // the live row about 1000 px
        show(); compose.waitForIdle()
        compose.runOnIdle { scope.launch { list.scrollToItem(1, 0) } }
        compose.waitForIdle()
        assertTrue("away from the bottom", !bottom.value)
        assertEquals("the older row is the list's first", 1, list.firstVisibleItemIndex)
        assertEquals("the live reply is still laid out, in the padding", "live-1", list.layoutInfo.visibleItemsInfo.first().key)
        compose.mainClock.autoAdvance = false
    }

    /** Re-check r2: the live reply grows below the older row you read; nothing you see moves. */
    @Test fun aReplyOnlyInTheBottomPaddingGrowsWithoutMovingTheRowAboveIt() {
        replyInThePaddingOnly()
        compose.runOnIdle { scope.launch { list.scrollToItem(1, 6) } }
        frame()
        val start = older()
        val seen = List(5) { words.intValue += 7; frame(); older() }
        assertTrue("seen before the growth: $start", !start.isNaN())
        assertEquals("the older row never moved, frame by frame", List(seen.size) { start }, seen)
    }

    /** Re-check r2: the same as a scroll ends there, the words that came in during it given then. */
    @Test fun aReplyOnlyInTheBottomPaddingCatchesUpWithoutMovingWhenTheScrollEnds() {
        replyInThePaddingOnly()
        val go = CompletableDeferred<Unit>()
        compose.runOnIdle { scope.launch(start = CoroutineStart.UNDISPATCHED) { list.scroll { scrollBy(6f); go.await() } } }
        frame()
        val start = older()
        val seen = List(3) { words.intValue += 7; frame(); older() }
        assertTrue("seen before the growth: $start", !start.isNaN())
        go.complete(Unit)
        val after = List(3) { frame(); older() }
        assertEquals("the older row never moved, frame by frame", List(seen.size + after.size) { start }, seen + after)
        assertEquals("all the words given once the scroll ended", (480 + 21) * 2, tall())
    }
}
