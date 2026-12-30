package app.talaria.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** A reply read as it comes in: at every step the same blocks as when all of it is read at once, and what is over isn't read again. */
class GrowingReplyTest {

    private val t = "```"
    private val prose = "# Disk on ci-1\n\nThe disk is **94%** full.\nIt grew by 3 GB since Monday.\n\n## Critical: what to do\nRemove the old images, see https://example.com/docs/prune for how.\n\n" +
        "- one\n- two\n  goes on\n\nThen look again.\n\n---\n\nHigh: not a heading\n\n### High: the log\n\nLast words, with `code` in them.\n"
    private val table = "Intro:\n\n| Host | CPU | Note |\n|---|--:|:-:|\n| a | 1.2% | x \\| y |\n| b | – | [z](https://z.example) |\n| c | 12 apples |\n| d\t| 7% | `q` | too many |\n\nAfter it.\n"

    private val samples = mapOf(
        "prose" to prose,
        "marks inside code" to "Run:\n\n$t$t\n$t bash\nls\n$t\n$t$t\n\nand\n\n~~~ kotlin\nval a = \"\"\"$t\"\"\"\n$t\n~~~\n\ndone\n",
        "open code" to "Run this:\n${t}bash\nfor i in 1 2; do\n\n  echo \$i | sort\n\n# a comment\n- not a list\n| a | b |\n|---|---|\n",
        "code under a list" to "Steps:\n\n1. First\n\n   ${t}bash\n   ls\n   $t\n\n2. Second:\n   $t\n   a\n   $t\n3. Third\n\nText after.\n\n1. New list\n",
        "code under a list, its lines at the edge" to "1. Write it:\n   ${t}bash\n   cat <<EOF > x\nline one\n- item\n2. two\nEOF\n   $t\n2. Next\n\nEnd.\n\nMore.\n\nAnd more.\n",
        "code under a list, never closed" to "- Do this\n  $t\n  ls\n\nText at the edge.\n\nMore text.\n\n## Heading\n\n$t\nclosed late\n$t\n\nEnd.\n\nReally.\n",
        "code on an item's own line" to "1. ${t}bash\n   ls\n   $t\n1. ${t}\n   pwd\n   $t\n\nAfter.\n\n1. again\n",
        "loose lists" to "- a\n\n- b\n\n  more of b\n\n- c\n    - deep\n    - [x] ticked\n\n* other\n* kind\n\n1) one\n2) two\n\nText\n\n- [ ] open\n",
        "counted on" to "1. one\n\n   > quoted\n\n1. two\n\n   $t\n   x\n   $t\n\n1. three\n\nText at the edge.\n\n1. from one again\n1. two\n",
        "a number in text" to "It was in\n2024. Then it stopped\n1. and a list\n2. goes on\n\nEnd.\n",
        "table" to table,
        "a table right under text, and text right under it" to "**Hosts**\n| a | b |\n|---|---|\n| 1 | 2 |\nNo bar here.\n| 3 | 4 |\n\n# Head | er\n| - | - |\n\nEnd.\n",
        "nearly a table" to "| a | b |\n| - | - | - |\n| 1 | 2 |\n\na | b\nc | d\n\nx | y\n--|--\n1 | 2\n",
        "a table in a list" to "- item\n\n  | a | b |\n  |---|---|\n  | 1 | 2 |\n\n- next\n\nEnd.\n\n| a |\n|---|\n| 1 |\n- a list\n",
        "quotes" to "> [!NOTE]\n> Look here\n> | a | b |\n> |---|---|\n> | 1 | 2 |\n>\n> > deeper\n> $t\n> code\n> $t\n\nText\n> right under\nand on\n\n>= 5 | x\n",
        "lines under a title" to "Title\n====\n\nOther\n---\n\n=====\n\n* * *\n\n***\n\n** **\n\n- - -\nText\n",
        "tabs" to "-\tone\n\t- two\n\n\t\tgoes\ton\n\nText\there\n\n\tindented\n\n$t\n\tcode\ttab\n$t\n\n| a\t| b |\n|---|---|\n|\t1 | 2\t|\n\nEnd\n",
        "headings" to "#no\n\n# yes #\n## C#\n###### six\n####### seven\n\nCritical: x\n# critical: y\nText\n# right under\n",
        "answer card" to "All good now.\n\n${t}talaria-card\ntitle: Disk on ci-1\nfact: Used | 94% of 200 GB\nbutton: Show me the list first\nnext: Remove it\n$t\n",
        "odd spaces" to "a\n \n b\n - c\n\n   \n  two in\n    four in\n\nx  \ny\n\n\n\n\nz",
    )

    private fun full(s: String) = MarkdownParser.parse(s)
    private val all get() = samples + samples.map { (name, s) -> "$name, from Windows" to s.replace("\n", "\r\n") } +
        ("all of them" to samples.values.joinToString("\n\n")) + ("all, close together" to samples.values.joinToString("") { it.trim() + "\n" })

    @Test fun atEveryLetterItIsWhatTheWholeTextGives() {
        for ((name, s) in all) {
            val r = GrowingReply()
            for (n in 1..s.length) assertEquals("$name, $n letters: …${s.substring(maxOf(0, n - 40), n)}", full(s.substring(0, n)), r.read(s.substring(0, n)))
            assertEquals("$name, over", full(s), r.read(s, complete = true))
        }
    }

    @Test fun inPiecesAndWithOtherTextInItsPlace() {
        val rnd = Random(11)
        val texts = all.values.toList()
        repeat(400) { round ->
            val r = GrowingReply()
            var s = texts.random(rnd)
            var n = 0
            repeat(30) {
                when (rnd.nextInt(12)) {
                    0 -> { s = texts.random(rnd); n = rnd.nextInt(s.length + 1) } // another reply
                    1 -> n = rnd.nextInt(n + 1) // shorter
                    2 -> { val at = rnd.nextInt(n + 1); s = s.substring(0, at) + listOf("x", "\n", "\n\n", "|", "$t\n", "- ").random(rnd) + s.substring(at) } // changed above
                    3 -> { s = s.substring(0, n) + texts.random(rnd); n = minOf(s.length, n + rnd.nextInt(60)) } // something else follows
                    else -> n = minOf(s.length, n + rnd.nextInt(80))
                }
                val now = s.substring(0, n)
                val complete = rnd.nextInt(15) == 0
                assertEquals("round $round, step $it: $now", full(now), r.read(now, complete))
            }
        }
    }

    /** Random lines of the kinds that matter to each other, letter by letter. */
    @Test fun linesInAnyOrder() {
        val lines = listOf("", "", "", "text", "text", "- a", "1. a", "1. b", "2. b", "  in", "   $t", "$t", "$t", "  - deep", "| a | b |", "|---|---|", "| 1 | 2 |", "> q", "# h", "---", "====", "EOF", "    four", "\ttab", "1. $t", "a | b", "  | a | b |", "  |---|---|")
        repeat(1500) { seed ->
            val rnd = Random(seed)
            val s = List(4 + rnd.nextInt(14)) { lines.random(rnd) }.joinToString("\n")
            val r = GrowingReply()
            var n = 0
            while (n < s.length) { n = minOf(s.length, n + 1 + rnd.nextInt(4)); assertEquals("seed $seed:\n${s.substring(0, n)}", full(s.substring(0, n)), r.read(s.substring(0, n))) }
        }
    }

    @Test fun whatIsOverStaysTheSameObject() {
        val s = (1..6).joinToString("\n") { prose + "\n" + table }
        val r = GrowingReply()
        var before = emptyList<MdBlock>()
        for (n in 1..s.length step 7) {
            val now = r.read(s.substring(0, n))
            for (i in 0 until before.size - 2) assertSame("block $i at $n", before[i], now[i])
            before = now
        }
        val last = r.read(s.substring(0, 1 + (s.length - 1) / 7 * 7), complete = true)
        assertEquals(before.size, last.size)
        last.forEachIndexed { i, b -> assertSame("as it ends, block $i", before[i], b) }
    }

    @Test fun aTablesRowsStayTheSameObjectsAndTheTableItselfIsNew() {
        val r = GrowingReply()
        var s = "Hosts\n\n| a | b |\n|---|---|\n"
        fun table() = r.read(s).filterIsInstance<MdBlock.Table>().single()
        var before = table()
        repeat(80) {
            s += "| host-$it | "; val half = table(); assertEquals(it + 1, half.rows.size)
            for (i in 0 until it) assertSame(before.rows[i], half.rows[i])
            s += "$it |\n"; val now = table()
            assertTrue("a new one: it is drawn again", now !== before && now.rows !== before.rows)
            for (i in 0 until it) assertSame(before.rows[i], now.rows[i])
            before = now
        }
        s += "\nThat's all of them.\n\nAnd"
        assertSame("over, it is the one that was drawn", before, table())
    }

    private fun linesRead(f: () -> Unit): Int { var n = 0; MarkdownParser.onLines = { n += it }; try { f() } finally { MarkdownParser.onLines = null }; return n }

    /** However long it is by then, a few words more are a few lines read. */
    @Test fun itsLengthDoesntMatter() {
        val rows = (1..600).joinToString("\n") { "| host-$it | $it% | fine |" }
        for ((name, s) in listOf("prose" to List(40) { prose }.joinToString("\n"), "table" to "| a | b | c |\n|---|---|---|\n$rows\n")) {
            val r = GrowingReply()
            var n = s.length / 10
            r.read(s.substring(0, n))
            var most = 0
            while (n < s.length) { n = minOf(s.length, n + 9); most = maxOf(most, linesRead { r.read(s.substring(0, n)) }) }
            assertTrue("$name: $most lines at once, of ${s.lines().size}", most < 30)
        }
    }

    /** What ended a table can be another line by the next time, also a row of it. */
    @Test fun aRowInPlaceOfTheLineThatEndedTheTable() {
        val rows = "| a | b |\n|---|---|\n| 1 | 2 |\n"
        for (steps in listOf(listOf("$rows\n", "$rows| 3 | 4"), listOf("$rows\n", rows, "$rows| 3 | 4 |\n"))) {
            val r = GrowingReply()
            for (now in steps) assertEquals(MarkdownParser.parse(now), r.read(now))
        }
    }

    @Test fun columnsOfNumbersAsTheWholeTableSaysIt() {
        val cells = listOf("1", "12%", "-", "", "–", "$3.50", "~5", "~", "x", "12 apples", "1.2 GB", "**4**", "$")
        repeat(300) { seed ->
            val rnd = Random(seed)
            val reading = TableReading()
            val r = GrowingReply()
            // Mostly numbers, so that a column is one for a while and then isn't.
            val s = "| a | b | c |\n|---|---|${if (seed % 5 == 0) "--:" else "---"}|\n" + List(12) { "| ${cells.random(rnd)} | ${cells.take(if (rnd.nextInt(8) == 0) 13 else 7).random(rnd)} | ${cells[rnd.nextInt(2)]} |\n" }.joinToString("")
            for (n in 1..s.length) (r.read(s.substring(0, n)).lastOrNull() as? MdBlock.Table)?.let { t ->
                assertEquals("seed $seed\n${s.substring(0, n)}", t.header.indices.map(t::alignEnd), reading.ends(t))
            }
        }
    }
}
