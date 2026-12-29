package app.talaria.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import app.talaria.chat.ChatModel
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.links.SampleReply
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
import kotlin.math.abs

/**
 * A long reply ends, and the agent takes its time with the saved history. From the last word until the saved reply is in its place, and a while
 * after it, what is read stays where it is: looked at in every frame, on the screen's own clock.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class EndOfReplyTest : UiTest() {
    /** The phone's animations are off: nothing takes time, a scroll neither. */
    private var still = false
    private val pace = object : androidx.compose.ui.MotionDurationScale { override val scaleFactor get() = if (still) 0f else 1f }
    @get:Rule override val compose = androidx.compose.ui.test.junit4.createComposeRule(kotlinx.coroutines.test.StandardTestDispatcher() + pace)
    private fun animationsOff() { still = true; android.provider.Settings.Global.putFloat(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f) }
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private lateinit var s: FakeHermes.Session
    private val timing = Timing(answerGapsMs = listOf(100, 200, 400), endedGapsMs = listOf(100), reconnectBackoffMs = listOf(100, 200))
    @After fun tearDown() { local.messagesDelayMs = 0; local.close() }

    private var QUESTION = "Explain the whole setup"
    private val START = "The first line of the reply."
    private val MIDDLE = "Part 5 of the reply."
    private val END = "The very end."
    private var reply = START + "\n\n" + (1..8).joinToString("\n\n") { i -> "Part $i of the reply. " + "More words about the setup. ".repeat(12).trim() } + "\n\n" + END

    private fun nodes(m: SemanticsMatcher): List<SemanticsNode> = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes()
    private fun hasTag(t: String) = nodes(hasTestTag(t)).isNotEmpty()
    private fun settle(ms: Long = 1000) { compose.waitForIdle(); compose.mainClock.advanceTimeBy(ms); compose.waitForIdle() }
    /** Where the one piece of text that holds [t] is. Two of it, or none, is a fault of its own. */
    private fun node(t: String) = nodes(hasText(t, substring = true) and !hasTestTag("announcer")).also { assertEquals("'$t' is there once", 1, it.size) }.single()
    private fun y(t: String) = node(t).positionInRoot.y
    private fun gap() = y(START) - node(QUESTION).let { it.positionInRoot.y + it.size.height }
    private fun model() = h.graph.runs.shownBy(chatKey("agent-0", s.id)).filterIsInstance<ChatModel>().single()

    private fun hold() { compose.waitForIdle(); compose.mainClock.autoAdvance = false }
    private fun go() { compose.mainClock.autoAdvance = true; settle() }
    private fun frame() { Snapshot.sendApplyNotifications(); ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame() }

    /** A long task in a long chat, at work, with its question sent from this phone. */
    private fun working(): FakeHermes.Run {
        s = local.newSession("Web server")
        repeat(12) { i -> with(local) { s.addMessage(msg("user", "Question $i")); s.addMessage(msg("assistant", "Answer $i. " + "More words to fill the screen. ".repeat(20))) } }
        h = UiHarness("Local" to local, timing = timing); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        until { has("Web server") }; settle(); compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") && has("Answer 11.") }; settle()
        compose.onNodeWithTag("composer").performTextInput(QUESTION); compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() && hasTag("liveLine") && h.graph.runs.trackers.value.any { it.state.value.runId != null } }
        val run = local.latestRun(); run.step("c1", "df -h"); until { has("df -h") }; settle(); return run
    }
    /** Its reply, in pieces as replies come: it outgrows the screen by a few pixels at a time, and is held at its start. */
    private fun FakeHermes.Run.says(): FakeHermes.Run {
        stepDone("c1"); reply.chunked(70).forEach { delta(it); settle(40) }; until { has(END) }; settle()
        assertTrue("the reply is longer than the screen", hasTag("jumpLatest")); return this
    }
    private fun toTheEnd() { compose.onNodeWithTag("jumpLatest").performClick(); until { !hasTag("jumpLatest") }; settle() }

    private fun done(run: FakeHermes.Run): () -> Unit = { run.finish(output = reply) }

    /**
     * [end]s the task with a history that answers [late] ms late, and calls [look] in every frame until the saved reply is there ([comes]; else
     * for two seconds) and for a second more.
     */
    private fun watch(late: Long, comes: Boolean = true, end: () -> Unit, look: (String) -> Unit) {
        val m = model(); hold(); look("before"); local.messagesDelayMs = late; end()
        val task = h.graph.runs.trackers.value.single(); val from = System.currentTimeMillis(); var n = 0
        fun there() = if (comes) m.merged.isNotEmpty() else System.currentTimeMillis() - from > 2_000
        while (!there()) { assertTrue("the saved reply never came", System.currentTimeMillis() - from < 20_000); frame(); look("frame ${++n}, ended: ${task.state.value.outcome != null}"); Thread.sleep(2) }
        assertTrue("it has ended", task.state.value.outcome != null)
        repeat(60) { frame(); look("the saved reply is in its place: $comes, frame $it after") }
        go(); look("at last")
    }
    /** None of [marks] moves by more than 4 pixels, ever. */
    private fun stays(late: Long, vararg marks: String = arrayOf(QUESTION, START), comes: Boolean = true, end: () -> Unit) {
        val at = marks.associateWith { y(it) }; val moved = mutableListOf<String>()
        watch(late, comes, end) { w -> at.forEach { (t, was) -> (y(t) - was).let { if (abs(it) > 4f) moved += "$w: '$t' by $it" } } }
        assertTrue("moved in ${moved.size} frames: ${moved.take(3)} ... ${moved.takeLast(2)}", moved.isEmpty())
    }

    // ---- at its start ----

    @Test fun nothingMovesWhenTheHistoryIsThereAtOnce() { val run = working().says(); stays(0, end = done(run)) }
    @Test fun norWhenItIsATenthOfASecondLate() { val run = working().says(); stays(100, end = done(run)) }
    @Test fun norAThird() { val run = working().says(); stays(300, end = done(run)) }
    @Test fun norAWholeSecond() { val run = working().says(); stays(1_000, end = done(run)) }

    @Test fun norWithTheStepsOpen() {
        val run = working(); compose.onNodeWithTag("logHeader").let { hdr -> hdr.performClick() }; settle(); run.says(); stays(1_000, end = done(run))
    }
    @Test fun norWhenItFails() { val run = working().says(); stays(1_000) { run.finish(status = "failed", output = "", error = "The model went away", transcript = with(local) { listOf(msg("assistant", reply)) } + run.failedTurn()) } }
    @Test fun norWhenItIsStopped() { val run = working().says(); stays(1_000) { run.finish(status = "cancelled", output = "", transcript = with(local) { listOf(msg("assistant", reply)) } + run.failedTurn()) } }
    @Test fun norWhenTheHistoryNeverComes() { val run = working().says(); stays(0, comes = false) { local.messagesFail = true; run.finish(output = reply) } }
    @Test fun norWithWordsAddedToTheTask() {
        val run = working(); add("Also check the logs"); run.stepDone("c1"); run.step("c2", "du -sh /var"); until { !has("Not read yet") }; settle()
        run.stepDone("c2"); reply.chunked(70).forEach { run.delta(it); settle(40) }; until { has(END) }; settle()
        stays(1_000, QUESTION, "Also check the logs", START, end = done(run))
    }
    @Test fun norWithWordsAddedAndTheStepsOpen() {
        val run = working(); compose.onNodeWithTag("logHeader").performClick(); settle(); add("Also check the logs"); run.stepDone("c1"); run.step("c2", "du -sh /var"); until { !has("Not read yet") }; settle()
        run.stepDone("c2"); reply.chunked(70).forEach { run.delta(it); settle(40) }; until { has(END) }; settle()
        stays(1_000, QUESTION, "Also check the logs", START, end = done(run))
    }
    @Test @Config(qualifiers = "w1100dp-h800dp-land-night-xhdpi") fun norInTwoPanes() { val run = working().says(); stays(1_000, end = done(run)) }
    @Test @Config(qualifiers = "w844dp-h390dp-land-night-xhdpi") fun norSideways() { val run = working().says(); stays(1_000, end = done(run)) }

    // ---- elsewhere in it ----

    @Test fun inTheMiddleOfItNothingMoves() {
        val run = working().says(); toTheEnd(); compose.onNodeWithTag("conversation").performTouchInput { swipeDown(durationMillis = 400) }; settle(2_000)
        assertTrue(hasTag("jumpLatest")); stays(1_000, MIDDLE, START, end = done(run))
    }
    /** Down there the end is what is followed: the buttons that come under it, and the saved reply, leave it in sight. */
    @Test fun atItsEndTheEndStaysInSight() {
        val run = working().says(); toTheEnd(); val list = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot
        watch(1_000, end = done(run)) { w -> val e = node(END); val top = e.positionInRoot.y; assertTrue("$w: $top..${top + e.size.height} in $list", top >= list.top && top + e.size.height <= list.bottom) }
        assertFalse(hasTag("jumpLatest"))
    }
    @Test fun inAnOlderAnswerNothingMoves() {
        val run = working().says(); compose.onNodeWithTag("conversation").performScrollToIndex(4); settle()
        val older = (0..11).map { "Answer $it." }.first { t -> nodes(hasText(t, substring = true)).size == 1 }
        stays(1_000, older, end = done(run))
    }

    // ---- with an answer card at its end, whose buttons wake as the task ends ----

    private fun carded(): FakeHermes.Run {
        reply += "\n\n```talaria-card\ntitle: Disk on ci-1\nfact: Used | 94% of 200 GB\nbutton: Remove the old images\nbutton: Show me the list first\n```"
        val run = working(); h.write { updateSettings { it.copy(answerCards = true) } }; until { h.graph.answerCards.value }; run.says(); until { hasTag("cardRest0") }; settle(); return run
    }
    @Test fun atTheStartOfAReplyWithACardNothingMoves() { val run = carded(); stays(1_000, end = done(run)); assertTrue(hasTag("cardButton0")) }
    /** The buttons under the reply come as it ends, and move it up once; as the saved reply takes its place nothing moves. The card keeps its height all along. */
    @Test fun atItsEndTheCardStaysInSightAndStandsStill() {
        val run = carded(); toTheEnd(); val list = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot
        val tops = mutableListOf<Pair<String, Float>>(); val heights = mutableSetOf<Int>()
        watch(1_000, end = done(run)) { w ->
            val c = nodes(hasTestTag("answerCard")).also { assertEquals("$w: one card", 1, it.size) }.single(); val top = c.positionInRoot.y; tops += w to top; heights += c.size.height
            assertTrue("$w: $top..${top + c.size.height} in $list", top >= list.top && top + c.size.height <= list.bottom)
        }
        assertEquals("its height", 1, heights.size); assertTrue("live now", hasTag("cardButton0")); assertFalse(hasTag("jumpLatest"))
        val joins = tops.indexOfFirst { "in its place" in it.first }; val was = tops[joins - 1]; assertTrue(was.first, "ended: true" in was.first)
        val moved = tops.drop(joins).filter { abs(it.second - was.second) > 4f }; assertTrue("moved as it joined the history, from ${was.second}: ${moved.take(3)}", moved.isEmpty())
    }

    // ---- with a suggestion for the empty box, which gets a line higher for it as the task ends ----

    private val NEXT = "Remove the old images"
    private fun suggesting(): FakeHermes.Run {
        reply += "\n\n```talaria-card\nnext: $NEXT\n```"
        val run = working(); h.write { updateSettings { it.copy(suggestNext = true) } }; until { h.graph.suggestNext.value }; run.says(); assertFalse("only when it has ended", hasTag("suggestion")); return run
    }
    private fun boxTop() = nodes(hasTestTag("composerSurface")).single().positionInRoot.y
    /** The box did get higher, once, and by one line; [stays] and the like have looked at what is over it. */
    private fun grew(from: Float) { settle(); assertTrue("it is suggested", hasTag("suggestion")); assertEquals("a line higher", 54f, (from - boxTop()) / compose.density.density, 1f) }

    @Test fun aSuggestionMovesNothingAtItsStart() { val run = suggesting(); val was = boxTop(); stays(1_000, end = done(run)); grew(was) }
    @Test fun norWithTheHistoryThereAtOnce() { val run = suggesting(); val was = boxTop(); stays(0, end = done(run)); grew(was) }
    /** The history can't be had: nobody knows if the agent has this reply. As with a card's buttons nothing is offered then, and the box is as it was. */
    @Test fun norWithoutTheHistory() {
        val run = suggesting(); val was = boxTop(); stays(0, comes = false) { local.messagesFail = true; run.finish(output = reply) }
        settle(); assertFalse(hasTag("suggestion")); assertEquals(was, boxTop(), 1f)
    }
    @Test fun norInTheMiddleOfIt() {
        val run = suggesting(); toTheEnd(); compose.onNodeWithTag("conversation").performTouchInput { swipeDown(durationMillis = 400) }; settle(2_000)
        val was = boxTop(); assertTrue(hasTag("jumpLatest")); stays(1_000, MIDDLE, START, end = done(run)); grew(was)
    }
    @Test fun norInAnOlderAnswer() {
        val run = suggesting(); compose.onNodeWithTag("conversation").performScrollToIndex(4); settle(); val was = boxTop()
        val older = (0..11).map { "Answer $it." }.first { t -> nodes(hasText(t, substring = true)).size == 1 }; stays(1_000, older, end = done(run)); grew(was)
    }
    @Test @Config(qualifiers = "w1100dp-h800dp-land-night-xhdpi") fun norInTwoPanesWithOne() { val run = suggesting(); val was = boxTop(); stays(1_000, end = done(run)); assertTrue(hasTag("suggestion")); assertEquals(was, boxTop(), 1f) }
    @Test fun withTheAnimationsOffNeither() { animationsOff(); val run = suggesting(); val was = boxTop(); stays(300, end = done(run)); grew(was) }
    /** The box has its new height in the frame the reply ends in, not one later. */
    @Test fun theBoxGrowsInTheFrameTheReplyEndsIn() {
        val run = suggesting(); val was = boxTop(); val seen = mutableListOf<Pair<Boolean, Float>>(); watch(1_000, end = done(run)) { seen += hasTag("suggestion") to boxTop() }
        assertEquals("one height without it, one with, and one change", 1, seen.zipWithNext().count { (a, b) -> a != b }); assertTrue(seen.all { (there, top) -> there == (top < was - 4f) })
    }
    /** At its end the end stays in sight: over the box, as high as that is by then. */
    @Test fun atItsEndItStaysInSightOverTheHigherBox() {
        val run = suggesting(); toTheEnd(); val was = boxTop(); val list = compose.onNodeWithTag("conversation")
        watch(1_000, end = done(run)) { w -> val e = node(END); val top = e.positionInRoot.y; val r = list.fetchSemanticsNode().boundsInRoot; assertTrue("$w: $top..${top + e.size.height} in $r", top >= r.top && top + e.size.height <= r.bottom) }
        assertFalse(hasTag("jumpLatest")); grew(was)
    }
    /** Used, typed over, emptied: the box keeps its height, and what is read its place. */
    @Test fun norWhenItIsUsed() {
        val run = suggesting(); stays(300, end = done(run)); settle(); val at = y(START) to boxTop(); val box = compose.onNodeWithTag("composer")
        for (key in listOf("r", " ")) { box.performTextInput(key); settle(); assertEquals("typed '$key'", at, y(START) to boxTop()); box.performTextClearance(); settle(); assertEquals("emptied after '$key'", at, y(START) to boxTop()) }
    }
    /** It goes as another task starts, from another phone say: nothing moves then either. */
    @Test fun norWhenItGoes() {
        val run = suggesting(); stays(300, end = done(run)); settle(); val was = y(START); h.write { updateSettings { it.copy(suggestNext = false) } }; until { !hasTag("suggestion") }; settle(); assertEquals(was, y(START), 4f)
    }

    // ---- a finger ----

    /** While a finger moves the chat, the chat goes where the finger goes, and nowhere else. */
    @Test fun aFingerKeepsTheChat() {
        val run = working().says(); toTheEnd(); val list = compose.onNodeWithTag("conversation")
        var finger = 0f; hold(); list.performTouchInput { down(center) }; repeat(6) { list.performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, 40f)) }; frame() }
        compose.mainClock.autoAdvance = true; val was = y(START); val wrong = mutableListOf<String>(); var n = 0
        watch(300, end = done(run)) { w ->
            (y(START) - was - finger).let { if (abs(it) > 4f) wrong += "$w: by $it" }
            if (!compose.mainClock.autoAdvance && ++n <= 60) { list.performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, 5f)) }; finger += 5f }
        }
        list.performTouchInput { advanceEventTime(300); moveBy(androidx.compose.ui.geometry.Offset.Zero); up() }; settle(2_000)
        (y(START) - was - finger).let { if (abs(it) > 4f) wrong += "lifted: by $it" }
        assertTrue("${wrong.size}: ${wrong.take(3)} ... ${wrong.takeLast(2)}", wrong.isEmpty())
    }

    /** The same with a suggestion: the box doesn't grow under the finger. It does once that is lifted, and then nothing moves. */
    @Test fun aFingerKeepsTheChatAndTheBox() {
        val run = suggesting(); toTheEnd(); val list = compose.onNodeWithTag("conversation"); val task = h.graph.runs.trackers.value.single()
        var finger = 0f; hold(); list.performTouchInput { down(center) }; repeat(6) { list.performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, 40f)) }; frame() }
        compose.mainClock.autoAdvance = true; val was = y(START); val box = boxTop(); val wrong = mutableListOf<String>(); var n = 0; var over = 0
        watch(300, end = done(run)) { w ->
            (y(START) - was - finger).let { if (abs(it) > 4f) wrong += "$w: by $it" }; if (boxTop() != box || hasTag("suggestion")) wrong += "$w: the box grew under the finger"
            if (task.state.value.outcome != null) over++
            if (!compose.mainClock.autoAdvance && ++n <= 60) { list.performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, 5f)) }; finger += 5f }
        }
        assertTrue("it was looked at after the end too", over > 10)
        list.performTouchInput { advanceEventTime(300); moveBy(androidx.compose.ui.geometry.Offset.Zero); up() }; settle(2_000)
        (y(START) - was - finger).let { if (abs(it) > 4f) wrong += "lifted: by $it" }
        assertTrue("${wrong.size}: ${wrong.take(3)} ... ${wrong.takeLast(2)}", wrong.isEmpty()); grew(box)
    }

    /** A fling, let go of and watched until it has come to rest: how far it went. [end]: meanwhile. [each]: in every frame. */
    private fun fling(each: () -> Unit = {}, end: () -> Unit = {}): Float {
        val list = compose.onNodeWithTag("conversation")
        toTheEnd(); hold(); val from = y(START); list.performTouchInput { swipeDown(startY = height * 0.3f, endY = height * 0.5f, durationMillis = 60) }; repeat(3) { frame() }
        val early = y(START); end(); repeat(10) { frame(); each() }; assertTrue("it still goes", y(START) > early + 20f)
        var last: Float; var n = 0; do { last = y(START); repeat(5) { frame(); each() } } while (abs(y(START) - last) > 0.5f && n++ < 200)
        go(); return y(START) - from
    }
    /** The task ends, and the frames wait until the app knows. */
    private fun over(run: FakeHermes.Run) {
        val task = h.graph.runs.trackers.value.single(); local.messagesDelayMs = 300; run.finish(output = reply); val from = System.currentTimeMillis()
        while (task.state.value.outcome == null && System.currentTimeMillis() - from < 10_000) { ShadowLooper.idleMainLooper(); Thread.sleep(2) }; assertTrue("over, while it goes", task.state.value.outcome != null)
    }
    /** A fling goes as far as it would have gone. */
    @Test fun aFlingIsNotStopped() {
        val run = working().says(); val m = model(); val far = fling(); assertEquals("the same way", far, fling { over(run) }, 4f)
        until { m.merged.isNotEmpty() }; settle(2_000); assertTrue("and it stays there", hasTag("jumpLatest"))
    }
    /** The same with a suggestion: the box grows once the chat has come to rest, not on the way. */
    @Test fun aFlingIsNotStoppedBySuggesting() {
        val run = suggesting(); val m = model(); val box = boxTop(); val far = fling(); val seen = mutableListOf<Pair<Float, Float>>()
        assertEquals("the same way", far, fling(each = { seen += y(START) to boxTop() }) { over(run) }, 4f)
        val grown = seen.indexOfFirst { it.second != box }; if (grown >= 0) { val at = seen[(grown - 1).coerceAtLeast(0)].first; assertTrue("it grew in frame $grown of ${seen.size}, on the way: $seen", grown > 0 && seen.drop(grown).all { abs(it.first - at) <= 4f }) }
        until { m.merged.isNotEmpty() }; settle(2_000); assertTrue("and it stays there", hasTag("jumpLatest")); grew(box)
    }

    // ---- afterwards ----

    /** The room that was kept over the reply is gone once nobody can see it go. */
    @Test fun theRoomIsNotKeptForGood() {
        val run = working().says(); stays(300, end = done(run)); val kept = gap()
        val list = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot
        repeat(2) { compose.onNodeWithTag("conversation").performTouchInput { swipeUp(durationMillis = 400) }; settle(2_000) }; assertTrue("it is out of sight", y(START) < list.top)
        var n = 0; while (y(QUESTION) < list.top && n++ < 20) { compose.onNodeWithTag("conversation").performTouchInput { swipeDown(durationMillis = 600) }; settle(1_500) }
        assertTrue("$kept, then ${gap()}", gap() < kept - 40f); assertTrue("and nothing of it is remembered", model().tookOver.isEmpty())
    }
    /** In a short chat it never gets out of sight: it goes as the reader goes to the end, which moves everything anyway. */
    @Test fun theRoomGoesOnTheWayToTheEnd() {
        reply = START + "\n\n" + "More words about the setup. ".repeat(12) + "\n\n" + END; val run = working(); run.stepDone("c1"); reply.chunked(70).forEach { run.delta(it); settle(40) }; until { has(END) }; settle()
        val list = compose.onNodeWithTag("conversation"); var n = 0; while (!hasTag("jumpLatest") && n++ < 5) { list.performTouchInput { swipeDown(startY = height * 0.3f, endY = height * 0.6f, durationMillis = 600) }; settle() }
        stays(300, end = done(run)); settle(); val kept = gap(); assertTrue(hasTag("jumpLatest")); toTheEnd(); settle(2_000)
        assertTrue("the question is still in sight", y(QUESTION) > list.fetchSemanticsNode().boundsInRoot.top); assertTrue("$kept, then ${gap()}", gap() < kept - 40f)
    }

    /** "Show all" of a long question opens it downwards, from its top, whether the task still runs or has ended. */
    private fun unfolds(over: Boolean) {
        QUESTION = (1..40).joinToString("\n") { "line-$it-of-it" }; val run = working().says(); fun top() = nodes(hasText("line-1-of-it", substring = true) and !hasTestTag("announcer")).minOf { it.positionInRoot.y }
        if (over) { local.messagesFail = true; run.finish(output = reply); until { h.graph.runs.trackers.value.all { it.state.value.outcome != null } }; settle(3_000) }
        val was = top(); hold(); compose.onNodeWithTag("foldQuestion", useUnmergedTree = true).performClick(); val moved = mutableListOf<Float>()
        repeat(60) { frame(); moved += top() - was }; go(); settle(2_000); moved += top() - was
        assertTrue("it opened", has("line-20-of")); assertTrue("its top stays: ${moved.distinct().take(5)}", moved.all { abs(it) <= 4f })
    }
    @Test fun aLongQuestionUnfoldsFromItsTop() = unfolds(over = false)
    @Test fun alsoOnceItIsOver() = unfolds(over = true)
    /** ... and so does a step, in steps that were left open, while the saved history isn't there. */
    @Test fun aStepOpensFromItsTopOnceItIsOver() {
        val run = working(); compose.onNodeWithTag("logHeader").performClick(); settle(); run.says(); local.messagesFail = true; run.finish(output = reply); until { h.graph.runs.trackers.value.all { it.state.value.outcome != null } }; settle(3_000)
        fun tap() { val was = y(QUESTION); compose.onAllNodes(hasTestTag("stepChevron"), useUnmergedTree = true)[0].performClick(); settle(2_000); assertEquals("its top stays", was, y(QUESTION), 4f) }
        val a = gap(); tap(); assertTrue("it opened", gap() > a + 20f); tap(); assertTrue("closed again: $a, then ${gap()}", gap() <= a + 4f)
    }
    @Test fun aStepOpenedAndClosedLeavesNoRoom() {
        val run = working(); compose.onNodeWithTag("logHeader").performClick(); settle(); run.says(); run.finish(output = reply); until { model().merged.isNotEmpty() }; settle(3_000)
        fun tap() { compose.onAllNodes(hasTestTag("stepChevron"), useUnmergedTree = true)[0].performClick(); settle(2_000) }
        val a = gap(); tap(); assertTrue("it opened", gap() > a + 20f); tap(); assertTrue("closed again: $a, then ${gap()}", gap() <= a + 4f)
    }
    /** What was open while the task ran is part of the room that is kept: closed after it, all of its height goes. [marks]: what stands over it and under it. */
    private fun goesWithItsRoom(marks: String, first: Int) {
        fun rows() = nodes(hasTestTag(marks)).map { it.positionInRoot.y }.let { it[first + 1] - it[first] }
        val gap = gap(); val high = rows(); compose.onAllNodes(hasTestTag(marks), useUnmergedTree = true)[first].performClick(); settle(2_000); val went = high - rows()
        assertTrue("it closed: $went", went > 90f); assertTrue("$went went, and from question to reply it was $gap and is ${gap()}", gap - gap() >= went - 4f)
    }
    @Test fun aFoldedChapterLeavesNoRoom() {
        val run = working(); compose.onNodeWithTag("logHeader").performClick(); settle(); run.stepDone("c1")
        for (i in 2..12) { run.step("c$i", "cat /srv/s$i/x.kt", say = if (i % 4 == 2) "Now the part $i of it, which is looked at with care." else ""); settle(60); run.stepDone("c$i"); settle(60) }
        reply.chunked(70).forEach { run.delta(it); settle(40) }; until { has(END) }; settle(); run.finish(output = reply); until { model().merged.isNotEmpty() }; settle(3_000)
        goesWithItsRoom("chapter", first = 1)
    }
    private fun closedAfterItRan(comes: Boolean) {
        val run = working(); compose.onNodeWithTag("logHeader").performClick(); settle(); run.stepDone("c1"); run.step("c2", "uptime"); settle(); compose.onAllNodes(hasTestTag("stepChevron"), useUnmergedTree = true)[0].performClick(); settle(); run.stepDone("c2")
        reply.chunked(70).forEach { run.delta(it); settle(40) }; until { has(END) }; settle(); local.messagesFail = !comes; run.finish(output = reply)
        until { if (comes) model().merged.isNotEmpty() else h.graph.runs.trackers.value.all { it.state.value.outcome != null } }; settle(3_000); goesWithItsRoom("stepChevron", first = 0)
    }
    @Test fun aStepOpenedWhileItRanAndClosedAfter() = closedAfterItRan(comes = true)
    @Test fun norBeforeTheHistoryIsThere() = closedAfterItRan(comes = false)
    /** The steps from before the added words do as the others: one opens from its top. */
    @Test fun anEarlierStepOpensFromItsTopOnceItIsOver() {
        val run = working(); compose.onNodeWithTag("logHeader").performClick(); settle(); add("Also check the logs"); run.stepDone("c1"); run.step("c2", "du -sh /var"); until { !has("Not read yet") }; settle()
        run.stepDone("c2"); reply.chunked(70).forEach { run.delta(it); settle(40) }; until { has(END) }; settle()
        local.messagesFail = true; run.finish(output = reply); until { h.graph.runs.trackers.value.all { it.state.value.outcome != null } }; settle(3_000)
        val was = y(QUESTION); val words = y("Also check the logs"); compose.onAllNodes(hasTestTag("stepChevron"), useUnmergedTree = true)[0].performClick(); settle(2_000)
        assertTrue("it opened over the words", y("Also check the logs") > words + 20f); assertEquals("its top stays", was, y(QUESTION), 4f)
    }
    /** The saved steps have their headings and stand higher than the live ones did: the reply, out of sight below, is what gives way. */
    @Test fun readingTheOpenStepsNothingMoves() {
        val run = working(); compose.onNodeWithTag("logHeader").performClick(); settle(); run.stepDone("c1")
        for (i in 2..16) { run.step("c$i", "cat /srv/s$i/x.kt", say = if (i % 4 == 2) "Now the part $i of it, which is looked at with care." else ""); settle(60); run.stepDone("c$i"); settle(60) }
        reply.chunked(70).forEach { run.delta(it); settle(40) }; until { has(END) }; settle()
        val list = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot
        assertTrue("the reply is below", y(START) > list.bottom && y(QUESTION) > list.top - 200f); stays(300, QUESTION, end = done(run))
    }

    // ---- with the keyboard, for a reader who was at the bottom and never scrolled ----

    private var tall by mutableStateOf(862)
    /** The keyboard comes or goes, over ten frames. */
    private fun keyboard(up: Boolean) { hold(); for (i in 1..10) { tall = if (up) 862 - 34 * i else 522 + 34 * i; frame() }; go() }
    private fun overKeyboard() { h = UiHarness("Local" to local, timing = timing); compose.setContent { TalariaTheme { Box(Modifier.fillMaxWidth().height(tall.dp)) { TalariaRoot(h.graph) } } } }
    private fun say(text: String) { compose.onNodeWithTag("composer").performTextInput(text); settle(); compose.onNodeWithTag("send").performClick() }

    /** The whole reply comes as the task ends, longer than what the keyboard leaves of the screen: from its question on, with no room over it, and all of it once the keyboard goes. */
    private fun allAtOnce(late: Long) {
        s = local.newSession("Disk space on ci-1"); overKeyboard(); until { hasTag("newChat") }; settle(); compose.onNodeWithTag("newChat").performClick(); until { hasTag("composer") }; settle(); keyboard(up = true)
        say("prices"); until { local.runs.isNotEmpty() && hasTag("liveLine") && h.graph.runs.trackers.value.any { it.state.value.runId != null } }; settle(3_000)
        fun top(m: SemanticsMatcher) = nodes(m and !hasTestTag("announcer")).firstOrNull()?.positionInRoot?.y
        fun question() = top(hasText("prices"))
        fun starts() = top(hasText("Short version", substring = true))
        hold(); local.messagesDelayMs = late; val run = local.latestRun(); val r = SampleReply
        with(local) { run.finish(output = r.REPLY, transcript = listOf(toolCallMsg("w1", "web_search", "{}"), toolResultMsg("w1", "web_search", r.wrapped("web_search", r.searchJson)),
            toolCallMsg("w2", "web_extract", "{}"), toolResultMsg("w2", "web_extract", r.wrapped("web_extract", r.extractJson)), msg("assistant", r.REPLY))) }
        val at = mutableListOf<Float?>(); val from = System.currentTimeMillis(); var after = 0
        while (after < 60) { assertTrue("the saved reply never came", System.currentTimeMillis() - from < 20_000); frame(); if (starts() != null) at += question(); if (hasTag("sources")) after++; Thread.sleep(2) }
        go(); settle(2_000); at += question(); val list = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot
        assertTrue("its question is at the top and stays there: ${at.distinct()} in $list", at.all { it != null && it >= list.top && it < list.top + 80f && abs(it - at[0]!!) <= 4f })
        assertTrue("no room is kept over the reply: ${question()}, ${starts()}", starts()!! - question()!! < 400f)
        fun end() = nodes(hasTestTag("sources")).single().let { it.positionInRoot.y + it.size.height }
        assertTrue("its end is below: ${end()} in $list", end() > list.bottom)
        keyboard(up = false); settle(2_000); val whole = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot
        assertTrue("all of it is in sight: ${question()}..${end()} in $whole", question()!! > whole.top && end() < whole.bottom && end() > whole.bottom - 300f)
    }
    @Test @Config(qualifiers = "w411dp-h914dp-notnight-420dpi") fun aReplyInOnePieceStartsUnderItsQuestion() = allAtOnce(300)
    @Test @Config(qualifiers = "w411dp-h914dp-notnight-420dpi") fun alsoWithALateHistory() = allAtOnce(1_500)

    /** A chat with a few short turns, and a question sent over the keyboard, which goes and comes back. */
    private fun shortChat(question: String): FakeHermes.Run {
        s = local.newSession("Disk space on ci-1"); repeat(6) { i -> with(local) { s.addMessage(msg("user", "Question $i")); s.addMessage(msg("assistant", "Earlier $i.")) } }
        overKeyboard(); until { has("Disk space on ci-1") }; settle(); compose.onNodeWithText("Disk space on ci-1").performClick(); until { hasTag("composer") && has("Earlier 5") }; settle(); keyboard(up = true)
        say(question); until { local.runs.isNotEmpty() && hasTag("liveLine") }; settle(); keyboard(up = false); return local.latestRun()
    }
    /** Words were added over the keyboard, which then went; the task fails. */
    @Test @Config(qualifiers = "w411dp-h914dp-notnight-420dpi") fun afterTheKeyboardWentTheEndStaysInSight() = failsAfterTheKeyboard()
    @Test @Config(qualifiers = "w411dp-h914dp-notnight-420dpi") fun soItDoesWithoutAnimations() { animationsOff(); failsAfterTheKeyboard() }
    private fun failsAfterTheKeyboard() {
        val run = shortChat("Try the key"); run.delta("Trying"); until { has("Trying") }; settle(2_000); keyboard(up = true)
        say("Mind the port"); until { local.steers.isNotEmpty() && has("Mind the port") }; settle()
        keyboard(up = false)
        run.finish("failed", output = "", usage = null, error = "Error code: 401 - invalid key", transcript = emptyList()); until { h.graph.runs.trackers.value.all { it.state.value.outcome != null } }; settle(1_000); Thread.sleep(1_000); settle(3_000)
        val list = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot
        val last = nodes(hasText("may still get", substring = true) and !hasTestTag("announcer")).map { it.positionInRoot.y + it.size.height }
        assertTrue("the end is in sight: $last in $list", last.isNotEmpty() && last.last() > list.top + 10f && last.last() <= list.bottom); assertFalse(hasTag("jumpLatest"))
        fun top(t: String) = nodes(hasText(t, substring = true) and !hasTestTag("announcer")).last().positionInRoot.y
        assertTrue("no room is kept: ${top("Try the key")}, ${top("Trying")}", top("Trying") - top("Try the key") < 400f)
    }
    /** A reply outgrows what the keyboard leaves, and fits once it is gone. [scrolls]: the reader looked further up in between, and stays there. */
    private fun fitsAgain(scrolls: Boolean) {
        val words = "More words about the setup. ".repeat(12).trim(); reply = "$START\n\n$words\n\n$words\n\n$END"
        val run = shortChat(QUESTION); keyboard(up = true); reply.chunked(70).forEach { run.delta(it); settle(40) }; until { has(END) }; settle(); assertTrue("it is held at its question", hasTag("jumpLatest"))
        if (scrolls) { compose.onNodeWithTag("conversation").performTouchInput { swipeDown(startY = height * 0.3f, endY = height * 0.6f, durationMillis = 600) }; settle() }
        keyboard(up = false); settle(); assertEquals(scrolls, hasTag("jumpLatest")); val was = y(START); val m = model()
        run.finish(output = reply); until { m.merged.isNotEmpty() }; settle(3_000); assertEquals(scrolls, hasTag("jumpLatest"))
        if (scrolls) return assertEquals("the reader's place", was, y(START), 4f)
        val list = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot; val e = node(END); assertTrue("the end is in sight", e.positionInRoot.y + e.size.height <= list.bottom && y(QUESTION) > list.top)
    }
    @Test @Config(qualifiers = "w411dp-h914dp-notnight-420dpi") fun aReplyThatFitsWithoutTheKeyboardIsFollowedAgain() = fitsAgain(scrolls = false)
    @Test @Config(qualifiers = "w411dp-h914dp-notnight-420dpi") fun butAReaderWhoScrolledUpKeepsTheirPlace() = fitsAgain(scrolls = true)

    private val WORDS = "More words about the setup. ".repeat(12).trim()
    private fun FakeHermes.Run.streams(text: String, last: String) { text.chunked(70).forEach { delta(it); settle(40) }; until { has(last) }; settle() }
    /** Gone to its end by "Jump to latest", the rest of the reply is followed: also once the keyboard went, and past the whole screen. */
    private fun followedAfterTheJump() {
        val run = shortChat(QUESTION); keyboard(up = true); run.streams("$START\n\n$WORDS\n\n$WORDS\n\nHalf way.", "Half way."); assertTrue("it is held at its question", hasTag("jumpLatest"))
        toTheEnd(); keyboard(up = false); settle(); assertFalse(hasTag("jumpLatest"))
        run.streams("\n\n$WORDS\n\n$WORDS\n\n$WORDS\n\n$WORDS\n\n$WORDS\n\n$END", END)
        val list = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot; val e = node(END).let { it.positionInRoot.y + it.size.height }
        assertTrue("followed to its end: $e in $list", e <= list.bottom + 1f && !hasTag("jumpLatest"))
    }
    @Test @Config(qualifiers = "w411dp-h914dp-notnight-420dpi") fun theRestIsFollowedAfterTheJump() = followedAfterTheJump()
    @Test @Config(qualifiers = "w411dp-h914dp-notnight-420dpi") fun soItIsWithoutAnimations() { animationsOff(); followedAfterTheJump() }
    /** A place chosen in the outline stays, though the reply under it comes to fit the screen. */
    @Test @Config(qualifiers = "w411dp-h914dp-notnight-420dpi") fun aPlaceChosenInTheOutlineStays() {
        val run = shortChat(QUESTION); keyboard(up = true); run.streams("$START\n\n$WORDS\n\n$WORDS\n\n$END", END)
        compose.onNodeWithTag("jumpOutline").performClick(); until { hasTag("outline") }; settle()
        compose.onNode(hasTestTag("outlineQuestion") and hasText("Question 5")).performClick(); until { !hasTag("outline") }; settle()
        fun at() = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot.let { l -> listOf("Question 5", QUESTION).map { t -> y(t) - l.bottom } }
        val was = at(); assertTrue("the new question is still on the screen: $was", was[1] < 0f); keyboard(up = false); settle(); assertEquals("the place chosen", was, at())
    }
    /** The task ended with the keyboard up, so the room of its steps stayed. As the keyboard goes, that room doesn't keep the reply from fitting; until then nothing moves. */
    @Test @Config(qualifiers = "w411dp-h914dp-notnight-420dpi") fun theRoomThatWasKeptDoesNotKeepItFromFitting() {
        reply = "$START\n\n$WORDS\n\n$WORDS\n\n$END"; val run = shortChat(QUESTION); keyboard(up = true); run.streams(reply, END); val m = model(); val was = y(QUESTION)
        run.finish(output = reply); until { m.merged.isNotEmpty() }; settle(3_000); assertEquals("nothing moved as it ended", was, y(QUESTION), 4f)
        val kept = gap(); while (gap() > kept - 40f && tall < 862) { tall += 4; settle(100) }; settle()
        val list = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot
        assertTrue("$kept was kept, then ${gap()}", gap() < kept - 40f); assertTrue("as soon as it fits: ${y(QUESTION)} in $list", y(QUESTION) > list.top && y(QUESTION) - list.top < 100f)
    }

    // ---- 0.0.7: with words added, by a reader who isn't down to the reply, or not at its end ----

    private val ADDED = "Also check the logs"
    private fun list() = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot
    /** A slow finger, that lets go at rest: the chat goes [px] down under it, and no further. */
    private fun drag(px: Float) {
        compose.onNodeWithTag("conversation").performTouchInput { down(center); moveBy(androidx.compose.ui.geometry.Offset(0f, viewConfiguration.touchSlop + 1f)); repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(0f, px / 10)) }; advanceEventTime(300); moveBy(androidx.compose.ui.geometry.Offset.Zero); up() }; settle(2_000)
    }
    /** Up in the chat until [t] is at the top of the screen. */
    private fun upTo(t: String) {
        val l = list(); var n = 0; fun there() = nodes(hasText(t, substring = true) and !hasTestTag("announcer")).singleOrNull()?.let { it.positionInRoot.y >= l.top } == true
        while (!there() && n++ < 300) drag(l.height / 5); assertTrue("'$t' is in sight", there() && y(t) < l.bottom)
    }
    private fun below(t: String) = nodes(hasText(t, substring = true) and !hasTestTag("announcer")).all { it.positionInRoot.y >= list().bottom }
    /** Steps with some words before every fourth: saved, those are headings, and the steps stand higher than they did. */
    private fun FakeHermes.Run.steps(which: IntRange) { for (i in which) { step("c$i", "cat /srv/s$i/x.kt", say = if (i % 4 == 2) "Now the part $i of it, which is looked at with care." else ""); settle(60); stepDone("c$i"); settle(60) } }
    private fun FakeHermes.Run.replies() { reply.chunked(70).forEach { delta(it); settle(40) }; until { has(END) }; settle() }
    /** [words] are added, and read as step [next] begins: only the chat's newest rows are looked at, so no other step comes before that is seen. */
    private fun reads(run: FakeHermes.Run, words: String, next: Int) { add(words); run.steps(next..next); until { !has("Not read yet") }; settle() }
    /** Steps left open: [before] of them, the words, [after] more, and the reply. The reader is at [at]. */
    private fun addedTo(before: Int, after: Int, open: Boolean = true, at: String = QUESTION): FakeHermes.Run {
        val run = working(); if (open) { compose.onNodeWithTag("logHeader").performClick(); settle() }; run.stepDone("c1"); run.steps(2..before)
        reads(run, ADDED, before + 1); run.steps(before + 2..before + after); run.replies(); if (y(at) < list().top) upTo(at); return run
    }
    private fun stepsAfterIt(late: Long = 1_000, marks: Array<String> = arrayOf(QUESTION, ADDED)) { val run = addedTo(1, 15); assertTrue("the reply is below", below(START)); stays(late, *marks, end = done(run)) }
    @Test fun atTheQuestionTheStepsAfterTheWordsMoveNothing() = stepsAfterIt()
    @Test fun norWithTheHistoryThereAtOnceEither() = stepsAfterIt(late = 0)
    @Test fun norWithoutAnimations() { animationsOff(); stepsAfterIt() }
    @Test @Config(qualifiers = "w1100dp-h800dp-land-night-xhdpi") fun norInTwoPanesWithWords() = atTheWords()
    @Test @Config(qualifiers = "w844dp-h390dp-land-night-xhdpi") fun norSidewaysWithWords() = atTheWords()
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi", fontScale = 2f) fun norOnASmallScreenWithLargeText() = stepsAfterIt(marks = arrayOf(QUESTION))
    /** The steps before the words get their headings too: the question stays, and what is under it goes down. */
    @Test fun norTheStepsBeforeThem() { val run = addedTo(14, 2); assertTrue(below(START)); stays(1_000, QUESTION, end = done(run)) }
    @Test fun norBothOfThem() { val run = addedTo(14, 14); assertTrue(below(START)); stays(1_000, QUESTION, end = done(run)) }
    @Test fun atTheWordsNothingMoves() = atTheWords()
    private fun atTheWords() { val run = addedTo(14, 14, at = ADDED); assertTrue(below(START) && y(QUESTION) < list().top); stays(1_000, ADDED, end = done(run)) }
    /** At the last steps, with neither the question nor the words in sight and the reply just below: the reply is what stays, as without the words, not words nobody sees. */
    @Test fun atTheLastStepsTheReplyStays() {
        val run = addedTo(1, 16, at = END); if (hasTag("jumpLatest")) toTheEnd(); val last = "/srv/s17/x.kt"; upTo(last); var n = 0; while (!below(START) && n++ < 40) drag(40f)
        assertTrue("the reply is below, the words are above", below(START) && y(last) < list().bottom && y(ADDED) < list().top - 100f); stays(1_000, START, end = done(run))
    }
    /** The whole reply comes in one piece, longer than the screen, for a reader at the bottom: the question goes to the top once, and stays there. */
    @Test fun aReplyInOnePieceAfterAddedWordsStartsUnderItsQuestion() {
        val run = working(); compose.onNodeWithTag("logHeader").performClick(); settle(); run.stepDone("c1")
        for (i in 2..3) { run.step("c$i", "cat /srv/s$i/x.kt", say = "Now the part $i of it, which is looked at with care."); settle(60); run.stepDone("c$i"); settle(60) }
        reads(run, ADDED, 4); assertFalse(hasTag("jumpLatest")); val at = mutableListOf<Pair<String, Float>>(); watch(1_000, end = done(run)) { w -> y(QUESTION).let { if (at.isEmpty() || abs(at.last().second - it) > 4f) at += w to it } }
        assertTrue("once: $at", at.size == 2 && "in its place" !in at[1].first && at[1].second >= list().top)
    }
    /** Never scrolled, the steps closed: the task just outgrows the screen and is held at its question. The last of its saved turns would fit by itself; that takes nobody to the end. */
    @Test fun aReaderWhoNeverScrolledStaysAtTheQuestion() {
        QUESTION = "Explain the whole setup " + "and all of the parts it has ".repeat(9).trim(); val run = working(); run.stepDone("c1"); reads(run, ADDED, 2); run.stepDone("c2")
        reply = "$START\n\n"; run.delta(reply); settle(60)
        fun more() { val w = "More words about it all, one part more. "; run.delta(w); reply += w; settle(300) }
        var n = 0; while (y(QUESTION) > list().top + 40f && n++ < 200) more(); more(); more() // just higher than the screen
        reply = reply.trim(); settle(); assertTrue("held at its question", n < 200 && y(QUESTION) >= list().top && y(QUESTION) < list().top + 60f); stays(1_000, QUESTION, START, end = done(run))
    }
    @Test fun norWithTheStepsClosed() { val run = addedTo(14, 14, open = false); stays(1_000, QUESTION, ADDED, START, end = done(run)) }
    @Test fun norWhenThatTaskIsStopped() {
        val run = addedTo(1, 15); stays(1_000, QUESTION, ADDED) { run.finish(status = "cancelled", output = "", transcript = with(local) { listOf(msg("assistant", reply)) } + run.failedTurn()) }
    }
    /** Words added twice, the first read after some steps, the second after more. */
    private fun twice(at: String): FakeHermes.Run {
        val run = working(); compose.onNodeWithTag("logHeader").performClick(); settle(); run.stepDone("c1"); run.steps(2..7)
        reads(run, ADDED, 8); run.steps(9..15); reads(run, "And the disk", 16); run.steps(17..27); run.replies(); if (y(at) < list().top) upTo(at); return run
    }
    @Test fun norWithWordsAddedTwice() { val run = twice(QUESTION); assertTrue(below(START)); stays(1_000, QUESTION, end = done(run)) }
    @Test fun norAtTheFirstOfThem() { val run = twice(ADDED); assertTrue(below(START) && y(QUESTION) < list().top); stays(1_000, ADDED, end = done(run)) }
    @Test fun norAtTheSecond() { val run = twice("And the disk"); assertTrue(below(START) && y(ADDED) < list().top); stays(1_000, "And the disk", end = done(run)) }
    /** At the end of the chat the end stays in sight, as without the words. */
    @Test fun atTheEndItIsFollowedWithWordsToo() {
        val run = addedTo(14, 14, at = END); if (hasTag("jumpLatest")) toTheEnd(); val l = list()
        watch(1_000, end = done(run)) { w -> val e = node(END); val top = e.positionInRoot.y; assertTrue("$w: $top..${top + e.size.height} in $l", top >= l.top && top + e.size.height <= l.bottom) }; assertFalse(hasTag("jumpLatest"))
    }
    /** The finger is on the chat as the saved reply comes: the chat goes where it goes, and once lifted what was read is where the finger left it. */
    @Test fun aFingerKeepsTheQuestion() {
        val run = addedTo(14, 14); val chat = compose.onNodeWithTag("conversation"); var finger = 0f; hold(); chat.performTouchInput { down(center) }; repeat(6) { chat.performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, 20f)) }; frame() }
        compose.mainClock.autoAdvance = true; val was = y(QUESTION); val wrong = mutableListOf<String>(); var n = 0
        watch(300, end = done(run)) { w ->
            (y(QUESTION) - was - finger).let { if (abs(it) > 4f) wrong += "$w: by $it" }
            if (!compose.mainClock.autoAdvance && ++n <= 60) { chat.performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, 3f)) }; finger += 3f }
        }
        chat.performTouchInput { advanceEventTime(300); moveBy(androidx.compose.ui.geometry.Offset.Zero); up() }; settle(2_000)
        (y(QUESTION) - was - finger).let { if (abs(it) > 4f) wrong += "lifted: by $it" }; assertTrue("${wrong.size}: ${wrong.take(3)} ... ${wrong.takeLast(2)}", wrong.isEmpty())
    }
    /** The finger is at the question as the saved reply comes, and goes on until that is out of sight: what is in sight then stays as it lifts. */
    @Test fun aFingerThatWentOnLeavesTheWordsWhereTheyAre() {
        val run = addedTo(6, 14); val chat = compose.onNodeWithTag("conversation"); fun move(px: Float) = chat.performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, px)) }
        hold(); chat.performTouchInput { down(center) }; repeat(4) { move(20f); frame() }; compose.mainClock.autoAdvance = true; watch(300, end = done(run)) { }; assertTrue("still at the question", y(QUESTION) >= list().top)
        var n = 0; while (nodes(hasText(QUESTION) and !hasTestTag("announcer")).any { it.positionInRoot.y > list().top - 200f } && n++ < 200) { move(-20f); settle(20) }
        chat.performTouchInput { advanceEventTime(300); moveBy(androidx.compose.ui.geometry.Offset.Zero) }; settle(500); val was = y(ADDED); assertTrue("the words are in sight", was > list().top && was < list().bottom)
        chat.performTouchInput { up() }; val moved = mutableListOf<Float>(); hold(); repeat(60) { frame(); moved += y(ADDED) - was }; go(); settle(2_000); moved += y(ADDED) - was; assertTrue("as it lifts: ${moved.distinct().take(5)}", moved.all { abs(it) <= 4f })
    }
    /** The finger is on the chat as the saved reply comes, and the steps over the words get their headings: until it lifts the list has the row as high as it was, and nothing more than that is drawn, so nothing lies over the words. */
    @Test fun underAFingerNothingIsDrawnOverTheWords() {
        val run = addedTo(6, 14); drag(list().top - y(QUESTION)); val chat = compose.onNodeWithTag("conversation"); fun move(px: Float) = chat.performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, px)) }
        hold(); chat.performTouchInput { down(center) }; repeat(4) { move(20f); frame() }; compose.mainClock.autoAdvance = true; watch(300, end = done(run)) { }; settle()
        val l = list(); val e = node(ADDED); val from = (e.positionInRoot.y - l.top).toInt(); assertTrue("both are in sight: ${y(QUESTION)}, ${y(ADDED)} in $l", y(QUESTION) >= l.top && from + e.size.height <= l.height)
        val all = chat.captureToImage().toPixelMap(); val left = (from until from + e.size.height).flatMap { y -> (0 until 150).map { x -> all[x, y] } } // the words are on the right, and the buttons in the middle
        chat.performTouchInput { advanceEventTime(300); moveBy(androidx.compose.ui.geometry.Offset.Zero); up() }; settle(2_000)
        assertEquals("beside the words nothing is drawn: one colour", 1, left.distinct().size)
    }
    /** Never scrolled, the keyboard up until the task is over: all of its turns fit once that goes, so the end comes into sight, and what comes next is followed. */
    private fun theKeyboardGoes(long: Int, vararg words: List<String>) {
        reply = START + "\n\n" + "More words about the setup. ".repeat(long).trim() + "\n\n" + END; val run = shortChat(QUESTION); keyboard(up = true)
        until { h.graph.runs.trackers.value.any { it.state.value.runId != null } }; run.step("c1", "df -h"); until { has("df -h") }; settle(); run.stepDone("c1") // before that nothing can be added to it
        words.forEachIndexed { i, together ->
            for (w in together) { val n = local.steers.size; say(w); until { local.steers.size > n && has(w) }; settle() }
            run.step("c${i + 2}", "uptime"); settle(60); run.stepDone("c${i + 2}"); until { !has("Not read yet") }; settle() // read as that step begins, seen as it ends
        }
        run.replies(); run.finish(output = reply); until { model().merged.isNotEmpty() }; settle(3_000); assertTrue("held over the keyboard", hasTag("jumpLatest"))
        fun inSight(t: String) = node(t).let { it.positionInRoot.y >= list().top && it.positionInRoot.y + it.size.height <= list().bottom + 1f }
        keyboard(up = false); settle(2_000); for (t in listOf(QUESTION, START, END) + words.flatMap { it }) assertTrue("'$t' at ${y(t)} in ${list()}", inSight(t)); assertFalse(hasTag("jumpLatest"))
        say("The next one"); until { local.runs.size > 1 && has("The next one") }; settle(2_000); local.latestRun().delta("A short answer."); until { has("A short answer.") }; settle(2_000); assertTrue("the next is followed", inSight("A short answer."))
    }
    @Test @Config(qualifiers = "w411dp-h914dp-notnight-420dpi") fun onceTheKeyboardGoesTheEndIsInSight() = theKeyboardGoes(5, listOf(ADDED))
    @Test @Config(qualifiers = "w411dp-h914dp-notnight-420dpi") fun alsoOfALongerReply() = theKeyboardGoes(8, listOf(ADDED))
    @Test @Config(qualifiers = "w411dp-h914dp-notnight-420dpi", fontScale = 0.7f) fun alsoWithWordsAddedTwice() = theKeyboardGoes(2, listOf(ADDED), listOf("And the disk"))
    @Test @Config(qualifiers = "w411dp-h914dp-notnight-420dpi") fun alsoWithTwoReadAtOnce() = theKeyboardGoes(6, listOf(ADDED, "And the disk"))
    @Test @Config(qualifiers = "w411dp-h914dp-notnight-420dpi") fun asWithoutWords() = theKeyboardGoes(12)
    /** Once it is over the rows are rows like any other: nothing of it is remembered. */
    @Test fun afterwardsTheyAreRowsLikeAnyOther() {
        val run = addedTo(14, 14); stays(300, QUESTION, end = done(run)); val m = model(); compose.onNodeWithTag("jumpLatest").performClick(); settle(3_000); assertFalse(hasTag("jumpLatest")); assertTrue(m.tookOver.isEmpty())
        val l = list(); val e = node(END); assertTrue("the end is in sight", e.positionInRoot.y + e.size.height <= l.bottom)
    }

    /** Words nobody read, and the task ends: for a reader who went [px] up from the end, less than the words are high and more. */
    private fun unread(px: Float, late: Long = 1_000, vararg marks: String = arrayOf(START, END), end: (FakeHermes.Run) -> Unit = { it.fails() }) {
        val run = working().says(); add(ADDED); assertTrue(has("Not read yet")); if (hasTag("jumpLatest")) toTheEnd(); val at = y(END); drag(px)
        assertTrue("went up by ${y(END) - at}", y(END) - at > px - 4f); stays(late, *marks) { end(run) }
    }
    private fun FakeHermes.Run.fails() = finish(status = "failed", output = "", error = "The model went away", transcript = with(local) { listOf(msg("assistant", reply)) } + failedTurn())
    @Test fun norWithWordsNeverReadWhenItFails() = unread(80f)
    @Test fun norSomeMoreAboveTheEnd() = unread(240f)
    @Test fun norFarAboveTheEnd() = unread(700f)
    @Test fun norThenWithTheHistoryAtOnce() = unread(240f, late = 0)
    @Test fun norWhenItReadThemInItsLastWords() = unread(240f) { it.finish(output = reply) }
    /** Stopped, they are offered in a card over the box: that comes up under the chat and takes it along, as every card there does. Nothing else moves it. */
    @Test fun norWhenItIsStoppedWithWordsUnread() {
        val run = working().says(); add(ADDED); if (hasTag("jumpLatest")) toTheEnd(); drag(240f)
        fun over() = list().bottom - y(END)
        val was = over(); val moved = mutableListOf<String>()
        watch(1_000, end = { run.finish(status = "cancelled", output = "", transcript = with(local) { listOf(msg("assistant", reply)) } + run.failedTurn()) }) { w -> (over() - was).let { if (abs(it) > 4f) moved += "$w: by $it" } }
        assertTrue("${moved.size}: ${moved.take(3)}", moved.isEmpty()); assertTrue(has("Didn't reach the agent in time"))
    }
    @Test @Config(qualifiers = "w1100dp-h800dp-land-night-xhdpi") fun norInTwoPanesWithWordsUnread() = unread(240f)
    @Test @Config(qualifiers = "w844dp-h390dp-land-night-xhdpi") fun norSidewaysWithWordsUnread() = unread(240f)
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi", fontScale = 2f) fun norOnASmallScreenWithWordsUnread() = unread(240f, marks = arrayOf(END))
    /** One read, one not. */
    @Test fun norWithOneReadAndOneNot() {
        val run = addedTo(3, 13, at = END); add("And the disk"); assertTrue(has("Not read yet")); if (hasTag("jumpLatest")) toTheEnd(); drag(240f); stays(1_000, START, END) { run.fails() }
    }
    /** At the end the words stay in sight, and what is said of them. */
    @Test fun atTheEndTheWordsStayInSight() {
        val run = working().says(); add(ADDED); if (hasTag("jumpLatest")) toTheEnd(); val l = list()
        watch(1_000, end = { run.fails() }) { w -> val e = node(ADDED); val top = e.positionInRoot.y; assertTrue("$w: $top..${top + e.size.height} in $l", top >= l.top && top + e.size.height <= l.bottom) }; assertFalse(hasTag("jumpLatest"))
    }

    // ---- 0.0.9: steps left open keep the look, and so the height, they had while the task ran, for as long as they are on the screen ----

    /** Steps with some words before each: saved, those are headings, and higher. */
    private fun FakeHermes.Run.told(which: IntRange) { for (i in which) { step("c$i", "cat /srv/s$i/x.kt", say = "Now the part $i of it."); settle(60); stepDone("c$i"); settle(60) } }
    /** Up to the last step: neither the question nor the words are in sight, and the reply is just below. */
    private fun atTheLastSteps(run: FakeHermes.Run) {
        if (hasTag("jumpLatest")) toTheEnd(); val last = "/srv/s17/x.kt"; upTo(last); var n = 0; while (!below(START) && n++ < 60) drag(40f)
        assertTrue("the reply is below, the rest is above", below(START) && y(last) < list().bottom && nodes(hasText(QUESTION)).all { it.positionInRoot.y < list().top - 100f })
        stays(1_000, START, last, end = done(run))
    }
    private fun alone(): FakeHermes.Run { val run = working(); compose.onNodeWithTag("logHeader").performClick(); settle(); run.stepDone("c1"); run.steps(2..17); run.replies(); return run }
    @Test fun atTheLastStepsTheyStayToo() = atTheLastSteps(addedTo(1, 16, at = END))
    @Test fun soTheyDoWithoutAddedWords() = atTheLastSteps(alone())
    @Test @Config(qualifiers = "w844dp-h390dp-land-night-xhdpi") fun soTheyDoSideways() = atTheLastSteps(addedTo(1, 16, at = END))
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi", fontScale = 2f) fun soTheyDoOnASmallScreenWithLargeText() = atTheLastSteps(addedTo(1, 16, at = END))

    /** Four steps, words, and twelve more; the reply is below. [cut]: the question's own words are just out of sight, the rest of its bubble isn't. */
    private fun withBothInSight(cut: Boolean = true, scrolls: Boolean = true, first: FakeHermes.Run.() -> Unit = { told(2..4) }): FakeHermes.Run {
        val run = working(); compose.onNodeWithTag("logHeader").performClick(); settle(); run.stepDone("c1"); run.first(); reads(run, ADDED, 5); run.steps(6..17); run.replies()
        if (scrolls) { upTo(QUESTION); drag(list().top - y(QUESTION) + if (cut) -node(QUESTION).size.height - 4f else 12f) }
        assertTrue("the reply is below, the words are in sight: ${y(QUESTION)}, ${y(ADDED)} in ${list()}", below(START) && y(ADDED) < list().bottom - 40f && (y(QUESTION) < list().top) == (cut && scrolls)); return run
    }
    private val STEP = "/srv/s3/x.kt"
    private fun inSightNothingMoves(late: Long = 1_000) { val run = withBothInSight(); stays(late, ADDED, STEP, end = done(run)) }
    @Test fun withABitOfTheQuestionInSightTheWordsStay() = inSightNothingMoves()
    @Test fun alsoWithTheHistoryAtOnce() = inSightNothingMoves(late = 0)
    @Test fun alsoWithoutAnimations() { animationsOff(); inSightNothingMoves() }
    @Test @Config(qualifiers = "w1100dp-h800dp-land-night-xhdpi") fun alsoInTwoPanes() = inSightNothingMoves()
    @Test fun withAllOfTheQuestionInSightTheWordsStayToo() { val run = withBothInSight(cut = false); stays(1_000, QUESTION, ADDED, STEP, end = done(run)) }
    @Test fun alsoForAReaderWhoNeverScrolled() { val run = withBothInSight(scrolls = false); assertTrue(hasTag("jumpLatest")); stays(1_000, QUESTION, ADDED, STEP, end = done(run)) }
    @Test fun alsoWhenItIsStopped() {
        val run = withBothInSight(); stays(1_000, ADDED, STEP) { run.finish(status = "cancelled", output = "", transcript = with(local) { listOf(msg("assistant", reply)) } + run.failedTurn()) }
    }
    @Test fun alsoWithWordsAddedTwiceInSight() {
        val run = working(); compose.onNodeWithTag("logHeader").performClick(); settle(); run.stepDone("c1"); run.told(2..3); reads(run, ADDED, 4); run.told(5..6); reads(run, "And the disk", 7); run.steps(8..17); run.replies()
        upTo(QUESTION); drag(list().top - y(QUESTION) - node(QUESTION).size.height - 4f); assertTrue(below(START)); stays(1_000, ADDED, STEP, "/srv/s5/x.kt", end = done(run))
    }
    /** Three files read in one folder are one line once they are saved: lower than they were. */
    @Test fun alsoWithStepsThatFoldOnceTheyAreSaved() {
        val run = withBothInSight { for (i in 2..4) { with(local) { s.addMessage(toolCallMsg("c$i", "read_file", """{"path": "/srv/app/f$i.kt"}""")) }; toolStart("c$i", "read_file", "/srv/app/f$i.kt"); settle(60); with(local) { s.addMessage(toolResultMsg("c$i", "read_file", "ok")) }; toolDone("c$i", "read_file", duration = 0.2); settle(60) } }
        stays(1_000, ADDED, "/srv/app/f3.kt", end = done(run))
    }
    /** The finger is on the chat as the saved reply comes: the words go where it goes, and stay as it lifts. */
    @Test fun aFingerKeepsTheWordsInSight() {
        val run = withBothInSight(); val chat = compose.onNodeWithTag("conversation"); hold(); chat.performTouchInput { down(center) }; repeat(6) { chat.performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(0f, 6f)) }; frame() }
        compose.mainClock.autoAdvance = true; stays(300, ADDED, STEP, end = done(run)); val was = y(ADDED)
        chat.performTouchInput { advanceEventTime(300); moveBy(androidx.compose.ui.geometry.Offset.Zero); up() }; settle(2_000); assertEquals("lifted", was, y(ADDED), 4f)
    }
    /** One of them opens and closes from its top, as ever: here the first one under the words. */
    @Test fun aStepInThemOpensFromItsTop() {
        val run = withBothInSight(cut = false); stays(1_000, QUESTION, ADDED, STEP, end = done(run)); val at = listOf(QUESTION, ADDED, STEP).associateWith { y(it) }; val under = y(START)
        fun tap() { compose.onAllNodes(hasTestTag("stepChevron"), useUnmergedTree = true)[0].performClick(); settle(2_000); at.forEach { (t, was) -> assertEquals("'$t' stays", was, y(t), 4f) } }
        tap(); assertTrue("it opened: $under, ${y(START)}", y(START) > under + 20f); tap(); assertTrue("closed again", y(START) <= under + 4f)
    }
    /** Nor as the message box gets the whole screen after, and gives it back: the chat was there all along. */
    @Test fun norAsTheBoxHadTheWholeScreen() {
        val run = withBothInSight(); stays(300, ADDED, STEP, end = done(run)); settle(2_000); val was = listOf(ADDED, STEP).associateWith { y(it) }
        fun tap(t: String) { compose.onNodeWithTag(t, useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); settle(2_000) }
        tap("deskGrip"); tap("deskGrip"); assertFalse(hasTag("conversation")); tap("writingHalf"); assertTrue(hasTag("conversation"))
        val view = (compose.onAllNodes(androidx.compose.ui.test.isRoot())[0].fetchSemanticsNode().root as androidx.compose.ui.platform.ViewRootForTest).view
        compose.runOnUiThread { (view.context as androidx.activity.ComponentActivity).onBackPressedDispatcher.onBackPressed() }; settle(2_000); assertFalse(hasTag("writingDesk")); was.forEach { (t, y) -> assertEquals("'$t'", y, y(t), 1f) }; assertFalse("as they were", hasTag("chapter"))
    }
    /** At the end of the chat nobody reads them: they have their headings at once, as before. */
    @Test fun atTheEndTheyHaveTheirHeadingsAtOnce() {
        val run = alone(); if (hasTag("jumpLatest")) toTheEnd(); assertFalse(hasTag("chapter")); done(run)(); until { model().merged.isNotEmpty() }; settle(2_000); assertTrue(hasTag("chapter")); assertFalse(hasTag("jumpLatest"))
    }
    /** Out of sight and back they look as they do in the history, with their headings, and the way there is steady. */
    @Test fun scrolledAwayAndBackTheyHaveTheirHeadings() {
        val run = withBothInSight(); stays(300, ADDED, STEP, end = done(run)); settle(2_000); assertFalse("as they were", hasTag("chapter"))
        toTheEnd(); assertTrue("away", nodes(hasText(QUESTION)).isEmpty()); upTo(QUESTION); assertTrue(hasTag("chapter")); val was = y(QUESTION); settle(2_000); assertEquals(was, y(QUESTION), 1f); assertTrue(has("Now the part 3 of it."))
    }

    private fun add(text: String) {
        compose.onNodeWithTag("composer").performTextInput(text); compose.onNodeWithTag("send").performClick(); until { local.steers.isNotEmpty() && has(text) }; settle()
    }
}
