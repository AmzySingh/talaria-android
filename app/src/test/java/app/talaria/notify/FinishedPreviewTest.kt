package app.talaria.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #56: what a finished task's notice shows of its reply. */
class FinishedPreviewTest {
    @Test fun aShortReplyAsItIs() { assertEquals("All backups finished.\nNothing failed.", finishedPreview("All backups finished.\n\n\nNothing failed.\n")) }
    @Test fun nothingSaysNothing() { assertNull(finishedPreview("  \n ")) }
    @Test fun aLongReplyUpTo600AtAWord() {
        val p = finishedPreview((1..200).joinToString(" ") { "word$it" })!!
        assertTrue(p.length <= 601 && p.endsWith("…")); assertTrue("cut at a word", p.removeSuffix("…").split(' ').last().matches(Regex("word\\d+")))
        assertTrue(p.length > 500)
    }

    /** Never half an emoji, and a line's end is a place to cut too. */
    @Test fun aCutKeepsCharactersWholeAndBreaksAtLines() {
        val emoji = finishedPreview("😀".repeat(400))!!
        assertTrue("whole emoji", emoji.removeSuffix("…").chunked(2).all { it == "😀" })
        val lines = finishedPreview((1..100).joinToString("\n") { "item-$it" })!!
        assertTrue(lines, lines.removeSuffix("…").lines().last().matches(Regex("item-\\d+")))
    }
}
