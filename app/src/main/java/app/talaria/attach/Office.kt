package app.talaria.attach

import java.math.BigDecimal
import java.math.RoundingMode

/** The words of a Word file: headings, lists with their numbers, tables, notes, and what stands above and below its pages. */
internal class Docx(private val z: Zip, private val budget: Budget, private val main: String) {
    private val left = LinkedHashSet<String>()
    private val links = Documents.links(z, main, budget)
    private fun part(type: String) = links.firstOrNull { it.type == type }?.target
    private fun <T> xml(path: String?, use: (Xml) -> T): T? = path?.let { z.xml(it, use) }

    // ---- how it looks: only as far as it says something ----
    private class Style { var based: String? = null; var level: Int? = null; var num: String? = null; var depth: Int? = null; var hidden: Boolean? = null; var up: String? = null }
    private val styles = HashMap<String, Style>()
    /** The style of a paragraph that names none. */
    private var normal: String? = null; private var allHidden = false
    private fun <T> style(id: String?, of: (Style) -> T?): T? { var s = styles[id]; repeat(20) { s?.let(of)?.let { return it }; s = styles[s?.based] }; return null }

    private class Level(val kind: String, val text: String, val start: Int, val plain: Boolean)
    private class Numbers(val look: String, val anew: Map<Int, Int>, val own: Map<Int, Level>)
    private val kinds = HashMap<String, Map<Int, Level>>() // a list's look
    private val looks = HashMap<String, String>() // a look that only names a style, which has the list
    private val lists = HashMap<String, Numbers>() // a list: its look, where it starts anew, and what looks different in it
    private val counts = HashMap<String, IntArray>()
    private val begun = HashSet<String>()

    private fun readStyles(x: Xml) = x.inside {
        if (x.name == "docDefaults") x.all { if (x.name == "vanish") allHidden = x.flag() }
        if (x.name == "style") {
            val id = x.attr("styleId").orEmpty(); val s = Style(); if (x.on("default") && x.attr("type") == "paragraph") normal = id
            x.inside { when (x.name) {
                "basedOn" -> s.based = x.attr("val")
                "name" -> s.level = Regex("heading ([1-9])", RegexOption.IGNORE_CASE).matchEntire(x.attr("val").orEmpty())?.let { it.groupValues[1].toInt() } ?: if (x.attr("val").equals("title", true)) 1 else null
                "pPr" -> x.inside { when (x.name) { "outlineLvl" -> if (s.level == null) s.level = outline(x); "numPr" -> x.inside { if (x.name == "numId") s.num = x.attr("val"); if (x.name == "ilvl") s.depth = x.attr("val")?.toIntOrNull() } } }
                "rPr" -> x.inside { if (x.name == "vanish") s.hidden = x.flag(); if (x.name == "vertAlign") s.up = x.attr("val") }
            } }
            styles[id] = s
        }
    }
    /** 9 is "body text": no heading. */
    private fun outline(x: Xml): Int? = x.attr("val")?.toIntOrNull()?.takeIf { it in 0..8 }?.plus(1)

    private fun readLists(x: Xml) = x.inside {
        val id: String
        when (x.name) {
            "abstractNum" -> { id = x.attr("abstractNumId").orEmpty(); val levels = HashMap<Int, Level>()
                x.inside { when (x.name) { "lvl" -> { val n = x.attr("ilvl")?.toIntOrNull() ?: 0; levels[n] = level(x) }; "numStyleLink" -> looks[id] = x.attr("val").orEmpty() } }
                kinds[id] = levels }
            "num" -> { id = x.attr("numId").orEmpty(); var look = ""; val anew = HashMap<Int, Int>(); val own = HashMap<Int, Level>()
                x.inside { when (x.name) { "abstractNumId" -> look = x.attr("val").orEmpty(); "lvlOverride" -> { val n = x.attr("ilvl")?.toIntOrNull() ?: 0; x.inside { when (x.name) { "startOverride" -> anew[n] = x.attr("val")?.toIntOrNull() ?: 1; "lvl" -> own[n] = level(x) } } } } }
                lists[id] = Numbers(look, anew, own) }
        }
    }
    private fun level(x: Xml): Level {
        var kind = "decimal"; var text = ""; var start = 1; var plain = false
        x.inside { when (x.name) { "numFmt" -> kind = x.attr("val").orEmpty(); "lvlText" -> text = x.attr("val").orEmpty().take(60); "start" -> start = x.attr("val")?.toIntOrNull() ?: 1; "isLgl" -> plain = x.flag() } }
        return Level(kind, text, start, plain)
    }

    /** What stands before a line of the list [id]: "2.1", "(a)", "-". */
    private fun number(id: String, depth: Int): String? {
        val list = lists[id] ?: return null; val anew = list.anew
        val look = looks[list.look]?.let { s -> style(s) { it.num } }?.let { lists[it]?.look } ?: list.look
        val levels = kinds[look].orEmpty() + list.own; val at = depth.coerceIn(0, 8); val level = levels[at] ?: return null
        val c = counts.getOrPut(look) { IntArray(9) { UNSET } }
        if (anew.isNotEmpty() && begun.add(id)) for ((n, start) in anew) if (n in 0..8) c[n] = start - 1
        c[at] = if (c[at] == UNSET) level.start else c[at] + 1
        for (i in at + 1..8) c[i] = UNSET
        if (level.kind == "bullet") return "-"
        if (level.kind == "none") return null
        return Regex("%([1-9])").replace(level.text) { m -> val i = m.groupValues[1].toInt() - 1; val l = levels[i]; val kind = l?.kind ?: "decimal"
            counted(if (c[i] == UNSET) l?.start ?: 1 else c[i], if (level.plain && kind != "decimalZero") "decimal" else kind) }.trim().ifEmpty { null }
    }

    // ---- the words ----
    private val notes = LinkedHashMap<Pair<String, String>, Int>()
    private fun gone(x: Xml, what: String) { if (x.name == "delText") { if (x.text().isNotBlank()) left += what } else { var any = false; x.all { if ((x.name == "t" || x.name == "delText") && x.text().isNotBlank()) any = true }; if (any) left += what } }

    private fun blocks(x: Xml, out: StringBuilder) {
        x.inside { block(x, out) }
    }
    private fun block(x: Xml, out: StringBuilder) {
        when (x.name) {
            "p" -> paragraph(x, out)
            "tbl" -> table(x, out)
            "del", "moveFrom" -> gone(x, DELETED)
            "altChunk" -> left += "A part that was put in from another file is left out."
            "Fallback", "sectPr", "tblPr", "tblGrid", "sdtPr" -> Unit
            else -> blocks(x, out)
        }
        if (out.length > Budget.CHARS) throw budget.tooLong()
    }
    private fun table(x: Xml, out: StringBuilder) {
        fun rows() { x.inside {
            if (x.name == "tr") {
                val cells = mutableListOf<String>()
                fun inRow() { x.inside { if (x.name == "tc") cell(x, cells) else if (!x.name.endsWith("Pr")) inRow() } }
                inRow(); if (cells.any { it.isNotBlank() }) out.append(Documents.row(cells)).append('\n')
            } else if (!x.name.endsWith("Pr")) rows()
        } }
        out.append('\n'); rows(); out.append('\n')
    }

    /** One that goes over several columns has empty ones after it, so that the next stands under its own heading. */
    private fun cell(x: Xml, cells: MutableList<String>) {
        var wide = 1; val s = StringBuilder()
        x.inside { if (x.name == "tcPr") x.inside { if (x.name == "gridSpan") wide = x.attr("val")?.toIntOrNull()?.coerceIn(1, 63) ?: 1 } else block(x, s) }
        cells += s.toString(); repeat(wide - 1) { cells += "" }
    }

    /** [gone]: its end is hidden or deleted, so Word doesn't count it when it is empty. */
    private class Para { var style: String? = null; var level: Int? = null; var num: String? = null; var depth: Int? = null; var gone = false }
    private val raised = Raised()
    private val formula = Formula { left += Signs.LEFT }
    private fun paragraph(x: Xml, out: StringBuilder) {
        val p = Para(); val s = StringBuilder()
        inline(x, s, out, p, style(normal) { it.hidden } ?: allHidden)
        val said = s.toString().trim('\n', ' ')
        val num = p.num ?: style(p.style) { it.num }
        val before = if (num == null || num == "0" || (p.gone && said.isBlank())) null else number(num, p.depth ?: style(p.style) { it.depth } ?: 0) // an empty one counts too
        val level = p.level ?: style(p.style) { it.level }
        if (said.isNotBlank()) {
            if (level != null) out.append('\n').append("#".repeat(level.coerceIn(1, 6))).append(' ')
            else if (before != null) out.append("  ".repeat((p.depth ?: 0).coerceIn(0, 8)))
            if (before != null) out.append(before).append(' ')
            out.append(said)
        }
        out.append('\n')
    }
    /** What stands in a paragraph. A box drawn in it has paragraphs of its own: they go to [out], before it. */
    private fun inline(x: Xml, s: StringBuilder, out: StringBuilder, p: Para?, hiddenStyle: Boolean) {
        var hidden = hiddenStyle; var up: String? = null; var font: String? = null
        x.inside {
            when (x.name) {
                "pPr" -> if (p != null) { x.inside { when (x.name) {
                    "rPr" -> x.inside { if (x.name == "del" || x.name == "moveFrom" || (x.name == "vanish" && x.flag())) p.gone = true }
                    "pStyle" -> p.style = x.attr("val")
                    "outlineLvl" -> p.level = outline(x)
                    "numPr" -> x.inside { if (x.name == "numId") p.num = x.attr("val"); if (x.name == "ilvl") p.depth = x.attr("val")?.toIntOrNull() }
                } }; hidden = style(p.style ?: normal) { it.hidden } ?: allHidden; if (hidden) p.gone = true }
                "rPr" -> x.inside { when (x.name) { "vanish" -> hidden = x.flag(); "vertAlign" -> up = x.attr("val"); "rFonts" -> font = x.attr("ascii") ?: x.attr("hAnsi"); "rStyle" -> { val id = x.attr("val"); style(id) { it.hidden }?.let { hidden = it }; up = style(id) { it.up } } } }
                "r" -> inline(x, s, out, null, hidden)
                "t" -> x.text().let { budget.read(it.length); if (!hidden) raised.put(s, Signs.shown(font, it) { left += Signs.LEFT }, up == "superscript", up == "subscript") else if (it.isNotBlank()) left += HIDDEN }
                "sym" -> if (hidden) left += HIDDEN else s.append(Signs.shown(x.attr("font"), (x.attr("char")?.toIntOrNull(16)?.takeIf { it in 0x20..0xFFFF } ?: 0xE000).toChar().toString()) { left += Signs.LEFT })
                "fldChar" -> x.inside { if (x.name == "ffData") field(x).let { if (hidden) { if (it.isNotEmpty()) left += HIDDEN } else s.append(it) } }
                "oMath" -> if (hidden) { if (x.text().isNotBlank()) left += HIDDEN } else formula.into(s, x, raised)
                "OLEObject" -> if (x.attr("ProgID").orEmpty().startsWith("Equation")) left += Signs.LEFT
                "tab", "ptab" -> s.append('\t')
                "br", "cr" -> s.append('\n')
                "noBreakHyphen" -> s.append('-')
                "footnoteReference", "endnoteReference" -> s.append("[note ${notes.getOrPut(x.name.removeSuffix("Reference") to x.attr("id").orEmpty()) { notes.size + 1 }}]")
                "del", "moveFrom", "delText" -> gone(x, DELETED)
                "txbxContent" -> blocks(x, out)
                "relIds" -> links.firstOrNull { it.id == x.ref("dm") }?.let { l -> Documents.diagram(z, l.target, budget).forEach { out.append(it).append('\n') } }
                "p", "tbl", "altChunk" -> block(x, out)
                "Fallback", "instrText", "sdtPr" -> Unit
                else -> if (!x.name.endsWith("Change")) inline(x, s, out, null, hidden)
            }
        }
    }

    /** A box to tick or a list to choose from, of a form made with Word's old fields: what it is set to stands beside the text. */
    private fun field(x: Xml): String {
        var said = ""
        x.inside { when (x.name) {
            "checkBox" -> { var usual = false; var now: Boolean? = null; x.inside { when (x.name) { "default" -> usual = x.flag(); "checked" -> now = x.flag() } }; said = if (now ?: usual) "☒" else "☐" }
            "ddList" -> { var usual = 0; var now: Int? = null; val all = mutableListOf<String>(); x.inside { when (x.name) { "default" -> usual = x.attr("val")?.toIntOrNull() ?: 0; "result" -> now = x.attr("val")?.toIntOrNull(); "listEntry" -> all += x.attr("val").orEmpty() } }; said = all.getOrNull(now ?: usual).orEmpty() }
        } }
        return said
    }

    fun read(): Words {
        xml(part("styles"), ::readStyles); xml(part("numbering"), ::readLists)
        val out = StringBuilder()
        xml(main) { x -> x.inside { if (x.name == "body") blocks(x, out) } } ?: throw Damaged()
        for (kind in listOf("header", "footer")) links.filter { it.type == kind }.map { l -> StringBuilder().also { s -> xml(l.target) { blocks(it, s) } }.toString().trim() }.filter { it.isNotEmpty() }.distinct()
            .takeIf { it.isNotEmpty() }?.let { out.append('\n').append(Documents.mark(if (kind == "header") "At the top of the pages" else "At the foot of the pages")).append(it.joinToString("\n")).append('\n') }
        if (notes.isNotEmpty()) {
            val said = HashMap<Pair<String, String>, String>()
            for (kind in listOf("footnote", "endnote")) xml(part(kind + "s")) { x -> x.inside { if (x.name == kind) { val id = x.attr("id").orEmpty(); said[kind to id] = StringBuilder().also { blocks(x, it) }.toString().trim() } } }
            out.append('\n').append(Documents.mark("Notes")); notes.toList().forEach { (k, n) -> out.append("[note $n] ").append(said[k].orEmpty()).append('\n') }
        }
        var comments = false; xml(part("comments")) { x -> x.inside { comments = true } }
        if (comments) left += COMMENTS
        return Words(null, listOf(out.toString()), left.toList())
    }

    companion object {
        private const val UNSET = Int.MIN_VALUE
        const val DELETED = "Text deleted with “track changes” is left out."
        const val HIDDEN = "Hidden text is left out."
        const val COMMENTS = "Comments are left out."

        /** [n] as lists count: 3, iii, C. */
        fun counted(n: Int, kind: String): String {
            fun letters() = if (n < 1 || n > 780) "$n" else ('a' + (n - 1) % 26).toString().repeat((n - 1) / 26 + 1)
            fun roman(): String { if (n !in 1..3999) return "$n"; var r = n; return buildString { for ((v, t) in ROMAN) while (r >= v) { append(t); r -= v } } }
            return when (kind) { "lowerLetter", "a" -> letters(); "upperLetter", "A" -> letters().uppercase(); "lowerRoman", "i" -> roman(); "upperRoman", "I" -> roman().uppercase(); "decimalZero" -> "%02d".format(java.util.Locale.ROOT, n); "bullet", "none" -> ""; else -> "$n" }
        }
        private val ROMAN = listOf(1000 to "m", 900 to "cm", 500 to "d", 400 to "cd", 100 to "c", 90 to "xc", 50 to "l", 40 to "xl", 10 to "x", 9 to "ix", 5 to "v", 4 to "iv", 1 to "i")
    }
}

/** The cells of an Excel file as they are shown: dates as dates, percents, money. */
internal class Xlsx(private val z: Zip, private val budget: Budget, private val main: String) {
    private val left = LinkedHashSet<String>()
    /** A text of a cell; [plain]: where it says nothing of how it looks, so that it is in the font of the cell. */
    private class Rich(val said: String, val plain: List<IntRange>)
    private val strings = ArrayList<Rich>()
    private val formats = ArrayList<String>()
    private var from1904 = false
    private var chars = 0L
    private var hiddenCells = false; private var noResult = false
    /** Beside [formats]: the font of each, where it has signs in the place of letters. */
    private val fonts = ArrayList<String?>()
    private val raised = Raised()

    private fun <T> xml(path: String?, use: (Xml) -> T): T? = path?.let { z.xml(it, use) }
    /** Of a text in runs: without how it is pronounced (Japanese). */
    private fun rich(x: Xml): Rich { val s = StringBuilder(); val plain = mutableListOf<IntRange>(); x.inside { val at = s.length; var own = false; if (x.name == "t") s.append(x.text()) else if (x.name == "r") { var up: String? = null; var font: String? = null
        x.inside { when (x.name) { "rPr" -> x.inside { own = true; when (x.name) { "vertAlign" -> up = x.attr("val"); "rFont" -> font = x.attr("val") } }; "t" -> raised.put(s, Signs.shown(font, x.text()) { left += Signs.LEFT }, up == "superscript", up == "subscript") } } }; if (!own && s.length > at) plain += at until s.length }; return Rich(s.toString(), plain) }
    /** With the signs of its cell's [font], where it is in that. */
    private fun shown(t: Rich, font: String?): String { val s = StringBuilder(t.said); for (r in t.plain.asReversed()) s.replace(r.first, r.last + 1, Signs.shown(font, s.substring(r.first, r.last + 1)) { left += Signs.LEFT }); return s.toString() }

    fun read(): Words {
        val links = Documents.links(z, main, budget)
        class Sheet(val name: String, val hidden: Boolean, val link: Documents.Link?)
        val sheets = mutableListOf<Sheet>()
        xml(main) { x -> x.inside { when (x.name) {
            "workbookPr" -> from1904 = x.on("date1904")
            "sheets" -> x.inside { val id = x.ref(); sheets += Sheet(Documents.label(x.attr("name").orEmpty()), x.attr("state").orEmpty().let { it == "hidden" || it == "veryHidden" }, links.firstOrNull { it.id == id }) }
        } } } ?: throw Damaged()
        xml(links.firstOrNull { it.type == "sharedStrings" }?.target) { x -> var n = 0L; x.inside { if (x.name == "si") strings += rich(x).also { n += it.said.length; if (n > Budget.CHARS) throw budget.tooLong() } } }
        xml(links.firstOrNull { it.type == "styles" }?.target) { x ->
            val own = HashMap<Int, String>(); val names = ArrayList<String?>()
            x.inside { when (x.name) {
                "numFmts" -> x.inside { x.attr("numFmtId")?.toIntOrNull()?.let { own[it] = x.attr("formatCode").orEmpty().take(255) } }
                "fonts" -> x.inside { var f: String? = null; x.inside { if (x.name == "name") f = x.attr("val") }; names += f }
                "cellXfs" -> x.inside { val id = x.attr("numFmtId")?.toIntOrNull() ?: 0; fonts += x.attr("fontId")?.toIntOrNull()?.let(names::getOrNull); formats += own[id] ?: Shown.BUILT_IN[id] ?: "General" }
            } }
        }
        val parts = sheets.filter { !it.hidden }.map { s ->
            val chart = s.link?.type == "chartsheet"
            val rows = if (chart) "" else s.link?.let { l -> xml(l.target) { sheet(it) } } ?: throw Damaged()
            val boxes = if (chart) "" else boxes(s.link!!.target)
            Documents.mark("Sheet: ${s.name}") + when { chart -> "(only a chart)"; rows.isBlank() && boxes.isEmpty() -> "(empty)"; else -> rows + boxes }
        }
        sheets.filter { it.hidden }.let { h -> if (h.isNotEmpty()) left += if (h.size == 1) "The hidden sheet “${h[0].name}” is left out." else "${h.size} hidden sheets are left out: ${h.take(5).joinToString(", ") { "“${it.name}”" }}${if (h.size > 5) " and more" else ""}." }
        if (hiddenCells) left += HIDDEN
        if (noResult) left += "Some formulas have no result saved in the file: they go as formulas."
        if (z.names.any { it.startsWith("xl/ctrlProps/", true) }) left += Signs.LEFT // boxes to tick, drawn over the cells
        if (z.names.any { it.startsWith("xl/comments", true) || it.startsWith("xl/threadedComments", true) }) left += Docx.COMMENTS
        if (parts.none { p -> p.substringAfter('\n').let { it != "(empty)" && it != "(only a chart)" } }) throw Refused("“${budget.name}” has no words or numbers in it that aren't hidden.")
        return Words(Piece.Sheet, parts, left.toList())
    }

    /** The words in boxes drawn on the sheet at [path], after its cells. */
    private fun boxes(path: String): String {
        val out = StringBuilder()
        fun shapes(x: Xml) { x.inside { when (x.name) {
            "Fallback" -> Unit
            "sp" -> { var hidden = false; val s = StringBuilder()
                x.inside { when (x.name) {
                    "nvSpPr" -> x.all { if (x.name == "cNvPr") hidden = x.on("hidden") && x.attr("id") !in controls }
                    "txBody" -> x.inside { if (x.name == "p") { x.all { when (x.name) { "t" -> s.append(x.text()); "br" -> s.append('\n') } }; s.append('\n') } }
                } }
                chars += s.length; if (chars > Budget.CHARS) throw budget.tooLong()
                if (s.isNotBlank()) if (hidden) left += Docx.HIDDEN else out.append(s.trim()).append('\n') }
            else -> shapes(x)
        } } }
        Documents.links(z, path, budget).filter { it.type == "drawing" }.forEach { l -> xml(l.target) { shapes(it) } }
        return if (out.isEmpty()) "" else "\n" + BOXES + out
    }

    /** The boxes to tick and the like of the sheet read last. Excel calls their drawings hidden, though they are to be seen. */
    private val controls = HashSet<String>()
    private fun sheet(x: Xml): String {
        controls.clear()
        val out = StringBuilder(); val hidden = java.util.BitSet(); var row = 0; var last = 0
        fun put(s: String) { chars += s.length; if (chars > Budget.CHARS) throw budget.tooLong(); out.append(s) }
        x.inside { when (x.name) {
            "cols" -> x.inside { if (x.on("hidden")) { val a = (x.attr("min")?.toIntOrNull() ?: 0).coerceIn(0, 16_385); hidden.set(a, (x.attr("max")?.toIntOrNull() ?: 0).coerceIn(a - 1, 16_384) + 1) } }
            "sheetData" -> x.inside { if (x.name == "row") {
                row = x.attr("r")?.toIntOrNull() ?: (row + 1); val away = x.on("hidden"); var col = 0; var at = 0; var any = false
                x.inside { if (x.name == "c") {
                    col = column(x.attr("r")) ?: (col + 1); val type = x.attr("t").takeIf { it != "n" }; val style = x.attr("s")?.toIntOrNull() ?: 0
                    var v: String? = null; var f: String? = null; val font = fonts.getOrNull(style)
                    x.inside { when (x.name) { "v" -> v = x.text(); "is" -> v = shown(rich(x), font); "f" -> f = x.text() } }
                    val look = formats.getOrNull(style) ?: "General"
                    var said = when (type) {
                        "s" -> v?.trim()?.toIntOrNull()?.let { shown(strings.getOrNull(it) ?: throw Damaged(), font) }.orEmpty()
                        "b" -> if (v == null) "" else if (v.trim() == "1") "TRUE" else "FALSE"
                        "str" -> Signs.shown(font, v.orEmpty()) { left += Signs.LEFT }
                        "d" -> v.orEmpty().takeUnless { Shown.number("1", look, from1904).isBlank() }.orEmpty() // a date is a number to its look
                        "inlineStr", "e" -> v.orEmpty()
                        else -> v?.let { Shown.number(it.trim(), look, from1904) }.orEmpty()
                    }
                    // A result that shows as nothing is no missing one; an empty text (type "str") is a result too.
                    if (f != null && said.isEmpty() && (v == null || type == null && v.isNullOrBlank())) { noResult = true; said = "=" + f.orEmpty().ifBlank { "?" } }
                    else if (type in TEXTS && said.isNotBlank() && Shown.hidesText(look)) { hiddenCells = true; said = "" }
                    if (said.isBlank()) { if ((type == null || type == "d") && !v.isNullOrBlank() && v.toDoubleOrNull() != 0.0) hiddenCells = true }
                    else if (away || hidden[col.coerceAtLeast(0)]) hiddenCells = true
                    else {
                        if (!any && last > 0 && row > last + 1) put("\n")
                        any = true; if (at == 0) at = 1
                        while (at < col) { put("\t"); at++; budget.tick() }
                        put(said.replace('\n', ' ').replace('\r', ' ').replace('\t', ' '))
                    }
                } }
                if (any) { put("\n"); last = row }
            } }
            "controls", "AlternateContent" -> x.all { if (x.name == "control") x.attr("shapeId")?.let { controls += it } }
        } }
        return out.toString()
    }
    /** "AB12": 28. */
    private fun column(ref: String?): Int? { var n = 0; for (c in ref.orEmpty()) { if (c !in 'A'..'Z') break; n = n * 26 + (c - 'A' + 1); if (n > 16_384) throw Damaged() }; return n.takeIf { it > 0 } }

    companion object { private val TEXTS = setOf("s", "str", "inlineStr"); const val HIDDEN = "Hidden rows, columns or cells are left out."; const val BOXES = "In boxes drawn on the sheet:\n" }
}

/** A number as a spreadsheet shows it, as far as that says something; anything out of the ordinary stays the plain number. */
internal object Shown {
    val BUILT_IN = mapOf(1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00", 9 to "0%", 10 to "0.00%", 14 to "yyyy-mm-dd", 15 to "yyyy-mm-dd", 16 to "yyyy-mm-dd", 17 to "yyyy-mm-dd", 18 to "h:mm", 19 to "h:mm:ss", 20 to "h:mm", 21 to "h:mm:ss", 22 to "yyyy-mm-dd h:mm",
        37 to "#,##0;-#,##0", 38 to "#,##0;-#,##0", 39 to "#,##0.00;-#,##0.00", 40 to "#,##0.00;-#,##0.00", 45 to "mm:ss", 46 to "[h]:mm:ss", 47 to "mm:ss") +
        (27..31).associateWith { "yyyy-mm-dd" } + (32..35).associateWith { "h:mm:ss" } + mapOf(36 to "yyyy-mm-dd") + (50..58).associateWith { "yyyy-mm-dd" }

    fun number(raw: String, format: String, from1904: Boolean): String {
        val v = raw.toDoubleOrNull()?.takeIf { !it.isNaN() && !it.isInfinite() } ?: return raw
        if (format.equals("General", true) || format == "@") return plain(v)
        val signs = signs(format)
        when {
            Regex("\\[(h+|m+|s+)]", RegexOption.IGNORE_CASE).containsMatchIn(format) -> return if (v < 0) plain(v) else seconds(v).let { s -> "%d:%02d:%02d".format(java.util.Locale.ROOT, s / 3600, s / 60 % 60, s % 60) }
            signs.any { it in "yd" } || ('m' in signs && 'h' !in signs && 's' !in signs) -> return date(v, 'h' in signs || 's' in signs, from1904) ?: plain(v)
            'h' in signs || 's' in signs -> return if (v < 0) plain(v) else time(seconds(v - Math.floor(v)) % 86_400)
        }
        return picture(v, format) ?: plain(v)
    }

    /** The letters of a date in it: without quoted words, colours, currencies and AM/PM. */
    private fun signs(format: String): String {
        val out = StringBuilder(); var i = 0; val f = format.substringBefore(';')
        while (i < f.length) { when (f[i]) { '"' -> { i = f.indexOf('"', i + 1); if (i < 0) break }; '[' -> { i = f.indexOf(']', i); if (i < 0) break }; '\\', '_', '*' -> i++; else -> out.append(f[i].lowercaseChar()) }; i++ }
        return out.toString().replace("general", "").replace("am/pm", "").replace("a/p", "").filter { it in "ydmhs" }
    }
    private fun seconds(days: Double) = Math.round(days * 86_400)
    private fun time(s: Long) = if (s % 60 == 0L) "%02d:%02d".format(java.util.Locale.ROOT, s / 3600, s / 60 % 60) else "%02d:%02d:%02d".format(java.util.Locale.ROOT, s / 3600, s / 60 % 60, s % 60)
    private fun date(v: Double, withTime: Boolean, from1904: Boolean): String? {
        if (v < 0 || v > 2_958_466) return null
        val all = if (withTime) seconds(v) else Math.floor(v).toLong() * 86_400
        val day = all / 86_400
        if (day == 0L && !from1904) return time(all % 86_400) // a time of day, written as a date
        val d = if (from1904) java.time.LocalDate.of(1904, 1, 1).plusDays(day) else java.time.LocalDate.of(1899, 12, if (day < 60) 31 else 30).plusDays(day) // Excel has a 29 February 1900
        return d.toString() + if (withTime) " " + time(all % 86_400) else ""
    }

    /** At most 15 digits, as a spreadsheet keeps them: 0.30000000000000004 is 0.3. */
    fun plain(v: Double): String {
        val a = Math.abs(v)
        if (v == 0.0) return "0"
        if (a >= 1e15 || a < 1e-6) return v.toString()
        return BigDecimal(v).round(java.math.MathContext(15)).stripTrailingZeros().toPlainString()
    }

    /** The parts of a format: for more than nothing, less, nothing, and for text. */
    private fun parts(format: String): List<String> {
        val parts = mutableListOf(StringBuilder()); var quoted = false; var k = 0
        while (k < format.length) { val c = format[k]; if (c == '\\' && !quoted && k + 1 < format.length) { parts.last().append(c).append(format[++k]) } else { if (c == '"') quoted = !quoted; if (c == ';' && !quoted) parts += StringBuilder() else parts.last().append(c) }; k++ }
        return parts.map { it.toString() }
    }
    /**
     * `;;;`, as a sheet hides what helps it reckon: a look with a part for text of its own shows the text only by an `@` there. Words of the
     * look's (`"-"`, `"***"`) stand in its place. What isn't surely that shows it, and so does a look with fewer parts.
     */
    fun hidesText(format: String): Boolean =
        parts(format).getOrNull(3)?.let { p -> ITS_OWN.replace(p, "").none { it in "@0#?\"[" || (it.isLetter() && it.code < 128) } } == true
    private val ITS_OWN = Regex("\"[^\"]*\"|\\\\.|[_*].|\\[[^\\]]*]")

    /** By a format such as `[$£-809]#,##0.00` or `0.0%`. Null: one that isn't followed here (fractions, thousands left off, conditions). */
    private fun picture(v: Double, format: String): String? {
        val parts = parts(format)
        // Which part a number has goes by them then, not by its sign. One that meets none goes on by its sign, but for a 0 that the second part may show.
        val asks = parts.map { CONDITION.find(it) }
        if (asks.any { it != null && meets(v, it) } || (v == 0.0 && asks[0] != null && asks.getOrNull(1) == null && !parts.getOrNull(1).isNullOrBlank())) return null
        val own = when { v < 0 && parts.size > 1 -> 1; v == 0.0 && parts.size > 2 -> 2; else -> 0 }
        val f = parts[own]; val before = StringBuilder(); val after = StringBuilder(); val digits = StringBuilder(); var percent = 0
        var i = 0
        while (i < f.length) {
            val c = f[i]; fun put(s: String) { (if (digits.isEmpty()) before else after).append(s) }
            when (c) {
                '"' -> { val e = f.indexOf('"', i + 1); if (e < 0) return null; put(f.substring(i + 1, e)); i = e }
                '[' -> { val e = f.indexOf(']', i); if (e < 0) return null; val t = f.substring(i + 1, e); if (t.startsWith("$")) put(t.drop(1).substringBefore('-')) else if (t.any { it in "<>=" }) return null; i = e }
                '\\' -> { if (i + 1 < f.length) put(f[i + 1].toString()); i++ }
                '_' -> { i++; put(" ") }
                '*' -> i++
                '0', '#', '?', '.', ',' -> if (after.isNotBlank()) return null else digits.append(c)
                '%' -> { percent++; put("%") }
                '/', 'E', 'e', '@' -> return null
                else -> if (c.isLetter() && c.code < 128) return null else put(c.toString())
            }
            i++
        }
        if (digits.endsWith(",") || digits.count { it == '.' } > 1) return null
        // Its own look for less than nothing can be a colour alone: that doesn't go along, so the minus does. Not where words or signs of its own say it ("Cr", "▼").
        val sign = if (v < 0 && (own == 0 || (before.toString() + after).none { it in "-−–(" } && words(f).let { it.isEmpty() || it == words(parts[0]) })) "-" else ""
        if (digits.none { it in "0#?" }) return (before.toString() + after).trim()
        val whole = digits.toString().substringBefore('.'); val part = digits.toString().substringAfter('.', "")
        if (whole.length > 60 || part.length > 30) return null
        var n = BigDecimal(plainOr(Math.abs(v)) ?: return null); repeat(percent) { n = n.movePointRight(2) }
        n = n.setScale(part.count { it in "0#?" }, RoundingMode.HALF_UP)
        var (a, b) = n.toPlainString().let { it.substringBefore('.') to it.substringAfter('.', "") }
        val least = part.indexOfLast { it == '0' } + 1; while (b.length > least && b.endsWith("0")) b = b.dropLast(1)
        a = a.trimStart('0').padStart(whole.count { it == '0' }, '0')
        if (',' in whole) a = a.reversed().chunked(3).joinToString(",").reversed()
        return (sign + before + a + (if (b.isEmpty()) "" else ".$b") + after).trim()
    }
    /** What a look for numbers writes beside the figures, but for money and percent. */
    private fun words(f: String) = WRITTEN.replace(f) { it.groupValues[1] + it.groupValues[2] }.filter { it.category != CharCategory.CURRENCY_SYMBOL }
    private val CONDITION = Regex("\\[(<=|>=|<>|<|>|=)([^\\]]*)]")
    /** One that can't be read counts as met: the number is shown. */
    private fun meets(v: Double, c: MatchResult): Boolean {
        val n = c.groupValues[2].trim().toDoubleOrNull() ?: return true
        return when (c.groupValues[1]) { "<=" -> v <= n; ">=" -> v >= n; "<>" -> v != n; "<" -> v < n; ">" -> v > n; else -> v == n }
    }
    private val WRITTEN = Regex("\"([^\"]*)\"|\\\\(.)|\\[[^\\]]*]|[_*].|[0#?.,%\\s]")
    private fun plainOr(v: Double): String? = plain(v).takeIf { 'E' !in it }
}

/** The words of a PowerPoint file, slide by slide in their order, each with its notes. */
internal class Pptx(private val z: Zip, private val budget: Budget, private val main: String) {
    private val left = LinkedHashSet<String>()
    private var chars = 0L
    private fun <T> xml(path: String, use: (Xml) -> T): T { if (path !in z) throw Damaged(); @Suppress("UNCHECKED_CAST") return z.xml(path, use) as T } // null may be the answer itself

    fun read(): Words {
        val links = Documents.links(z, main, budget); val ids = mutableListOf<String?>()
        xml(main) { x -> x.inside { if (x.name == "sldIdLst") x.inside { ids += x.ref() } } }
        val hidden = mutableListOf<Int>(); val bare = mutableListOf<Int>()
        val parts = ids.mapIndexed { i, id ->
            val path = links.firstOrNull { it.id == id }?.target ?: throw Damaged()
            val own = Documents.links(z, path, budget)
            val said = xml(path) { x -> if (x.attr("show").let { it == "0" || it == "false" }) null else StringBuilder().also { shapes(x, it, own, false) }.toString().trim() }
            if (said == null) { hidden += i + 1; return@mapIndexed Documents.mark("Slide ${i + 1}") + Documents.HIDDEN_SLIDE } // it keeps its place: they are asked for by number
            val notes = own.firstOrNull { it.type == "notesSlide" }?.let { l -> xml(l.target) { x -> StringBuilder().also { shapes(x, it, emptyList(), true) }.toString().trim() } }.orEmpty()
            if (own.any { it.type == "comments" }) left += Docx.COMMENTS
            if (said.isEmpty()) bare += i + 1
            chars += said.length + notes.length; if (chars > Budget.CHARS) throw budget.tooLong()
            Documents.mark("Slide ${i + 1}") + said.ifEmpty { "(no words on it)" } + if (notes.isEmpty()) "" else "\nNotes: $notes"
        }
        if (hidden.isNotEmpty()) left += if (hidden.size == 1) "Slide ${hidden[0]} is hidden and left out." else "Slides ${Documents.list(hidden)} are hidden and left out."
        if (bare.isNotEmpty()) left += if (bare.size == 1) "Slide ${bare[0]} has no words." else "Slides ${Documents.list(bare)} have no words."
        if (parts.size == bare.size + hidden.size && parts.none { "\nNotes: " in it }) throw Refused("“${budget.name}” has no words in it.")
        return Words(Piece.Slide, parts, left.toList())
    }

    private val raised = Raised()
    private val formula = Formula { left += Signs.LEFT }

    private fun shapes(x: Xml, out: StringBuilder, links: List<Documents.Link>, notes: Boolean) {
        x.inside { when (x.name) {
            "sp", "graphicFrame", "grpSp", "cxnSp", "pic" -> shape(x, out, links, notes)
            "Fallback", "extLst", "timing" -> Unit
            else -> shapes(x, out, links, notes)
        } }
    }
    private fun shape(x: Xml, out: StringBuilder, links: List<Documents.Link>, notes: Boolean) {
        var hidden = false; var kind = ""; val s = StringBuilder()
        fun walk() { x.inside { when {
            x.name.startsWith("nv") && x.name.endsWith("Pr") -> x.all { if (x.name == "cNvPr") hidden = x.on("hidden"); if (x.name == "ph") kind = x.attr("type").orEmpty() }
            x.name == "sp" || x.name == "graphicFrame" || x.name == "grpSp" || x.name == "cxnSp" || x.name == "pic" -> shape(x, s, links, notes)
            x.name == "p" -> paragraph(x, s)
            x.name == "tbl" -> { x.inside { if (x.name == "tr") { val cells = mutableListOf<String>(); x.inside { if (x.name == "tc") cells += StringBuilder().also { c -> fun cell() { x.inside { if (x.name == "p") paragraph(x, c) else cell() } }; cell() }.toString() }; s.append(Documents.row(cells)).append('\n') } } }
            x.name == "relIds" -> links.firstOrNull { it.id == x.ref("dm") }?.let { l -> Documents.diagram(z, l.target, budget).forEach { s.append(it).append('\n') } }
            x.name == "Fallback" || x.name == "extLst" -> Unit
            else -> walk()
        } } }
        walk()
        val said = s.toString().trim('\n')
        if (said.isBlank() || kind == "sldNum" || kind == "dt" || (notes && (kind == "hdr" || kind == "ftr"))) return
        if (hidden) { left += "Hidden parts of slides are left out."; return }
        if (kind == "title" || kind == "ctrTitle") out.append("# ")
        out.append(said).append('\n')
    }
    private fun paragraph(x: Xml, out: StringBuilder) {
        val s = StringBuilder(); var level = 0; var up = 0; var font: String? = null
        fun walk() { x.inside { when (x.name) {
            "pPr" -> level = x.attr("lvl")?.toIntOrNull() ?: 0
            "r" -> { up = 0; font = null; walk(); up = 0; font = null }
            "rPr" -> { up = x.attr("baseline")?.removeSuffix("%")?.toDoubleOrNull()?.let { if (it > 0) 1 else if (it < 0) -1 else 0 } ?: 0; x.inside { if (x.name == "latin") font = x.attr("typeface") } }
            "t" -> x.text().let { budget.read(it.length); raised.put(s, Signs.shown(font, it) { left += Signs.LEFT }, up > 0, up < 0) }
            "oMath" -> formula.into(s, x, raised)
            "br" -> s.append('\n')
            "fld" -> if (x.attr("type") != "slidenum") walk()
            "Fallback", "endParaRPr" -> Unit
            else -> walk()
        } } }
        walk(); if (s.isNotBlank()) out.append("  ".repeat(level.coerceIn(0, 8))).append(s).append('\n')
    }
}
