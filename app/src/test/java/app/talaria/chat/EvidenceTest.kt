package app.talaria.chat

import app.talaria.run.LogItem
import app.talaria.run.StepStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #117 (7) "Show in results": exact lines from one task's step results, with their step and a line either side. */
class EvidenceTest {
    private fun step(id: String, label: String, fullLength: Int = 0, fullKey: String? = null) = LogItem.Tool(id, "terminal", label, StepStatus.Ok, fullKey = fullKey, fullLength = fullLength)
    private val df = "Filesystem Size Used Avail Use% Mounted on\n/dev/sda1 100G 87G 13G 87% /\ntmpfs 2.0G 0 2.0G 0% /run"
    private val dfStep = step("c1", "df -h")
    private val other = step("c2", "uptime")

    @Test fun findsTheExactLineWithItsStepAndALineEitherSide() {
        val f = Evidence.find("87%", listOf(Evidence.Source(other, " 10:00 up 3 days, load 0.87", true), Evidence.Source(dfStep, df, true)))
        assertEquals(1, f.total)
        val h = f.hits.single()
        assertEquals(dfStep, h.step)
        assertEquals(2, h.number)
        assertEquals("/dev/sda1 100G 87G 13G 87% /", h.text)
        assertEquals(h.text.indexOf("87%"), h.at)
        assertEquals(listOf("Filesystem Size Used Avail Use% Mounted on"), h.before)
        assertEquals(listOf("tmpfs 2.0G 0 2.0G 0% /run"), h.after)
        assertEquals("found, and the results are whole: nothing to add", emptyList<String>(), Evidence.notes(f))
    }

    @Test fun exactTextCaseAsideNeverFuzzy() {
        val src = listOf(Evidence.Source(dfStep, "Restarted NGINX at 10:02\nnginx: ok", true))
        assertEquals(2, Evidence.find("nginx", src).total)
        assertEquals(0, Evidence.find("ngnix", src).total)
        assertEquals(0, Evidence.find("87 %", listOf(Evidence.Source(dfStep, df, true))).total)
        assertEquals("the words' own spaces around them don't count", 1, Evidence.find("  87%\n", listOf(Evidence.Source(dfStep, df, true))).total)
        assertEquals(0, Evidence.find("   ", listOf(Evidence.Source(dfStep, df, true))).total)
    }

    @Test fun inStepOrderAndAtMostTwentyOfMore() {
        val many = (1..25).joinToString("\n") { "row $it: 87%" }
        val f = Evidence.find("87%", listOf(Evidence.Source(dfStep, df, true), Evidence.Source(other, many, true)))
        assertEquals(26, f.total)
        assertEquals(Evidence.MAX_HITS, f.hits.size)
        assertEquals(dfStep, f.hits.first().step)
        assertEquals("row 1: 87%", f.hits[1].text)
        assertEquals(listOf("Showing the first 20 of 26 matching lines."), Evidence.notes(f))
    }

    @Test fun noMatchSaysSoAndACutShortResultIsSaidToo() {
        val whole = Evidence.find("99%", listOf(Evidence.Source(dfStep, df, true), Evidence.Source(other, "up", true)))
        assertEquals(listOf("No matching lines in this reply's steps."), Evidence.notes(whole))
        val cut = Evidence.find("99%", listOf(Evidence.Source(dfStep, df, false), Evidence.Source(other, "up", true)))
        assertEquals(listOf("No matching lines in this reply's steps.", "The result of 1 of this reply's 2 steps is cut short on this phone, so a matching line may be missing."), Evidence.notes(cut))
        val found = Evidence.find("87%", listOf(Evidence.Source(dfStep, df, false)))
        assertEquals("said even when something matched", listOf("The result of this reply's step is cut short on this phone, so a matching line may be missing."), Evidence.notes(found))
        val both = Evidence.find("x", listOf(Evidence.Source(dfStep, "x", false), Evidence.Source(other, "x", false), Evidence.Source(step("c3", "ls"), "", false)))
        assertEquals(listOf("The results of all 3 of this reply's steps are cut short on this phone, so a matching line may be missing."), Evidence.notes(both))
        val two = Evidence.find("x", listOf(Evidence.Source(dfStep, "x", false), Evidence.Source(other, "x", false), Evidence.Source(step("c3", "ls"), "", true)))
        assertEquals(listOf("The results of 2 of this reply's 3 steps are cut short on this phone, so a matching line may be missing."), Evidence.notes(two))
    }

    @Test fun aResultIsWholeOnlyWhenThePhoneHasAllOfIt() {
        assertTrue(Evidence.source(dfStep, df, null, previews = false).whole)
        assertTrue("a short result, all of it in the log", Evidence.source(step("a", "ls", fullLength = 3), "abc", null, previews = false).whole)
        assertFalse("only the phone's shortened copy", Evidence.source(step("a", "ls", fullLength = 9000, fullKey = "7"), "w".repeat(2000), 9000, previews = false).whole)
        assertFalse("the full row isn't loaded: only the log's preview", Evidence.source(step("a", "ls", fullLength = 9000, fullKey = "7"), "w".repeat(497) + "...", null, previews = false).whole)
        assertFalse("the live stream's previews", Evidence.source(dfStep, df, null, previews = true).whole)
    }

    /** Second review: a history call with no result row (stopped, or not written yet) has no output here at all: not whole, and said so. */
    @Test fun aCallWithNoResultIsNotWholeAndIsSaid() {
        val none = dfStep.copy(noResult = true)
        assertFalse("no result: not whole, though its length is 0", Evidence.source(none, "", null, previews = false).whole)
        val f = Evidence.find("87%", listOf(Evidence.source(none, "", null, previews = false)))
        assertEquals(listOf("No matching lines in this reply's steps.", "The result of this reply's step isn't on this phone (the history has no result for it), so a matching line may be missing."), Evidence.notes(f))
        val two = Evidence.find("87%", listOf(Evidence.source(none, "", null, previews = false), Evidence.Source(other, "87%", true)))
        assertEquals(listOf("The result of 1 of this reply's 2 steps isn't on this phone (the history has no result for it), so a matching line may be missing."), Evidence.notes(two))
        // A result that is there and empty is still whole: nothing to say.
        assertTrue(Evidence.source(dfStep, "", null, previews = false).whole)
        assertEquals(listOf("No matching lines in this reply's steps."), Evidence.notes(Evidence.find("87%", listOf(Evidence.source(dfStep, "", null, previews = false)))))
    }

    @Test fun aVeryLongLineShowsThePartAroundTheWords() {
        val line = "a".repeat(5000) + " 87% " + "b".repeat(5000)
        val h = Evidence.find("87%", listOf(Evidence.Source(dfStep, "before\n$line\n" + "c".repeat(1000), true))).hits.single()
        assertTrue(h.text.length <= Evidence.LINE_MAX + 2)
        assertEquals("87%", h.text.substring(h.at, h.at + 3))
        assertTrue(h.text.startsWith("…") && h.text.endsWith("…"))
        assertTrue(h.after.single().length <= Evidence.LINE_MAX + 1 && h.after.single().endsWith("…"))
    }

    /** Round 1: words longer than the shown part of a line (240) made the part start after them, and the panel crashed drawing it. */
    @Test fun wordsLongerThanTheShownPartAreShownWholeAndMarkedRight() {
        for (n in listOf(242, 243, 300)) {
            val sel = (0 until n).map { "abcdefghij "[it % 11] }.joinToString("").trim()
            val line = "q".repeat(400) + sel + "z".repeat(1000 - 400 - sel.length)
            val h = Evidence.find(sel, listOf(Evidence.Source(dfStep, "before\n$line", true))).hits.single()
            assertTrue("$n: ${h.at}", h.at in 0..h.text.length - sel.length)
            assertEquals("$n: the words are where it marks them", sel, h.text.substring(h.at, h.at + sel.length))
            assertTrue("$n: cut either side", h.text.startsWith("…") && h.text.endsWith("…"))
        }
    }

    /** Round 1: a selection over two lines (paragraphs are joined by a line break) is never in one line: it isn't looked for. */
    @Test fun wordsOverSeveralLinesAreNotLookedFor() {
        val f = Evidence.find("87%\nof the disk", listOf(Evidence.Source(dfStep, df, false)))
        assertEquals(0, f.total)
        assertEquals(listOf("Choose words from one line to look for them."), Evidence.notes(f))
        assertEquals("outer line breaks don't count", 1, Evidence.find("\n87%\n", listOf(Evidence.Source(dfStep, df, true))).total)
    }

    /** Round 1: only what Show all can show (its first 200,000 characters) is looked through; a longer result is cut short. */
    @Test fun onlyWhatShowAllShowsIsLookedThrough() {
        val long = "a".repeat(app.talaria.history.StepOutput.MAX_SHOWN) + "\nneedle"
        val s = Evidence.source(step("a", "cat big.log", fullLength = long.length, fullKey = "7"), long, null, previews = false)
        assertFalse(s.whole)
        assertEquals(app.talaria.history.StepOutput.MAX_SHOWN, s.text.length)
        assertEquals(0, Evidence.find("needle", listOf(s)).total)
        assertTrue(Evidence.source(dfStep, "a".repeat(app.talaria.history.StepOutput.MAX_SHOWN), null, previews = false).whole)
    }
}
