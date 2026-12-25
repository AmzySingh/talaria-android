package app.talaria.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import app.talaria.data.chatKey
import app.talaria.history.ReplyQuote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** #196, WRITE-6: the large box sends, and its title says what Send does, true at the moment of the tap. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class WriteLargeTest : WriteBoxTest() {
    private fun title() = nodes(androidx.compose.ui.test.hasTestTag("deskTitle")).single().let(::allTexts).single()
    private fun half() { tap("deskGrip"); until { hasTag("writingDesk") }; idle() }
    private fun full() { half(); tap("deskGrip"); until { !hasTag("conversation") }; idle() }
    private fun closed() { until { !hasTag("writingDesk") }; idle() }

    @Test fun aNewTaskFromTheLargeBox() {
        chat(); type("Please go through each server"); half(); assertEquals("Message to Homelab", title()); assertTrue(hasTag("send"))
        val twice = action("send"); compose.runOnUiThread { twice(); twice() }; until { local.runs.isNotEmpty() }; closed(); settle()
        assertEquals("once", listOf("Please go through each server"), local.runs.values.map { it.input }); assertEquals(0, posts("/steer")); assertEquals("", box())
    }
    @OptIn(ExperimentalTestApi::class)
    @Test fun ctrlEnterFromTheWholeScreen() {
        chat(); type("restart nginx"); full(); compose.onNodeWithTag("composer").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) } }; until { local.runs.isNotEmpty() }; closed(); assertEquals("restart nginx", local.latestRun().input)
    }
    /** While a task runs: into it, after it, after it only if it succeeds, with what waits. */
    @Test fun theTitleSaysWhereItGoes() {
        working(); type("Also the logs"); half(); assertEquals("Adds to the running task", title())
        pick("If it succeeds"); assertEquals("Waits until it succeeds", title()); pick("When it's done"); assertEquals("Waits until it's done", title())
        idle(); send(); until { live()?.queued == "Also the logs" }; closed(); assertEquals(0, posts("/steer"))
        type("and the disks"); half(); assertEquals("Adds to the running task", title()); pick("Add to what's waiting"); assertEquals("Adds to what's waiting", title())
        pick("Add now"); idle(); send(); until { local.steers.isNotEmpty() }; assertEquals(listOf("and the disks"), local.steers.toList()); closed()
    }
    /** The task ends while the box says "Adds to the running task": a tap at that moment, and one just after the title changed, sends nothing; then it does what it says. */
    @Test fun aTitleThatIsNotTrueAnyMoreSendsNothing() {
        val run = working(); type("Also the logs"); half(); late(change = { run.finish(output = "Moved.") }) { live() == null }
        compose.mainClock.autoAdvance = false; val end = System.currentTimeMillis() + 10_000; while (title() != "Message to Homelab" && System.currentTimeMillis() < end) { ShadowLooper.idleMainLooper(); compose.mainClock.advanceTimeByFrame(); Thread.sleep(3) }
        assertEquals("Message to Homelab", title()); compose.onNodeWithTag("send").performClick(); compose.mainClock.advanceTimeByFrame(); compose.mainClock.autoAdvance = true
        settle(); assertEquals(1, local.runs.size); assertEquals(0, posts("/steer")); assertEquals("Also the logs", box()); assertTrue(hasTag("writingDesk"))
        send(); until { local.runs.size == 2 }; assertEquals("Also the logs", local.latestRun().input); closed()
    }
    /** With an approval out of sight the first tap only shows it; then Send says what comes first, and Deny is one tap. */
    @Test fun withAnApprovalWaitingTheFirstTapOnlyShowsIt() {
        val run = working(); type("Also the logs"); full(); run.approval("a1", "sudo reboot", "Reboot."); until { hasTag("deskWaiting") }; idle()
        assertEquals("Answer Homelab first", title()); val twice = action("send"); compose.runOnUiThread { twice(); twice() }
        until { hasTag("conversation") && hasTag("approvalCard") }; assertTrue("half, not the ordinary box", hasTag("writingDesk")); settle(); assertEquals(0, posts("/steer")); assertTrue(local.answers.isEmpty())
        send(); until { has("Answer Homelab first. Your words are kept.") }; assertEquals("Also the logs", box()); assertTrue(hasTag("writingDesk"))
        tap("choice-deny"); until { local.answers.isNotEmpty() && !hasTag("approvalCard") }; idle(); assertEquals("Adds to the running task", title()); send(); until { local.steers.isNotEmpty() }; closed()
    }
    /** A question that comes over words for the task doesn't get them; its own answer goes from the large box, under its own title. */
    @Test fun aQuestionAndItsAnswer() {
        val run = working(); type("Also the logs"); half(); run.clarify("q1", "Which disk?", listOf("sda")); until { hasTag("questionCard") }; idle()
        assertEquals("Answer Homelab first", title()); send(); settle(); assertTrue(local.answers.isEmpty()); assertEquals(0, posts("/steer"))
        tap("ownWords"); until { box() == "" }; idle(); type("sdc"); if (!hasTag("writingDesk")) half(); assertEquals("Your answer", title()); send(); until { local.answers.isNotEmpty() }; assertEquals(listOf("q1" to "sdc"), local.answers.map { it.second to it.third })
        until { !hasTag("questionCard") }; assertEquals("Also the logs", box())
    }
    /** Not sent after all: the words and the large box stay. And words begun again and taken out by hand don't close it. */
    @Test fun whatDoesNotGoStays() {
        chat(); fun put(t: String) { compose.runOnUiThread { h.graph.drafts.setText(chatKey("agent-0", sid), t) }; idle() }
        val quote = ReplyQuote.withQuote("", "their words"); put(quote); half(); send(); until { has("Add your question about it.") }; idle(); assertTrue(hasTag("writingDesk")); assertEquals(quote, box())
        type("and mine"); put(""); assertTrue(hasTag("writingDesk")); assertTrue(local.runs.isEmpty())
    }
    /** Undo gives the ordinary box back, with the words. */
    @Test fun undoFromTheLargeBox() {
        chat(); undoOn(); type("restart nginx"); half(); send(); until { hasTag("undoSend") }; assertFalse(hasTag("writingDesk")); tap("undoSend"); idle(); assertFalse(hasTag("writingDesk")); assertEquals("restart nginx", box()); settle(2_000); assertTrue(local.runs.isEmpty())
    }
    @Test fun aCommandIsSaidAsItself() { chat(); type("/retry"); half(); assertEquals("/retry", title()); type(" that please"); assertEquals("Message to Homelab", title()) }
}
