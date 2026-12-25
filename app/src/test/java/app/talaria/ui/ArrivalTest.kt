package app.talaria.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import app.talaria.fake.FakeHermes
import app.talaria.run.Timing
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
import org.robolectric.shadows.ShadowLooper

/** VIS-12: a card above the message box comes and goes gently, and while it moves no finger on it counts. On the screen's own clock, a frame at a time. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ArrivalTest {
    @get:Rule val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private val nav = Navigator(Screen.List)
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(400, 600, 800))
    private val felt = mutableListOf<HapticFeedbackType>()
    private val haptics = object : HapticFeedback { override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { felt += hapticFeedbackType } }
    private var tall by mutableStateOf(844)
    @After fun tearDown() { animations(true); local.close() }

    private fun animations(on: Boolean) = android.provider.Settings.Global.putFloat(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, if (on) 1f else 0f)
    private fun nodes(m: SemanticsMatcher) = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes()
    private fun has(t: String) = nodes(hasText(t, substring = true)).isNotEmpty()
    private fun hasTag(t: String) = nodes(hasTestTag(t)).isNotEmpty()
    private fun until(ms: Long = 10_000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
    private fun press(tag: String) { node(tag).performSemanticsAction(SemanticsActions.OnClick) }
    /** How much of it can be seen, in pixels. */
    private fun seen(tag: String) = nodes(hasTestTag(tag)).singleOrNull()?.boundsInRoot?.height ?: 0f
    private fun whole(tag: String) = node(tag).fetchSemanticsNode().size.height.toFloat()
    private fun posted() = local.answers.map { it.second to it.third }
    /** Time for an answer that was sent to reach the agent. */
    private fun aMoment() { ShadowLooper.idleMainLooper(); Thread.sleep(300); ShadowLooper.idleMainLooper() }

    // ---- the clock, held ----
    private fun hold() { compose.waitForIdle(); compose.mainClock.autoAdvance = false }
    private fun go() { compose.mainClock.autoAdvance = true; idle() }
    private fun frame() { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame() }
    private fun frames(done: () -> Boolean) = until { frame(); done() }
    /** Until all of the card is there: how much of it was seen, a frame at a time, and for how many ms it moved. */
    private fun grow(tag: String): List<Float> { val all = mutableListOf(seen(tag)); while (all.size < 60 && (all.size < 3 || all.last() < whole(tag))) { frame(); all += seen(tag) }; return all }
    /** Until it stands there: its last pixel, and the end of the movement a few frames later. */
    private fun settle() { while (seen("approvalCard") < whole("approvalCard")) frame(); repeat(5) { frame() } }
    private fun touch(at: Offset) { compose.onRoot().performTouchInput { click(at) } }

    private fun working(): FakeHermes.Run {
        local.newSession("Web server"); h = UiHarness("Homelab" to local, timing = timing)
        compose.setContent { CompositionLocalProvider(LocalHapticFeedback provides haptics) { TalariaTheme { Box(Modifier.fillMaxWidth().height(tall.dp)) { TalariaRoot(h.graph, nav = nav) } } } }
        until { has("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }; idle()
        compose.onNodeWithTag("composer").performTextInput("Clean up"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() && hasTag("liveLine") }
        val run = local.latestRun(); until { h.graph.runs.trackers.value.any { it.state.value.runId == run.id } }; idle(); return run
    }
    /** An approval that has just come, in its first frame, the clock held. */
    private fun coming(): FakeHermes.Run = working().also { hold(); it.approval("a1", "rm -rf build", "recursive delete"); frames { hasTag("approvalCard") } }
    /** The place where [tag] will be: the card's lower edge doesn't move, so it is told before all of it shows. */
    private fun untilTouchable(tag: String): Offset { var n = 0; while (n++ < 40) { val b = node(tag).fetchSemanticsNode().boundsInRoot; if (b.height > 60f) return b.center; frame() }; throw AssertionError("$tag never showed") }

    @Test fun anApprovalGrowsIntoPlaceInsteadOfJumping() {
        coming(); val box = node("composer").fetchSemanticsNode().boundsInRoot.top; val all = grow("approvalCard")
        assertTrue("from nothing: $all", all.first() < whole("approvalCard") / 3); assertEquals("only ever larger: $all", all.sorted(), all)
        assertTrue("in about 220 ms: $all", all.size in 10..18); assertEquals("the box stays where it is", box, node("composer").fetchSemanticsNode().boundsInRoot.top, 1f)
    }
    @Test fun aQuestionDoesToo() {
        val run = working(); hold(); run.clarify("q1", "Which host?", listOf("web-1", "web-2")); frames { hasTag("questionCard") }
        val all = grow("questionCard"); assertTrue("$all", all.first() < whole("questionCard") / 3 && all.size in 10..18)
    }
    @Test fun aMessageThatWaitsDoesToo() {
        working(); compose.onNodeWithTag("composer").performTextInput("Then restart nginx"); until { has("When it's done") }
        compose.onNodeWithText("When it's done").performClick(); idle(); hold(); press("send"); frames { hasTag("queuedChip") }
        val all = grow("queuedChip"); assertTrue("$all", all.first() < whole("queuedChip") / 2 && all.size in 8..18)
    }

    /** Not even Deny: nobody can have aimed at something that is still on its way. Settled, Deny works at once. */
    @Test fun aFingerOnItWhileItComesDoesNothing() {
        coming(); val at = untilTouchable("choice-deny"); assertTrue("it still moves", seen("approvalCard") < whole("approvalCard"))
        touch(at); frame(); aMoment(); assertEquals(emptyList<Any>(), posted()); assertTrue(hasTag("approvalCard"))
        settle()
        assertEquals(emptyList<Any>(), posted()); touch(node("choice-deny").fetchSemanticsNode().boundsInRoot.center); frame(); go(); until { posted() == listOf("a1" to "deny") }
    }
    /** ... also one that rests until it has settled. */
    @Test fun aFingerThatCameTooEarlyDoesNothingWhenItIsLifted() {
        coming(); val at = untilTouchable("choice-deny"); assertTrue(seen("approvalCard") < whole("approvalCard")); compose.onRoot().performTouchInput { down(at) }
        settle(); compose.onRoot().performTouchInput { up() }; frame(); aMoment(); assertEquals(emptyList<Any>(), posted())
        go(); touch(node("choice-deny").fetchSemanticsNode().boundsInRoot.center); until { posted() == listOf("a1" to "deny") }
    }
    /** A screen reader doesn't aim: its Deny counts from the first frame. */
    @Test fun denyFromAScreenReaderCountsAtOnce() { coming(); press("choice-deny"); frame(); go(); until { posted() == listOf("a1" to "deny") } }
    /** The pause before an Allow works begins once the card can be read, so it is no shorter than it was. */
    @Test fun anAllowWaitsItsWholeMomentAfterTheCardHasSettled() {
        coming(); while (seen("approvalCard") < whole("approvalCard")) frame()
        compose.mainClock.advanceTimeBy(540); press("choice-once"); frame(); aMoment(); assertEquals("too soon", emptyList<Any>(), posted())
        compose.mainClock.advanceTimeBy(200); press("choice-once"); frame(); go(); until { posted() == listOf("a1" to "once") }
    }
    /** The end of the command shows for a moment where the strip then lies over it: that is not having read it (SEC-1). */
    @Test fun whatIsOnlySeenWhileItComesIsNotRead() {
        val run = working(); var covered = 0; var n = 0
        for (t in 640 downTo 380 step 20) {
            tall = t; idle(); n++; val id = "a$n"; run.approval(id, (1..9).joinToString("\n") { "line $it" }, "script"); until { hasTag("approvalCard") }; idle()
            val strip = nodes(hasTestTag("stripDeny")).firstOrNull { it.layoutInfo.isPlaced && it.boundsInRoot.height > 0 }
            if (strip != null) {
                val end = nodes(hasText("line 9", substring = true) and hasAnyAncestor(hasTestTag("command"))).single(); val bottom = end.positionInRoot.y + end.size.height
                val top = node("cutStrip").fetchSemanticsNode().boundsInRoot.top; val free = SemanticsProperties.Disabled !in node("choice-once").fetchSemanticsNode().config
                assertEquals("$t: its end at $bottom, the strip from $top", bottom <= top, free)
                if (bottom > top && bottom < node("composer").fetchSemanticsNode().boundsInRoot.top) covered++
            }
            run.settle(id); until { !hasTag("approvalCard") }; idle()
        }
        assertTrue("the case was there", covered > 0)
    }

    // ---- going ----

    private fun room() = seen("aboveComposer")

    @Test fun itShrinksAwayAndIsOnlyAPictureOfItself() {
        val run = coming(); go(); val deny = node("choice-deny").fetchSemanticsNode().boundsInRoot.center; compose.onRoot().captureToImage(); hold(); val full = room()
        run.settle("a1"); frames { !hasTag("approvalCard") }
        val all = mutableListOf(room()); assertTrue("not in one jump: $all of $full", all[0] > full / 2)
        assertEquals("nothing on it can be tapped or read out", emptyList<Any>(), nodes(hasAnyAncestor(hasTestTag("aboveComposer"))).filter { it.config.any { c -> c.key == SemanticsActions.OnClick || c.key == SemanticsProperties.Text } })
        compose.onRoot().captureToImage() // drawn anew while it goes, its picture lost: the card isn't asked for it. That it can be seen: a check on the phone
        frame(); touch(deny); touch(node("aboveComposer").fetchSemanticsNode().boundsInRoot.center)
        while (all.size < 40 && all.last() > 0f) { frame(); all += room() }
        assertEquals("only ever smaller: $all", all.sortedDescending(), all); assertTrue("in about 150 ms: $all", all.size in 6..13); aMoment(); assertEquals(emptyList<Any>(), posted())
    }
    /** Two approvals: a second tap on Deny, meant for the first, doesn't deny the one that comes in its place, and the place isn't empty in between. */
    @Test fun aSecondTapDoesNotAnswerTheNextOne() {
        val run = working(); run.approval("a1", "rm -rf build", "recursive delete"); run.approval("a2", "ls /srv", "List."); until { hasTag("moreAfter") }; idle()
        val at = node("choice-deny").fetchSemanticsNode().boundsInRoot.center; hold(); touch(at); frames { has("ls /srv") && !has("rm -rf build") }
        assertTrue("no gap: ${room()}", room() > 200f); touch(at); repeat(4) { frame(); touch(at) }; aMoment(); assertEquals(listOf("a1" to "deny"), posted())
        go(); touch(node("choice-deny").fetchSemanticsNode().boundsInRoot.center); until { posted() == listOf("a1" to "deny", "a2" to "deny") }
    }
    /** Another one that comes while the last one shrinks away is its own card, from the height that is left. */
    @Test fun anotherOneThatComesWhileTheLastOneGoes() {
        val run = coming(); go(); hold(); run.settle("a1"); frames { !hasTag("approvalCard") }; repeat(3) { frame() }
        run.approval("a2", "ls /srv", "List."); frames { hasTag("approvalCard") }; assertTrue(has("ls /srv")); assertFalse(has("rm -rf build"))
        go(); assertEquals(whole("approvalCard"), seen("approvalCard"), 1f); press("choice-once"); until { posted() == listOf("a2" to "once") }
    }

    // ---- cut off, or not wanted ----

    /** Another screen while it comes, and back: it stands there, and works. */
    @Test fun itIsThereAfterAnotherScreen() {
        coming(); repeat(4) { frame() }; compose.runOnUiThread { nav.push(Screen.Settings) }; frames { has("App settings") }; compose.runOnUiThread { nav.pop() }; frames { hasTag("approvalCard") }
        assertEquals("not a second time", whole("approvalCard"), seen("approvalCard"), 1f); touch(node("choice-deny").fetchSemanticsNode().boundsInRoot.center); frame(); go(); until { posted() == listOf("a1" to "deny") }
    }
    /** The app lock while it comes: once it is open an Allow waits its moment, then works. */
    @Test fun itIsThereAfterTheAppLock() {
        coming(); repeat(4) { frame() }; compose.runOnUiThread { h.graph.locked.value = true }; repeat(3) { frame() }; compose.runOnUiThread { h.graph.locked.value = false }; go(); idle()
        assertEquals(whole("approvalCard"), seen("approvalCard"), 1f); press("choice-once"); until { posted() == listOf("a1" to "once") }
    }
    @Test fun nothingMovesWithAnimationsTurnedOff() {
        animations(false); val run = coming(); assertEquals("whole at once", whole("approvalCard"), seen("approvalCard"), 1f)
        touch(node("choice-deny").fetchSemanticsNode().boundsInRoot.center); frame(); aMoment(); assertEquals("Deny at once", listOf("a1" to "deny"), posted()); frames { !hasTag("approvalCard") }
        go(); run.approval("a2", "ls /srv", "List."); until { hasTag("approvalCard") }; idle(); hold(); run.settle("a2"); frames { !hasTag("approvalCard") }
        val then = room(); go(); assertEquals("gone at once", room(), then, 1f)
    }

    // ---- what is felt ----

    @Test fun anAllowIsFeltOnceItHasArrived() {
        coming(); go(); local.respondDelayMs = 1_500; press("choice-once"); idle(); assertEquals("only the tap", listOf(HapticFeedbackType.SegmentTick), felt)
        until { !hasTag("approvalCard") }; until { felt.size > 1 }; assertEquals(listOf(HapticFeedbackType.SegmentTick, HapticFeedbackType.Confirm), felt)
    }
    @Test fun aDenyIsFeltAsAnotherOneAndAFailureAsNeither() {
        coming(); go(); local.failResponds.set(20); press("choice-deny"); until { hasTag("answerFailed") }; idle()
        assertTrue("nothing says that it arrived: $felt", HapticFeedbackType.Reject !in felt && HapticFeedbackType.Confirm !in felt); assertEquals(2, felt.size)
        local.failResponds.set(0); press("choice-deny"); until { felt.lastOrNull() == HapticFeedbackType.Reject }; assertEquals(listOf("a1" to "deny"), posted())
    }
}
