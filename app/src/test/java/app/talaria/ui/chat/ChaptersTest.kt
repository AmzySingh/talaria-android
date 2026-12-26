package app.talaria.ui.chat

import app.talaria.api.MessageDto
import app.talaria.history.Transcript
import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** READ-5: how a finished log is cut into chapters. */
class ChaptersTest {
    private var n = 0
    private fun step(status: StepStatus = StepStatus.Ok) = LogItem.Tool("s${n++}", "terminal", "ls", status)
    private fun note(text: String) = LogItem.Note("n${n++}", text)

    @Test fun everyItemStaysInItsOrder() {
        val items = listOf(LogItem.Thought("t0", "Hm"), step(), note("One"), step(), step(StepStatus.Fail), LogItem.You("y", "Approved: ls"), note("Two"), LogItem.Thought("t1", "Hm"), step())
        val c = Chapters.of(items)!!
        assertEquals(listOf("Start", "One", "Two"), c.map { it.title })
        assertEquals(listOf("1 step", "2 steps · 1 failed", "1 step"), c.map { it.count })
        assertEquals(items.filterNot { it is LogItem.Note }, c.flatMap { it.items })
        assertEquals(listOf(items[4], items[5]), c.flatMap { it.inSight })
    }

    @Test fun fewerThanTwoNotesAreNoChapters() {
        assertNull(Chapters.of(emptyList())); assertNull(Chapters.of(listOf(step(), note("One"), step())))
        assertNull("an empty note is none", Chapters.of(listOf(note("One"), step(), note(" "), step())))
    }

    @Test fun aNoteFirstNeedsNoStartAndAThoughtBeforeItHasNoHeading() {
        assertEquals(listOf("One", "Two"), Chapters.of(listOf(note("One"), step(), note("Two")))!!.map { it.title })
        assertEquals(listOf(null, "One", "Two"), Chapters.of(listOf(LogItem.Thought("t", "Hm"), note("One"), step(), note("Two")))!!.map { it.title })
    }

    @Test fun marksAreReadAndNothingElseIsChanged() {
        assertEquals(listOf("Now nginx.", "See the docs"), Chapters.of(listOf(note("Now **nginx**."), note("See [the docs](https://example.com/x)")))!!.map { it.title })
    }

    /** An answer card at the end of a note is words in its heading too, once cards are on. */
    @Test fun aCardInANoteIsWords() {
        val items = listOf(note("The disk is full.\n\n```talaria-card\ntitle: Disk\nfact: Used | 94%\nbutton: Go on\n```"), step(), note("Two"), step())
        for (c in listOf(Chapters.of(items, cards = true), LogLayout.of(items, filtered = false, foldRepeats = true, running = false, cards = true).chapters)) // (as the log and its sheet ask for them)
            c!!.first().title!!.let { assertTrue(it, "Used: 94%" in it && "talaria-card" !in it && "button" !in it && "Go on" !in it) }
        assertTrue("off: as it was", "button: Go on" in Chapters.of(items)!!.first().title!!)
    }

    /** READ-12: a question a page long is folded, so what is under it is looked for further up. */
    @Test fun aHeadingUnderALongQuestionIsFoundWhereItIsDrawn() {
        val short = Outline.headings("q", "Words. ".repeat(100) + "\n\n## Next").single().down
        val long = Outline.headings("line\n".repeat(2_000), "Words. ".repeat(100) + "\n\n## Next").single().down
        assertTrue("$short $long", short > 0.95f && long > 0.95f)
        val first = Outline.headings("line\n".repeat(2_000), "## Next\n\n" + "Words. ".repeat(1_000)).single().down
        assertTrue("$first", first < 0.1f)
        val turns = Transcript.turns(listOf(MessageDto(id = JsonPrimitive(1), role = "user", content = JsonPrimitive("line\n".repeat(2_000) + "the disk")), MessageDto(id = JsonPrimitive(2), role = "assistant", content = JsonPrimitive("Answer. " + "Words. ".repeat(1_000)))))
        assertTrue(findSpots(emptyList(), turns, "Answer").single().down < 0.1f)
        assertTrue("far into the question, which is open then", findSpots(emptyList(), turns, "the disk").single().down > 0.4f)
    }
}
