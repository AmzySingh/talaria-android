package app.talaria.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.talaria.fake.FakeHermes
import app.talaria.run.Timing
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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

/** #192, DEC-2 and SEC-1: a card that is cut off says so and offers Deny, never an Allow; and nothing allows a command whose end was never on screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class ApprovalReadTest {
    @get:Rule val compose = createComposeRule()
    private val local = FakeHermes()
    private lateinit var h: UiHarness
    private val timing = Timing(answerGapsMs = listOf(50, 100), endedGapsMs = listOf(50), reconnectBackoffMs = listOf(50, 100, 200), sendBackoffMs = listOf(400, 600, 800))
    @After fun tearDown() { local.close() }

    private fun nodes(m: SemanticsMatcher) = compose.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes()
    private fun has(t: String) = nodes(hasText(t, substring = true)).isNotEmpty()
    private fun hasTag(t: String) = nodes(hasTestTag(t)).isNotEmpty()
    /** It can be seen: in the tree without a place, it isn't. */
    private fun strip() = nodes(hasTestTag("stripDeny")).any { it.layoutInfo.isPlaced && it.boundsInRoot.height > 0 }
    private fun until(ms: Long = 10_000, cond: () -> Boolean) = compose.waitUntil(ms) { ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS); cond() }
    private fun idle() { compose.waitForIdle(); compose.mainClock.advanceTimeBy(800); compose.waitForIdle() }
    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
    private fun press(tag: String) { node(tag).performSemanticsAction(SemanticsActions.OnClick) }
    private fun tap(tag: String) { press(tag); idle() }
    private fun aMoment() { compose.mainClock.advanceTimeBy(50); ShadowLooper.idleMainLooper(); Thread.sleep(300); ShadowLooper.idleMainLooper() }
    private fun posted() = local.answers.map { it.third }
    private fun enabled(tag: String) = node(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) == null
    private fun state(tag: String) = node(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)
    /** Tapped with everything a finger could do: it doesn't work, says why, and nothing leaves the phone. */
    private fun refused(tag: String) {
        assertFalse("$tag is off", enabled(tag)); assertEquals("More of the command below", state(tag))
        tap(tag); aMoment(); idle(); assertEquals("$tag allows nothing", emptyList<String>(), posted())
    }
    private fun works(tag: String, answer: String) { until { enabled(tag) }; assertEquals(null, state(tag)); tap(tag); until { posted() == listOf(answer) } }

    private val long = (1..60).joinToString("\n") { n -> "line $n of a rather long script" }
    /** The screen's height in dp: less of it, as with a keyboard or a split screen. */
    private var tall by mutableStateOf(2_000)
    private fun started(scale: Float = 1f): FakeHermes.Run {
        local.newSession("Web server"); h = UiHarness("Homelab" to local, timing = timing)
        compose.setContent { val d = LocalDensity.current; CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) { TalariaTheme { Box(Modifier.fillMaxWidth().height(tall.dp)) { TalariaRoot(h.graph) } } } }
        until { has("Web server") }; idle(); compose.onNodeWithText("Web server").performClick(); until { hasTag("composer") }; idle()
        compose.onNodeWithTag("composer").performTextInput("Clean up"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }
        return local.latestRun()
    }
    private fun waiting(command: String = long, scale: Float = 1f, explained: Boolean = false): FakeHermes.Run {
        return started(scale).also { it.approval("a1", command, "recursive delete", explanation = if (explained) FakeHermes.explanation(why = "It has a reason. ".repeat(12).trim()) else null); until { hasTag("approvalCard") }; idle() }
    }
    private fun desk() { tap(if (hasTag("stripRead")) "stripRead" else "deskOpen"); until { hasTag("approvalDesk") }; idle() }
    private fun toTheEnd() { var n = 0; while (hasTag("deskMore") && n++ < 60) tap("deskMore"); assertFalse(hasTag("deskMore")) }
    private fun under(tag: String) = hasAnyAncestor(hasTestTag(tag))
    private fun texts(tag: String) = nodes(under(tag)).flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    /** The card scrolled towards its buttons, with the clock held: a frame at a time. */
    private fun down() { node("aboveComposer").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 9_000f) } }

    // ---- the strip ----

    @Test fun aCardThatIsCutSaysHowMuchMoreAndOffersDenyButNeverAnAllow() {
        waiting(); assertTrue(strip())
        assertEquals("only these can be tapped", listOf("Read it all and decide", "Deny"), texts("cutStrip").filter { "more line" !in it })
        assertEquals(2, nodes(under("cutStrip") and hasClickAction()).size)
        val strip = node("cutStrip").fetchSemanticsNode().boundsInRoot; val box = node("composer").fetchSemanticsNode().boundsInRoot
        assertTrue("above the box: $strip $box", strip.bottom <= box.top)
        val read = node("stripRead").fetchSemanticsNode().boundsInRoot; val deny = node("stripDeny").fetchSemanticsNode().boundsInRoot
        assertTrue("Deny on the right, both 48 dp", read.right <= deny.left && read.top == deny.top && read.height >= 95 && deny.height >= 95)
        // The number is right: the lines that aren't whole above the strip.
        val text = nodes(under("command") and hasText("line 60", substring = true)).single(); val laid = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        text.config[SemanticsActions.GetTextLayoutResult].action!!(laid)
        val below = (0 until laid[0].lineCount).count { text.positionInRoot.y + laid[0].getLineBottom(it) > strip.top + 1 }
        assertTrue("$below", below in 10..59); assertEquals(listOf("$below more lines"), texts("cutStrip").filter { "more line" in it })
        // Nor does the card's own Allow work under it.
        press("choice-once"); aMoment(); assertEquals(emptyList<String>(), posted())
        tap("stripDeny"); until { posted() == listOf("deny") }; until { !strip() }
    }
    /** The strip lies over the card's lower part: the card's edge goes on beside it, as strong and as wide. */
    @Test fun theCardsEdgeGoesOnBesideTheStrip() {
        waiting(); val strip = node("cutStrip").fetchSemanticsNode().boundsInRoot; val p = compose.onRoot().captureToImage().toPixelMap(); val left = strip.left.toInt(); val right = strip.right.toInt() - 1
        for (x in 0..2) for (at in listOf(left + x, right - x)) {
            assertEquals("above it, $x px in", app.talaria.ui.theme.T.askBorder, p[at, strip.top.toInt() - 20])
            assertEquals("beside it, $x px in", app.talaria.ui.theme.T.askBorder, p[at, strip.top.toInt() + 40])
        }
    }
    @Test fun readItAllOpensTheFullScreenAndAnswersNothing() {
        waiting(); tap("stripRead"); until { hasTag("approvalDesk") }; assertFalse(strip()); assertEquals(emptyList<String>(), posted())
    }
    /** Scrolled to the card's own buttons the strip goes; a tap on its way to it is no Allow. */
    @Test fun theStripGoesWhenTheCardsOwnButtonsAreInView() {
        waiting(); assertTrue(strip()); compose.mainClock.autoAdvance = false
        down(); until { compose.mainClock.advanceTimeByFrame(); !strip() }
        press("choice-once"); aMoment(); assertEquals("under the finger", emptyList<String>(), posted())
        compose.mainClock.autoAdvance = true; idle(); assertFalse(strip()); works("choice-once", "once")
    }
    @Test fun denyOnTheCardWorksAtOnceAfterTheStripToo() {
        waiting(); compose.mainClock.autoAdvance = false; down(); until { compose.mainClock.advanceTimeByFrame(); !strip() }
        press("choice-deny"); compose.mainClock.autoAdvance = true; until { posted() == listOf("deny") }
    }
    /** The strip goes when the buttons come into view, but not from under a finger: a Deny that began on it counts. */
    @Test fun aDenyThatBeganOnTheStripCounts() {
        waiting(); val at = node("stripDeny").fetchSemanticsNode().boundsInRoot.center; compose.onRoot().performTouchInput { down(at) }; down(); idle()
        assertTrue("still under the finger", hasTag("stripDeny")); compose.onRoot().performTouchInput { up() }; until { posted() == listOf("deny") }
    }
    /** A finger that rests on it when another command comes answers nothing: that one was never seen. */
    @Test fun aFingerOnTheStripWhenAnotherCommandComesAnswersNothing() {
        val run = waiting(); val p = run.pending.single(); val at = node("stripDeny").fetchSemanticsNode().boundsInRoot.center; compose.onRoot().performTouchInput { down(at) }
        val q = JsonObject(p + ("command" to JsonPrimitive(long.replace("line", "step")))); run.pending[0] = q; run.emit("approval.request", q); until { has("step 60") }; idle()
        compose.onRoot().performTouchInput { up() }; idle(); aMoment(); idle(); assertEquals(emptyList<String>(), posted()); tap("stripDeny"); until { posted() == listOf("deny") }
    }
    @Test fun aCardThatFitsHasNoStripAndWorksAsBefore() { waiting("rm -rf build"); assertFalse(strip()); works("choice-once", "once") }
    @Test @Config(qualifiers = "w640dp-h320dp-land-night-xhdpi") fun sidewaysTheStripHasDenyAndTheWayToAllOfIt() {
        waiting(); assertTrue(strip())
        for (t in listOf("stripRead", "stripDeny")) { val b = node(t).fetchSemanticsNode(); assertEquals("$t whole", b.size.height.toFloat(), b.boundsInRoot.height, 1f) }
        tap("stripDeny"); until { posted() == listOf("deny") }
    }
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun atTwiceTheTextSizeToo() {
        waiting(scale = 2f); for (t in listOf("stripRead", "stripDeny")) { val b = node(t).fetchSemanticsNode(); assertEquals("$t whole", b.size.height.toFloat(), b.boundsInRoot.height, 1f); assertTrue(b.boundsInRoot.right <= 640f) }
        tap("stripDeny"); until { posted() == listOf("deny") }
    }

    /** With a keyboard or a split screen: the strip only where its Deny is whole, else the card itself scrolls to its own. Never neither. */
    private fun inLittleRoom(scale: Float, from: Int) {
        tall = from; waiting(scale = scale); val seen = mutableListOf<String>(); var without = 0; var t = from
        while (t >= 120) {
            tall = t; idle(); val room = node("aboveComposer").fetchSemanticsNode().boundsInRoot.height; seen += "$t: $room px, strip ${strip()}"
            if (room < 100f) break // Deny itself wouldn't fit
            if (without == 0) assertFalse("$seen: nothing was read", enabled("choice-once")) // later the way to Deny goes past the command's end
            if (strip()) { val d = node("stripDeny").fetchSemanticsNode(); assertTrue("$seen: ${d.boundsInRoot}", d.boundsInRoot.height >= 95 && d.size.height <= d.boundsInRoot.height + 1) }
            else {
                if (without == 0) without = t
                node("choice-deny").performScrollTo(); idle(); val shown = node("choice-deny").fetchSemanticsNode().boundsInRoot.height; assertTrue("$seen: $shown", shown >= minOf(95f, room - 1))
                node("aboveComposer").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -20_000f) }; idle()
            }
            t -= 10
        }
        assertTrue("both ways: $seen", "strip true" in seen.first() && without > 0)
        tall = without; idle(); node("choice-deny").performScrollTo(); idle(); val at = node("choice-deny").fetchSemanticsNode().boundsInRoot.center; compose.onRoot().performTouchInput { click(at) }; until { posted() == listOf("deny") }
    }
    @Test @Config(qualifiers = "w640dp-h360dp-land-night-xhdpi") fun sidewaysWithAKeyboardDenyIsWhole() = inLittleRoom(1f, 280)
    @Test @Config(qualifiers = "w640dp-h400dp-land-night-xhdpi") fun sidewaysWithAKeyboardAndLargeTextToo() = inLittleRoom(2f, 360)
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi") fun uprightWithAKeyboardAndLargeTextToo() = inLittleRoom(2f, 420)
    /** Without a strip Allow waits all the same, and the end can be reached. */
    @Test @Config(qualifiers = "w640dp-h360dp-land-night-xhdpi") fun withoutAStripAllowWaitsForTheEndToo() {
        tall = 280; waiting(); while (strip() && tall > 120) { tall -= 10; idle() }; assertFalse("$tall", strip()); refused("choice-once"); var n = 0
        while (!enabled("choice-once") && n++ < 400) { node("aboveComposer").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 40f) }; idle() }
        assertTrue("$n", n > 5); works("choice-once", "once")
    }

    // ---- what counts as on screen ----

    /** It came behind a sheet or the lock, and was out of sight when that went: nobody has read it. */
    private fun cameBehind(cover: () -> Unit, uncover: () -> Unit) {
        tall = 844; val run = started(); cover(); run.approval("a1", "rm -rf build", "recursive delete"); until { h.graph.runs.states.value.single().prompts.isNotEmpty() }; idle(); aMoment(); idle()
        tall = 250; idle(); uncover(); until { hasTag("choice-once") }; idle(); refused("choice-once")
        tall = 844; idle(); works("choice-once", "once")
    }
    @Test fun behindASheetNothingCountsAsRead() = cameBehind(
        { compose.onNode(hasContentDescription("Saved answers")).performSemanticsAction(SemanticsActions.OnClick); until { has("Saved copies for this agent") }; idle() }, { tap("sheetWaiting"); until { !has("Saved copies for this agent") } })
    @Test fun behindTheAppLockNothingCountsAsRead() = cameBehind({ compose.runOnUiThread { h.graph.locked.value = true }; idle() }, { compose.runOnUiThread { h.graph.locked.value = false }; idle() })
    /** VIS-14: its end was where it could be read only while the lock screen still lay over it, its wing opening. */
    @Test fun behindTheOpeningLockScreenNothingCountsAsRead() {
        tall = 844; val run = started(); compose.runOnUiThread { h.graph.lock.known.value = true; h.graph.locked.value = true }; idle(); run.approval("a1", "rm -rf build", "recursive delete"); until { h.graph.runs.states.value.single().prompts.isNotEmpty() }; idle(); aMoment(); idle()
        fun frame() { androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications(); ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame() }
        compose.mainClock.autoAdvance = false; compose.runOnUiThread { h.graph.locked.value = false }; repeat(6) { frame() }; assertTrue("still covered", hasTag("unlock"))
        tall = 250; repeat(4) { frame() }; assertTrue("still covered", hasTag("unlock")); compose.mainClock.autoAdvance = true; until { !hasTag("unlock") }; idle(); refused("choice-once")
        tall = 844; idle(); works("choice-once", "once")
    }
    /** Turned, split or with a keyboard: what was read stays read, and what wasn't stays unread. */
    @Test fun anotherSizeOfTheScreenChangesNothing() {
        tall = 844; waiting(); desk(); tall = 600; idle(); refused("choice-once"); toTheEnd(); until { enabled("choice-once") }
        tall = 500; idle(); assertTrue(enabled("choice-once")); tall = 844; idle(); works("choice-once", "once")
    }

    // ---- the full screen: Allow waits for the end ----

    /** Too short to pin the buttons: the same strip, with the way to the end. */
    @Test @Config(qualifiers = "w640dp-h320dp-land-night-xhdpi") fun sidewaysTheFullScreenHasDenyInSightToo() {
        waiting(); desk(); assertEquals(listOf("Go to the end", "Deny"), texts("cutStrip").filter { "more line" !in it }); assertEquals("never an Allow", 2, nodes(under("cutStrip") and hasClickAction()).size)
        for (t in listOf("stripEnd", "stripDeny")) { val b = node(t).fetchSemanticsNode(); assertEquals("$t whole", b.size.height.toFloat(), b.boundsInRoot.height, 1f) }
        val at = node("stripDeny").fetchSemanticsNode().boundsInRoot.center; compose.onRoot().performTouchInput { click(at) }; until { posted() == listOf("deny") }
    }
    @Test @Config(qualifiers = "w640dp-h320dp-land-night-xhdpi") fun goToTheEndOnlyGoesThere() {
        waiting(); desk(); tap("stripEnd"); until { !strip() }; idle(); assertEquals(emptyList<String>(), posted()); works("choice-once", "once")
    }

    @Test fun onceWaitsForTheEndAndDenyDoesNot() {
        waiting(); desk(); assertTrue(hasTag("deskMore")); refused("choice-once"); assertTrue(enabled("choice-deny"))
        toTheEnd(); works("choice-once", "once")
    }
    @Test fun denyWorksWithNothingRead() {
        waiting(); tap("stripRead"); until { hasTag("approvalDesk") }; compose.mainClock.autoAdvance = false; press("choice-deny"); compose.mainClock.autoAdvance = true; until { posted() == listOf("deny") }
    }
    @Test fun theWiderChoicesWaitToo() {
        waiting(); desk(); tap("stopAsking"); until { hasTag("widerSays") }
        refused("choice-session"); refused("choice-always"); assertFalse("no way on to Always", hasTag("confirmAlways"))
        tap("stepBack"); toTheEnd(); tap("stopAsking"); works("choice-session", "session")
    }
    @Test fun oneSmallScrollIsNotTheEnd() { waiting(); desk(); tap("deskMore"); refused("choice-once") }
    /** Each line that says there is more is right to the last: while it shows, the end hasn't been seen; without it, it has. */
    @Test fun moreBelowAndTheWaitGoTogether() {
        waiting(); desk(); var n = 0
        while (hasTag("deskMore") && n++ < 60) { assertFalse("still more below, tap $n", enabled("choice-once")); tap("deskMore") }
        assertTrue(n > 1); until { enabled("choice-once") }; assertEquals(emptyList<String>(), posted())
    }
    /** Read once, it stays read: back up to look again changes nothing. */
    @Test fun scrollingBackUpAfterTheEndKeepsIt() {
        waiting(); desk(); toTheEnd(); repeat(4) { node("deskMiddle").performTouchInput { swipeDown() }; idle() }
        assertTrue(hasTag("deskMore")); works("choice-once", "once")
    }
    /** Another command under the same prompt was never read, whatever was read of the one before. */
    @Test fun anotherCommandStartsAgain() {
        val run = waiting(); val p = run.pending.single(); desk(); toTheEnd(); until { enabled("choice-once") }
        val q = JsonObject(p + ("command" to JsonPrimitive(long.replace("line", "step")))); run.pending[0] = q; run.emit("approval.request", q); until { has("step 60") }; idle()
        assertTrue("still on the full screen", hasTag("approvalDesk")); refused("choice-once"); toTheEnd(); works("choice-once", "once")
    }
    /** On the card too: another command under the same prompt is shown from its top, with the strip. */
    @Test fun anotherCommandOnTheCardStartsAgain() {
        val run = waiting(); val p = run.pending.single(); node("stopAsking").performScrollTo(); until { !strip() && enabled("choice-once") }
        val q = JsonObject(p + ("command" to JsonPrimitive(long.replace("line", "step")))); run.pending[0] = q; run.emit("approval.request", q); until { has("step 60") && strip() }; idle()
        refused("choice-once"); node("stopAsking").performScrollTo(); until { !strip() }; idle(); works("choice-once", "once")
    }
    @Test fun theNextPromptStartsAgain() {
        val run = waiting(); desk(); toTheEnd(); until { enabled("choice-once") }
        run.approval("a2", long.replace("line", "step"), "recursive delete"); run.settle("a1"); until { has("step 60") && strip() }; idle()
        desk(); refused("choice-once"); toTheEnd(); works("choice-once", "once"); assertEquals("a2", local.answers.single().second)
    }
    @Test fun oneVeryLongLineIsReadToItsEndToo() {
        waiting("printf " + "0123456789".repeat(400) + " | sudo tee /etc/passwd"); desk(); refused("choice-once"); toTheEnd(); works("choice-once", "once")
    }
    /** Under a long explanation even a short command may not have been seen. */
    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi") fun aLongExplanationAboveItCountsForNothing() {
        waiting("rm -rf /srv/" + "deep/".repeat(12), scale = 2f, explained = true); desk()
        // On a screen this small it is either one long page or a short pinned part: either way the end is below.
        refused("choice-once"); if (hasTag("deskMore")) toTheEnd() else { node("choice-once").performScrollTo(); idle() }
        works("choice-once", "once")
    }
    @Test fun aShortCommandNeedsNoScrolling() { waiting("rm -rf build"); desk(); assertFalse(hasTag("deskMore")); works("choice-once", "once") }
    /** Sideways it is one page: at its top the end of the command is as far away as the buttons. */
    @Test @Config(qualifiers = "w640dp-h320dp-land-night-xhdpi") fun sidewaysItWaitsAsWell() {
        waiting(); desk(); refused("choice-once"); node("choice-once").performScrollTo(); idle(); works("choice-once", "once")
    }
    /** Nothing to read: the card says that there is no command. */
    @Test fun withNoCommandAtAllItStillAnswers() { waiting(""); works("choice-once", "once") }
}
