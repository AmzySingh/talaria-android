package app.talaria.chat

import app.talaria.history.Turn
import app.talaria.run.FormattingNote
import app.talaria.run.RunUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** #56: "Copy whole chat", and the note that asks agents for code blocks. */
class WholeChatTest {
    private fun turn(key: String, you: String?, answer: String, machine: Boolean = false, result: String = "") =
        Turn(key, null, you, log = listOf(app.talaria.run.LogItem.Tool("t$key", "terminal", "ls", app.talaria.run.StepStatus.Ok)), answer = answer, startedAt = null, endedAt = null, machine = machine, result = result)

    @Test fun everyMessageInOrderLabelledWithoutSteps() {
        val (text, n) = WholeChat.forClipboard(
            listOf(turn("1", "Why is ci-1 full?", "**/var** is 91% full.\n\n```sh\ndu -sh /var\n```"), turn("2", null, "", machine = true, result = "There are 42 files.")),
            listOf(RunUi("l", "a", "s", runId = "r", userText = "Clear it", answer = "Done.")), "Homelab",
        )
        assertEquals("You:\nWhy is ci-1 full?\n\nHomelab:\n**/var** is 91% full.\n\n```sh\ndu -sh /var\n```\n\nHomelab:\nThere are 42 files.\n\nYou:\nClear it\n\nHomelab:\nDone.", text)
        assertEquals(5, n)
        assertTrue("no work-log steps", "terminal" !in text && "ls" !in text.lines())
    }

    /** Only what reached the agent: a send not (yet) accepted isn't part of the chat; what was added to a task while it worked is. */
    @Test fun unsentSendsAreLeftOutAndAdditionsKept() {
        val working = RunUi("w", "a", "s", runId = "r", userText = "Check the disks", log = listOf(app.talaria.run.LogItem.Tool("t", "terminal", "df", app.talaria.run.StepStatus.Ok), app.talaria.run.LogItem.You("z", "Timed out, not run")), answer = "All fine.",
            added = listOf(app.talaria.history.AddedWords("1", "Also check /var", 5, "w", state = app.talaria.history.AddedWords.State.Read, row = "9", pin = "t"), app.talaria.history.AddedWords("2", "And /home", 6, "w")))
        val failed = RunUi("f", "a", "s", userText = "Never arrived", sendFailed = true)
        val sending = RunUi("p", "a", "s", userText = "On its way")
        val (text, n) = WholeChat.forClipboard(emptyList(), listOf(working, failed, sending), "Homelab")
        assertEquals("You:\nCheck the disks\n\nYou:\nAlso check /var\n\nHomelab:\nAll fine.\n\nYou:\nAnd /home", text); assertEquals(4, n)
    }

    /** Too long for the clipboard: the newest messages that fit, and it says how many of how many. */
    @Test fun tooLongKeepsTheNewestThatFit() {
        val turns = (1..50).map { turn("$it", "question $it", "x".repeat(40_000)) }
        val c = WholeChat.forClipboard(turns, emptyList(), "Homelab")
        assertTrue(c.text.toByteArray().size <= WholeChat.MAX_BYTES)
        assertTrue(c.text.endsWith("x".repeat(40_000)) && c.text.contains("question 50") && !c.text.contains("question 1\n"))
        assertEquals(100, c.of); assertTrue(c.count in 1 until 100)
    }

    /** The newest message alone is too long: nothing is copied (the clipboard keeps what it had), and the count says so. */
    @Test fun aSingleMessageTooLongCopiesNothing() {
        val c = WholeChat.forClipboard(listOf(turn("1", "q", "é".repeat(WholeChat.MAX_BYTES))), emptyList(), "Homelab")
        assertEquals(WholeChat.Copy("", 0, 2), c)
    }

    /** Your own message, copied alone: too long for the clipboard, it isn't copied and says so; else it is. */
    @Test fun oneMessageTooLongIsSaid() {
        assertEquals(null, WholeChat.tooLongToCopy("check the backups"))
        assertEquals("This message is too long to copy at once. Nothing was copied.", WholeChat.tooLongToCopy("é".repeat(WholeChat.MAX_BYTES)))
    }

    @Test fun nothingSaysNothing() { assertEquals("" to 0, WholeChat.forClipboard(emptyList(), emptyList(), "Homelab").let { it.text to it.count }) }

    /** An answer card is words without its options, once cards are on; off, or broken, as it was written. */
    @Test fun aCardIsWords() {
        val good = "It is full.\n\n```talaria-card\nfact: Used | 94%\nbutton: Go on\n```"; val broken = good.replace("fact", "chart")
        fun of(answer: String, cards: Boolean) = WholeChat.forClipboard(listOf(turn("1", null, answer)), listOf(RunUi("l", "a", "s", runId = "r", userText = "q", answer = answer)), "Local", cards).text
        assertEquals("Local:\nIt is full.\n\nUsed: 94%\n\nYou:\nq\n\nLocal:\nIt is full.\n\nUsed: 94%", of(good, true))
        assertEquals("Local:\n$good\n\nYou:\nq\n\nLocal:\n$good", of(good, false)); assertEquals(of(broken, false), of(broken, true))
    }

    @Test fun theNoteAsksForCodeBlocks() {
        assertTrue(FormattingNote.TEXT.contains("anything meant to be copied: in fenced code blocks with a language tag, one block per separate item."))
        assertTrue(FormattingNote.TEXT.length < 1500 && FormattingNote.TEXT.all { it.code < 0x7f })
    }
}
