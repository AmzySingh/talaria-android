package app.talaria.home

import android.service.quicksettings.Tile
import app.talaria.api.Prompt
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.11.1 (#118): what the widget and the tile say, from the tasks the app follows and its unread chats. */
class HomeFaceTest {
    private fun task(id: String, agent: String = "a", asks: Boolean = false) = RunUi(id, agent, "s$id", runId = "r$id", userText = "restart nginx on the web server", startedAtMs = 10,
        phase = if (asks) RunPhase.WaitingApproval else RunPhase.Running,
        prompts = if (asks) listOf(Prompt(Prompt.Kind.Approval, "p$id", 1, command = "sudo systemctl restart nginx", receivedAtMs = 20)) else emptyList())

    private val tasks = listOf(
        task("asks", asks = true), task("works"),
        task("done").copy(outcome = RunPhase.Done), task("failed").copy(sendFailed = true), // not followed any more
        task("gone", agent = "removed", asks = true), // an agent no longer set up
    )
    private val unread = setOf("a/s1", "a/s2", "removed/s3")

    @Test fun itCountsWhatWaitsAndNeverSaysWhatItIs() {
        val f = homeFace(tasks, unread, setOf("a"), lockOn = false)
        assertEquals(HomeFace(private = false, needYou = 1, working = 1, toRead = 2), f)
        assertEquals("1 needs you", f.headline)
        assertEquals("2 to read · 1 working", f.detail)
        assertEquals("Talaria. 1 needs you. 2 to read · 1 working", f.spoken)
        assertTrue(f.wingsOpen); assertTrue(f.announces); assertTrue("gold", f.urgent)
        for (words in listOf(f.headline, f.detail, f.spoken)) assertFalse(words, "nginx" in words || "web server" in words)
        assertEquals("2 need you", homeFace(listOf(task("x", asks = true), task("y", asks = true)), emptySet(), setOf("a"), false).headline)
        assertEquals("1 to read", homeFace(emptyList(), setOf("a/s1"), setOf("a"), false).headline)
    }

    /** AND-8: a task the app stopped following, or whose agent restarted, isn't working as far as anyone knows. */
    @Test fun aTaskNobodyFollowsIsSomethingToCheckNotWorking() {
        val lost = task("lost").copy(parked = true); val restarted = task("restarted").copy(phase = RunPhase.Unknown)
        val f = homeFace(listOf(lost), emptySet(), setOf("a"), lockOn = false)
        assertEquals(HomeFace(private = false, toCheck = 1), f)
        assertEquals("1 to check", f.headline); assertEquals("", f.detail); assertFalse("gold is only for what needs the owner", f.urgent)
        assertTrue(f.wingsOpen); assertTrue(f.announces)
        val all = homeFace(listOf(lost, restarted, task("works"), task("asks", asks = true)), setOf("a/s1"), setOf("a"), lockOn = false)
        assertEquals("1 needs you", all.headline)
        assertEquals("2 to check · 1 to read · 1 working", all.detail)
        assertEquals("", homeFace(listOf(lost), emptySet(), setOf("a"), lockOn = true).detail)
        // One that asks says so, whatever else is known of it.
        assertEquals(HomeFace(private = false, needYou = 1), homeFace(listOf(task("asks", asks = true).copy(parked = true)), emptySet(), setOf("a"), lockOn = false))
    }

    /** One chat is one thing, as for the tap and in the sheet. */
    @Test fun aChatWithATaskThatIsUnreadTooCountsOnce() {
        val f = homeFace(listOf(task("asks", asks = true)), setOf("a/sasks", "a/s1"), setOf("a"), lockOn = false)
        assertEquals("Talaria. 1 needs you. 1 to read", f.spoken)
        assertEquals(HomeFace(private = false, needYou = 1), homeFace(listOf(task("asks", asks = true)), setOf("a/sasks"), setOf("a"), lockOn = false))
        assertEquals("over: it is to read", HomeFace(private = false, toRead = 1), homeFace(listOf(task("done").copy(outcome = RunPhase.Done)), setOf("a/sdone"), setOf("a"), lockOn = false))
    }

    /** OUT-4: a tap goes by what is true then, not by what was drawn. */
    @Test fun aTapGoesToWhatItAnnounces() {
        val a = setOf("a")
        assertEquals("one that waits", HomeTarget.Chat("a", "sasks"), homeTarget(listOf(task("asks", asks = true)), emptySet(), a))
        assertEquals("one to read", HomeTarget.Chat("a", "s1"), homeTarget(emptyList(), setOf("a/s1", "removed/s3"), a))
        assertEquals("its own chat is unread too: still one", HomeTarget.Chat("a", "sworks"), homeTarget(listOf(task("works")), setOf("a/sworks"), a))
        assertEquals("two tasks of one chat are one", HomeTarget.Chat("a", "s9"), homeTarget(listOf(task("x").copy(sessionId = "s9"), task("y").copy(sessionId = "s9")), emptySet(), a))
        assertEquals("one nobody follows", HomeTarget.Chat("a", "slost"), homeTarget(listOf(task("lost").copy(parked = true)), emptySet(), a))
        assertEquals("several, one works", HomeTarget.Tasks, homeTarget(tasks, unread, a))
        assertEquals("several, only to read", HomeTarget.List, homeTarget(emptyList(), unread, a))
        assertNull("over, or its agent gone", homeTarget(listOf(task("done").copy(outcome = RunPhase.Done), task("gone", agent = "removed")), setOf("removed/s3"), a))
    }

    @Test fun withTheAppLockOnOrNotYetKnownOffOnlyAGenericLauncher() {
        for (lock in listOf(true, null)) {
            val f = homeFace(tasks, unread, setOf("a"), lockOn = lock)
            assertEquals(HomeFace.GENERIC, f)
            assertTrue(f.private)
            assertEquals("Talaria", f.headline); assertEquals("", f.detail); assertEquals("Talaria", f.spoken)
            assertEquals(0, f.toReview); assertFalse(f.wingsOpen); assertFalse(f.announces); assertFalse(f.urgent)
        }
        // Whatever counts a private face is made with, it shows none of them.
        val made = HomeFace(private = true, needYou = 2, working = 1, toRead = 3)
        assertEquals("Talaria", made.headline); assertEquals("", made.detail); assertFalse(made.wingsOpen); assertFalse(made.announces); assertFalse(made.urgent)
    }

    @Test fun theWingsFoldWhenThereIsNothingNew() {
        val working = homeFace(listOf(task("w1"), task("w2")), emptySet(), setOf("a"), false)
        assertTrue("an agent at work opens it too (VIS-14)", working.wingsOpen)
        assertEquals("2 working", working.headline); assertTrue("but a tap goes to it", working.announces)
        assertEquals("not said twice (review r1)", "", working.detail); assertEquals("Talaria. 2 working", working.spoken)
        val quiet = homeFace(emptyList(), emptySet(), setOf("a"), false)
        assertEquals("Nothing new", quiet.headline); assertEquals("", quiet.detail); assertFalse(quiet.wingsOpen); assertFalse(quiet.announces)
        val news = homeFace(emptyList(), setOf("a/s1"), setOf("a"), false)
        assertTrue(news.wingsOpen); assertTrue("a tap goes to what is unread (OUT-4)", news.announces); assertEquals("1 to read", news.headline)
    }

    @Test fun theTileSaysWhatWaitsAndIsLitOnlyThen() {
        assertEquals(TileLook("Talaria", "1 needs you", Tile.STATE_ACTIVE), tileLook(HomeFace(false, 1, 1, 2)))
        assertEquals(TileLook("Talaria", "1 working", Tile.STATE_INACTIVE), tileLook(HomeFace(false, working = 1)))
        val private = tileLook(HomeFace(true, 1, 1, 2))
        assertEquals("Talaria", private.label); assertNull(private.subtitle); assertEquals(Tile.STATE_INACTIVE, private.state)
    }
}
