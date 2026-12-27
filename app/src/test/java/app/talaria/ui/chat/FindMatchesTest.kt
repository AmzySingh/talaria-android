package app.talaria.ui.chat

import app.talaria.api.MessageDto
import app.talaria.history.Transcript
import app.talaria.history.Turn
import app.talaria.run.RunUi
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The matches for [text], looked through once. */
fun findSpots(live: List<RunUi>, turns: List<Turn>, text: String): List<FindSpot> = FindMatches().spots(live, turns, text)

/** 1.9.5: Find with a reply streaming in. */
class FindMatchesTest {
    private val history = Transcript.turns((1..40).flatMap { i ->
        listOf(MessageDto(id = JsonPrimitive(2 * i), role = "user", content = JsonPrimitive("Question $i about the disk")), MessageDto(id = JsonPrimitive(2 * i + 1), role = "assistant", content = JsonPrimitive("Answer $i")))
    })
    /** The history turns, counting each look at one. */
    private var looks = 0
    private val turns: List<Turn> = object : AbstractList<Turn>() {
        override val size get() = history.size
        override fun get(index: Int): Turn { looks++; return history[index] }
    }
    private val live = RunUi("t1", "a", "s", userText = "And now?", answer = "The disk")

    @Test fun aStreamedWordLooksThroughTheLiveTurnsOnly() {
        val m = FindMatches()
        val first = m.spots(listOf(live), turns, "disk")
        assertEquals(41, first.size)
        val looked = looks
        val next = m.spots(listOf(live.copy(answer = "The disk is fine")), turns, "disk")
        assertEquals("the history wasn't looked through again", looked, looks)
        assertEquals(first.map { it.key to it.index }, next.map { it.key to it.index })
        m.spots(listOf(live), turns, "Answer 4")
        assertTrue("other words: looked through again", looks > looked)
    }

    /** UI-6: a "new steps" line before the live turns moves every row by one: the spots say where the rows really are. */
    @Test fun spotsCountTheRowsBeforeTheLiveTurns() {
        val spots = FindMatches().spots(listOf(live), turns, "Question 40", above = 1)
        assertEquals(listOf("turn-${history.last().key}" to 2), spots.map { it.key to it.index })
        assertEquals(listOf("live-t1" to 1), FindMatches().spots(listOf(live), turns, "now", above = 1).map { it.key to it.index })
    }

    private fun found(reply: String, words: String) = FindMatches().spots(emptyList(), Transcript.turns(listOf(
        MessageDto(id = JsonPrimitive(1), role = "user", content = JsonPrimitive("Question")), MessageDto(id = JsonPrimitive(2), role = "assistant", content = JsonPrimitive(reply)))), words).size

    /** Answer cards are looked through as words: what they say, never their options. */
    @Test fun aCardIsLookedThroughAsWords() {
        val reply = "It is full.\n\n```talaria-card\nfact: Used | 94%\nbutton: Go on\n```"
        fun at(words: String, cards: Boolean) = FindMatches(cards).spots(listOf(live.copy(answer = reply)), Transcript.turns(listOf(MessageDto(id = JsonPrimitive(1), role = "user", content = JsonPrimitive("Question")), MessageDto(id = JsonPrimitive(2), role = "assistant", content = JsonPrimitive(reply)))), words).size
        assertEquals(2, at("Used: 94%", true)); assertEquals(0, at("Go on", true)); assertEquals(0, at("talaria-card", true)); assertEquals("off: as it is written", 2, at("button: Go on", false))
    }

    /** CHAT-4: the words as the screen shows them, not as they were written. */
    @Test fun wordsAreFoundAsTheyAreShown() {
        assertEquals(1, found("Restart **nginx** with `systemctl` now", "restart nginx with systemctl"))
        assertEquals("a line break is a space", 1, found("Restart\nnginx now", "restart nginx"))
        assertEquals("the site drawn for a link", 1, found("See [the page](https://example.com/deep/path).", "the page example.com"))
        assertEquals("a link's address isn't shown", 0, found("See [the page](https://example.com/deep/path).", "deep/path"))
        assertEquals("nor are the marks", 0, found("Restart **nginx** now", "**nginx**"))
        assertEquals("sources are behind their button", 0, found("It grew.\n\nSources: The Disk Weekly — https://one.com/a", "disk weekly"))
        assertEquals("in code, tables and lists", 3, listOf("```\nset x=1\n```" to "x=1", "| a | b |\n|---|---|\n| c | **d** e |" to "d e", "- one\n- **two** three" to "two three").sumOf { (t, w) -> found(t, w) })
        assertEquals("not across two items", 0, found("- one\n- two", "one two"))
        assertEquals("signs are only signs", 1, found("Costs (about) 3.5", "(about) 3.5"))
    }

    // ---- 0.0.5 (READ-7): the piece of the reply a match is shown with ----

    private val mark = androidx.compose.ui.text.SpanStyle(background = androidx.compose.ui.graphics.Color.Yellow)
    private fun piece(reply: String, words: String, scale: Float = 1f) = pieceAround(app.talaria.markdown.drawnWords(reply), words, mark, scale)
    private fun marked(a: androidx.compose.ui.text.AnnotatedString) = a.spanStyles.map { a.text.substring(it.start, it.end) }

    @Test fun aPieceBeginsWithItsOwnParagraphAndTheNextOnesFollow() {
        val p = piece("# Report\n\nAll done.\n\n## db-1: Postgres is open\n\nPort 5432 listens.\n\n- web-1", "postgres")!!
        assertEquals("db-1: Postgres is open. Port 5432 listens. web-1", p.text); assertEquals(listOf("Postgres"), marked(p))
        assertEquals(null, piece("Nothing here.", "postgres"))
    }
    @Test fun aMatchFarIntoItsParagraphIsNearTheStartOfThePiece() {
        val reply = "Some words before it. ".repeat(40) + "Then Postgres came. " + "And after. ".repeat(60)
        for (scale in listOf(1f, 2f)) {
            val p = piece(reply, "postgres", scale)!!
            assertTrue(p.text, p.text.startsWith("…") && p.text.endsWith("…")); assertEquals("whole words", "", reply.split(" ").toSet().let { all -> p.text.trim('…').split(" ").dropLast(1).firstOrNull { it !in all }.orEmpty() })
            assertTrue("in the first two lines at $scale: ${p.text}", p.text.indexOf("Postgres") in 1..(33 / scale).toInt()); assertEquals("Postgres", marked(p).first())
        }
    }
    /** Two paragraphs side by side in the piece don't make a match that Find wouldn't have. */
    @Test fun aMatchIsNeverMadeOfTwoParagraphs() {
        val p = piece("Look at the disk!\n\nFull it is. The disk full now.", "disk full")!!
        assertEquals(listOf("disk full"), marked(p)); assertEquals("Full it is. The disk full now.", p.text)
        assertEquals("Look at the disk! Full it is.", piece("Look at the disk!\n\nFull it is.", "disk")!!.text)
    }
    @Test fun aPictureCharacterIsNeverCutInHalf() {
        for (n in 20..60) piece("\uD83D\uDE00".repeat(n) + "x".repeat(n % 2) + "needle" + "\uD83D\uDE00".repeat(200), "needle")!!.text.trim('…').let { t -> assertTrue("$n", !t.first().isLowSurrogate() && !t.last().isHighSurrogate()) }
    }
    /** The list over the bar looks for other words with what was read already, and doesn't disturb the bar's own. */
    @Test fun twoSearchesShareWhatWasRead() {
        val turns = Transcript.turns(listOf(MessageDto(id = JsonPrimitive(1), role = "user", content = JsonPrimitive("Q")), MessageDto(id = JsonPrimitive(2), role = "assistant", content = JsonPrimitive("A **bold** word"))))
        val bar = FindMatches(); val list = bar.beside()
        val key = list.spots(emptyList(), turns, "bold").single().key
        assertEquals(1, bar.spots(emptyList(), turns, "word").size); assertEquals(listOf("A bold word"), bar.lookedThrough(key)); assertTrue(bar.lookedThrough(key)[0] === list.lookedThrough(key)[0])
    }
}
