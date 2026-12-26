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

    /** A button that takes an answer says so in its next frame: none does, and none has reached the agent. */
    private fun sentNothing(why: String = "") { frame(); assertFalse("$why: a button took it", hasTag("onItsWay")); aMoment(); assertEquals(why, emptyList<Any>(), posted()) }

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
        touch(at); sentNothing(); assertTrue(hasTag("approvalCard"))
        settle()
        assertEquals(emptyList<Any>(), posted()); touch(node("choice-deny").fetchSemanticsNode().boundsInRoot.center); frame(); go(); until { posted() == listOf("a1" to "deny") }
    }
    /** ... also one that rests until it has settled. */
    @Test fun aFingerThatCameTooEarlyDoesNothingWhenItIsLifted() {
        coming(); val at = untilTouchable("choice-deny"); assertTrue(seen("approvalCard") < whole("approvalCard")); compose.onRoot().performTouchInput { down(at) }
        settle(); compose.onRoot().performTouchInput { up() }; sentNothing()
        go(); touch(node("choice-deny").fetchSemanticsNode().boundsInRoot.center); until { posted() == listOf("a1" to "deny") }
    }
    /** A screen reader doesn't aim: its Deny counts from the first frame. */
    @Test fun denyFromAScreenReaderCountsAtOnce() { coming(); press("choice-deny"); frame(); go(); until { posted() == listOf("a1" to "deny") } }
    /** The pause before an Allow works begins once the card can be read, so it is no shorter than it was. */
    @Test fun anAllowWaitsItsWholeMomentAfterTheCardHasSettled() {
        coming(); while (seen("approvalCard") < whole("approvalCard")) frame()
        compose.mainClock.advanceTimeBy(540); press("choice-once"); sentNothing("too soon")
        compose.mainClock.advanceTimeBy(200); press("choice-once"); frame(); go(); until { posted() == listOf("a1" to "once") }
    }
    /** What came behind the lock: the pause begins once the lock screen has gone, not while its wing still opens over the card. */
    @Test fun afterTheLockAnAllowWaitsUntilItCouldBeSeen() {
        val run = working(); compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; idle(); run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("approvalCard") }; idle(); idle()
        hold(); compose.runOnUiThread { h.graph.locked.value = false }; frame(); assertTrue("its wing opens over the card", hasTag("unlock")); frames { !hasTag("unlock") }
        compose.mainClock.advanceTimeBy(500); press("choice-once"); sentNothing("half a second in sight")
        compose.mainClock.advanceTimeBy(200); press("choice-once"); frame(); go(); until { posted() == listOf("a1" to "once") }
    }
    /** A finger that rests on a choice of one question, not moving, when another takes its place: it lifts from nothing. */
    @Test fun aFingerRestingOnAChoiceDoesNotAnswerTheNextQuestion() {
        val run = working(); run.clarify("q1", "Which host?", listOf("web-1", "web-2")); until { hasTag("skipQuestion") }; idle(); idle(); val at = nodes(hasText("web-1")).single().boundsInRoot.center // "Skip" comes a while after the question: before that the choices stand lower
        compose.onRoot().performTouchInput { down(at) }; run.settle("q1"); run.clarify("q2", "Delete which?", listOf("db-1", "db-2")); until { has("db-1") && hasTag("skipQuestion") }; idle(); idle()
        assertTrue("the same place", nodes(hasText("db-1")).single().boundsInRoot.let { at.y in it.top..it.bottom }); hold(); compose.onRoot().performTouchInput { up() }; sentNothing()
        go(); compose.onNodeWithText("db-1").performClick(); until { posted() == listOf("q2" to "db-1") }
    }

    // ---- what comes late to a card that stands there already ----

    /** "Skip" comes once the agent's version is known, which can be a while after the question. It moves the choices up. */
    private fun beforeSkip() { local.healthDelayMs = 2_500; val run = working(); run.clarify("q1", "Which host?", listOf("web-1", "web-2")); until { hasTag("questionCard") }; idle(); idle(); assertFalse("it isn't there yet", hasTag("skipQuestion")) }
    /** ... under a finger on its way to one of them. */
    @Test fun aFingerOnItsWayToAChoiceDoesNotSkipTheQuestion() {
        beforeSkip(); val card = nodes(hasTestTag("questionCard")).single().boundsInRoot
        hold(); frames { hasTag("skipQuestion") }; val now = nodes(hasTestTag("skipQuestion")).single().boundsInRoot; assertTrue("it came in the card", now.bottom <= card.bottom + 1f)
        assertTrue("and moved it", nodes(hasTestTag("questionCard")).single().boundsInRoot.top < card.top - 30f)
        touch(now.center); sentNothing("its first frame"); compose.mainClock.advanceTimeBy(450); touch(now.center); sentNothing("half a second")
        compose.mainClock.advanceTimeBy(200); touch(now.center); frame(); go(); until { posted() == listOf("q1" to "") }
    }
    /** Nor does what a finger meant for one choice then finds in its place, or one that rests there until all is still. */
    @Test fun noChoiceIsTakenForAnotherWhenSkipComes() {
        beforeSkip(); val at = nodes(hasText("web-1")).single().boundsInRoot.center; hold(); compose.onRoot().performTouchInput { down(at) }; frames { hasTag("skipQuestion") }
        compose.mainClock.advanceTimeBy(900); compose.onRoot().performTouchInput { up() }; sentNothing("rested")
        touch(nodes(hasText("web-2")).single().boundsInRoot.center); frame(); go(); until { posted() == listOf("q1" to "web-2") }
    }
    /** A screen reader doesn't aim: nothing waits for it. */
    @Test fun aScreenReaderAnswersWhileSkipComes() { beforeSkip(); hold(); frames { hasTag("skipQuestion") }; compose.onNodeWithText("web-2").performSemanticsAction(SemanticsActions.OnClick); frame(); go(); until { posted() == listOf("q1" to "web-2") } }
    /** A card that never comes to rest can be answered all the same: a pause that could last for ever would be worse. */
    @Test fun aCardThatKeepsMovingCanStillBeAnswered() {
        beforeSkip(); hold(); fun move() { tall = if (tall == 844) 824 else 844; repeat(12) { frame() } }
        move(); touch(nodes(hasText("web-1")).single().boundsInRoot.center); sentNothing("it has just moved")
        repeat(16) { move() }; touch(nodes(hasText("web-1")).single().boundsInRoot.center); frame(); go(); until { posted() == listOf("q1" to "web-1") }
    }
    /** Another request comes behind this one: its line in the header moves the buttons of a card that is scrolled. "Yes, always allow" then lies where Deny was. */
    private fun denyWhereAnAllowComes(desk: Boolean) {
        if (desk) tall = 420 // all of the full screen scrolls as one
        val run = working(); run.approval("a1", (1..60).joinToString("\n") { "line $it" }, "recursive delete"); until { hasTag("approvalCard") }; idle(); if (desk) { press("deskOpen"); until { hasTag("approvalDesk") }; idle() }
        node("choice-deny").performScrollTo(); idle(); idle(); press("stopAsking"); idle(); press("choice-always"); idle(); node("choice-deny").performScrollTo(); idle(); idle()
        val deny = nodes(hasTestTag("choice-deny")).single().boundsInRoot; val at = Offset(nodes(hasTestTag("confirmAlways")).single().boundsInRoot.center.x, deny.top + 4f)
        hold(); run.approval("a2", "ls /srv", "List."); frames { hasTag("moreAfter") }
        assertTrue("an Allow lies there now", nodes(hasTestTag("confirmAlways")).single().boundsInRoot.contains(at)); touch(at); sentNothing()
        touch(nodes(hasTestTag("choice-deny")).single().boundsInRoot.center); frame(); go(); until { posted() == listOf("a1" to "deny") } // and Deny doesn't wait
    }
    @Test fun aFingerOnItsWayToDenyNeverAllows() = denyWhereAnAllowComes(desk = false)
    @Test fun norOnTheFullScreen() = denyWhereAnAllowComes(desk = true)
    // ---- what the layout moves by itself ----

    private fun placeOf(tag: String) = nodes(hasTestTag(tag)).single().boundsInRoot
    private fun choice(t: String) = nodes(hasText(t)).single().boundsInRoot
    private val long = (1..60).joinToString("\n") { "line $it" }
    /** An approval that is longer than its room, read to its end: its buttons, or with [always] the last step of them, can be tapped. */
    private fun longApproval(always: Boolean, desk: Boolean = false, room: Int = 788) {
        tall = room; val run = working(); run.approval("a1", long, "recursive delete"); until { hasTag("approvalCard") }; idle(); if (desk) { press("deskOpen"); until { hasTag("approvalDesk") }; idle() }
        node("choice-deny").performScrollTo(); idle(); idle()
        if (always) { press("stopAsking"); idle(); press("choice-always"); idle(); node("choice-deny").performScrollTo(); idle(); idle() }
        toItsEnd(if (desk) "approvalDesk" else "aboveComposer")
    }
    /** A finger scrolls it down to its very end: any more room moves it then. */
    private fun toItsEnd(tag: String) { val from = placeOf(tag).center; compose.onRoot().performTouchInput { swipe(from, from - Offset(0f, 200f), 200) }; idle(); idle() }
    private fun longQuestion() { tall = 790; val run = working(); run.clarify("q1", long, listOf("web-1", "web-2", "web-3")); until { hasTag("skipQuestion") }; idle(); node("skipQuestion").performScrollTo(); idle(); idle(); toItsEnd("aboveComposer") }
    /** The card gets [by] dp more room, as when the keyboard closes or the helpers' bar goes: Android scrolls it back by that much, and all on it moves down. */
    private fun moreRoom(by: Int) { hold(); tall += by; repeat(4) { frame() } }

    private fun roomWhereDenyWas(desk: Boolean) {
        longApproval(always = true, desk = desk, room = if (desk) 340 else 788); val at = Offset(placeOf("confirmAlways").center.x, placeOf("choice-deny").center.y)
        moreRoom(56); assertTrue("an Allow lies there now", placeOf("confirmAlways").contains(at)); touch(at); sentNothing("an Allow that had just moved there")
        touch(placeOf("choice-deny").center); frame(); go(); until { posted() == listOf("a1" to "deny") } // and Deny doesn't wait
    }
    @Test fun moreRoomPutsNoAllowWhereDenyWas() = roomWhereDenyWas(desk = false)
    @Test fun norDoesItOnTheFullScreen() = roomWhereDenyWas(desk = true)
    @Test fun moreRoomTakesNoChoiceForAnother() {
        longQuestion(); val at = choice("web-2").center; moreRoom(54); val now = choice("web-1"); assertTrue("web-1 lies there", at.y in now.top - 20f..now.bottom + 20f)
        touch(Offset(now.center.x, at.y)); sentNothing("a choice that had just moved there")
    }

    /** The card moves a little, so a finger is still on the same button: neither one that was down already nor one that comes within 0.6 s counts. After that one does. */
    private fun rests(place: () -> androidx.compose.ui.geometry.Rect) {
        val was = place(); hold(); compose.onRoot().performTouchInput { down(was.center) }; moreRoom(7); assertTrue("it moved, under the finger", place().let { it.top > was.top + 10f && it.contains(was.center) })
        compose.mainClock.advanceTimeBy(900); compose.onRoot().performTouchInput { up() }; sentNothing("rested")
    }
    private fun comesAtOnce(sent: Pair<String, String>, place: () -> androidx.compose.ui.geometry.Rect) {
        moreRoom(12); touch(place().center); sentNothing("at once"); compose.mainClock.advanceTimeBy(400); touch(place().center); sentNothing("within 0.6 s")
        compose.mainClock.advanceTimeBy(250); touch(place().center); frame(); go(); until { posted() == listOf(sent) }
    }
    @Test fun aFingerThatRestsOnYesAlwaysAllow() { longApproval(always = true); rests { placeOf("confirmAlways") } }
    @Test fun aTapOnYesAlwaysAllowJustAfterItMoved() { longApproval(always = true); comesAtOnce("a1" to "always") { placeOf("confirmAlways") } }
    @Test fun aFingerThatRestsOnAllowOnce() { longApproval(always = false); rests { placeOf("choice-once") } }
    @Test fun aTapOnAllowOnceJustAfterItMoved() { longApproval(always = false); comesAtOnce("a1" to "once") { placeOf("choice-once") } }
    @Test fun aFingerThatRestsOnAChoice() { longQuestion(); rests { choice("web-2") } }
    @Test fun aTapOnAChoiceJustAfterItMoved() { longQuestion(); comesAtOnce("q1" to "web-2") { choice("web-2") } }
    @Test fun aFingerThatRestsOnSkip() { longQuestion(); rests { placeOf("skipQuestion") } }
    @Test fun aTapOnSkipJustAfterItMoved() { longQuestion(); comesAtOnce("q1" to "") { placeOf("skipQuestion") } }

    /** What the owner scrolls is where the owner put it: a tap counts as soon as the finger, or the fling it left, has stopped. */
    private fun scrolledByHand(fling: Boolean, desk: Boolean = false) {
        longApproval(always = false, desk = desk, room = if (desk) 340 else 788); hold(); val was = placeOf("choice-once").center.y
        val from = placeOf(if (desk) "approvalDesk" else "aboveComposer").center; fun finger(what: TouchInjectionScope.() -> Unit) { compose.onRoot().performTouchInput(what); frame() }
        finger { down(from) }; repeat(4) { finger { moveBy(Offset(0f, 30f)) } }; finger { advanceEventTime(300); moveBy(Offset.Zero) }; finger { up() }; frame()
        assertTrue("it was scrolled: $was, ${placeOf("choice-once")}", placeOf("choice-once").center.y > was + 20f)
        if (fling) {
            finger { down(from) }; finger { moveBy(Offset(0f, -40f)) }; finger { moveBy(Offset(0f, -30f)) }; finger { up() }; var last: Float
            do { last = placeOf("choice-once").center.y; repeat(3) { frame() } } while (placeOf("choice-once").center.y != last); assertEquals("back at its end", was, last, 1f)
        }
        touch(placeOf("choice-once").center); frame(); go(); until { posted() == listOf("a1" to "once") }
    }
    @Test fun theOwnersOwnScrollingIsNoMove() = scrolledByHand(fling = false)
    @Test fun norIsAFling() = scrolledByHand(fling = true)
    @Test fun norIsItOnTheFullScreen() = scrolledByHand(fling = false, desk = true)
    /** What isn't a finger's scrolling (a screen reader's, a button brought into view) moves the card for a finger as anything else does. */
    @Test fun whatScrollsItselfIsAMove() {
        longApproval(always = false); val from = placeOf("aboveComposer").center; compose.onRoot().performTouchInput { down(from); repeat(4) { moveBy(Offset(0f, 30f)) }; advanceEventTime(300); moveBy(Offset.Zero); up() }; idle(); idle()
        val was = placeOf("choice-once").top; node("stopAsking").performScrollTo(); compose.waitForIdle(); assertTrue("it moved", placeOf("choice-once").top < was - 20f); hold(); touch(placeOf("choice-once").center); sentNothing("it has just scrolled there")
        compose.mainClock.advanceTimeBy(700); touch(placeOf("choice-once").center); frame(); go(); until { posted() == listOf("a1" to "once") }
    }
    /** Pulled open by its header, with the finger still down as the full screen comes: a screen reader's answer counts. */
    @Test fun pulledOpenAScreenReaderCanAnswer() {
        val run = working(); run.approval("a1", "rm -rf build", "recursive delete"); until { hasTag("approvalCard") }; idle(); idle()
        node("approvalAgent").performTouchInput { down(center); repeat(8) { moveBy(Offset(0f, -20f)) } }; until { hasTag("approvalDesk") }; idle()
        runCatching { compose.onRoot().performTouchInput { up() } }; idle(); idle(); press("choice-once"); idle(); until { posted() == listOf("a1" to "once") }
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

    /** With words in the box: the row that says when they go makes room as gently, so nothing jumps, neither when a question comes nor when it goes. */
    @Test fun theRowOfTheBoxMakesRoomGently() {
        val run = working(); compose.onNodeWithTag("composer").performTextInput("Then restart nginx"); until { hasTag("queueWhen") }; idle(); val row = room(); assertTrue(row > 90f)
        hold(); run.approval("a1", "rm -rf build", "recursive delete"); frames { hasTag("approvalCard") }; val all = mutableListOf(row, room()); while (all.size < 40 && seen("approvalCard") < whole("approvalCard")) { frame(); all += room() }; repeat(5) { frame(); all += room() }
        assertTrue("never lower on the way: $all", all.zipWithNext().all { (a, b) -> b >= a - 4f }); val full = all.last(); assertTrue("no jump: $all", all.zipWithNext().all { (a, b) -> b - a < full / 3 })
        run.settle("a1"); frames { !hasTag("approvalCard") }; val back = mutableListOf(full, room()); repeat(20) { frame(); back += room() }
        assertTrue("not first higher: $back", back[1] <= full + 4f); assertTrue("no jump: $back", back.zipWithNext().all { (a, b) -> a - b < full / 3 }); assertEquals(row, back.last(), 1f)
    }
    /** The gap to the card beside it comes and goes with it: 8 dp are 16 pixels here. */
    @Test fun theGapIsNoJumpEither() {
        val run = working(); compose.onNodeWithTag("composer").performTextInput("Then restart nginx"); until { has("When it's done") }; compose.onNodeWithText("When it's done").performClick(); idle(); press("send"); until { hasTag("queuedChip") }; idle()
        val chip = room(); hold(); run.approval("a1", "rm -rf build", "recursive delete"); frames { hasTag("approvalCard") }; assertTrue("$chip, then ${room()}", room() - chip < 8f)
        settle(); assertEquals("the gap is there, after the card's own 14 dp", 28f + 16f, nodes(hasTestTag("queuedChip")).single().boundsInRoot.top - nodes(hasTestTag("approvalCard")).single().boundsInRoot.bottom, 1f)
        run.settle("a1"); frames { !hasTag("approvalCard") }; val all = mutableListOf(room()); repeat(20) { frame(); all += room() }
        assertEquals(chip, all.last(), 1f); val end = all.indexOfFirst { it == all.last() }; assertTrue("$all", all[end - 1] - all[end] < 8f)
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
        assertEquals("only ever smaller: $all", all.sortedDescending(), all); assertTrue("in about 150 ms: $all", all.size in 6..13); sentNothing()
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
        touch(node("choice-deny").fetchSemanticsNode().boundsInRoot.center); until { posted() == listOf("a1" to "deny") }; frames { !hasTag("approvalCard") }
        go(); run.approval("a2", "ls /srv", "List."); until { hasTag("approvalCard") }; idle(); hold(); run.settle("a2"); frames { !hasTag("approvalCard") }
        val then = room(); go(); assertEquals("gone at once", room(), then, 1f)
    }

    // ---- what is felt ----

    @Test fun anAllowIsFeltOnceItHasArrived() {
        val held = java.util.concurrent.CountDownLatch(1); coming(); go(); local.respondHeld.set(held); press("choice-once"); idle(); assertEquals("only the tap", listOf(HapticFeedbackType.SegmentTick), felt); held.countDown()
        until { !hasTag("approvalCard") }; until { felt.size > 1 }; assertEquals(listOf(HapticFeedbackType.SegmentTick, HapticFeedbackType.Confirm), felt)
    }
    @Test fun aDenyIsFeltAsAnotherOneAndAFailureAsNeither() {
        coming(); go(); local.failResponds.set(20); press("choice-deny"); until { hasTag("answerFailed") }; idle()
        assertTrue("nothing says that it arrived: $felt", HapticFeedbackType.Reject !in felt && HapticFeedbackType.Confirm !in felt); assertEquals(2, felt.size)
        local.failResponds.set(0); press("choice-deny"); until { felt.lastOrNull() == HapticFeedbackType.Reject }; assertEquals(listOf("a1" to "deny"), posted())
    }
}
