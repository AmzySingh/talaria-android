package app.talaria.chat

import app.talaria.api.HermesClient
import app.talaria.fake.FakeHermes
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** #159: one source's chats, page by page, while the agent's list moves under it. */
class SourcePagesTest {
    private val fake = FakeHermes()
    private val t = System.currentTimeMillis() / 1000.0
    private val pages = SourcePages(HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp()), "cron", Semaphore(2))
    @After fun tearDown() = fake.close()

    /** [place] 0 is the newest; below 0: newer still. */
    private fun run(place: Int) = fake.newSession("Run $place", "run_$place").also { it.source = "cron"; it.lastActive = t - 1_000 - place }
    private fun next() = runBlocking { pages.next() }
    private fun places() = pages.rows.map { it.id.removePrefix("run_").toInt() }

    @Test fun everyRowOnceToTheEnd() {
        repeat(75, ::run)
        next(); next(); assertTrue(pages.more); next()
        assertEquals((0 until 75).toList(), places()); assertFalse(pages.more)
        val asked = fake.requests.size; next(); assertEquals("the end: nothing more is asked", asked, fake.requests.size)
    }

    @Test fun newRunsAndAFewGoneSkipNothing() {
        repeat(90, ::run); next()
        (-1 downTo -30).forEach(::run) // as many new ones as a page holds
        next(); assertTrue("not the end", pages.more)
        fake.sessions.remove("run_3"); fake.sessions.remove("run_4")
        while (pages.more) next()
        assertEquals((0 until 90).toList(), places()); assertFalse(pages.moved)
    }

    /** So many gone that the next page doesn't join on: said, never a silent gap. */
    @Test fun aGapIsSaid() {
        repeat(90, ::run); next()
        repeat(12) { fake.sessions.remove("run_$it") }
        next(); assertTrue(pages.moved); assertEquals((0 until 30).toList(), places())
    }

    /** Hermes brings every pinned one along on each page, archived ones too, and leaves pinned ones out of `has_more`. */
    @Test fun pinnedOnesNeitherEndTheListNorComeTwice() {
        repeat(65, ::run); fake.sessions["run_2"]!!.pinned = true; fake.sessions["run_50"]!!.pinned = true
        run(200).also { it.pinned = true; it.archived = true }
        while (pages.more) next()
        assertEquals((0 until 65).toList(), places())
    }

    /** Enough pinned ones to fill the last page: the end, not "the list has changed". */
    @Test fun aListFilledUpWithPinnedOnesIsWhole() {
        repeat(50, ::run); repeat(10) { fake.sessions["run_$it"]!!.pinned = true }
        while (pages.more && !pages.moved) next()
        assertEquals((0 until 50).toList(), places()); assertFalse("whole, not changed", pages.moved); assertEquals("nothing asked for in vain", 2, fake.requests.size)
    }

    @Test fun anAgentThatDoesntKnowSourcesShowsNothingElse() {
        repeat(5, ::run); fake.newSession("Mine", "mine"); fake.ignoresSource = true
        next(); assertEquals((0 until 5).toList(), places())
    }

    @Test fun aFailedPageKeepsWhatIsThereAndCanBeAskedAgain() {
        repeat(40, ::run); next(); fake.morePagesFail = true
        next(); assertNotNull(pages.failed); assertEquals(30, pages.rows.size)
        fake.morePagesFail = false; next(); assertNull(pages.failed); assertEquals(40, pages.rows.size)
    }

    @Test fun namesInPlainWords() {
        assertEquals("Terminal", ChatSource.of("cli").name); assertEquals("Telegram", ChatSource.of("telegram").name)
        assertEquals("Hermes files both as this", "Desktop or terminal", ChatSource.of("local").name); assertEquals("in the terminal or desktop app", ChatSource.of("local").where)
        for ((id, from) in mapOf("telegram" to "from Telegram", "local" to "from the terminal or desktop app", "email" to "from email", "webhook" to "from a webhook", "sms" to "from text messages", "acp" to "from a code editor", "zork" to "from zork"))
            assertEquals(from, ChatSource.of(id).from)
        assertEquals("zork", ChatSource.of("zork").name); assertEquals("in zork", ChatSource.of("zork").where)
        assertEquals("evil", ChatSource.of("‮evil\n").name); assertEquals("another app", ChatSource.of(null).name)
    }
}
