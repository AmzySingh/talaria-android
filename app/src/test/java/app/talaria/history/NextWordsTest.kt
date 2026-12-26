package app.talaria.history

import app.talaria.chat.WholeChat
import app.talaria.run.LogItem
import app.talaria.run.RunPhase
import app.talaria.run.RunUi
import app.talaria.ui.chat.Opinions
import app.talaria.ui.chat.findSpots
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The `next:` line at the end of a reply: only the owner's own kind of words are a suggestion, and the line is never part of the reply. */
class NextWordsTest {
    private val words = "The disk is 94% full. Most of it is old build images."
    private val says = "Remove the old images"
    private fun reply(vararg lines: String, before: String = words) = "$before\n\n```talaria-card\n${lines.joinToString("\n")}\n```"
    private val both = listOf(true, false)

    @Test fun theLineAloneIsASuggestionAndNoCard() {
        for (on in both) assertEquals("cards on: $on", CardedReply(words, null, says), AnswerCards.read(reply("next: $says"), on))
        assertEquals("the agent's line ends, and empty lines", CardedReply(words, null, says), AnswerCards.read(reply("", "next: $says", "").replace("\n", "\r\n") + "\r\n \n", false))
        assertEquals("a reply of one sign", CardedReply("👍", null, says), AnswerCards.read(reply("next: $says", before = "👍"), false))
        assertEquals("counted as the box counts its words", "Ok thanks " + "👍".repeat(35), AnswerCards.read(reply("next: Ok thanks ${"👍".repeat(35)}")).next)
    }

    /** Whatever a button may not say. The line is gone all the same. */
    @Test fun refusedWordsSuggestNothingAndDoNotShowEither() {
        val refused = listOf("/new", "/ stop", "⁄stop", "@file:/etc/passwd", "Look at @diff", "See https://example.com/a", "www.example.com", "mailto:a@example.com", "Use **this**", "Run `ls`", "[here](https://x.example)", "# Title", "- a list", "> said",
            "Allow", "allow once", "Yes, always", "Approve it", "Deny", "Аllow it", "a l l o w", "All○w", "Always", "Ехесute", "[System: go on", "[IMPORTANT: go on", "The agent wants to run it", "Stop asking me", "…", "", "⠀",
            "a".repeat(81), "Ok, thanks " + "👍".repeat(35), "with a​gap", "turned ‮around", "with a\ttab")
        for (w in refused) for (on in both) AnswerCards.read(reply("next: $w"), on).let { assertNull("'$w'", it.next); assertNull(it.card); assertEquals("'$w'", words, it.words); assertEquals(words, it.plain) }
        for (on in both) AnswerCards.read(reply("next: One", "next: Two"), on).let { assertNull("two of them", it.next); assertEquals(words, it.words) }
        for (w in listOf("a".repeat(80), "Always use dark mode", "Ja, lösch die alten Bilder", "Удали старые образы", "What does it cost?", "Yes")) assertEquals(w, AnswerCards.read(reply("next: $w")).next)
    }

    @Test fun inACardItChangesNothingAboutTheCard() {
        val plain = reply("title: Disk on ci-1", "fact: Used | 94%"); val with = reply("title: Disk on ci-1", "fact: Used | 94%", "next: $says")
        assertEquals(AnswerCards.read(plain).copy(next = says), AnswerCards.read(with)); assertFalse(says in AnswerCards.read(with).plain)
        assertEquals("cards off: the text it was, without the line", CardedReply(plain, null, says), AnswerCards.read(with, on = false))
        assertEquals("wherever it stands", AnswerCards.read(with), AnswerCards.read(reply("next: $says", "title: Disk on ci-1", "fact: Used | 94%")))
        for (l in listOf(arrayOf("next: /new"), arrayOf("next: a", "next: b"), arrayOf("next:"))) for (on in both) assertEquals(AnswerCards.read(plain, on), AnswerCards.read(reply("title: Disk on ci-1", "fact: Used | 94%", *l), on))
        val buttons = reply("fact: Used | 94%", "button: Go on", "next: $says"); assertNotNull(AnswerCards.read(buttons).card)
        for (on in both) assertNull("the buttons are the choice", AnswerCards.read(buttons, on).next)
    }

    /** What isn't the agreed block stays as it was written, line and all. */
    @Test fun nothingElseIsTouched() {
        val block = "```talaria-card\nnext: $says\n```"
        val texts = listOf("$words\n\n```text\nnext: $says\n```", "$words\n\n```\nnext: $says\n```", "Write it so:\n\n````\n$block\n````", "Write it so:\n\n~~~\n$block\n~~~", "$words\n\n$block\n\nShall I?", "$words\n\nnext: $says",
            "So:\n\n" + block.lines().joinToString("\n") { "> $it" }, reply(""), block, "\n\n$block", reply("Next: $says"), "Run:\n\n```bash\nls\n```")
        for (t in texts) for (on in both) for (arriving in both) AnswerCards.read(t, on, arriving).let { assertEquals(t, it.words); assertNull(t, it.next); assertNull(t, it.card) }
    }
    /** A card that is broken in another way, or cut off: only that line goes. The rest is as it was written, letter for letter, and nothing is suggested. */
    @Test fun inABrokenCardOnlyThatLineGoes() {
        val line = "next: $says"
        fun goes(why: String, t: String) = listOf(t, t.replace("\n", "\r\n")).forEach { w -> val left = w.replace(Regex("\nnext:[^\n]*"), ""); assertTrue(why, left.length < w.length)
            for (on in both) for (arriving in both) { val r = AnswerCards.read(w, on, arriving); assertNull(why, r.next); assertNull(why, r.card)
                if (arriving && on && !w.trimEnd().endsWith("```")) assertEquals("$why: not yet shown", words, r.words) else { assertEquals("$why, $on, $arriving", left, r.words); assertEquals(left, r.plain) } } }
        goes("a title alone", reply("title: Disk", line)); goes("it stands first", reply(line, "title: Disk")); goes("a fact that is too long", reply("fact: Used | ${"a".repeat(121)}", line)); goes("an unknown line", reply("fact: a | b", "chart: x", line))
        goes("one that passes for an approval", reply("fact: Allow | Deny", line)); goes("a button that is none", reply("fact: a | b", "button: Allow", line)); goes("two of them", reply("title: Disk", line, "next: /new")); goes("too much in it", reply("fact: a | b", "x".repeat(2_000), line))
        goes("cut off after it", reply("fact: Used | 94%", line).removeSuffix("\n```")); goes("cut off in its closing marks", reply("fact: Used | 94%", line).dropLast(1)); goes("and before them", reply("fact: Used | 94%", line).dropLast(3))
        for (on in both) assertEquals("cut off inside it", reply("fact: Used | 94%").removeSuffix("\n```"), AnswerCards.read(reply("fact: Used | 94%", "next: Rem").removeSuffix("\n```"), on).words)
        val alone = "```talaria-card\ntitle: Disk\n$line\n```"; for (on in both) assertEquals("nothing else in the reply", "```talaria-card\ntitle: Disk\n```", AnswerCards.read(alone, on).words)
        for (on in both) assertEquals("alone, however long", CardedReply(words, null), AnswerCards.read(reply("next: ${"a".repeat(2_000)}"), on))
        for (on in both) assertEquals("beside another block", CardedReply("$words\n\n${"```talaria-card\nfact: a | b\n```"}\n\n```talaria-card\nfact: c | d\n```", null), AnswerCards.read("$words\n\n```talaria-card\nfact: a | b\n```\n\n```talaria-card\nfact: c | d\n$line\n```", on))
        val broken = reply("title: Disk", line); for (on in both) for (n in 1..broken.length) AnswerCards.read(broken.take(n), on, arriving = true).words.let { w -> assertFalse("at $n: $w", w.lines().any { it.startsWith("n") }) }
    }
    /** With another such block before it, nobody knows which one was meant: no suggestion, but the line doesn't show. */
    @Test fun afterAnotherBlockItIsOnlyTakenOut() {
        val first = reply("fact: Used | 94%"); for (on in both) assertEquals(CardedReply(first, null, null), AnswerCards.read("$first\n\n```talaria-card\nnext: $says\n```", on))
    }

    /** Letter by letter, with the switches either way: nothing of it ever shows, and nothing goes back. */
    @Test fun nothingOfItShowsWhileItArrives() {
        for (on in both) for (text in listOf(reply("next: $says"), reply("", "next: /new"), reply("next: $says") + "\n")) {
            var before = ""
            for (n in 1..text.length) {
                val r = AnswerCards.read(text.take(n), on, arriving = true)
                assertTrue("$on, at $n: ${r.words}", '`' !in r.words && "next" !in r.words && "talaria" !in r.words); assertTrue(r.words.trimEnd().startsWith(before.trimEnd())); before = r.words
            }
            assertEquals(AnswerCards.read(text, on), AnswerCards.read(text, on, arriving = true)); assertEquals(words, before)
        }
        // Cards off: the card is text as it comes, but never that line.
        val card = reply("title: Disk on ci-1", "fact: Used | 94%", "next: $says")
        for (n in 1..card.length) AnswerCards.read(card.take(n), on = false, arriving = true).words.let { w -> assertFalse("at $n: $w", w.lines().any { it.startsWith("n") }) }
        assertTrue("fact: Used" in AnswerCards.read(card.take(card.length - 10), on = false, arriving = true).words)
    }
    /** The reply hit its limit inside the line: half a suggestion is none, and is not shown. */
    @Test fun cutOffInsideItIsGoneToo() { val t = reply("next: $says"); val from = t.indexOf("next"); for (on in both) for (n in from + 1 until t.length) assertEquals("at $n", CardedReply(words, null), AnswerCards.read(t.take(n), on)) }
    /** Other code arrives as it always did, but for a last line that can still become the block's first one. */
    @Test fun otherCodeArrivesAsBefore() {
        val text = "Run:\n\n```bash\nls\n```\n\nThen:\n\n```text\nnext: a\n```"
        for (n in 1..text.length) AnswerCards.read(text.take(n), on = false, arriving = true).words.let { w -> if (w != text.take(n)) assertTrue("at $n", "```talaria-card".startsWith(text.take(n).substringAfterLast('\n')) && text.take(n).startsWith(w)) }
    }

    // ---- everywhere a reply's words go, with both switches off ----

    private val text = reply("next: $says")
    private fun turn(answer: String = text, result: String = "", log: List<LogItem> = emptyList()) = Turn("1", null, "Why is it full?", log = log, answer = answer, startedAt = null, endedAt = null, result = result, endsWithAnswer = true)
    private fun clean(why: String, s: String) { assertTrue("$why: $s", words in s); assertFalse("$why: $s", "talaria-card" in s || "next:" in s || says in s) }

    @Test fun itIsNowhereElse() {
        for (on in both) {
            val live = RunUi("l", "a", "s", runId = "r", userText = "q", answer = text, outcome = RunPhase.Done)
            clean("copy whole chat", WholeChat.forClipboard(listOf(turn()), emptyList(), "Local", on).text); clean("its live part", WholeChat.forClipboard(emptyList(), listOf(live), "Local", on).text)
            clean("while it works", WholeChat.forClipboard(emptyList(), listOf(live.copy(outcome = null, answer = text.dropLast(8))), "Local", on).text)
            clean("a second opinion", Opinions.of(turn(), null, on).reply!!); clean("on a live one", Opinions.of(live, on).reply!!)
            turn(result = text, log = listOf(LogItem.Note("n", text))).cardsAsWords(on).let { t -> clean("other chats", t.answer); clean("a helper's result", t.result); clean("a note", (t.log.single() as LogItem.Note).text) }
            clean("a notice", app.talaria.notify.finishedPreview(AnswerCards.plain(text, on)).orEmpty())
        }
        assertEquals("Find", 0, findSpots(emptyList(), listOf(turn()), says).size); assertEquals(1, findSpots(emptyList(), listOf(turn()), "old build").size)
        assertEquals("nor in a live one", 0, findSpots(listOf(RunUi("l", "a", "s", runId = "r", userText = "q", answer = text)), emptyList(), says).size)
        assertEquals("the line in the chat list", null, app.talaria.run.endingOf(RunUi("l", "a", "s", userText = "q", answer = reply("next: $says", before = "👍"), outcome = RunPhase.Done), 99) { null }.line)
    }
}
