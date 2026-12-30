package app.talaria.ui

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.toSize
import app.talaria.chat.ChatModel
import app.talaria.data.chatKey
import app.talaria.fake.FakeHermes
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.shadows.ShadowLooper

/**
 * A long reply comes in one piece, and the saved one before the screen was drawn in between (a busy phone). Its live row never showed it: the
 * finished turn that takes that row's place is what outgrows the screen, and it is held at its question all the same (SPEC, Scrolling).
 */
class ReplyAtOnceTest : UiTest() {
    private val question = "Explain the whole setup"
    private val first = "The first line of the reply."
    private val last = "The very end."
    private val parts = (1..12).joinToString("\n\n") { "Part $it of the reply. " + "More words about the setup. ".repeat(12).trim() }
    private val long = "$first\n\n$parts\n\n$last"

    /** Where the one piece of text that holds [t] is, also what of it is off the screen. */
    private fun only(t: String): Rect {
        val all: List<SemanticsNode> = nodes(hasText(t, substring = true) and !hasTestTag("announcer"))
        assertEquals("'$t' is there once", 1, all.size)
        return Rect(all.single().positionInRoot, all.single().size.toSize())
    }
    private fun list() = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot

    private fun frame() {
        Snapshot.sendApplyNotifications()
        ShadowLooper.idleMainLooper()
        compose.mainClock.advanceTimeByFrame()
    }

    /** A question just sent in a chat that has [before] turns, and the agent at work on it. */
    private fun asked(before: Int): FakeHermes.Run {
        val s = local.newSession("Web server")
        with(local) {
            repeat(before) { i ->
                s.addMessage(msg("user", "Question $i"))
                s.addMessage(msg("assistant", "Answer $i. " + "More words to fill the screen. ".repeat(20)))
            }
        }
        h = UiHarness("Local" to local, timing = timing)
        compose.setContent { TalariaTheme { TalariaRoot(h.graph) } }
        waitFor("Web server"); idle()
        compose.onNodeWithText("Web server").performClick()
        until { hasTag("composer") && (before == 0 || has("Answer ${before - 1}.")) }; idle()
        compose.onNodeWithTag("composer").performTextInput(question)
        compose.onNodeWithTag("send").performClick()
        until { local.runs.isNotEmpty() && hasTag("liveLine") && h.graph.runs.trackers.value.any { it.state.value.runId != null } }; idle()
        return local.latestRun()
    }

    /** The task ends with [reply]. No frame is drawn until the saved reply has its place; [each] looks at every frame that shows it. */
    private fun FakeHermes.Run.endsUnseen(reply: String, each: () -> Unit = {}) {
        val model = h.graph.runs.shownBy(chatKey("agent-0", sessionId)).filterIsInstance<ChatModel>().single()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        finish(output = reply)
        val from = System.currentTimeMillis()
        while (model.merged.isEmpty()) {
            assertTrue("the saved reply never came", System.currentTimeMillis() - from < 20_000)
            ShadowLooper.idleMainLooper()
            Thread.sleep(2)
        }
        assertTrue("the task's own row is what is drawn still", hasTag("liveLine"))
        while (hasTag("liveLine")) {
            assertTrue("never drawn", System.currentTimeMillis() - from < 20_000)
            frame()
        }
        repeat(60) { each(); frame() }
        compose.mainClock.autoAdvance = true; idle()
        each()
    }

    private fun assertAtItsStart() {
        val l = list(); val q = only(question); val f = only(first)
        assertTrue("the question is at the top: $q in $l", q.top >= l.top && q.top < l.top + 60f)
        assertTrue("and the first line under it: $f in $l", f.top > q.bottom && f.bottom < l.bottom)
    }
    private fun assertAtItsEnd() {
        assertTrue("${only(last)} in ${list()}", only(last).bottom <= list().bottom)
        assertFalse(hasTag("jumpLatest"))
    }

    @Test fun itIsHeldAtItsQuestion() {
        asked(before = 12).endsUnseen(long) { assertAtItsStart() }
        assertTrue(hasTag("jumpLatest"))
    }

    /** And from there it is like any other: "Jump to latest" goes to its end. */
    @Test fun inANewChatTooAndItsEndIsOneTapAway() {
        asked(before = 0).endsUnseen(long) { assertAtItsStart() }
        compose.onNodeWithTag("jumpLatest").performClick(); idle()
        assertAtItsEnd()
    }

    @Test fun oneThatFitsStaysAtTheBottom() {
        asked(before = 12).endsUnseen("$first A short one.") {
            val l = list()
            assertTrue("all of it shows", only(question).top > l.top + 60f && only(first).bottom <= l.bottom)
        }
        assertFalse(hasTag("jumpLatest"))
    }

    /** Longer than the screen already, and its reader went to its end: the rest is followed there. */
    @Test fun aReaderAtTheEndOfALongOneStaysAtTheEnd() {
        val run = asked(before = 12)
        long.removeSuffix(last).chunked(400).forEach { run.delta(it); idle(60) }
        waitTag("jumpLatest")
        compose.onNodeWithTag("jumpLatest").performClick(); idle()
        assertFalse(hasTag("jumpLatest"))
        run.endsUnseen(long)
        assertAtItsEnd()
    }
}
