package app.talaria.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import app.talaria.api.Prompt
import app.talaria.run.Conn
import app.talaria.run.RunError
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.ui.chat.ErrorCard
import app.talaria.ui.chat.LatestNavigation
import app.talaria.ui.common.TaskCounts
import app.talaria.ui.common.rememberTimeToAnswer
import app.talaria.ui.common.tasksWords
import app.talaria.ui.common.timeToAnswer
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

/** #191 (1.11.5): HOME-5's one way to say how long is left, and the words for a wait whose connection is lost (DEC-12). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-night-xhdpi", application = TestApp::class)
class TimeToAnswerTest : UiTest() {
    @get:Rule override val compose = mainThreadComposeRule()

    /** Asked when the phone had run for 1,000 s; [limitS]: the agent's own limit. */
    private fun asks(limitS: Double? = null, kind: Prompt.Kind = Prompt.Kind.Approval, timed: Boolean = true, atMs: Long = 1_000_000) = RunUi("l", "agent-0", "s", runId = "r", userText = "x",
        phase = if (kind == Prompt.Kind.Approval) RunPhase.WaitingApproval else RunPhase.WaitingAnswer,
        prompts = listOf(Prompt(kind, "p1", 1, timeoutS = limitS, receivedAtMs = atMs, serverTimed = timed, observedElapsedMs = 1_000_000)))
    /** [after] seconds later. */
    private fun words(s: RunUi, after: Double) = timeToAnswer(s, 5, 1_000_000 + (after * 1000).toLong(), 1_000_000 + (after * 1000).toLong())

    @Test fun theAgentsOwnLimitCountsDownInWholeMinutes() {
        val s = asks(limitS = 300.0)
        assertEquals(listOf("5 min left", "4 min left", "4 min left", "3 min left", "1 min left", "under 1 min", "under 1 min", "may have run out"),
            listOf(0.0, 0.1, 60.0, 60.1, 240.0, 240.1, 299.9, 300.0).map { words(s, it) })
    }
    /** Seen 4 minutes after it was raised (the app was closed, or the connection lost): nobody can promise the whole limit. */
    @Test fun oneSeenLateIsAGuessToo() {
        val s = asks(limitS = 300.0, atMs = 1_000_000 - 240_000)
        assertEquals(listOf("up to 5 min", "up to 4 min", "under 1 min", "may have run out"), listOf(0.0, 60.0, 250.0, 300.0).map { words(s, it) })
        assertEquals("a clock that is behind takes nothing away", "4 min left", words(asks(limitS = 300.0, atMs = 1_030_000), 60.0))
    }
    /** Stop was tapped with the approval still open: it isn't the owner's to answer any more. */
    @Test fun stoppingIsSaidBeforeWhatWasWaitedFor() {
        for (k in listOf(Prompt.Kind.Approval, Prompt.Kind.Clarify)) assertEquals("Stopping…", app.talaria.ui.chat.liveLineText(asks(kind = k).copy(stopping = true)))
    }
    @Test fun theAppsOwnGuessIsCalledSo() {
        val s = asks()
        assertEquals(listOf("up to 5 min", "up to 5 min", "up to 4 min", "up to 2 min", "up to 1 min", "under 1 min", "may have run out"),
            listOf(0.0, 59.0, 60.0, 180.1, 240.0, 240.1, 301.0).map { words(s, it) })
    }
    @Test fun withoutAKnownLimitItSaysHowLongItWaits() {
        for (s in listOf(asks(kind = Prompt.Kind.Clarify), asks(limitS = 300.0, timed = false)))
            assertEquals(listOf("now", "now", "waiting 1 min", "waiting 59 min", "waiting 1 h", "waiting 2 h"), listOf(0.0, 59.9, 60.0, 3599.0, 3600.0, 7300.0).map { words(s, it) })
        assertEquals("unknown since when", "now", words(asks(kind = Prompt.Kind.Clarify, atMs = 0), 900.0))
    }

    /** By the minute, never by the second: the words are looked up again only when they can change. */
    @Test fun itIsLookedUpOnlyWhenTheMinuteChanges() {
        var now = 1_000_000L + 100; var looks = 0; val s = asks(limitS = 300.0, atMs = System.currentTimeMillis())
        compose.mainClock.autoAdvance = false
        compose.setContent { Text(rememberTimeToAnswer(s, 5) { looks++; now }, modifier = Modifier.testTag("t")) }
        compose.mainClock.advanceTimeBy(100); compose.onNodeWithTag("t").assertTextEquals("4 min left"); val first = looks
        now += 50_000; compose.mainClock.advanceTimeBy(50_000); assertEquals("not looked at in between", first, looks)
        now += 10_500; compose.mainClock.advanceTimeBy(10_500); compose.onNodeWithTag("t").assertTextEquals("3 min left"); assertEquals(first + 1, looks)
    }

    /** DEC-12: lost while it waits, it neither works nor needs an answer now: to check, for the bar, the notice and the widget alike. */
    @Test fun aWaitOutOfReachIsToCheck() {
        val lost = asks().copy(conn = Conn.Reconnecting); val works = RunUi("w", "agent-0", "s2", runId = "r2", userText = "x", phase = RunPhase.Running)
        assertEquals("1 needs you · 1 working · 1 to check", tasksWords(listOf(works, lost, asks().copy(localId = "n"))))
        val c = TaskCounts(listOf(lost)); assertEquals(listOf(0, 0, 1), listOf(c.needYou, c.working, c.toCheck))
        assertEquals("a task that works and lost its connection still counts as working", "1 working", tasksWords(listOf(works.copy(conn = Conn.Reconnecting))))
    }

    @Test fun theCardAndTheLineAboveSayItWaitsNotThatItWorks() {
        compose.setContent { TalariaTheme { Column {
            Box(Modifier.testTag("waits")) { ErrorCard(RunError.Unreachable, "Local", waiting = true) {} }
            Box { LatestNavigation(false, asks().copy(conn = Conn.Reconnecting), true, false, Conn.Reconnecting, false, false, {}, {}, "Local") }
        } } }
        until { has("Local was waiting for you when the connection dropped.") && has("Reconnecting… Local was waiting for your answer") }
        assertFalse(has("keeps working")); assertFalse(has("still working"))
    }
    /** The control: a task that works. */
    @Test fun aTaskThatWorksStillSaysSo() {
        val works = RunUi("w", "agent-0", "s2", runId = "r2", userText = "x", phase = RunPhase.Running)
        compose.setContent { TalariaTheme { Column {
            ErrorCard(RunError.Unreachable, "Local") {}
            Box { LatestNavigation(false, works, false, false, Conn.Reconnecting, false, false, {}, {}, "Local") }
        } } }
        until { has("keeps working") }; assertTrue(has("the agent is still working"))
    }
}
