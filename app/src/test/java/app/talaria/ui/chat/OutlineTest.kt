package app.talaria.ui.chat

import app.talaria.history.Turn
import app.talaria.run.LogItem
import app.talaria.run.RunUi
import app.talaria.run.StepStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.11.0 (#117): Bird's-eye view. What the outline holds, worked out from the chat as loaded; and where each part is in it. */
class OutlineTest {
    private fun tool(id: String) = LogItem.Tool(id, "read_file", "/srv/$id", StepStatus.Ok)
    private fun turn(key: String, q: String?, answer: String, steps: Int = 0, machine: Boolean = false) =
        Turn(key, "u$key", q, log = List(steps) { tool("$key-$it") }, answer = answer, startedAt = null, endedAt = null, machine = machine, result = if (machine) "Helper said so" else "")

    @Test fun questionsHeadingsAndStepsInOrderOldestFirst() {
        val turns = listOf(
            turn("1", "How do I set up the backup?", "Here's how.\n\n## Install\nrun it\n\n## Schedule\nnightly", steps = 3),
            turn("2", "And restore?", "# Restore\nCopy it back.", steps = 1),
        )
        val live = listOf(RunUi("t9", "a", "s", userText = "Thanks!", answer = "### You're welcome", log = listOf(tool("x"), tool("y"))))
        val o = Outline.of(turns, live)
        assertEquals(listOf("turn-1", "turn-2", "live-t9"), o.map { it.key })
        assertEquals(listOf("How do I set up the backup?", "And restore?", "Thanks!"), o.map { it.question })
        assertEquals(listOf(listOf("Install", "Schedule"), listOf("Restore"), listOf("You're welcome")), o.map { e -> e.headings.map { it.text } })
        assertEquals(listOf(2, 1, 3), o.map { e -> e.headings.map { it.level } }.map { it.first() })
        assertEquals(listOf(3, 1, 2), o.map { it.steps })
    }

    @Test fun headingsAreTheWordsAsWrittenNotWhatLooksLikeOne() {
        val reply = """
            |# Plan: **phase one** and `make`
            |Some text.
            |```bash
            |# not a heading, a comment
            |```
            |#not-a-heading either
            |> ## a quote's heading isn't the reply's
            |
            |## Done ##
        """.trimMargin()
        assertEquals(listOf("Plan: phase one and make", "Done"), Outline.headings("Q", reply).map { it.text })
    }

    /** Second review: a line in code that ends like a real heading isn't taken for it, its words or its place. */
    @Test fun aCodeLineEndingLikeAHeadingIsNotItsWordsOrItsPlace() {
        val code = "```bash\n# Example backup\n```\n"
        val reply = "Intro.\n$code" + "words ".repeat(100) + "\n# backup\nThe end."
        val h = Outline.headings("Q", reply).single()
        assertEquals("backup", h.text)
        assertEquals("where the real heading is", ("Q".length + reply.indexOf("\n# backup") + 1).toFloat() / ("Q".length + reply.length), h.down, 0.0001f)
        // The same with ~~~ fences and an indented fence.
        val tilde = "~~~\n## Example backup\n~~~\n  ```\n## Old backup\n  ```\n## backup"
        assertEquals(listOf("backup"), Outline.headings("", tilde).map { it.text })
        assertEquals(tilde.lastIndexOf("## backup").toFloat() / tilde.length, Outline.headings("", tilde).single().down, 0.0001f)
    }

    /** Re-check: a fence indented under a list item is part of the item (as the chat reads it), not a code block: the heading after it is found, in its place. */
    @Test fun aFenceInAListItemDoesNotHideTheHeadingAfterIt() {
        val reply = "- item\n  ```sh\n\n# backup"
        val h = Outline.headings("", reply).single()
        assertEquals("backup", h.text)
        assertEquals(reply.indexOf("# backup").toFloat() / reply.length, h.down, 0.0001f)
    }

    @Test fun theOwnersOwnWordsNotAQuoteOfTheAgentsAndAHelpersResultIsNoQuestion() {
        val o = Outline.of(listOf(
            turn("1", "[Replying to: \"the disk is full\"]\n\nWhich disk?", "The second."),
            turn("2", null, "## Result", machine = true),
            turn("3", null, "More, after a steer."),
        ), emptyList())
        assertEquals("Which disk?", o[0].question)
        assertEquals(null, o[1].question); assertTrue(o[1].helper)
        assertEquals(null, o[2].question); assertEquals(false, o[2].helper)
    }

    @Test fun aHeadingIsFurtherDownTheFurtherDownTheReplyItIs() {
        val h = Outline.headings("Q?", "# Top\n" + "words ".repeat(200) + "\n## Middle\n" + "words ".repeat(200) + "\n## End")
        assertEquals(3, h.size)
        assertTrue(h.map { it.down }.toString(), h[0].down < 0.1f && h[1].down in 0.4f..0.6f && h[2].down > 0.9f)
        assertTrue(h.all { it.down in 0f..1f })
    }

    @Test fun eachPartsRowInTheConversationNewestAtTheBottom() {
        // Rows from the bottom: 2 above the live turns (a "new steps" line and an addition), the live turns newest first, then the
        // history newest first, each turn after what may have been added under it.
        val turns = listOf("a", "b", "c"); val live = listOf("t1", "t2")
        val under = mapOf("b" to 2)
        fun row(k: String) = Outline.row(k, above = 2, live = live, turns = turns) { under[it] ?: 0 }
        assertEquals(2, row("live-t2")); assertEquals(3, row("live-t1"))
        assertEquals(4, row("turn-c")); assertEquals(7, row("turn-b")); assertEquals(8, row("turn-a"))
        assertEquals(null, row("turn-zz"))
    }

    /** FMT-7: the closing marks of a heading come after a space. */
    @Test fun aHeadingKeepsAMarkThatIsPartOfItsWords() {
        val o = Outline.of(listOf(turn("1", "Which?", "## C#\ntext\n\n## Install ##\ntext")), emptyList())
        assertEquals(listOf("C#", "Install"), o.single().headings.map { it.text })
    }
}
