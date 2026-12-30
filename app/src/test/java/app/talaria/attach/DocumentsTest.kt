package app.talaria.attach

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 1.12.4 (#214): the words of documents. The samples were written by other programs' libraries (test/resources/docs/make.py, make2.py); what must never go is called SECRET… in them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = app.talaria.ui.TestApp::class)
class DocumentsTest {
    private val samples = listOf("report.docx", "budget.xlsx", "formulas.xlsx", "talk.pptx", "plan.odt", "bills.ods", "talk.odp", "book.epub", "letter.rtf")
    private fun sample(name: String) = javaClass.getResourceAsStream("/docs/$name")!!.readBytes()
    private fun read(b: ByteArray, name: String = "x"): Words = Documents.read(RawFile(name, b)).let { w -> Words(w.piece, w.parts.map { Documents.clean(it) }, w.left) }
    private fun words(name: String) = read(sample(name), name).also { assertFalse(it.parts.toString(), "SECRET" in it.parts.toString()) }
    private fun all(name: String) = words(name).parts.joinToString("\n\n")
    private fun refused(b: ByteArray, name: String = "x"): String = try { "read: " + read(b, name).parts.toString().take(200) } catch (e: Refused) { e.words }
    private fun zip(vararg parts: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> for ((n, b) in parts) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } } }.toByteArray()
    private val rels = """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="a" Type="http://x/officeDocument" Target="%s"/></Relationships>"""
    private val w = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\""
    private fun word(body: String, before: String = "", vararg more: Pair<String, ByteArray>) = zip("_rels/.rels" to rels.format("word/document.xml").toByteArray(), "word/document.xml" to "$before<w:document $w><w:body>$body</w:body></w:document>".toByteArray(), *more)
    private fun para(t: String) = "<w:p><w:r><w:t>$t</w:t></w:r></w:p>"

    // ---- what goes ----

    @Test fun wordKeepsHeadingsListsClausesTablesAndNotes() {
        val r = words("report.docx"); assertNull(r.piece); val t = r.parts.single()
        for (line in listOf("# Boiler service report", "# What was found", "The pressure was 1.4 bar, which is fine — “good” even. Café.", "- Valve checked", "1. Close the valve", "2. Drain the tank", "Part | Price | Note", "Pump | £120.00 | two years / guarantee",
            "Agreed price: £250", "4. Payment", "  4.1 Within 30 days", "  4.2 Late payment", "    (a) costs interest", "    (b) and a fee", "5. Ending", "After the box", "Private and confidential")) assertTrue("$line\n---\n$t", line in t.lines())
        assertEquals("a box in the page is in the file twice", 1, t.lines().count { it == "In a box" })
        assertEquals(listOf("Text deleted with “track changes” is left out.", "Hidden text is left out.", "Comments are left out."), r.left)
    }
    @Test fun wordsNotesStandWhereTheyWereAndAtTheEnd() {
        val links = """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="f" Type="http://x/footnotes" Target="footnotes.xml"/></Relationships>"""
        val t = read(word("<w:p><w:r><w:t>Paid</w:t><w:footnoteReference w:id=\"2\"/><w:t>.</w:t></w:r></w:p>", "", "word/_rels/document.xml.rels" to links.toByteArray(),
            "word/footnotes.xml" to "<w:footnotes $w><w:footnote w:id=\"0\" w:type=\"separator\"><w:p/></w:footnote><w:footnote w:id=\"2\">${para("In cash")}</w:footnote></w:footnotes>".toByteArray())).parts.single()
        assertEquals("Paid[note 1].\n\n--- Notes ---\n[note 1] In cash", t)
    }
    @Test fun excelShowsWhatItsCellsShow() {
        val r = words("budget.xlsx"); assertEquals(Piece.Sheet, r.piece)
        assertEquals("--- Sheet: Budget ---\nItem\tPaid on\tAmount\tShare\tExact\tAt\tTook\nRent, March\t2026-03-01\t£1,234.50\t12.5%\t0.3\t2026-03-01 14:30\t36:00:00\nRefund\t1900-02-01\t-20.00\t-\tTRUE\t1,234,568\t3 pcs\n\n\t\t1214.50", r.parts[0])
        assertEquals(listOf("--- Sheet: Empty ---\n(empty)", "--- Sheet: Plan & more ---\n\tx < y", "--- Sheet: Graph ---\n(only a chart)"), r.parts.drop(1))
        assertEquals(listOf("The hidden sheet “Costs” is left out.", "Hidden rows, columns or cells are left out.", "Comments are left out."), r.left)
    }
    @Test fun aFormulaWithoutAResultGoesAsAFormula() { val r = words("formulas.xlsx"); assertTrue(r.parts[0], r.parts[0].endsWith("2\t2026-12-23\n3\t09:05\n=A1*A2")); assertEquals(listOf("Some formulas have no result saved in the file: they go as formulas."), r.left) }
    /** An Excel file of one sheet: each cell of its one row, with the look of its own. */
    private fun sheet(vararg cells: Pair<String, String>): Words {
        fun links(vararg l: String) = "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" + l.joinToString("") { t -> "<Relationship Id=\"$t\" Type=\"http://x/$t\" Target=\"$t.xml\"/>" } + "</Relationships>"
        val m = "xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\""
        fun q(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
        return read(zip("_rels/.rels" to rels.format("xl/workbook.xml").toByteArray(), "xl/_rels/workbook.xml.rels" to links("worksheet", "styles", "sharedStrings").toByteArray(),
            "xl/workbook.xml" to "<workbook $m><sheets><sheet name=\"A\" sheetId=\"1\" r:id=\"worksheet\"/></sheets></workbook>".toByteArray(),
            "xl/sharedStrings.xml" to "<sst $m><si><t>Shared</t></si></sst>".toByteArray(),
            "xl/styles.xml" to "<styleSheet $m><numFmts>${cells.mapIndexed { i, (f, _) -> "<numFmt numFmtId=\"${200 + i}\" formatCode=\"${q(f)}\"/>" }.joinToString("")}</numFmts><cellXfs>${cells.indices.joinToString("") { "<xf numFmtId=\"${200 + it}\"/>" }}</cellXfs></styleSheet>".toByteArray(),
            "xl/worksheet.xml" to "<worksheet $m><sheetData><row r=\"1\">${cells.mapIndexed { i, (_, c) -> c.replaceFirst("<c", "<c s=\"$i\"") }.joinToString("")}</row></sheetData></worksheet>".toByteArray()))
    }
    /** Three ways a file holds a text: all are hidden by a look whose part for text is empty, and shown by any other. */
    @Test fun aTextThatItsLookHidesIsLeftOut() {
        val texts = listOf("<c t=\"s\"><v>0</v></c>", "<c t=\"str\"><f>B1</f><v>Shared</v></c>", "<c t=\"inlineStr\"><is><t>Shared</t></is></c>")
        for (t in texts) {
            for (f in listOf(";;;", "0;-0;0;", "0;-0;0;[Red]", "0;-0;0;_)", "0;-0;0;* ", "0;\";\";0;",
                // words of its own, or none, but never the cell's
                "\"\";\"\";\"\";\"\"", ";;;\"***\"", ";;;\" \"", ";;;\\ ", ";;;-", "0;-0;0;\"-\"", "0;0;0;\"hidden @\"", ";;;\\@", ";;;[Red]\"x\"_)", ";;;[$€-2]")) { val r = sheet("General" to "<c><v>7</v></c>", f to t); assertEquals("$f $t", "--- Sheet: A ---\n7", r.parts.single()); assertEquals(f, listOf(Xlsx.HIDDEN), r.left) }
            for (f in listOf(";;", "0;-0;;@", "General", "@", "0;-0;0;\"to \"@", "\"a;b;c;\"0", "\"-\"", "0;-0;\"-\"", ";;;\"x\"@", ";;;@\"\"", ";;;General", "0;0;0;0", ";;;\"open")) { val r = sheet(f to t); assertEquals("$f $t", "--- Sheet: A ---\nShared", r.parts.single()); assertEquals(f, emptyList<String>(), r.left) }
        }
    }
    /** A date held as one is a number to its look. */
    @Test fun aDateThatItsLookHidesIsLeftOut() {
        val day = "<c t=\"d\"><v>2026-12-24</v></c>"
        for (f in listOf(";;;", "\"\";\"\";\"\"", ";;")) { val r = sheet("General" to "<c><v>7</v></c>", f to day); assertEquals(f, "--- Sheet: A ---\n7", r.parts.single()); assertEquals(f, listOf(Xlsx.HIDDEN), r.left) }
        for (f in listOf("yyyy-mm-dd", "General", "0;;;", "dd/mm/yyyy;;;")) { val r = sheet(f to day); assertEquals(f, "--- Sheet: A ---\n2026-12-24", r.parts.single()); assertEquals(f, emptyList<String>(), r.left) }
    }
    /** A formula goes only where the file has no result for it, never for one whose result shows as nothing. */
    @Test fun aFormulaWhoseResultShowsNothingIsNotSent() {
        val hidden = sheet("General" to "<c><v>7</v></c>", ";;;" to "<c><f>SECRET1</f><v>12</v></c>"); assertEquals("--- Sheet: A ---\n7", hidden.parts.single()); assertEquals(listOf(Xlsx.HIDDEN), hidden.left)
        for (v in listOf("0", "0.0")) { val zero = sheet("General" to "<c><v>7</v></c>", "0;-0;;@" to "<c><f>A1-A1</f><v>$v</v></c>"); assertEquals("--- Sheet: A ---\n7", zero.parts.single()); assertEquals("a zero that isn't shown is nothing to say", emptyList<String>(), zero.left) }
        val empty = sheet("General" to "<c><v>7</v></c>", "General" to "<c t=\"str\"><f>IF(A1,\"\")</f><v></v></c>"); assertEquals("its result is no words", "--- Sheet: A ---\n7", empty.parts.single()); assertEquals(emptyList<String>(), empty.left)
        for (c in listOf("<c><f>A1*2</f></c>", "<c><f>A1*2</f><v></v></c>", "<c t=\"str\"><f>A1*2</f></c>")) { val none = sheet("0;-0;;@" to c); assertEquals(c, "--- Sheet: A ---\n=A1*2", none.parts.single()); assertEquals(1, none.left.size) }
    }
    /** With conditions of its own a look doesn't go by more or less than nothing: which part a number has isn't followed here, so none is taken as hidden. */
    @Test fun aNumberUnderALookWithConditionsIsNeverLost() {
        for (f in listOf("[<100]0;;", "[<=100]General;;", "[>-10]0;;", "[Red][<100]0;;", "[=1]\"Yes\";[=0]0;")) for (v in listOf("-5", "0", "50", "150")) {
            assertEquals("$v $f", v, Shown.number(v, f, false))
            val r = sheet(f to "<c><v>$v</v></c>"); assertEquals("$v $f", "--- Sheet: A ---\n$v", r.parts.single()); assertEquals("$v $f", emptyList<String>(), r.left)
        }
    }
    /** One that meets no condition and falls to an empty part is hidden, as a sheet hides it, and that is said. */
    @Test fun aNumberThatALookWithConditionsHidesIsntSent() {
        for ((v, f) in listOf("-5" to "[>0]0;;", "-5" to "[>=0]0;;;", "-5" to "[>100]0;;", "0" to "[>0]0;;", "0" to "[Blue][>0]0;[Red][<0]-0;")) assertEquals("$v $f", "", Shown.number(v, f, false))
        val r = sheet("General" to "<c><v>7</v></c>", "[>0]0;;" to "<c><v>-5</v></c>"); assertEquals("--- Sheet: A ---\n7", r.parts.single()); assertEquals(1, r.left.size)
        assertEquals("0", Shown.number("0", "[>100]0;0;", false))
    }
    @Test fun numbersAreShownAsASpreadsheetShowsThem() {
        for ((v, f, said) in listOf(Triple("0.1", "General", "0.1"), Triple("42.099999999999994", "General", "42.1"), Triple("1E+300", "0.00", "1.0E300"), Triple("-5", "#,##0.00;[Red](#,##0.00)", "(5.00)"), Triple("-1234.1", "0.00;[Red]0.00", "-1234.10"), Triple("-1234", "#,##0;[Red]#,##0", "-1,234"), Triple("-1234.1", "\"$\"#,##0.00;[Red]\"$\"#,##0.00", "-$1,234.10"), Triple("-5", "0;[Red]-0", "-5"), Triple("5", "0.00;[Red]0.00", "5.00"), Triple("-5", "0 ;[Red]0", "-5"), Triple("-5", "0.00_);[Red]0.0", "-5.0"), Triple("-5", "[$€-2] 0;[Red][$€-2] 0", "-€ 5"),
            // which side it is stands in the look itself: no minus of ours
            Triple("-1234.5", "#,##0.00\" Dr\";#,##0.00\" Cr\"", "1,234.50 Cr"), Triple("-0.05", "[Green]▲0%;[Red]▼0%", "▼5%"), Triple("0.5", "0%", "50%"), Triple("1234567", "#,##0", "1,234,567"),
            Triple("45000", "dd/mm/yyyy", "2023-03-15"), Triple("45000.75", "[$-409]m/d/yy h:mm AM/PM;@", "2023-03-15 18:00"), Triple("0.5", "h:mm", "12:00"), Triple("1", "\"Day \"0", "Day 1"), Triple("61", "yyyy-mm-dd", "1900-03-01"), Triple("59", "yyyy-mm-dd", "1900-02-28"),
            Triple("5", "# ?/?", "5"), Triple("7", "0.0,", "7"), Triple("x", "0", "x"), Triple("-1", "yyyy-mm-dd", "-1"), Triple("99999999", "yyyy-mm-dd", "99999999"))) assertEquals("$v $f", said, Shown.number(v, f, false))
        assertEquals("a Mac's calendar", "1904-01-02", Shown.number("1", "yyyy-mm-dd", true))
    }
    @Test fun powerpointGoesInTheOrderItIsShownWithItsNotes() {
        val r = words("talk.pptx"); assertEquals(Piece.Slide, r.piece)
        assertEquals(listOf("--- Slide 1 ---\n# Moved to the front", "--- Slide 2 ---\n# Second in the file, first shown\nOne\n  Deeper\nNotes: Say hello", "--- Slide 3 ---\n(no words on it)", "--- Slide 4 ---\n(hidden, left out)", "--- Slide 5 ---\n# Figures\nYear | Sold\n2026 | 12"), r.parts)
        assertEquals(listOf("Hidden parts of slides are left out.", "Slide 4 is hidden and left out.", "Slide 3 has no words."), r.left)
    }
    @Test fun openDocuments() {
        assertEquals("# Garden plan\nPlant  beans. [note 1: In May]\n1. Dig\n2. Sow\n  a) Beans\n3. Water\n\nBed | Crop\n1 | Beans", all("plan.odt")); assertEquals(listOf("Hidden text is left out."), words("plan.odt").left)
        assertEquals("--- Sheet: Bills ---\nWater\t23/12/26\t£12.50\nGas\t\t\t10%", all("bills.ods")); assertEquals(listOf("The hidden sheet “Old” is left out."), words("bills.ods").left)
        assertEquals("--- Slide 1 ---\n# Hello\nFirst words\n\n--- Slide 2 ---\n(hidden, left out)\n\n--- Slide 3 ---\n# Bye\nLast words", all("talk.odp")); assertEquals(listOf("Slide 2 is hidden and left out."), words("talk.odp").left)
    }
    @Test fun aBookGoesChapterByChapter() {
        val r = words("book.epub"); assertEquals(Piece.Part, r.piece)
        assertEquals("--- Part 1 ---\n# The gate\nIt was open & wide.\nNobody came.\n\n- one\n- two", r.parts[0]); assertEquals("--- Part 2 ---\n# The road\nA long road — with a bend.\n\nMile | Tree\n1 | Oak", r.parts[1])
    }
    /** An empty first cell, as a table's corner often is, keeps its row a row; paragraphs in one cell stay apart, as in the other kinds of document. */
    @Test fun aBooksTableKeepsItsRowsAndItsCellsWords() {
        fun html(s: String) = Html(s, Budget("x")).words().trimEnd()
        assertEquals("a | b\n | c", html("<table><tr><td>a</td><td>b</td></tr><tr><td></td><td>c</td></tr></table>"))
        assertEquals("Intro\n\n | 2023 | 2024\nOak | 1 | 2", html("<p>Intro</p><table><tr><th></th><th>2023</th><th>2024</th></tr><tr><td>Oak</td><td>1</td><td>2</td></tr></table>"))
        assertEquals("Foo / Bar | c", html("<table><tr><td><p>Foo</p><p>Bar</p></td><td><div><p>c</p></div></td></tr></table>"))
        assertEquals("a |\n- x\n- y", html("<table><tr><td>a</td><td><ul><li><p>x</p></li><li><p>y</p></li></ul></td></tr></table>"))
        assertEquals("a raised figure that starts a paragraph", "10 / 1 net | c", html("<table><tr><td><p>10</p><p><sup>1</sup> net</p></td><td>c</td></tr></table>"))
    }
    @Test fun richTextInOldAndNewLetters() {
        assertEquals("# Letter\nDear Zoë, the café costs €12 — “ok”. 😀\nПривет ří\n1.\tFirst\n2.\tSecond [note 1: A small note]\nSeen\nPart | Price\nPump / two | 120\nour site end.\n\n--- At the top or foot of the pages ---\nKept for you", all("letter.rtf"))
        assertEquals(listOf("Hidden text is left out.", "Text deleted with “track changes” is left out."), words("letter.rtf").left)
    }

    // ---- what a reader can't see, and what isn't letters ----

    /** Hidden by the style of its paragraph, by the style above that, by a field, a section or the look of a cell: out, and said. */
    @Test fun whatAStyleHidesIsLeftOutAndNamed() {
        assertEquals("Shown", all("hiddenstyle.docx")); assertEquals(listOf(Docx.HIDDEN), words("hiddenstyle.docx").left)
        assertEquals("Shown\n\nShown for now\n\n# 1. Ending", all("hidden.odt")); assertEquals(listOf(Docx.HIDDEN), words("hidden.odt").left)
        val ods = words("hiddenvalue.ods"); assertEquals("a result without its look still goes, a cell made to show nothing doesn't", listOf("--- Sheet: A ---\nShown\t\t12.5\n\nIn boxes drawn on the sheet:\nIn a box"), ods.parts); assertEquals(listOf(Xlsx.HIDDEN), ods.left)
    }
    @Test fun hiddenSlidesKeepTheirPlace() {
        for (f in listOf("hidden2.pptx", "hidden2.odp")) { val r = words(f); assertEquals(f, listOf("This is slide 1", Documents.HIDDEN_SLIDE, "This is slide 3", "This is slide 4").mapIndexed { i, t -> "--- Slide ${i + 1} ---\n$t" }, r.parts); assertEquals(listOf("Slide 2 is hidden and left out."), r.left) }
    }
    @Test fun fractionsPowersAndTicksKeepTheirMeaning() {
        val r = words("maths.docx"); assertEquals("Dose 1/2 mg\n10^6\n☑ Yes ☐ No\n☒ I agree", r.parts.single()); assertEquals(emptyList<String>(), r.left)
        fun run(t: String, look: String) = "<w:r><w:rPr>$look</w:rPr><w:t>$t</w:t></w:r>"
        val up = "<w:vertAlign w:val=\"superscript\"/>"
        assertEquals("on the 5th, 12 m^2, Acme®, H2O", read(word("<w:p>" + run("on the 5", "") + run("th", up) + run(", 12 m", "") + run("2", up) + run(", Acme", "") + run("®", up) + run(", H", "") + run("2", "<w:vertAlign w:val=\"subscript\"/>") + run("O", "") + "</w:p>")).parts.single())
        // a sign nobody here knows, and a formula of the old kind: never in silence
        val odd = read(word("<w:p>${run("a", "")}<w:r><w:sym w:font=\"Wingdings 3\" w:char=\"F041\"/></w:r></w:p>")); assertEquals("a□" to listOf(Signs.LEFT), odd.parts.single() to odd.left)
        assertEquals("x^2 {y}^", read("{\\rtf1 x{\\super 2} \\{y\\}^}".toByteArray()).parts.single().trim()); assertEquals("5^2 is 25", Html("5<sup>2</sup> is 25", Budget("x")).words())
    }
    /** The letters of Symbol and Wingdings are signs only where the text is certainly in that font, and known; everything else stays as the file has it. */
    @Test fun ordinaryWordsNeverTurnIntoSigns() {
        val r = words("bullet.xlsx"); assertEquals("--- Sheet: A ---\n• Pay 90 days after delivery\n☑ I agree to pay 500\nαβ\nNote: see B2", r.parts.single()); assertEquals(listOf(Signs.LEFT), r.left)
        fun run(t: String, font: String) = "<w:p><w:r><w:rPr><w:rFonts w:ascii=\"$font\" w:hAnsi=\"$font\"/></w:rPr><w:t>$t</w:t></w:r></w:p>"
        assertEquals("⊗⊕∅∩∪⊃⊇⊄⊂⊆∈", read(word(run("\uF0C4\uF0C5\uF0C6\uF0C7\uF0C8\uF0C9\uF0CA\uF0CB\uF0CC\uF0CD\uF0CE", "Symbol"))).parts.single())
        val w = read(word(run("≥ 5 mg α –", "Symbol").replace(" 5 mg ", " ") + run("☒", "Wingdings") + run("Yes please", "Wingdings") + run("\uF0FE\uF041", "Wingdings"))); assertEquals("≥ α –\n☒\nYes please\n☑□", w.parts.single()); assertEquals(listOf(Signs.LEFT), w.left)
    }
    @Test fun figuresInAFormulaStandApart() {
        val r = words("math.docx"); assertEquals(listOf("log2 of 8: log_2 8", "sin x: sin x", "x1 times 2: x_1 2", "10^3 then 5: 10^3 5", "half then 5: 1/2 5", "half m v2: 1/2 mv^2", "chem: CO_2", "half dose 1/2 5 mg"), r.parts.single().lines()); assertEquals(emptyList<String>(), r.left)
        val half = "<m:oMath xmlns:m=\"http://schemas.openxmlformats.org/officeDocument/2006/math\">%s<m:f><m:num><m:r><m:t>1</m:t></m:r></m:num><m:den><m:r><m:t>2</m:t></m:r></m:den></m:f></m:oMath>"
        for ((before, typed, said) in listOf(Triple("The end.", " ", "The end. 1/2"), Triple("The end.", "", "The end. 1/2"), Triple("(", "", "(1/2"), Triple("a ", "", "a 1/2"))) assertEquals(said, read(word("<w:p><w:r><w:t xml:space=\"preserve\">$before</w:t></w:r>${half.format(if (typed == "") "" else "<m:r><m:t xml:space=\"preserve\">$typed</m:t></m:r>")}</w:p>")).parts.single())
    }
    /** Excel calls the drawing of every box to tick hidden, though it is on the sheet. */
    @Test fun theWordsBesideATickBoxAreNotHidden() { val r = words("tickbox.xlsx"); assertEquals("--- Sheet: A ---\nForm\n\nIn boxes drawn on the sheet:\nI accept the terms", r.parts.single()); assertEquals(listOf(Docx.HIDDEN, Signs.LEFT), r.left) }
    @Test fun clausesHaveTheNumbersThatWordShows() { assertEquals("1. First\n\n3. Third", all("numbers.docx")); assertEquals("Article I. Terms\n  Section 1.01 Price", all("legal.docx")) }
    @Test fun aSheetsLossesPowersAndDrawnBoxesGoAlong() { val r = words("red.xlsx"); assertEquals("--- Sheet: Profit ---\nResult\t-1234.10\t10^6\n\nIn boxes drawn on the sheet:\nNot yet checked", r.parts.single()); assertEquals(1, r.left.size) }
    /** A reader shows nothing of what stands after the end of a letter: it is left out, and said. */
    @Test fun whatStandsAfterTheEndOfALetterIsLeftOutAndNamed() {
        for (after in listOf("{SECRET\\par}", "SECRET\\par ", "\\par SECRET\\par}")) { val r = read("{\\rtf1 One\\par}\n$after".toByteArray()); assertEquals("One", r.parts.single()); assertEquals(listOf("There is more after the end of the text: it is left out."), r.left) }
        assertEquals(emptyList<String>(), read("{\\rtf1 One\\par}}\r\n\\pard\\par\n}\u0000".toByteArray()).left)
    }
    @Test fun anEmptyDeletedRunDoesNotSwallowWhatFollows() { assertEquals("a b", read(word("<w:p><w:r><w:t>a</w:t></w:r><w:r><w:delText> </w:delText><w:t xml:space=\"preserve\"> b</w:t></w:r></w:p>")).parts.single()) }

    // ---- what it is ----

    @Test fun theBytesDecideNeverTheName() {
        for (s in samples) assertEquals(s, Reader.Type.Document, Reader.type(sample(s)))
        for (b in listOf(zip("a.txt" to "hi".toByteArray()), zip("word/document.xml" to "x".toByteArray()), zip("mimetype" to "application/zip".toByteArray()), zip("_rels/.rels" to rels.format("../../etc/passwd").toByteArray()))) { assertEquals(Reader.Type.Unknown, Reader.type(b)); assertEquals("“x.docx” can't be sent yet. Pictures, PDFs, documents and text files can.", Reader.whyNot(RawFile("x.docx", b))) }
    }
    @Test fun aPasswordAndAnOldFileSayWhatToDo() {
        fun why(b: ByteArray): String { assertEquals(Reader.Type.Unknown, Reader.type(b)); return Reader.whyNot(RawFile("x", b)) }
        val box = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte()) + ByteArray(600)
        assertEquals("“x” is protected with a password. Save a copy without one and attach that.", why(sample("locked.docx")))
        assertTrue("Save it as .docx or PDF" in why(box + "WordDocument".toByteArray(Charsets.UTF_16LE))); assertTrue("Save it as .xlsx or PDF" in why(box + "Workbook".toByteArray(Charsets.UTF_16LE))); assertTrue("Save it as .pptx or PDF" in why(box + "PowerPoint Document".toByteArray(Charsets.UTF_16LE)))
        assertTrue("can't be sent yet" in why(box))
        val odt = zip("mimetype" to "application/vnd.oasis.opendocument.text".toByteArray(), "META-INF/manifest.xml" to "<m:manifest xmlns:m=\"m\"><m:file-entry><m:encryption-data/></m:file-entry></m:manifest>".toByteArray(), "content.xml" to ByteArray(50) { it.toByte() })
        assertTrue(refused(odt), "protected with a password" in refused(odt))
        val shop = zip("mimetype" to "application/epub+zip".toByteArray(), "META-INF/encryption.xml" to "<e><EncryptionMethod Algorithm=\"http://www.w3.org/2001/04/xmlenc#aes128-cbc\"/></e>".toByteArray()); assertTrue("locked by the shop" in refused(shop))
        // a zip whose parts are locked one by one: the mark in its list and at the part itself
        val b = word(para("x")); val name = "word/document.xml"
        for (i in 0..b.size - 46 - name.length) if (b[i].toInt() == 'P'.code && b[i + 1].toInt() == 'K'.code && b[i + 2].toInt() == 1 && String(b, i + 46, name.length) == name) b[i + 8] = 1
        assertTrue(refused(b), "protected with a password" in refused(b))
    }

    // ---- damaged and hostile ----

    @Test fun halfAFileIsDamaged() {
        for (s in samples) { val b = sample(s); val half = b.copyOf(b.size / 2); val t = Reader.type(half); val said = if (t == Reader.Type.Document) refused(half, s) else Reader.whyNot(RawFile(s, half)); assertEquals("“$s” is damaged, or only a part of it is there.", said) }
        // one letter changed in a part that isn't packed: the sum in the zip's list doesn't fit
        val b = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> z.setLevel(0); for ((n, t) in listOf("_rels/.rels" to rels.format("word/document.xml"), "word/document.xml" to "<w:document $w><w:body>${para("Pay 100")}</w:body></w:document>")) { z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } } }.toByteArray()
        assertEquals("read: [Pay 100]", refused(b)); b[String(b, Charsets.ISO_8859_1).indexOf("Pay 100") + 4] = '9'.code.toByte(); assertTrue(refused(b), "is damaged" in refused(b))
    }
    @Test(timeout = 60_000) fun whatIsMadeToFillThePhoneIsRefused() {
        fun bomb(n: Int) = "<w:document $w><w:body>${para("x")}".toByteArray() + ByteArray(n) { ' '.code.toByte() }
        val main = "_rels/.rels" to rels.format("word/document.xml").toByteArray()
        assertTrue("too big to be read safely" in refused(zip(main, "word/document.xml" to bomb(40_000_000))))
        val dice = java.util.Random(1); val big = zip(main, "word/document.xml" to bomb(Budget.PART.toInt() + 1_000_000).also { b -> for (i in 1_000 until b.size step 50) b[i] = ('\t'.code + dice.nextInt(2)).toByte() })
        assertTrue("not packed so tight that this alone gives it away", big.size > Budget.PART / Budget.RATIO * 2); assertTrue(refused(big), "too big to be read safely" in refused(big))
        assertTrue("many parts together", runCatching { Budget("x").apply { repeat(3) { unpacked(25_000_000) } } }.exceptionOrNull() is Refused)
        val parts = zip(*(0..Budget.PARTS).map { "a$it" to ByteArray(0) }.toTypedArray()); assertEquals(Reader.Type.Unknown, Reader.type(parts)); assertTrue("too many parts" in Reader.whyNot(RawFile("x", parts)))
        // counted while it is read, not when a paragraph is over: this one never is
        assertTrue("far too much text" in refused(word("<w:p><w:r>" + (0..40).joinToString("") { "<w:t>${String(CharArray(100_000) { 'a' + dice.nextInt(20) })}</w:t>" })))
        // a part that is too big is no file that is too big, and the file is named
        val book = zip("mimetype" to "application/epub+zip".toByteArray(), "META-INF/container.xml" to "<c><rootfile full-path=\"a.opf\"/></c>".toByteArray(), "a.opf" to "<p><item id=\"a\" href=\"a.html\"/><itemref idref=\"a\"/></p>".toByteArray(), "a.html" to ByteArray(11_000_000) { ('a'.code + dice.nextInt(20)).toByte() }); assertEquals("“x” is too big to be read safely.", refused(book))
        assertTrue("tags in tags in tags", "damaged" in refused(word("<w:sdt>".repeat(100_000) + "</w:sdt>".repeat(100_000))))
        assertTrue("groups in groups", "damaged" in refused(("{\\rtf1" + "{".repeat(2_000_000)).toByteArray()))
        // one long text, shown by many cells
        val x = "xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\""
        val links = """<R><Relationship Id="s" Type="x/worksheet" Target="s.xml"/><Relationship Id="t" Type="x/sharedStrings" Target="t.xml"/></R>"""
        val many = zip("_rels/.rels" to rels.format("xl/workbook.xml").toByteArray(), "xl/workbook.xml" to "<workbook $x><sheets><sheet name=\"a\" r:id=\"s\"/></sheets></workbook>".toByteArray(), "xl/_rels/workbook.xml.rels" to links.toByteArray(),
            "xl/t.xml" to "<sst $x><si><t>${"ab ".repeat(300_000)}</t></si></sst>".toByteArray(), "xl/s.xml" to "<worksheet $x><sheetData>${"<row><c t=\"s\"><v>0</v></c></row>".repeat(100_000)}</sheetData></worksheet>".toByteArray())
        assertTrue(refused(many), "far too much text" in refused(many))
        val rows = zip("mimetype" to "application/vnd.oasis.opendocument.spreadsheet".toByteArray(), "content.xml" to "<o xmlns:t=\"t\"><body><spreadsheet><t:table t:name=\"a\"><t:table-row t:number-rows-repeated=\"1048576\"><t:table-cell t:number-columns-repeated=\"16384\"><p>x</p></t:table-cell></t:table-row></t:table></spreadsheet></body></o>".toByteArray())
        assertTrue(refused(rows), "far too much text" in refused(rows))
    }
    @Test fun nothingOutsideIsFetchedAndNothingGrows() {
        val laughs = "<!DOCTYPE a [<!ENTITY a \"ha\"><!ENTITY b \"&a;&a;&a;&a;&a;&a;&a;&a;\">]>"
        assertTrue("damaged" in refused(word(para("&b;"), laughs))); assertTrue("damaged" in refused(word(para("&b;"), "<!DOCTYPE a SYSTEM \"file:///etc/passwd\">"))); assertTrue("damaged" in refused(word(para("&b;"))))
        assertEquals("a & b", read(word(para("a &amp; b"))).parts.single())
    }
    @Test fun namesInAZipAreOnlyNames() {
        val before = java.io.File("..").list()!!.toSet()
        assertEquals("ok", read(word(para("ok"), "", "../../evil.txt" to "x".toByteArray(), "/etc/evil" to "x".toByteArray())).parts.single()); assertEquals(before, java.io.File("..").list()!!.toSet())
        assertNull(Documents.path("word", "../../x")); assertEquals("media/x", Documents.path("word", "../media/./x")); assertEquals("a", Documents.path("word", "/a"))
        // two parts of one name: what one program shows isn't what another reads
        val twice = String(word(para("ok"), "", "word/Xocument.xml" to "x".toByteArray()), Charsets.ISO_8859_1).replace("word/Xocument", "word/document").toByteArray(Charsets.ISO_8859_1); assertEquals(Reader.Type.Unknown, Reader.type(twice)); assertTrue("damaged" in Reader.whyNot(RawFile("x", twice)))
        // something put before the zip, as some mail programs do, moves everything along
        val z = Zip(ByteArray(33) + word(para("ok")), Budget("x")); assertNotNull(z.bytes("word/document.xml"))
    }
    /** What was changed at random is read or refused, nothing else, and never slowly. */
    @Test(timeout = 120_000) fun anyDamageIsReadOrRefused() {
        val r = java.util.Random(3)
        for (s in samples) { val b = sample(s); repeat(60) { val c = b.copyOf(); repeat(1 + r.nextInt(5)) { c[r.nextInt(c.size)] = r.nextInt(256).toByte() }; if (Reader.type(c) == Reader.Type.Document) refused(c) else Reader.whyNot(RawFile(s, c)) } }
    }
    @Test fun itStopsWhenNobodyWaitsForIt() {
        class Gone : Exception()
        var n = 0; assertTrue(runCatching { Documents.read(RawFile("x", sample("budget.xlsx"))) { n++; throw Gone() } }.isFailure); assertEquals("at its first sign of life", 1, n)
        assertTrue("too long to read" in runCatching { Budget("x", millis = -1).look() }.exceptionOrNull().let { (it as Refused).words })
    }

    /** A small sheet of 40,000 hidden columns: whoever has given up on it has the phone back at once. */
    @Test fun aSheetOfHiddenColumnsGivesSignsOfLife() { var at = System.nanoTime(); var longest = 0L; fun beat() { val t = System.nanoTime(); longest = maxOf(longest, t - at); at = t }; runCatching { Documents.read(RawFile("x", sample("spin.ods"))) { beat() } }; beat(); assertTrue("${longest / 1_000_000} ms", longest < 3_000_000_000) }

    // ---- the text ----

    @Test fun nothingUnseenAndNoMarksOfHermesAndNumbersOfPagesInWords() {
        assertEquals("ab c\n\nd [ screenshot]", Documents.clean("\n\n a\u200Bb\u202E c  \r\n \n\n\n\nd\u0007 [screenshot]\n").trim())
        assertEquals("a\tb", Documents.clean("a\tb\t\n")); assertEquals("", Documents.clean(" \n\t\n"))
        assertEquals("3", Documents.list(listOf(3))); assertEquals("3 and 4", Documents.list(listOf(4, 3))); assertEquals("1, 5 to 7 and 9", Documents.list(listOf(1, 5, 6, 7, 9))); assertEquals("1, 3, 5, 7, 9, 11, 13, 15 and more", Documents.list((1..40 step 2).toList()))
    }
}
