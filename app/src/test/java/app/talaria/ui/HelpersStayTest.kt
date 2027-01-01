package app.talaria.ui

import androidx.compose.ui.test.*
import app.talaria.data.chatKey
import app.talaria.fake.FakeHelpers
import app.talaria.fake.FakeHermes
import app.talaria.helpers.HelperWatch
import app.talaria.history.SentOff
import app.talaria.ui.theme.TalariaTheme
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch

/** #222, from its first review: helpers and their reports stay, with many newer ones on the agent and after Hermes shortened the chat. */
class HelpersStayTest : UiTest() {

    private fun later() { compose.mainClock.advanceTimeBy(HelperWatch.EVERY_MS); compose.waitForIdle(); Thread.sleep(150); idle() }
    private fun looks() = local.requests.count { it.query["source"] == "subagent" }
    private fun ago(s: Double) = buildJsonObject { put("timestamp", JsonPrimitive(System.currentTimeMillis() / 1000.0 - s)) }
    private fun chat() = with(local) { newSession("Photo backup").also { it.addMessage(msg("user", "Copy the photos", ago(7_200.0))) } }
    private fun start() { h = UiHarness("Homelab" to local); compose.setContent { TalariaTheme { TalariaRoot(h.graph) } } }
    private fun open(s: FakeHermes.Session) { until { hasTag("row-${s.id}") }; idle(); compose.onNodeWithTag("row-${s.id}").performClick(); until { hasTag("composer") }; idle() }
    /** As the phone kept it when the reply ended. */
    private fun kept(c: FakeHermes.Session, f: FakeHelpers, ago: Double) {
        val at = System.currentTimeMillis() / 1000.0 - ago
        h.graph.openHelpers.note("agent-0", c.id, listOf(SentOff(f.id, goals = f.goals, calledAt = at, sentAt = at + 0.2))); until { h.graph.openHelpers.open.isNotEmpty() }
    }

    /** More than a page of newer helpers. The report is there, the app is left and opened again: it is gone. */
    @Test fun aFetchedReportStaysWhenTheAppIsLeftAndOpenedAgain() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Watch the copy"), at = 5_000.0); f.finishes(f.one, "All photos are copied.", ago = 3_600.0)
        val o = local.newSession("Another chat")
        repeat(31) { i -> FakeHelpers(local, o, listOf("Task $i"), id = "deleg_%08x".format(0x1000 + i), at = 1_000.0).let { it.finishes(it.one, "Fine.", ago = 900.0) } }
        start(); open(c); until { hasTag("helperFetched") }
        val n = looks(); compose.runOnUiThread { h.graph.foreground.value = false }; idle(); compose.runOnUiThread { h.graph.foreground.value = true }
        until { looks() > n }; repeat(2) { later() }
        assertTrue("the report is still in the chat", hasTag("helperResult"))
    }

    /** The same for one still at work, which waits quietly while others are busy: the bar goes after 10 seconds. */
    @Test fun theBarStaysAtTheSecondLook() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Watch the copy"), at = 1_500.0); f.step(f.one, "wait", ago = 1_200.0)
        val o = local.newSession("Another chat")
        repeat(31) { i -> FakeHelpers(local, o, listOf("Task $i"), id = "deleg_%08x".format(0x1000 + i), at = 600.0).let { it.finishes(it.one, "Fine.", ago = 300.0) } }
        start(); open(c); until { hasTag("helpersBar") }
        val n = looks(); until { later(); looks() > n }; repeat(2) { later() }
        assertTrue("it still works", hasTag("helpersBar"))
    }

    /** The chat was shortened, so the step's row is gone; the report's row is there, and is read. Then the app is closed. */
    @Test fun aReportReadInAShortenedChatIsNoNewsLater() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Watch the copy"), at = 600.0, rows = false); f.finishes(f.one, "All photos are copied.", ago = 60.0); f.reports()
        start(); kept(c, f, 600.0); open(c); until { hasTag("helperResult") }; repeat(3) { later() }
        until { h.graph.openHelpers.open.isEmpty() } // read here: nothing is left to say (saving that takes a moment)
        compose.runOnUiThread { h.graph.foreground.value = false }; idle(); assertEquals(emptyList<String>(), h.graph.openHelpers.open.map { it.id })
    }

    /** The same chat, and Hermes dropped the report (busy for over four minutes): it can only come from the helper. */
    @Test fun aDroppedReportOfAShortenedChatIsStillShown() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Watch the copy"), at = 3_000.0, rows = false); f.finishes(f.one, "All photos are copied.", ago = 600.0)
        with(local) { c.addMessage(msg("assistant", "The other work is done.", ago(300.0))) }
        start(); kept(c, f, 3_000.0); open(c); repeat(4) { later() }
        assertTrue("its report is in the chat", hasTag("helperResult"))
    }

    /** No shortening: the helper still works, some long exchanges came since. */
    @Test fun theBarIsThereWithTheStepFarUp() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Watch the copy"), at = 1_500.0); f.step(f.one, "wait", ago = 60.0)
        with(local) { repeat(4) { t ->
            c.addMessage(msg("user", "Question $t", ago(1_000.0 - t * 100)))
            repeat(12) { i -> c.addMessage(toolCallMsg("c$t-$i", "terminal", """{"command":"ls $i"}""")); c.addMessage(toolResultMsg("c$t-$i", "terminal", """{"output":"x","exit_code":0}""")) }
            c.addMessage(msg("assistant", (1..60).joinToString("\n\n") { "Paragraph $it of answer $t." }, ago(990.0 - t * 100)))
        } }
        start(); kept(c, f, 1_500.0); open(c); repeat(4) { later() }
        assertTrue("a helper works on in this chat", hasTag("helpersBar"))
    }

    /** As Hermes really does it: the step's row and its reply are summarised away, the newest rows stay under new ids. The fetched report stays too, also once it was read. */
    @Test fun afterTheChatWasShortenedTheReportStays() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Watch the copy"), at = 3_000.0); f.finishes(f.one, "All photos are copied.", ago = 600.0)
        with(local) { c.addMessage(msg("user", "Do the other work", ago(500.0))); c.addMessage(msg("assistant", "The other work is done.", ago(300.0))) }
        start(); open(c); until { hasTag("helperFetched") }; until { h.graph.openHelpers.saved.value.past.singleOrNull()?.read == true }
        local.compact(c, 2); val n = looks(); compose.runOnUiThread { h.graph.foreground.value = false }; idle(); compose.runOnUiThread { h.graph.foreground.value = true }
        until { looks() > n }; repeat(3) { later() }
        assertTrue(hasTag("helperFetched")); assertEquals("once", 1, compose.onAllNodes(hasTestTag("helperResult"), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(emptyList<Any>(), h.graph.openHelpers.open)
    }

    /** Nor is it gone for as long as the agent takes to say whether there are older rows. */
    @Test fun theReportStaysWhileOlderRowsAreAskedFor() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Watch the copy"), at = 3_000.0); f.finishes(f.one, "All photos are copied.", ago = 600.0)
        with(local) { c.addMessage(msg("user", "Do the other work", ago(500.0))); c.addMessage(msg("assistant", "The other work is done.", ago(300.0))) }
        start(); open(c); until { hasTag("helperFetched") }; until { h.graph.openHelpers.saved.value.past.singleOrNull()?.read == true }
        val asked = CountDownLatch(1); local.olderHeld.set(asked); local.compact(c, 2)
        compose.runOnUiThread { h.graph.foreground.value = false }; idle(); compose.runOnUiThread { h.graph.foreground.value = true }
        until { local.olderHeld.get() == null }; idle(); assertTrue("while the agent is asked", hasTag("helperFetched"))
        asked.countDown(); until { local.answering.get() == 0 }; idle(); assertTrue("and after", hasTag("helperFetched"))
    }

    /** What is left begins in the middle of a long reply: its start is asked for by itself, though the report stands above it. */
    @Test fun theStartOfTheReplyIsLoadedThoughAReportStandsFirst() {
        val c = chat()
        fun exchanges(from: Double, n: Int) = with(local) { repeat(n) { i ->
            c.addMessage(msg("user", "Question $i", ago(from - i * 10)))
            c.addMessage(msg("assistant", (1..9).joinToString("\n\n") { "Paragraph $it of answer $i." }, ago(from - 2 - i * 10)))
        } }
        val f = FakeHelpers(local, c, listOf("Watch the copy"), at = 3_000.0); f.finishes(f.one, "All photos are copied.", ago = 2_400.0)
        exchanges(2_000.0, 6) // the report is off the screen, and the top of the chat far away
        start(); open(c); until { h.graph.helpers.lastRow("agent-0", c.id, f.one.id) != null }; repeat(2) { later() }; assertFalse(hasTag("helperFetched"))
        with(local) {
            c.addMessage(msg("user", "Do the other work", ago(500.0)))
            repeat(25) { i -> c.addMessage(toolCallMsg("c$i", "terminal", """{"command":"ls $i"}""")); c.addMessage(toolResultMsg("c$i", "terminal", """{"output":"x","exit_code":0}""")) }
            c.addMessage(msg("assistant", "The other work is done.", ago(400.0)))
        }
        exchanges(390.0, 12)
        fun older() = local.requests.count { it.method == "GET" && it.path == "/api/sessions/${c.id}/messages" && (it.query["offset"] ?: "0") != "0" }
        val n = older(); local.compact(c, 76)
        compose.runOnUiThread { h.graph.foreground.value = false }; idle(); compose.runOnUiThread { h.graph.foreground.value = true }
        until { older() > n }
    }

    // ---- from its second review: Hermes shortens the chat before the task that sent the helper has ended ----

    private fun readBack() = local.requests.count { it.query["include_compacted"] == "true" && it.query["tool_preview_chars"] != null }
    /** The chat is open all the time, and the reply has ended. */
    private fun shortenedMeanwhile(): FakeHelpers {
        val c = chat(); start()
        // As the app itself does: here nothing is told of a task's end by itself.
        val settled = h.graph.javaClass.getDeclaredMethod("onRunSettled", app.talaria.run.RunTracker::class.java).apply { isAccessible = true }; h.graph.runs.onSettled = { settled.invoke(h.graph, it) }
        open(c); compose.onNodeWithTag("composer").performTextInput("Back up"); compose.onNodeWithTag("send").performClick(); until { local.runs.isNotEmpty() }; idle()
        val run = local.runs.values.last(); run.toolStart("d1", "delegate_task", "copy"); until { drawn("copy") }
        val f = FakeHelpers(local, c, listOf("Wait for the copy"), rows = false); run.toolDone("d1", "delegate_task", duration = 0.0)
        until { compose.mainClock.advanceTimeBy(500); hasTag("helpersBar") }
        c.compacted += f.sent.take(2); run.finish(output = "The rest is done.", transcript = listOf(local.msg("assistant", "The rest is done.")))
        until { drawn("The rest is done.") }; until { later(); h.graph.openHelpers.open.map { it.id } == listOf(f.id) }
        return f
    }
    @Test fun shortenedBeforeTheReplyEndedTheBarStays() { shortenedMeanwhile(); repeat(3) { later() }; until { later(); hasTag("helpersBar") } }
    @Test fun shortenedBeforeTheReplyEndedADroppedReportIsShown() {
        val f = shortenedMeanwhile(); f.finishes(f.one, "All photos are copied."); later()
        val now = h.graph.helpers.now; h.graph.helpers.now = { now() + 6 * 60_000L }
        compose.runOnUiThread { h.graph.foreground.value = false }; idle(); compose.runOnUiThread { h.graph.foreground.value = true }
        until { later(); hasTag("helperFetched") }
    }

    /** Hermes then has the report and the owner's next question in one row. */
    @Test fun aReportJoinedToTheNextQuestionIsStillItself() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Watch the copy"), at = 3_000.0); f.finishes(f.one, "All photos are copied.", ago = 600.0); f.reports()
        with(local) { c.addMessage(msg("user", "Do the other work", ago(500.0))); c.addMessage(msg("assistant", "The other work is done.", ago(300.0))) }
        local.compact(c, 3); start(); kept(c, f, 3_000.0); open(c); until { hasTag("helperResult") }; repeat(3) { later() }
        assertEquals("once", 1, compose.onAllNodes(hasTestTag("helperResult"), useUnmergedTree = true).fetchSemanticsNodes().size); assertFalse("its own, not fetched", hasTag("helperFetched"))
        assertTrue(drawn("Do the other work")); assertFalse("no words of the machine", drawn("ASYNC DELEGATION") || drawn("transcript")); until { h.graph.openHelpers.open.isEmpty() }
    }

    /** The phone followed none of it: the task ran while the app was closed, or was asked elsewhere. */
    @Test fun inAShortenedChatOneThePhoneNeverKnewOfIsFound() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Watch the copy"), at = 1_500.0, rows = false); f.step(f.one, "wait", ago = 60.0); c.compacted += f.sent
        start(); open(c); until { hasTag("helpersBar") }; assertEquals(listOf(f.id), h.graph.openHelpers.open.map { it.id })
        val n = readBack(); assertTrue(n > 0); repeat(3) { later() }; assertEquals("once", n, readBack())
    }
    @Test fun aShortenedChatWithoutHelpersIsNotReadBack() {
        val c = chat(); val o = local.newSession("Another chat"); FakeHelpers(local, o, listOf("Watch the copy"), at = 60.0); with(local) { c.compacted += msg("user", "Long ago", ago(9_000.0)) }
        start(); open(c); until { looks() == 1 }; repeat(3) { later() }
        assertEquals("one small question", 1, looks()); assertEquals(0, readBack()); assertFalse(hasTag("helpersBar"))
    }

    private fun long(name: String) = "$name begins here.\n\n" + (1..14).joinToString("\n\n") { "Part $it of it. " + "More words about the servers. ".repeat(12) } + "\n\n$name ends here."
    private fun inSight(tag: String): Boolean {
        val list = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot
        return compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().any { it.boundsInRoot.let { b -> b.height > 0 && b.top >= list.top - 1 && b.top < list.bottom } }
    }
    private fun unread(c: FakeHermes.Session) = h.write { setUnread(chatKey("agent-0", c.id), true) }

    /** The report joins only after the chat was opened at the start of its last reply, which is taller than the screen. */
    @Test fun aTapOnItsNoticeEndsAtAFetchedReport() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Watch the copy"), at = 3_000.0, say = long("Two")); f.finishes(f.one, "All photos are copied.", ago = 600.0)
        start(); kept(c, f, 3_000.0); unread(c); open(c); until { hasTag("helperFetched") }; idle()
        assertTrue("it is on the screen", inSight("helperFetched"))
    }

    /** One read before is no news: the chat opens at the reply that is, as always. */
    @Test fun aReportReadBeforeDoesNotTakeTheChatFromANewReply() {
        val c = chat(); val f = FakeHelpers(local, c, listOf("Watch the copy"), at = 3_000.0); f.finishes(f.one, "All photos are copied.", ago = 600.0)
        with(local) { c.addMessage(msg("user", "And now?", ago(200.0))); c.addMessage(msg("assistant", long("Two"), ago(100.0))) }
        start(); kept(c, f, 3_000.0); h.graph.openHelpers.seen("agent-0", emptySet(), setOf(f.id)); until { h.graph.openHelpers.open.isEmpty() }
        unread(c); open(c); until { looks() > 0 }; repeat(2) { later() }
        assertFalse("not gone back to", inSight("helperFetched"))
    }
}
