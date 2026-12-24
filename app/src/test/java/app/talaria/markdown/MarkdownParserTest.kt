package app.talaria.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {
    @Test fun blocks() {
        val md = """
            # Title
            Some **bold** and *italic* text
            continues here.

            - one
            - two
              - nested
            1. first
            2. second

            ```kotlin
            val x = 1
            ```
            > quoted

            | Host | Status |
            |------|:------:|
            | web-1 | ok |
            | db-1 | open \| bad |

            ---
        """.trimIndent()
        val b = MarkdownParser.parse(md)
        assertEquals(MdBlock.Heading(1, "Title"), b[0])
        assertEquals(MdBlock.Paragraph("Some **bold** and *italic* text\ncontinues here."), b[1])
        val ul = b[2] as MdBlock.ListBlock
        assertEquals(listOf("one", "two", "nested"), ul.items.map { it.text }); assertEquals(1, ul.items[2].depth)
        assertTrue((b[3] as MdBlock.ListBlock).ordered)
        assertEquals(MdBlock.Code("kotlin", "val x = 1"), b[4])
        assertTrue(b[5] is MdBlock.Quote)
        val t = b[6] as MdBlock.Table
        assertEquals(listOf("Host", "Status"), t.header); assertEquals(listOf("db-1", "open | bad"), t.rows[1])
        assertEquals(MdBlock.Rule, b[7])
    }

    @Test fun tableColumnsOfNumbersAlignRight() {
        val t = MarkdownParser.parse("| When | Kit | Note | Marked |\n|---|---|:--|--:|\n| 2024 | **$175–235** | cheap | x |\n| Now | £699+ | 12 things | y |\n| ? | – | 3 | z |").single() as MdBlock.Table
        assertEquals(listOf(false, true, false, true), (0..3).map { t.alignEnd(it) })
        listOf("~$2,000", "607%", "1,200.5", "-3", "12 GB", "£5", "≈ 4", "10–20", "1.5x").let { v -> assertTrue(MdBlock.Table(listOf("a", "b"), v.map { listOf("r", it) }).alignEnd(1)) }
    }

    @Test fun nestedListsKeepTheirOwnKind() {
        val l = MarkdownParser.parse("1. A\n  - x\n  - y\n2. B").single() as MdBlock.ListBlock
        assertEquals(listOf(true, false, false, true), l.items.map { it.ordered })
        assertEquals(listOf(0, 1, 1, 0), l.items.map { it.depth })
    }

    @Test fun hugeHeadingLineIsFast() {
        val t = System.nanoTime()
        MarkdownParser.parse("# a" + " ".repeat(20000) + "b" + " ".repeat(20000))
        assertTrue((System.nanoTime() - t) / 1_000_000 < 500)
    }

    @Test fun severityHeadings() {
        val b = MarkdownParser.parse("### Critical: db-1 is open\n## high: updates\n## Lowly heading")
        assertEquals(MdBlock.Heading(3, "db-1 is open", Severity.Critical), b[0])
        assertEquals(Severity.High, (b[1] as MdBlock.Heading).severity)
        assertEquals(null, (b[2] as MdBlock.Heading).severity)
    }

    @Test fun unclosedFenceStillRendersWhileStreaming() {
        assertEquals(MdBlock.Code(null, "partial"), MarkdownParser.parse("```\npartial").single())
    }

    @Test fun inline() {
        val n = InlineParser.parse("Run `df -h` then **check *this*** and [docs](https://x.y/z) or https://a.b/c.")
        assertEquals(Inline.Code("df -h"), n[1])
        assertTrue(n[3] is Inline.Bold)
        assertEquals("https://x.y/z", (n[5] as Inline.Link).address.url)
        assertEquals("https://a.b/c", (n[7] as Inline.Link).address.url)
        assertEquals("Run df -h then check this and docs or https://a.b/c.", InlineParser.plain(n))
    }

    @Test fun unsafeLinksBecomeText() {
        assertEquals(listOf(Inline.Text("x")), InlineParser.parse("[x](javascript:alert(1))").filter { it !is Inline.Text || (it as Inline.Text).text.isNotBlank() }.take(1))
    }

    @Test fun snakeCaseIsNotItalic() {
        assertEquals("my_var_name", InlineParser.plain(InlineParser.parse("my_var_name")))
        assertTrue(InlineParser.parse("my_var_name").all { it is Inline.Text })
    }

    /** 1.9.3: each `>` was another level of parsing and drawing; past 8 they are plain text. */
    @Test fun deepQuotesStopNesting() {
        var b = MarkdownParser.parse(">".repeat(5_000) + " deep").single()
        var levels = 0
        while (b is MdBlock.Quote) { levels++; b = b.blocks.single() }
        assertEquals(8, levels)
        assertEquals(">".repeat(4_992) + " deep", (b as MdBlock.Paragraph).text)
        assertEquals(8, generateSequence(MarkdownParser.parse((0 until 5_000).joinToString("\n") { ">".repeat(it + 1) + " $it" }).single()) { (it as? MdBlock.Quote)?.blocks?.lastOrNull() }.count { it is MdBlock.Quote })
    }
}
