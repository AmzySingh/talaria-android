package app.talaria.ui

import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import app.talaria.fake.FakeHermes
import app.talaria.markdown.InlineParser
import app.talaria.ui.common.AskItem
import app.talaria.ui.theme.TalariaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** As a task ends, the reply on the screen goes on as the saved one: it isn't made again, and it shows what the agent saved, once. */
@Config(shadows = [NoMagnifier::class])
class ReplyGoesOnTest : UiTest() {
    private val menu = FakeTextMenu()
    private val first = "The first paragraph of it."
    private val rows = (1..4).joinToString("\n") { "| web-$it | $it% |" }
    private val reply = "$first\n\n| Host | CPU |\n|---|---|\n$rows\n\n```bash\ndf -h\ndu -sh /var\nls -la\n```\n\nThat is all."

    private fun opened(before: Int = 1): FakeHermes.Session {
        val s = local.newSession("Web server")
        with(local) {
            repeat(before) { i ->
                s.addMessage(msg("user", "Question $i"))
                s.addMessage(msg("assistant", "Answer $i. " + "More words to fill the screen. ".repeat(20)))
            }
        }
        h = UiHarness("Local" to local, timing = timing)
        compose.setContent { CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides menu) { TalariaTheme { TalariaRoot(h.graph) } } }
        open()
        return s
    }
    private fun open() {
        waitFor("Web server"); idle()
        compose.onNodeWithText("Web server").performClick(); waitTag("composer"); idle()
    }
    private fun ask(words: String): FakeHermes.Run {
        val n = local.runs.size
        compose.onNodeWithTag("composer").performTextInput(words)
        compose.onNodeWithTag("send").performClick()
        until { local.runs.size > n && hasTag("liveLine") }
        return local.latestRun()
    }
    private fun saved() { until(20_000) { h.graph.runs.trackers.value.isEmpty() }; idle() }

    /** The one text with [words], as the screen knows it: another one made in its place has another number. */
    private fun idOf(words: String) = nodes(hasText(words, substring = true) and !hasTestTag("announcer")).single().id
    private fun count(words: String) = nodes(hasText(words, substring = true) and !hasTestTag("announcer")).size
    private fun top(words: String) = nodes(hasText(words, substring = true) and !hasTestTag("announcer")).single().positionInRoot.y

    @Test fun nothingOfItIsMadeAgain() {
        opened(); val run = ask("How is it?"); run.delta(reply); waitFor("That is all."); idle()
        val parts = listOf(first, "web-3", "du -sh /var", "That is all."); val were = parts.map(::idOf)
        val read = java.util.Collections.synchronizedList(mutableListOf<String>())
        InlineParser.onRead = { if (Thread.currentThread() === android.os.Looper.getMainLooper().thread) read += it }
        try { run.finish(output = reply); saved() } finally { InlineParser.onRead = null }
        assertEquals(were, parts.map(::idOf))
        assertEquals("only its end, which could still have grown", listOf("That is all."), read.distinct().filter { it in reply })
    }

    /** Another reply comes in under it: a finished one isn't gone through at every word of that. */
    @Test fun aFinishedOneIsLeftAloneWhileTheNextComesIn() {
        opened(); val run = ask("How is it?"); run.delta("Start."); waitFor("Start."); idle()
        val made = mutableListOf<String>(); app.talaria.ui.chat.onSaved = { made += it }
        try { for (i in 1..20) { run.delta(" Word$i"); idle(60) }; waitFor("Word20"); idle() } finally { app.talaria.ui.chat.onSaved = null }
        assertTrue("$made", made.size <= 1)
    }

    /** What the agent saved is what shows, also where that isn't what came in. */
    @Test fun theSavedWordsTakeTheirPlace() {
        opened(); val run = ask("How is it?"); run.delta(reply); waitFor("That is all."); idle()
        val other = reply.replace("| web-3 | 3% |", "| mail-3 | 99% |").replace("That is all.", "Look at mail-3.")
        run.finish(output = reply, transcript = listOf(local.msg("assistant", other))); saved()
        until { drawn("Look at mail-3.") }
        assertFalse(drawn("web-3")); assertFalse(drawn("That is all."))
        for (w in listOf(first, "web-1", "99%", "du -sh /var", "Look at mail-3.")) assertEquals(w, 1, count(w))
    }

    /** Its sources are taken out of its end as it is saved: a shorter text in the same place. */
    @Test fun itsSourcesGoToTheirButton() {
        opened(); val text = "$reply\n\nSources:\n- https://example.com/disk\n- https://example.com/log"
        val run = ask("How is it?"); run.delta(text); waitFor("That is all."); idle()
        run.finish(output = text); saved()
        assertTrue(drawn("2 sources") || has("Sources")); assertEquals(1, count(first)); assertEquals(1, count("That is all."))
        assertFalse("not in the reply any more", nodes(hasText("https://example.com/log", substring = true)).isNotEmpty())
    }

    private fun oneOfEach(vararg words: String) { for (w in words) assertEquals(w, 1, count(w)) }

    @Test fun afterStopItIsThereOnce() {
        opened(); val run = ask("How is it?"); run.delta("$first\n\nMore of"); waitFor("More of"); idle()
        run.finish("cancelled", output = "$first\n\nMore of", transcript = listOf(local.msg("assistant", "$first\n\nMore of"))); saved()
        oneOfEach("How is it?", first, "More of")
    }
    @Test fun afterAFailedTaskItIsThereOnce() {
        opened(); val run = ask("How is it?"); run.delta("$first\n\nMore of"); waitFor("More of"); idle()
        run.finish("failed", output = "", error = "The model broke off", transcript = listOf(local.msg("assistant", "$first\n\nMore of"))); saved()
        oneOfEach("How is it?", first, "More of")
    }
    @Test fun afterALostConnectionItIsThereOnce() {
        opened(); val run = ask("How is it?"); run.delta("$first\n\nMore of"); waitFor("More of"); idle()
        local.dropAllConnections(); run.finish(output = reply); saved()
        oneOfEach("How is it?", first, "web-3", "That is all.")
    }
    @Test fun leftAsItEndsAndBackItIsThereOnce() {
        opened(); val run = ask("How is it?"); run.delta(first); waitFor(first); idle()
        compose.onNodeWithContentDescription("Back to chats").performClick(); waitTag("newChat")
        run.finish(output = reply); saved(); open(); waitFor("That is all.")
        oneOfEach("How is it?", first, "web-3", "That is all.")
    }
    /** Several in one chat: each goes on in a row of its own. */
    @Test fun theNextTasksReplyHasItsOwnRow() {
        opened()
        for (i in 1..3) { val run = ask("Ask $i"); run.delta("Reply $i."); waitFor("Reply $i."); run.finish(output = "Reply $i."); saved() }
        for (i in 1..3) { assertEquals(1, count("Ask $i")); assertEquals(1, count("Reply $i.")) }
        assertTrue((1..3).map { top("Reply $it.") }.zipWithNext().all { (a, b) -> a < b })
    }

    // ---- a message that waited goes out in the same moment ----

    private fun queue(words: String) {
        compose.onNodeWithTag("composer").performTextInput(words); until { drawn("When it's done") }
        compose.onNodeWithText("When it's done").performClick(); idle()
        compose.onNodeWithTag("send").performClick(); waitTag("queuedChip"); idle()
    }
    private fun list() = compose.onNodeWithTag("conversation").fetchSemanticsNode().boundsInRoot

    @Test fun withAQueuedMessageAReaderAtTheEndSeesItGoOut() {
        opened(before = 8); val run = ask("How is it?"); run.delta("$first It is short."); waitFor(first); idle(); queue("Then restart nginx")
        run.finish(output = "$first It is short."); until { local.runs.size == 2 && count("Then restart nginx") == 1 && !hasTag("queuedChip") }; idle()
        assertTrue("the new question is in sight", top("Then restart nginx") in list().top..list().bottom)
        assertFalse(hasTag("jumpLatest")); assertEquals(1, count(first)); assertEquals("sent once", 2, local.runs.size)
    }

    /** Scrolled up in a long reply: what is read stays where it is over the box (which gets lower as the message leaves it), also as the next task writes under it. */
    @Test fun withAQueuedMessageWhatIsReadStays() {
        val long = (1..40).joinToString("\n\n") { "Part $it: words about the setup that take a line or two on a phone, so that it is long." }
        opened(before = 4); val run = ask("How is it?"); long.chunked(600).forEach { run.delta(it); idle(60) }; waitFor("Part 40:"); idle(); queue("Then restart nginx")
        if (hasTag("jumpLatest")) { compose.onNodeWithTag("jumpLatest").performClick(); idle() }
        compose.onNodeWithTag("conversation").performTouchInput { swipeDown(startY = centerY - 200f, endY = centerY + 200f, durationMillis = 600) }; idle(2_000)
        val l = list(); val read = (1..40).map { "Part $it:" }.first { w -> top(w) > l.top + 40f }
        fun up() = list().bottom - top(read)
        val was = up()
        run.finish(output = long); until { local.runs.size == 2 && !hasTag("queuedChip") }; idle(2_000)
        assertEquals(read, was, up(), 1f)
        local.latestRun().delta("Restarted.\n\nIt runs again."); idle(2_000)
        assertEquals("$read, with the next reply under it", was, up(), 1f)
        assertEquals(1, count("Part 40:")); assertEquals(1, count("How is it?"))
    }

    /** Words were added to the task as well: it ends in several rows, and the next message comes in under those. */
    @Test fun withWordsAddedAndAQueuedMessageWhatIsReadStays() {
        val part = { n: IntRange -> n.joinToString("\n\n") { "Part $it: words about the setup that take a line or two on a phone, so that it is long." } }
        opened(before = 4); val run = ask("How is it?"); run.step("c1", "df -h"); until { drawn("df -h") }; run.stepDone("c1"); idle()
        compose.onNodeWithTag("composer").performTextInput("Look at the logs too"); compose.onNodeWithTag("send").performClick(); until { run.waiting.isNotEmpty() }; idle()
        run.step("c2", "ls /var/log"); until { drawn("ls /var/log") }; run.stepDone("c2"); idle()
        part(1..40).chunked(600).forEach { run.delta(it); idle(60) }; waitFor("Part 40:"); idle(); queue("Then restart nginx")
        if (hasTag("jumpLatest")) { compose.onNodeWithTag("jumpLatest").performClick(); idle() }
        compose.onNodeWithTag("conversation").performTouchInput { swipeDown(startY = centerY - 200f, endY = centerY + 200f, durationMillis = 600) }; idle(2_000)
        val l = list(); val read = (1..40).map { "Part $it:" }.first { w -> top(w) > l.top + 40f }
        fun up() = list().bottom - top(read)
        val was = up()
        run.finish(output = part(1..40)); until { local.runs.size == 2 && !hasTag("queuedChip") }; idle(2_000)
        assertEquals(read, was, up(), 1f)
        for (w in listOf("How is it?", "Look at the logs too", "Then restart nginx")) assertTrue(w, count(w) <= 1)
    }

    // ---- what the reader has done in it ----

    @Test fun wordsChosenInItStayChosen() {
        opened(); val run = ask("How is it?"); run.delta(reply); waitFor("That is all."); idle()
        compose.onNodeWithText(first).performTouchInput { longClick(Offset(30f, height / 2f)) }; idle(); until { menu.shown != null }
        run.finish(output = reply); saved()
        until { menu.shown != null }; compose.runOnUiThread { menu.choose(AskItem) }; idle()
        val quoted = nodes(hasTestTag("composer") or hasTestTag("replyQuote")).joinToString { it.config.toString() }
        assertTrue(quoted, listOf("The", "first").any { it in quoted })
    }

    /** Chosen words the saved reply doesn't have go, and nothing breaks. */
    @Test fun chosenWordsThatWereNotSavedJustGo() {
        opened(); val run = ask("How is it?"); run.delta("$reply\n\nOne more line, to choose."); waitFor("One more line"); idle()
        compose.onNodeWithText("One more line", substring = true).performTouchInput { longClick() }; idle(); until { menu.shown != null }
        run.finish(output = "Short.", transcript = listOf(local.msg("assistant", "Short."))); saved()
        until { drawn("Short.") }; assertFalse(drawn("One more line")); assertFalse(drawn("web-3"))
    }
}
