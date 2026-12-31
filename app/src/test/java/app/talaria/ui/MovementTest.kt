package app.talaria.ui

import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import app.talaria.run.LogItem
import app.talaria.run.Moment
import app.talaria.run.Moments
import app.talaria.run.StepStatus
import app.talaria.ui.chat.LocalStepsDone
import app.talaria.ui.chat.LocalWingLanding
import app.talaria.ui.chat.UserBubble
import app.talaria.ui.chat.WorkLog
import app.talaria.ui.chat.rememberStepsDone
import app.talaria.ui.chat.rememberWingLanding
import app.talaria.ui.chat.wingLandsBeside
import app.talaria.ui.common.JustNow
import app.talaria.ui.common.LocalCovered
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.Movement
import app.talaria.ui.common.ToastHost
import app.talaria.ui.common.Toaster
import app.talaria.ui.list.UnreadDot
import app.talaria.ui.list.rememberRipple
import app.talaria.ui.theme.T
import app.talaria.ui.theme.TalariaTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.shadows.ShadowLooper

/** The small movements by themselves: each starts with its event, is drawn, ends as the screen looks without it, and moves nothing. */
class MovementTest : UiTest() {
    private val seen = java.util.Collections.synchronizedList(mutableListOf<Pair<String, Float>>())
    private val moments = Moments()
    private val toaster = Toaster()
    private var locked by mutableStateOf(false)
    private var there by mutableStateOf(true)
    private val owner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }

    @Before fun listen() { Movement.seen = { n, at -> seen += n to at }; JustNow.now = { 0 } }
    @After fun tearDown() { Movement.seen = null; JustNow.now = android.os.SystemClock::uptimeMillis; animations(true) }
    private fun animations(on: Boolean) = Settings.Global.putFloat(
        ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, if (on) 1f else 0f)
    private fun starts(name: String) = seen.toList().count { it == name to 0f }
    private fun atRest(name: String) = seen.toList().lastOrNull { it.first == name }?.second ?: 1f

    private fun show(what: @Composable () -> Unit) {
        compose.setContent { TalariaTheme { CompositionLocalProvider(LocalLocked provides locked, LocalCovered provides locked, LocalLifecycleOwner provides owner) {
            Box(Modifier.fillMaxSize().background(T.bg).testTag("all")) { if (there) what() }
        } } }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        pass(100) // from here on it listens
    }
    private fun tell(m: Moment) = compose.runOnUiThread { moments.tell(m) }
    /** With what was just changed seen first. */
    private fun pass(ms: Long) { ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
    private fun picture() = compose.onNodeWithTag("all").captureToImage().toPixelMap().buffer.toList()

    /** [event] starts [name], once; half way it is seen; after [ms] it looks as [before] it did, and nothing runs any more. */
    private fun playsOnce(name: String, ms: Long, before: List<Int>, event: () -> Unit) {
        val was = starts(name)
        event()
        pass(ms / 3)
        assertEquals("it starts", was + 1, starts(name))
        assertTrue(atRest(name) in 0.01f..0.99f)
        assertNotEquals("it is drawn", before, picture())
        pass(ms)
        assertEquals(1f, atRest(name), 0f)
        assertEquals("as without it", before, picture())
        val all = seen.size
        pass(3_000)
        assertEquals("nothing goes on", all, seen.size)
        assertEquals(was + 1, starts(name))
    }

    private fun dot() = show { val ring = rememberRipple(moments, "a/1"); Box(Modifier.padding(60.dp).testTag("dot")) { UnreadDot(ring) } }
    @Test fun aRingRoundTheDot() {
        dot()
        val rest = picture()
        val at = compose.onNodeWithTag("dot").fetchSemanticsNode().boundsInRoot
        tell(Moment.Answered("a/2"))
        tell(Moment.Accepted("a/1"))
        pass(400)
        assertEquals("another chat", 0, starts("ripple"))
        playsOnce("ripple", 340, rest) { tell(Moment.Answered("a/1")) }
        assertEquals("it takes no room", at, compose.onNodeWithTag("dot").fetchSemanticsNode().boundsInRoot)
        compose.runOnUiThread { there = false }
        pass(100)
        tell(Moment.Answered("a/1"))
        pass(100)
        compose.runOnUiThread { there = true }
        pass(500)
        assertEquals("the row came into view after it", 1, starts("ripple"))
    }
    /** What every movement has from [app.talaria.ui.common.PlaysOn]. */
    @Test fun lockedOrLeftItEndsAndNothingIsMadeUpFor() {
        dot()
        val rest = picture()
        tell(Moment.Answered("a/1"))
        pass(100)
        assertTrue(atRest("ripple") < 1f)
        compose.runOnUiThread { locked = true }
        pass(32)
        assertEquals("locked", 1f, atRest("ripple"), 0f)
        tell(Moment.Answered("a/1"))
        pass(100)
        compose.runOnUiThread { locked = false }
        pass(500)
        assertEquals("not after the lock either", 1, starts("ripple"))
        assertEquals(rest, picture())
        tell(Moment.Answered("a/1"))
        pass(100)
        assertEquals(2, starts("ripple"))
        assertTrue(atRest("ripple") < 1f)
        compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.STARTED }
        pass(32)
        assertEquals("left", 1f, atRest("ripple"), 0f)
        tell(Moment.Answered("a/1"))
        pass(100)
        compose.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        pass(500)
        assertEquals("nor as the app comes back", 2, starts("ripple"))
        animations(false)
        tell(Moment.Answered("a/1"))
        pass(500)
        assertEquals("turned off meanwhile", 2, starts("ripple"))
        assertEquals(rest, picture())
    }

    @Test fun aWingBesideSent() {
        var size by mutableStateOf(1f)
        show {
            CompositionLocalProvider(LocalWingLanding provides rememberWingLanding(moments, away = false), LocalDensity provides Density(LocalDensity.current.density, size)) {
                UserBubble("Which herbs like shade?", sentAtMs = 1_000_000, besideSent = wingLandsBeside("t1"))
            }
        }
        val rest = picture()
        val at = node("sentAt").fetchSemanticsNode().boundsInRoot
        playsOnce("wing", 320, rest) { tell(Moment.Accepted("t1")) }
        assertEquals("nothing moves for it", at, node("sentAt").fetchSemanticsNode().boundsInRoot)
        tell(Moment.Accepted("t2"))
        pass(100)
        assertEquals("not beside another message", rest, picture())
        pass(500)
        compose.runOnUiThread { size = 6f }
        pass(100)
        val big = picture()
        tell(Moment.Accepted("t1"))
        pass(100)
        assertEquals("no room: not at all", big, picture())
    }

    private fun step(id: String, how: StepStatus, unsure: Boolean = false) = LogItem.Tool(id, "terminal", "look at $id", how, unsure = unsure)
    @Test fun aTickIsDrawnOnlyWhereTheStepWasSeenAtWork() {
        var steps by mutableStateOf(listOf(step("a", StepStatus.Ok), step("b", StepStatus.Running), step("c", StepStatus.Running)))
        animations(false) // the ring of a running step turns: not looked at here
        show {
            CompositionLocalProvider(LocalStepsDone provides rememberStepsDone(moments, "t1")) {
                WorkLog(steps, running = true, title = "Working", liveLine = null, elapsed = null, open = true, onToggle = {}, isStepOpen = { false }, onToggleStep = {}, waiting = true)
            }
        }
        animations(true)
        fun ends(id: String, last: Boolean = false) = compose.runOnUiThread {
            moments.tell(Moment.StepDone("t1", id))
            steps = steps.map { if (it.id == id) step(id, StepStatus.Ok) else it }
        }
        ends("b")
        pass(60)
        assertEquals(1, starts("tick"))
        assertTrue(atRest("tick") < 1f)
        val half = picture()
        ends("c")
        pass(48)
        assertEquals("the next one ends the last", 2, starts("tick"))
        assertEquals(1, seen.toList().count { it == "tick" to 1f })
        pass(300)
        val rest = picture()
        assertNotEquals(half, rest)
        val all = seen.size
        pass(2_000)
        assertEquals(all, seen.size)
        tell(Moment.StepDone("t1", "a"))
        pass(60)
        assertEquals("one that was done when it came", rest, picture())
        pass(300)
        tell(Moment.StepDone("t2", "b"))
        pass(60)
        assertEquals("another task's", 3, starts("tick"))
        compose.runOnUiThread { there = false }
        pass(50)
        compose.runOnUiThread { there = true }
        pass(100)
        assertEquals("shown again", rest, picture())
    }

    private fun toast(font: Float = 1f) = show {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) { ToastHost(toaster) }
    }
    private fun toastDraws(name: String, ms: Long, say: () -> Unit) {
        toast()
        compose.runOnUiThread { say() }
        pass(48)
        assertEquals(1, starts(name))
        assertTrue(atRest(name) < 1f)
        val at = node("toastText").fetchSemanticsNode().boundsInRoot
        val half = picture()
        pass(ms)
        assertEquals(1f, atRest(name), 0f)
        val rest = picture()
        assertNotEquals("the mark moves", half, rest)
        assertEquals("the words don't", at, node("toastText").fetchSemanticsNode().boundsInRoot)
        val all = seen.size
        pass(500)
        assertEquals(all, seen.size)
        compose.runOnUiThread { there = false }
        pass(50)
        compose.runOnUiThread { there = true }
        pass(48)
        assertEquals("shown again: as it was", rest, picture())
        assertEquals(1, starts(name))
        compose.runOnUiThread { toaster.plain?.let { toaster.dismiss(it.id) }; toaster.pending?.let { toaster.dismiss(it.id) } }
        pass(1_000)
        animations(false)
        compose.runOnUiThread { say() }
        pass(48)
        assertEquals("all of it at once", rest, picture())
        assertEquals(1, starts(name))
    }
    @Test fun aBookmarkBesideSaved() = toastDraws("Bookmark", 240) { toaster.answerSaved(true, "Add details") {} }
    @Test fun twoSheetsBesideCopied() = toastDraws("Paper", 200) { toaster.copied() }

    @Test fun otherMessagesHaveNoMark() {
        toast()
        for (words in listOf("Already saved", "Copied 3 messages", "Saved")) {
            compose.runOnUiThread { toaster.show(words) }
            pass(1_000)
            assertTrue(has(words))
            assertFalse(words, hasTag("toastMark"))
        }
        assertTrue(seen.isEmpty())
    }
    @Test fun aSecondCopyIsNews() {
        toast()
        compose.runOnUiThread { toaster.copied() }
        pass(500)
        compose.runOnUiThread { toaster.copied() }
        pass(500)
        assertEquals(2, starts("Paper"))
    }
    /** Copied just before the app was locked: said when it opens again, as it is. */
    @Test fun whatWaitedBehindTheLockDoesntMove() {
        toast()
        compose.runOnUiThread { toaster.copied() }
        pass(48)
        assertTrue(atRest("Paper") < 1f)
        compose.runOnUiThread { locked = true }
        pass(32)
        assertEquals("locked", 1f, atRest("Paper"), 0f)
        assertFalse(hasTag("toastMark"))
        compose.runOnUiThread { toaster.copied() }
        JustNow.now = { 5_000 }
        compose.runOnUiThread { locked = false }
        pass(500)
        assertTrue(hasTag("toastMark"))
        assertEquals(1, starts("Paper"))
    }
    @Test @org.robolectric.annotation.Config(qualifiers = "w320dp-h700dp-night-xhdpi") fun withoutRoomTheWordsStandAlone() {
        toast(2f)
        compose.runOnUiThread { toaster.answerSaved(true, "Add details") {} }
        pass(500)
        assertTrue("the words are whole", node("toastText").fetchSemanticsNode().boundsInRoot.width > 0)
        assertEquals("no mark", 0, compose.onAllNodesWithTag("toastMark", useUnmergedTree = true).fetchSemanticsNodes().count { it.layoutInfo.isPlaced })
    }
}
