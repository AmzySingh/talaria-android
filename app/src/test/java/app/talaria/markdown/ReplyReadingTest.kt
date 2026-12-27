package app.talaria.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shapes agents really write: steps with commands under them, small tables, names with underscores. */
class ReplyReadingTest {
    private fun parse(s: String) = MarkdownParser.parse(s)
    private fun plain(s: String) = InlineParser.plain(InlineParser.parse(s))
    private fun items(b: MdBlock) = (b as MdBlock.ListBlock).items
    private fun codes(s: String) = parse(s).filterIsInstance<MdBlock.Code>()

    // ---- FMT-1: what is indented under a list item ----

    private val install = MdBlock.Code("bash", "sudo apt update\nif true; then\n  sudo apt install nginx\nfi")

    private fun stepsWithCode(md: String) {
        val b = parse(md)
        assertEquals(md, listOf("ListBlock", "Code", "ListBlock"), b.map { it::class.simpleName })
        assertEquals(listOf("Install it:"), items(b[0]).map { it.text })
        assertEquals(md, install, b[1])
        assertEquals(listOf(2 to "Restart:"), items(b[2]).map { it.number to it.text })
        assertEquals(2, (b[2] as MdBlock.ListBlock).start)
    }
    private fun under(indent: String) = "```bash\n${install.text}\n```".lines().joinToString("\n") { indent + it }

    @Test fun codeStraightUnderAStep() = stepsWithCode("1. Install it:\n${under("   ")}\n2. Restart:")
    @Test fun codeUnderAStepAfterABlankLineFourSpacesIn() = stepsWithCode("1. Install it:\n\n${under("    ")}\n\n2. Restart:")
    @Test fun codeUnderAStepAfterABlankLineThreeSpacesIn() = stepsWithCode("1. Install it:\n\n${under("   ")}\n\n2. Restart:")
    @Test fun codeUnderAStepIndentedByATab() = stepsWithCode("1. Install it:\n${under("\t")}\n2. Restart:")

    @Test fun codeUnderANestedBullet() {
        val b = parse("- Config\n  - Edit it:\n\n    ```yaml\n    a:\n      b: 1\n    ```\n  - Save\n- Done")
        assertEquals(MdBlock.Code("yaml", "a:\n  b: 1"), b[1])
        assertEquals("the next bullets keep their level", listOf("Save" to 1, "Done" to 0), items(b[2]).map { it.text to it.depth })
        // The same for one that belongs to the outer bullet, however deep the bullet before it was.
        assertEquals(MdBlock.Code("sh", "x"), parse("- a\n  - b\n    - c\n\n    ```sh\n    x\n    ```")[1])
    }

    @Test fun anItemThatIsItselfACodeBlock() {
        val b = parse("1. ```bash\n   make\n   ```\n2. Next")
        assertEquals(MdBlock.Code("bash", "make"), b[1])
        assertEquals(listOf(2 to "Next"), items(b[2]).map { it.number to it.text })
    }

    @Test fun anUnclosedBlockUnderAnItemEndsWithTheItem() {
        val b = parse("- item\n  ```sh\n  ls\n\n# backup\ntext\n\n```\nother\n```")
        assertEquals(listOf(MdBlock.Code("sh", "ls"), MdBlock.Heading(1, "backup"), MdBlock.Paragraph("text"), MdBlock.Code(null, "other")), b.drop(1))
        assertEquals("one item's unclosed block doesn't take the next item", 2, codes("- a\n  ```sh\n  x\n- b\n  ```sh\n  y\n  ```").size)
    }

    /** Read before 1.11.5 too, and still: the code (or a line of it) isn't indented, though its marks are. */
    @Test fun codeThatIsNotIndentedLikeItsMarks() {
        assertEquals(listOf(MdBlock.Code("bash", "sudo apt update\nls")), codes("1. Do:\n\n   ```bash\nsudo apt update\nls\n   ```\n2. Next"))
        assertEquals(listOf(MdBlock.Code("bash", "sudo apt update\nls")), codes("1. Do:\n\n   ```bash\nsudo apt update\nls\n```\n2. Next"))
        assertEquals(listOf(MdBlock.Code("bash", "cat <<E\nline\nE")), codes("1. Do:\n   ```bash\n   cat <<E\nline\nE\n   ```\n2. Next"))
        assertEquals("ten and on: the marks three in", listOf(MdBlock.Code(null, "x")), codes("10. Do:\n   ```\n   x\n   ```\n11. Next"))
    }

    /** What each block is, and the steps by number: "2 Restart it.", "code: ls". */
    private fun shape(s: String) = parse(s).flatMap { b -> when (b) {
        is MdBlock.ListBlock -> b.items.map { (if (it.ordered) "${it.number} " else "- ") + it.text }
        is MdBlock.Code -> listOf("code: ${b.text}")
        is MdBlock.Paragraph -> listOf("text: ${b.text}")
        else -> listOf(b::class.simpleName!!)
    } }

    /** Review r1: what explains the code belongs to the step, and the next step is still one. */
    @Test fun aLineOfExplanationAfterAStepsCodeKeepsTheStepsAfterIt() {
        val md = "1. Install:\n   ```bash\n   apt update\n   ```\n   This refreshes the list.\n2. Restart it.\n3. Check it."
        assertEquals(listOf("1 Install:", "code: apt update", "text: This refreshes the list.", "2 Restart it.", "3 Check it."), shape(md))
        assertEquals(2, (parse(md).last() as MdBlock.ListBlock).start)
        assertEquals("after a table", listOf("1 See:", "Table", "text: Pick one.", "2 Go"), shape("1. See:\n   | a | b |\n   |---|---|\n   | 1 | 2 |\n\n   Pick one.\n2. Go"))
        assertEquals("a nested one", listOf("1 A", "2 b", "code: x", "text: Why.", "3 c", "2 D"), shape("1. A\n   2. b\n      ```\n      x\n      ```\n      Why.\n   3. c\n2. D"))
        assertEquals("a year at the start of a line isn't a step", listOf("1 A", "code: x", "text: It was in\n2024. Not since."), shape("1. A\n   ```\n   x\n   ```\n   It was in\n   2024. Not since."))
        assertEquals(listOf("1 A", "text: It was in\n2024. Not since."), shape("1. A\n\nIt was in\n2024. Not since."))
    }

    private val unclosed = "1. Install:\n   ```\n   sudo apt install nginx\n2. Start it:\n   ```\n   sudo systemctl start nginx\n   ```\n3. Done"

    /** Review r1: the next step's bare marks open its own block, they don't close the one before. */
    @Test fun anUnclosedBlockEndsAtTheNextStepWhateverOpensThere() {
        assertEquals(listOf("1 Install:", "code: sudo apt install nginx", "2 Start it:", "code: sudo systemctl start nginx", "3 Done"), shape(unclosed))
        assertEquals("bullets", listOf("- a", "code: x", "- b", "code: y", "- c"), shape("- a\n  ```\n  x\n- b\n  ```\n  y\n  ```\n- c"))
        assertEquals("nested", listOf("1 a", "- b", "code: x", "- c", "code: y", "2 d"), shape("1. a\n   - b\n     ```\n     x\n   - c\n     ```\n     y\n     ```\n2. d"))
        assertEquals("the code isn't indented", listOf("1 a", "code: x", "2 b", "code: y", "3 c"), shape("1. a\n   ```\nx\n2. b\n   ```\ny\n   ```\n3. c"))
        assertEquals("nor is this, but its numbers are its own", listOf("1 a", "code: 1. x\n2. y", "2 b"), shape("1. a\n   ```\n1. x\n2. y\n   ```\n2. b"))
        assertEquals("text and a block of its own after it", listOf("1 a", "code: x", "text: Then run:", "code: y", "text: Bye."), shape("1. a\n   ```\n   x\n\nThen run:\n```\ny\n```\nBye."))
        assertEquals(listOf("1 a", "code: x", "Heading", "code: y", "text: Bye."), shape("1. a\n   ```\n   x\n## Next\n```\ny\n```\nBye."))
    }

    /** Review r1: lines that must start at the edge (what "<<EOF" writes) are the block's, and so are its closing marks there. */
    @Test fun unindentedLinesAndClosingMarksStayWithTheirBlock() {
        assertEquals(listOf("1 Create:", "code: cat > a.env <<EOF\nKEY=1\nEOF", "2 Restart it."), shape("1. Create:\n   ```bash\n   cat > a.env <<EOF\nKEY=1\nEOF\n```\n2. Restart it."))
        assertEquals("empty lines and a comment in it", listOf("1 Do:", "code: cat > a.conf <<E\n# Main\n[a]\n\n[b]\nx=1\nE", "2 Next"), shape("1. Do:\n   ```bash\n   cat > a.conf <<E\n# Main\n[a]\n\n[b]\nx=1\nE\n```\n2. Next"))
        assertEquals("a list in it, under a numbered step", listOf("1 Do:", "code: cat > a.yml <<E\n- hosts: all\nE", "2 Next"), shape("1. Do:\n   ```bash\n   cat > a.yml <<E\n- hosts: all\nE\n   ```\n2. Next"))
    }

    /** #191: lines that look like the next item, in a block whose own closing marks still come. */
    @Test fun aListInACommandDoesNotEndItsBlock() {
        assertEquals("under a bullet", listOf("- Add:", "code: items:\n- a\n- b", "- Next"), shape("- Add:\n  ```yaml\n  items:\n- a\n- b\n  ```\n- Next"))
        assertEquals("under a step", listOf("1 Write:", "code: cat > notes.md <<EOF\n1. one\n2. two\nEOF", "2 Next"), shape("1. Write:\n   ```\n   cat > notes.md <<EOF\n1. one\n2. two\nEOF\n   ```\n2. Next"))
        assertEquals("after a heading and an empty line of its own", listOf("1 Write:", "code: cat > notes.md <<EOF\n## Todo\n\n1. one\nEOF", "text: Done."), shape("1. Write:\n   ```\n   cat > notes.md <<EOF\n## Todo\n\n1. one\nEOF\n   ```\n\nDone."))
        assertEquals("the next item's own block, both closed or not", listOf("- a", "code: x", "- b", "code: y"), shape("- a\n  ```\n  x\n- b\n  ```\n  y\n  ```"))
    }

    /** Review r1: "1." for every step is counted on, over what stands between them. */
    @Test fun stepsAllWrittenOneCountOn() {
        fun step(s: String) = "1. $s\n   ```\n   $s\n   ```\n"
        assertEquals(listOf("1 a", "code: a", "2 b", "code: b", "3 c", "code: c"), shape(step("a") + step("b") + "\n" + step("c")))
        assertEquals("each level its own", listOf("1 a", "1 x", "code: x", "2 y", "2 b", "1 z"), shape("1. a\n   1. x\n      ```\n      x\n      ```\n   1. y\n1. b\n   1. z"))
        assertEquals("a new list starts at one", listOf("1 a", "code: a", "text: Or:", "1 b", "- c", "1 d"), shape(step("a") + "\nOr:\n\n1. b\n\n- c\n\n1. d"))
        assertEquals("written numbers are kept", listOf("1 a", "code: a", "5 b"), shape(step("a") + "5. b"))
    }

    /** As a reply comes in, no step already there turns into text or code, whatever has come of the next line. */
    @Test fun stepsStayStepsAtEveryPointOfAReplyComingIn() {
        val explained = "1. Install:\n   ```bash\n   apt update\n   ```\n   This refreshes it.\n2. Restart it:\n   ```\n   x\n   ```\n   Why.\n3. Check it."
        for (md in listOf(unclosed, explained)) for (n in 0..md.length) {
            val part = md.take(n)
            val steps = part.lines().dropLast(1).mapNotNull { it.firstOrNull()?.takeIf(Char::isDigit) }
            assertEquals(part, steps, shape(part).map { it.first() }.filter(Char::isDigit).take(steps.size))
        }
    }

    /** Review r1: "more than" at the start of a wrapped line isn't a quote. */
    @Test fun aWrappedLineThatStartsWithMoreThanStaysInItsItem() =
        assertEquals(listOf("- needs >= 3 replicas", "- b"), shape("- needs\n  >= 3 replicas\n- b"))

    @Test fun aTableAndAQuoteUnderAnItem() {
        val t = parse("- item:\n  | a | b |\n  |---|---|\n  | 1 | 2 |\n- next")
        assertEquals(listOf("item:"), items(t[0]).map { it.text })
        assertEquals(MdBlock.Table(listOf("a", "b"), listOf(listOf("1", "2")), listOf(false, false)), t[1])
        assertEquals(listOf("next"), items(t[2]).map { it.text })
        val q = parse("- item\n  > quote")
        assertEquals(listOf("item"), items(q[0]).map { it.text }); assertEquals(MdBlock.Quote(listOf(MdBlock.Paragraph("quote"))), q[1])
    }

    @Test fun aLineBreakInAnItemIsKeptAndAWrappedLineIsJoined() {
        assertEquals(listOf("one\ntwo three"), items(parse("- one  \n  two\n  three").single()).map { it.text })
    }

    @Test fun manyIndentedLinesAreQuick() {
        for (s in listOf("- a\n" + "  more words\n".repeat(20_000), "- a\n  ```sh\n".repeat(10_000), "- a\n" + "  ~~~x\n  ```\n".repeat(10_000))) {
            val t = System.nanoTime(); parse(s); val ms = (System.nanoTime() - t) / 1_000_000
            assertTrue("${s.take(12)} took $ms ms", ms < 1000)
        }
    }

    // ---- FMT-3: tabs ----

    @Test fun tabsInCodeAreKept() {
        assertEquals(MdBlock.Code("make", "all:\n\tgo build"), parse("```make\nall:\n\tgo build\n```").single())
        assertEquals("under a step", listOf(MdBlock.Code("make", "all:\n\tgo build")), codes("1. Write:\n   ```make\n   all:\n   \tgo build\n   ```"))
        assertEquals("in a quote", MdBlock.Quote(listOf(MdBlock.Code(null, "a\tb"))), parse("> ```\n> a\tb\n> ```").single())
        assertEquals("elsewhere a tab is a space", MdBlock.Paragraph("a b"), parse("a\tb").single())
    }

    @Test fun listsNestedWithTabsNest() = assertEquals(listOf(0, 1, 2), items(parse("- A\n\t- B\n\t\t- C").single()).map { it.depth })

    // ---- FMT-4: what opens and closes a code block ----

    @Test fun aCommandBetweenThreeMarksOnOneLineIsNotAnOpenBlock() {
        val b = parse("Run this:\n\n```docker ps```\n\nThen look at it.")
        assertEquals(listOf("Run this:", "```docker ps```", "Then look at it."), b.map { (it as MdBlock.Paragraph).text })
        assertEquals(listOf(Inline.Code("docker ps")), InlineParser.parse("```docker ps```"))
    }

    @Test fun onlyTheMarkAloneClosesABlock() {
        assertEquals(listOf(MdBlock.Code("bash", "a\n```x\nb")), parse("```bash\na\n```x\nb\n```"))
        assertEquals("a longer one closes too", listOf(MdBlock.Code("a", "x"), MdBlock.Paragraph("y")), parse("```a\nx\n````  \ny"))
        assertEquals("a shorter one doesn't", listOf(MdBlock.Code("md", "```\nx\n```")), parse("````md\n```\nx\n```\n````"))
    }

    // ---- FMT-5: tables ----

    @Test fun shortSeparatorsMakeATable() {
        for (sep in listOf("|:-:|:-:|", "| - | - |", "|-|-|", "- | -")) assertTrue(sep, parse("| a | b |\n$sep\n| 1 | 2 |").single() is MdBlock.Table)
        assertEquals(listOf(MdBlock.Paragraph("Status: up | down"), MdBlock.Rule, MdBlock.Paragraph("Next")), parse("Status: up | down\n---\nNext"))
        assertTrue("as many columns as headings", parse("a | b | c\n--- | ---\n1 | 2 | 3").none { it is MdBlock.Table })
        assertTrue("a heading with a bar in it", parse("| a \\| b | c |\n|---|---|\n| 1 | 2 |").single() is MdBlock.Table)
    }

    // ---- FMT-6: line breaks and entities ----

    @Test fun htmlLineBreaksAndEntities() {
        for (br in listOf("<br>", "<br/>", "<br />", "<BR>")) assertEquals(listOf(Inline.Text("a"), Inline.Break, Inline.Text("b")), InlineParser.parse("a${br}b"))
        assertEquals(listOf(Inline.Code("<br>")), InlineParser.parse("`<br>`"))
        assertEquals(listOf(Inline.Code("&lt;")), InlineParser.parse("`&lt;`"))
        assertEquals("<b> & \"it's\" x", plain("&lt;b&gt; &amp; &quot;it&#39;s&quot;&nbsp;x"))
        assertEquals("only once", "&lt;", plain("&amp;lt;"))
        assertEquals("nothing else is read", "<b>x</b> &copy; AT&T <brx>", plain("<b>x</b> &copy; AT&T <brx>"))
        assertEquals("https://a.com/?a=1&lt;=2", (InlineParser.parse("https://a.com/?a=1&lt;=2").single() as Inline.Link).address.url)
    }

    // ---- FMT-7 and FMT-12: marks that aren't marks ----

    @Test fun namesKeepTheirUnderscores() {
        for (s in listOf("TALARIA__DB__HOST", "mcp__github__list_issues", "2 ** 3 and 3 ** 2", "a __ b __ c", "x __a__b")) assertEquals(s, plain(s))
        assertEquals(listOf(Inline.Bold(listOf(Inline.Text("Bold:"))), Inline.Text("text")), InlineParser.parse("**Bold:**text"))
        assertEquals(listOf(Inline.Bold(listOf(Inline.Text("a__b"))), Inline.Text(".")), InlineParser.parse("__a__b__."))
        assertEquals(listOf(Inline.Bold(listOf(Inline.Text("bold "), Inline.Italic(listOf(Inline.Text("it")))))), InlineParser.parse("**bold *it***"))
    }

    @Test fun aSingleStarNeverClosesOnHalfOfTwo() {
        assertEquals(listOf(Inline.Italic(listOf(Inline.Text("italic with "), Inline.Bold(listOf(Inline.Text("bold"))), Inline.Text(" inside")))), InlineParser.parse("*italic with **bold** inside*"))
        assertEquals(listOf(Inline.Text("Match *.kt files and "), Inline.Bold(listOf(Inline.Text("bold"))), Inline.Text(" text")), InlineParser.parse("Match *.kt files and **bold** text"))
        assertEquals(listOf(Inline.Bold(listOf(Inline.Italic(listOf(Inline.Text("bold italic")))))), InlineParser.parse("***bold italic***"))
        assertEquals(listOf(Inline.Italic(listOf(Inline.Text("a "), Inline.Bold(listOf(Inline.Text("b"))))), Inline.Text(" c")), InlineParser.parse("*a **b*** c"))
        assertEquals("2 ** 3 = 8", plain("*2 ** 3* = 8"))
    }

    /** A star or an underscore inside `code` is the code's own: it closes no bold, italic or strike around it. */
    @Test fun marksInsideCodeCloseNothing() {
        assertEquals(listOf(Inline.Bold(listOf(Inline.Code("**kwargs")))), InlineParser.parse("**`**kwargs`**"))
        assertEquals(listOf(Inline.Bold(listOf(Inline.Text("Edited "), Inline.Code("src/**/*.ts")))), InlineParser.parse("**Edited `src/**/*.ts`**"))
        assertEquals(listOf(Inline.Text("Match *.log and "), Inline.Code("*.txt")), InlineParser.parse("Match *.log and `*.txt`"))
        assertEquals(listOf(Inline.Italic(listOf(Inline.Text("all "), Inline.Code("*.txt"), Inline.Text(" files")))), InlineParser.parse("*all `*.txt` files*"))
        assertEquals(listOf(Inline.Strike(listOf(Inline.Code("a ~~ b")))), InlineParser.parse("~~`a ~~ b`~~"))
        assertEquals(listOf(Inline.Bold(listOf(Inline.Code("a ` ** b")))), InlineParser.parse("**``a ` ** b``**"))
    }

    @Test fun aCodeMarkWithoutAPairHidesNoClosingMark() {
        assertEquals(listOf(Inline.Bold(listOf(Inline.Text("a ` b"))), Inline.Text(" c")), InlineParser.parse("**a ` b** c"))
        assertEquals("an escaped one opens nothing", listOf(Inline.Bold(listOf(Inline.Text("a ` b"))), Inline.Text(" and "), Inline.Code("c")), InlineParser.parse("**a \\` b** and `c`"))
    }

    // ---- FMT-16: small ones ----

    @Test fun aHeadingKeepsAHashThatIsPartOfAWord() {
        assertEquals(listOf(MdBlock.Heading(2, "C#"), MdBlock.Heading(2, "Done"), MdBlock.Heading(2, "F# notes")), parse("## C#\n## Done ##\n## F# notes #"))
    }

    @Test fun aLineRightUnderTextIsALine() {
        assertEquals(listOf(MdBlock.Paragraph("text"), MdBlock.Rule, MdBlock.Paragraph("more")), parse("text\n---\nmore"))
        assertEquals(listOf(MdBlock.Paragraph("Title"), MdBlock.Rule), parse("Title\n===="))
        assertEquals(listOf(MdBlock.Paragraph("====")), parse("===="))
    }

    @Test fun aSpacedLineAfterAListIsALine() {
        val list = MdBlock.ListBlock(false, listOf(ListItem("a", 0), ListItem("b", 0)))
        for (rule in listOf("* * *", "- - -")) for (gap in listOf("\n", "\n\n"))
            assertEquals("$rule$gap", listOf(list, MdBlock.Rule, MdBlock.Paragraph("Text")), parse("- a\n- b$gap$rule\n\nText"))
        assertEquals("two are still an item", 3, items(parse("- a\n- b\n- - x").single()).size)
    }

    @Test fun anItemWhoseBoldIsComingInIsNoLine() {
        for (gap in listOf("\n", "\n\n")) assertEquals(listOf("**One:** x", "**"), items(parse("* **One:** x$gap* **").single()).map { it.text })
        for (s in listOf("* **", "** **")) assertFalse(s, MdBlock.Rule in parse(s))
        for (s in listOf("***", "* * *", "- - -", "****")) assertEquals(s, listOf(MdBlock.Rule), parse(s))
    }

    @Test fun aListAfterASpacedLineCountsFromItsOwnStart() {
        assertEquals(listOf(1, 1), parse("1. a\n2. b\n\n* * *\n\n1. c").filterIsInstance<MdBlock.ListBlock>().map { it.start })
    }

    @Test fun aTickedStepKeepsItsPlaceInTheNumbers() {
        fun marks(s: String) = markers(items(parse(s).single()))
        assertEquals(listOf("1.", "☑", "3.", "☐", "5."), marks("1. a\n2. [x] b\n3. c\n4. [ ] d\n5. e"))
        assertEquals("a list that starts at a ticked step", listOf("☑", "5."), marks("4. [x] a\n5. b"))
        assertEquals("ticked bullets under a step count nothing", listOf("1.", "☑", "2."), marks("1. a\n   - [x] b\n2. c"))
    }

    @Test fun everyMarkCanBeEscaped() = assertEquals("\$100, <tag>, 50%, a\"b", plain("\\\$100, \\<tag\\>, 50\\%, a\\\"b"))

    @Test fun aPictureLinkHasNoStrayMark() {
        assertEquals("A chart", plain("![A chart](https://a.com/x.png)")); assertTrue(InlineParser.parse("![A chart](https://a.com/x.png)").single() is Inline.Link)
        assertEquals("Wow! [x] and ![y]", plain("Wow! [x] and ![y]"))
    }

    @Test fun listsNestedByFourSpacesGoOneStepAtATime() {
        assertEquals(listOf(0, 1, 2, 3, 1, 0), items(parse("- a\n    - b\n        - c\n            - d\n    - e\n- f").single()).map { it.depth })
        assertEquals("right-aligned numbers are one level", listOf(0, 0), items(parse(" 9. a\n10. b").single()).map { it.depth })
    }

    @Test fun aNoteSaysWhatItIs() {
        assertEquals(MdBlock.Quote(listOf(MdBlock.Paragraph("**Note**\nBack up first."))), parse("> [!NOTE]\n> Back up first.").single())
        assertEquals(MdBlock.Quote(listOf(MdBlock.Paragraph("**Warning**"))), parse("> [!warning]").single())
        assertEquals(MdBlock.Quote(listOf(MdBlock.Paragraph("[!NOTE] x"))), parse("> [!NOTE] x").single())
        assertFalse("not at any place but the start", "**" in (parse("> a\n> [!NOTE]").single() as MdBlock.Quote).blocks.toString())
    }
}
