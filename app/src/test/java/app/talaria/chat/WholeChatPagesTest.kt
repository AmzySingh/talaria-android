package app.talaria.chat

import app.talaria.api.HermesClient
import app.talaria.fake.FakeHermes
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** #56: the whole chat in the display view, page by page, while the chat goes on. */
class WholeChatPagesTest {
    private val fake = FakeHermes()
    @After fun tearDown() { fake.close() }

    /** Many rows arrive between pages: paging still goes back to the start, each row once, and ends. */
    @Test fun rowsArrivingWhilePagingDontStopIt() = runBlocking {
        val s = fake.newSession("Long")
        with(fake) { (1..60).forEach { s.addMessage(msg(if (it % 2 == 1) "user" else "assistant", "m$it")) } }
        val p = WholeChatPages(HermesClient(fake.baseUrl.toHttpUrl(), { fake.apiKey }, HermesClient.defaultHttp()), s.id)
        p.loadMore() // m31..m60
        with(fake) { (61..100).forEach { s.addMessage(msg(if (it % 2 == 1) "user" else "assistant", "m$it")) } } // 40 more meanwhile
        var asks = 0
        while (p.hasMore && asks < 10) { p.loadMore(); asks++ }
        assertFalse("it ends", p.hasMore)
        val words = p.rows.map { it.content.toString().trim('"') }
        assertEquals("from the start, each once, in order; what came after opening isn't put among them", (1..60).map { "m$it" }, words)
        assertEquals(words.size, words.toSet().size)
    }
}
