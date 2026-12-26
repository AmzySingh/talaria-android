package app.talaria.run

import app.talaria.api.HermesClient
import app.talaria.fake.FakeHermes
import app.talaria.history.AnswerCards
import app.talaria.history.Transcript
import app.talaria.links.Pages
import app.talaria.links.Sources
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The trial: good, broken and half-arrived blocks from a pretend agent, by the app's own way: live, finished and in the history. */
class AnswerCardTrialTest {
    private val fake = FakeHermes()
    private val host = TestHost()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp())
    @After fun tearDown() { scope.cancel(); fake.close() }

    private val words = "The disk is 94% full. Most of it is old build images."
    private fun block(vararg lines: String) = "\n\n```talaria-card\n${lines.joinToString("\n")}\n```"
    private val good = words + block("title: Disk on ci-1", "fact: Used | 94% of 200 GB", "button: Remove the old images", "button: Show me the list first")
    private val broken = words + block("title: Disk on ci-1", "chart: disk-by-day", "button: Remove the old images")

    private fun RunTracker.await(cond: (RunUi) -> Boolean): RunUi = runBlocking { withTimeout(8000) { state.first { cond(it) } } }
    private fun started(): Pair<RunTracker, FakeHermes.Run> {
        val t = RunTracker(RunUi("local-1", "agent-1", null, userText = "How full is it?", startedAtMs = host.now()), { client }, host, scope, Timing()); t.startSend(); t.await { it.runId != null }
        return t to fake.latestRun()
    }
    /** What came so far, after each piece. */
    private fun arrives(t: RunTracker, run: FakeHermes.Run, text: String, piece: Int, each: (RunUi) -> Unit) {
        var sent = ""
        for (p in text.chunked(piece)) { run.delta(p); sent += p; each(t.await { it.answer == sent }) }
    }
    private fun history(s: RunUi) = Transcript.turns(s.transcript!!).last().answer

    @Test fun aGoodCardIsTheSameLiveFinishedAndInTheHistory() {
        for (piece in listOf(1, 7, 40)) {
            val (t, run) = started(); var cards = 0
            arrives(t, run, good, piece) { s ->
                val r = AnswerCards.read(s.finalText, arriving = true)
                assertTrue(r.words, words.startsWith(r.words.trimEnd()))
                if (r.card != null) cards++
            }
            assertEquals("only when it was closed", 1, cards)
            val live = AnswerCards.read(t.state.value.finalText, arriving = true)
            run.finish(output = good); val s = t.await { it.synced }
            assertNotNull(live.card); assertEquals(live, AnswerCards.read(s.finalText)); assertEquals(live, AnswerCards.read(history(s)))
            assertEquals("the check of the saved reply reads all of it, as before", AnswerCheck.Result.There, AnswerCheck.of(Transcript.turns(s.transcript!!), s))
        }
    }

    @Test fun aBrokenOneIsTheTextItWas() {
        val (t, run) = started()
        arrives(t, run, broken, 5) { s -> val r = AnswerCards.read(s.finalText, arriving = true); assertNull(r.card); if (s.finalText != broken) assertTrue(r.words, words.startsWith(r.words.trimEnd())) }
        run.finish(output = broken); val s = t.await { it.synced }
        for (text in listOf(s.finalText, history(s))) assertEquals(broken, AnswerCards.read(text).words)
    }

    @Test fun oneThatNeverFinishedIsText() {
        val half = good.substringBefore("button: Show")
        for (end in listOf("completed", "cancelled")) {
            val (t, run) = started()
            arrives(t, run, half, 9) { s -> assertTrue(words.startsWith(AnswerCards.read(s.finalText, arriving = true).words.trimEnd())) }
            run.finish(end, output = half); val s = t.await { it.outcome != null }
            AnswerCards.read(s.finalText).let { assertNull(it.card); assertEquals(half.trim(), it.words.trim()) }
        }
    }

    /** The agent goes on working after it: what was a reply is a note by then, and the next reply decides. */
    @Test fun aCardBeforeAnotherStepIsNoReply() {
        val (t, run) = started()
        run.delta(good); assertNotNull(AnswerCards.read(t.await { it.answer == good }.finalText, arriving = true).card)
        run.toolStart("c1", "terminal", "df -h"); val s = t.await { it.commentary.isNotBlank() }
        assertEquals("", s.finalText); assertEquals("and the note holds the block", good, s.commentary)
    }

    /** Found on the way: sources stand before the card, and are only looked for at a reply's end: they are read from its words. */
    @Test fun sourcesBeforeACardAreFoundOnlyInItsWords() {
        val cited = "$words\n\nSources:\n- [Docs](https://docs.example.com/disk)" + block("fact: Used | 94%")
        assertEquals("the list stays in the text", cited, Sources.read(cited, Pages.None).text)
        val read = Sources.read(AnswerCards.read(cited).words, Pages.None)
        assertEquals(words, read.text); assertEquals(1, read.sources.size)
    }

    /** Where a reply is used elsewhere the block would show as it was written; the plain words don't have it. */
    @Test fun elsewhereItIsPlainWords() {
        assertTrue("a notice today", "button: Remove" in app.talaria.notify.finishedPreview(good)!!)
        assertEquals("$words\nDisk on ci-1\nUsed: 94% of 200 GB", app.talaria.notify.finishedPreview(AnswerCards.read(good).plain))
        assertEquals("the chat list's line is the first of the words either way", words, firstLine(good))
    }
}
