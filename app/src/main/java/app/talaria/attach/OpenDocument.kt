package app.talaria.attach

/** The words of an OpenDocument file (LibreOffice): text, sheets or slides. What a cell or a number shows stands in the file as text. */
internal class OpenDocument(private val z: Zip, private val budget: Budget, private val kind: Documents.Kind) {
    private val left = LinkedHashSet<String>()
    private var chars = 0L
    /** What a style says of hiding and of raised figures (null: nothing), and which one it goes by. One of the same name in the text itself counts, not the one in the file of styles. */
    private class Style(val above: String?, val list: String?, val look: String?) { var hidden: Boolean? = null; var up: Int? = null }
    private val styles = HashMap<String, Style>()
    private fun <T> style(family: String, name: String?, of: (Style) -> T?): T? { var s = styles["$family $name"]; repeat(20) { s?.let(of)?.let { return it }; s = s?.above?.let { styles["$family $it"] } }; return null }
    private fun hides(family: String, x: Xml) = style(family, x.attr("style-name")) { it.hidden } == true
    /** Ways to write a number that show nothing, wholly or on a condition (Excel's ";;;"). */
    private val silent = HashSet<String>()
    private var outline: Map<Int, Level> = emptyMap(); private val chapter = IntArray(11)
    private val raised = Raised()
    private class Level(val kind: String, val after: String, val before: String, val shown: Int, val start: Int)
    private val lists = HashMap<String, HashMap<Int, Level>>()
    private var note = 0

    private fun <T> xml(path: String, use: (Xml) -> T): T? = z.xml(path, use)
    private fun hide(x: Xml) { if (x.text().isNotBlank()) left += Docx.HIDDEN }
    private fun roomFor(n: Int) { chars += n; if (chars > Budget.CHARS) throw budget.tooLong() }

    fun read(): Words {
        // A file with a password: its parts are there, but no zip says that they are locked.
        // Only looked through for a word: older OpenOffice begins it with a DOCTYPE, and no XML with one is read here.
        val manifest = z.bytes("META-INF/manifest.xml", 10_000_000)?.toString(Charsets.ISO_8859_1).orEmpty()
        if ("encryption-data" in manifest) throw locked(budget.name)
        if ("opendocument.formula" in manifest) left += Signs.LEFT // a formula is a file of its own in it
        val edges = mutableListOf<Pair<String, String>>()
        xml("styles.xml") { x -> x.inside { when (x.name) {
            "styles", "automatic-styles" -> readStyles(x)
            "master-styles" -> if (kind == Documents.Kind.Odt) x.all { if (x.name.startsWith("header") || x.name.startsWith("footer")) StringBuilder().also { blocks(x, it, null, 0) }.toString().trim().let { if (it.isNotEmpty()) edges += x0(x.name) to it } }
        } } }
        val parts = mutableListOf<String>()
        xml("content.xml") { x -> x.inside { when (x.name) {
            "automatic-styles" -> readStyles(x)
            "body" -> x.inside { when (kind) {
                Documents.Kind.Ods -> sheets(x, parts)
                Documents.Kind.Odp -> slides(x, parts)
                else -> parts += StringBuilder().also { blocks(x, it, null, 0) }.toString()
            } }
        } } } ?: throw Damaged()
        if (kind == Documents.Kind.Odt && edges.isNotEmpty()) parts[0] = parts[0] + "\n" + edges.distinct().groupBy({ it.first }, { it.second }).map { (k, v) -> Documents.mark(k) + v.joinToString("\n") }.joinToString("\n")
        return Words(when (kind) { Documents.Kind.Ods -> Piece.Sheet; Documents.Kind.Odp -> Piece.Slide; else -> null }, parts, left.toList())
    }
    private fun x0(tag: String) = if (tag.startsWith("header")) "At the top of the pages" else "At the foot of the pages"

    private fun readStyles(x: Xml) = x.inside {
        val name = x.attr("name").orEmpty()
        if (x.name == "style") { val s = Style(x.attr("parent-style-name"), x.attr("list-style-name"), x.attr("data-style-name")); styles[x.attr("family").orEmpty() + " " + name] = s
            x.inside { when (x.name) {
                "text-properties" -> { x.attr("display")?.let { s.hidden = it == "none" }; x.attr("text-position")?.trim()?.let { p -> s.up = if (p.startsWith("super")) 1 else if (p.startsWith("sub")) -1 else p.substringBefore('%').toDoubleOrNull()?.let { if (it > 0) 1 else if (it < 0) -1 else 0 } ?: 0 } }
                "table-properties" -> x.attr("display")?.let { s.hidden = it == "false" }
                "drawing-page-properties" -> x.attr("visibility")?.let { s.hidden = it == "hidden" }
            } } }
        if (x.prefix == "number") { var shows = false; var none = false
            x.inside { when (x.name) { "text-properties" -> Unit; "map" -> if (x.attr("apply-style-name") in silent) none = true; "text" -> if (x.text().isNotBlank()) shows = true; else -> shows = true } }
            if (!shows || none) silent += name }
        if (x.name == "list-style" || x.name == "outline-style") { val levels = HashMap<Int, Level>(); if (x.name == "outline-style") outline = levels else lists[name] = levels
            x.inside { val n = x.attr("level")?.toIntOrNull() ?: 1
                levels[n] = if (x.name == "list-level-style-number" || x.name == "outline-level-style") Level(x.attr("num-format").orEmpty().ifEmpty { "none" }, x.attr("num-suffix").orEmpty().take(8), x.attr("num-prefix").orEmpty().take(8), x.attr("display-levels")?.toIntOrNull() ?: 1, x.attr("start-value")?.toIntOrNull() ?: 1) else Level("bullet", "", "", 1, 1) } }
    }

    // ---- text ----

    private fun shown(level: Level, at: Int, levels: Map<Int, Level>, c: IntArray) = level.before + (at - level.shown + 1..at).filter { it >= 1 }.map { Docx.counted(c[it], levels[it]?.kind ?: "1") }.filter { it.isNotEmpty() }.joinToString(".") + level.after
    /** A heading that is counted as a chapter: "2.1 ". One in a list has the list's number. */
    private fun chapter(x: Xml, n: Int): String {
        val level = outline[n]?.takeIf { it.kind != "none" } ?: return ""
        if (x.attr("is-list-header") == "true" || style("paragraph", x.attr("style-name")) { it.list } == "") return ""
        chapter[n] = x.attr("start-value")?.toIntOrNull()?.takeIf { x.attr("restart-numbering") == "true" } ?: if (chapter[n] == 0) level.start else chapter[n] + 1
        for (i in 1 until n) if (chapter[i] == 0) chapter[i] = outline[i]?.start ?: 1
        for (i in n + 1..10) chapter[i] = 0
        return shown(level, n, outline, chapter).trim() + " "
    }

    private fun blocks(x: Xml, out: StringBuilder, style: String?, depth: Int) { x.inside { block(x, out, style, depth) } }
    private fun block(x: Xml, out: StringBuilder, style: String?, depth: Int) {
        when (x.name) {
            "p" -> line(x, out)
            "h" -> { val n = x.attr("outline-level")?.toIntOrNull()?.coerceIn(1, 10) ?: 1; val number = if (depth == 0 && !hides("paragraph", x)) chapter(x, n) else ""; val s = StringBuilder(); line(x, s); if (s.isNotBlank()) out.append('\n').append("#".repeat(minOf(n, 6))).append(' ').append(number).append(s.trim()).append('\n') }
            "list" -> list(x, out, x.attr("style-name") ?: style, depth + 1, null)
            "table" -> { out.append('\n'); table(x, out); out.append('\n') }
            "tracked-changes" -> x.all { if (x.name == "deletion" && x.text().isNotBlank()) left += Docx.DELETED }
            "section" -> if (x.attr("display") == "none" || x.attr("is-hidden") == "true") hide(x) else blocks(x, out, style, depth) // hidden on a condition: whether it is so now is said beside it
            "annotation" -> left += Docx.COMMENTS
            "forms", "sequence-decls", "variable-decls", "user-field-decls", "notes" -> Unit
            else -> blocks(x, out, style, depth)
        }
        if (out.length > Budget.CHARS) throw budget.tooLong()
    }
    private var gone = false // a field in the paragraph hides all of it
    private fun line(x: Xml, out: StringBuilder) {
        val s = StringBuilder(); val before = gone; gone = false
        inline(x, s, out, hides("paragraph", x), style("paragraph", x.attr("style-name")) { it.up } ?: 0)
        if (gone) { if (s.isNotBlank()) left += Docx.HIDDEN; s.setLength(0) }
        gone = before; out.append(s.toString().trim('\n', ' ')).append('\n')
    }

    private val counts = HashMap<String, IntArray>()
    private fun list(x: Xml, out: StringBuilder, style: String?, depth: Int, above: IntArray?) {
        val levels = lists[style].orEmpty(); val at = depth.coerceAtMost(10); val level = levels[at]
        val on = x.attr("continue-numbering") == "true" || x.attr("continue-list") != null
        val c = above ?: (if (on) counts[style.orEmpty()] else null) ?: IntArray(11)
        if (!on || above != null) c[at] = (level?.start ?: 1) - 1
        if (style != null) counts[style] = c
        x.inside { if (x.name == "list-item" || x.name == "list-header") {
            val head = x.name == "list-header"; x.attr("start-value")?.toIntOrNull()?.let { c[at] = it - 1 }; if (!head) c[at]++
            var number: String? = null; val s = StringBuilder(); val below = StringBuilder()
            x.inside { when (x.name) { "number" -> number = x.text(); "list" -> list(x, below, x.attr("style-name") ?: style, depth + 1, c); else -> block(x, s, style, depth) } }
            val said = s.toString().trim()
            val shown = number ?: when { head || level == null || level.kind == "none" -> if (head) "" else "-"; level.kind == "bullet" -> "-"
                else -> shown(level, at, levels, c) }
            if (said.isNotEmpty()) out.append("  ".repeat((at - 1).coerceAtLeast(0))).append(shown).append(if (shown.isEmpty()) "" else " ").append(said).append('\n')
            out.append(below)
        } }
    }

    /** What stands in a paragraph; a box in it has paragraphs of its own, which go to [out]. */
    private fun inline(x: Xml, s: StringBuilder, out: StringBuilder, hidden: Boolean, up: Int) {
        x.inside({ budget.read(it.length); if (!hidden) raised.put(s, it.replace(SPACE, " "), up > 0, up < 0) else if (it.isNotBlank()) left += Docx.HIDDEN }) {
            if (hidden && x.name in OWN) hide(x) else when (x.name) {
                "s" -> repeat(x.attr("c")?.toIntOrNull()?.coerceIn(1, 100) ?: 1) { s.append(' ') }
                "tab" -> s.append('\t')
                "line-break" -> s.append('\n')
                "note" -> { var body = ""; x.inside { if (x.name == "note-body") body = StringBuilder().also { blocks(x, it, null, 0) }.toString().trim() }; s.append(" [note ${++note}: $body] ") }
                "annotation" -> left += Docx.COMMENTS
                "hidden-text" -> if (x.attr("is-hidden") == "false") inline(x, s, out, hidden, up) else left += Docx.HIDDEN
                "hidden-paragraph" -> if (x.attr("is-hidden") == "true") gone = true
                "span" -> { val name = x.attr("style-name"); inline(x, s, out, style("text", name) { it.hidden } ?: hidden, style("text", name) { it.up } ?: up) }
                "control" -> left += Signs.LEFT // a box to tick, or the like
                "text-box" -> blocks(x, out, null, 0)
                "list", "table" -> block(x, out, null, 0)
                "title", "desc" -> if (x.prefix != "svg") inline(x, s, out, hidden, up)
                "p", "h" -> { inline(x, s, out, hidden, up); s.append('\n') }
                "binary-data", "annotation-end", "script" -> Unit
                else -> inline(x, s, out, hidden, up)
            }
        }
    }

    private fun table(x: Xml, out: StringBuilder) {
        fun rows() { x.inside { when (x.name) {
            "table-row" -> { val cells = mutableListOf<String>(); x.inside { if (x.name == "table-cell") cells += StringBuilder().also { blocks(x, it, null, 0) }.toString() else if (x.name == "covered-table-cell") cells += "" }
                if (cells.any { it.isNotBlank() }) out.append(Documents.row(cells)).append('\n') }
            "table-rows", "table-header-rows", "table-row-group" -> rows()
        } } }
        rows()
    }

    // ---- sheets ----

    private fun sheets(x: Xml, parts: MutableList<String>) {
        val hidden = mutableListOf<String>(); var hiddenCells = false
        x.inside { if (x.name == "table") {
            val name = Documents.label(x.attr("name").orEmpty())
            if (x.attr("style-name") == "ta_extref") return@inside // LibreOffice's own copy of cells in another file: no sheet to anybody
            if (hides("table", x)) { hidden += name; return@inside }
            val out = StringBuilder(); val boxes = StringBuilder(); val away = java.util.BitSet(); val looks = java.util.TreeMap<Int, String>(); var columns = 0; var row = 0; var last = 0
            fun rows() { x.inside { when (x.name) {
                "table-column" -> { val n = x.attr("number-columns-repeated")?.toIntOrNull()?.coerceIn(1, 20_000) ?: 1; if (x.attr("visibility").let { it == "collapse" || it == "filter" }) away.set(columns + 1, columns + n + 1); looks[columns + 1] = x.attr("default-cell-style-name").orEmpty(); columns += n; if (columns > 40_000) throw Damaged() }
                "shapes" -> blocks(x, boxes, null, 0)
                "table-columns", "table-header-columns", "table-column-group", "table-rows", "table-header-rows", "table-row-group" -> rows()
                "table-row" -> {
                    val times = x.attr("number-rows-repeated")?.toIntOrNull()?.coerceIn(1, 2_000_000) ?: 1; val gone = x.attr("visibility").let { it == "collapse" || it == "filter" }; val look = x.attr("default-cell-style-name")
                    val line = StringBuilder(); var col = 1; var at = 1; var any = false
                    x.inside { if (x.name == "table-cell" || x.name == "covered-table-cell") {
                        val n = x.attr("number-columns-repeated")?.toIntOrNull()?.coerceIn(1, 20_000) ?: 1
                        val value = x.attr("string-value") ?: x.attr("date-value") ?: x.attr("time-value") ?: x.attr("boolean-value") ?: x.attr("value")
                        val cell = x.attr("style-name") ?: look ?: looks.floorEntry(col)?.value; val s = StringBuilder(); x.inside { block(x, s, null, 0) }
                        // A value without words: written so by a program that didn't work it out, or its look is to show nothing.
                        val said = Documents.oneLine(s.toString()).ifEmpty { if (value.isNullOrBlank() || style("table-cell", cell) { it.look } !in silent) value.orEmpty() else { if (value.toDoubleOrNull() != 0.0) hiddenCells = true; "" } }.replace('\t', ' ')
                        if (said.isNotEmpty()) for (c in col until col + n) {
                            budget.tick()
                            if (gone || away[c]) { hiddenCells = true; continue }
                            while (at < c) { line.append('\t'); at++ }
                            line.append(said); any = true
                            if (line.length > Budget.CHARS) throw budget.tooLong()
                        }
                        col += n; if (col > 40_000) throw Damaged()
                    } }
                    if (any) { if (last > 0 && row > last) out.append('\n'); repeat(times) { roomFor(line.length + 1); out.append(line).append('\n') }; last = row + times }
                    row += times
                }
            } } }
            rows()
            if (boxes.isNotBlank()) { roomFor(boxes.length); out.append('\n').append(Xlsx.BOXES).append(boxes.trim()).append('\n') }
            parts += Documents.mark("Sheet: $name") + out.toString().ifBlank { "(empty)" }
        } }
        if (hidden.isNotEmpty()) left += if (hidden.size == 1) "The hidden sheet “${hidden[0]}” is left out." else "${hidden.size} hidden sheets are left out: ${hidden.take(5).joinToString(", ") { "“$it”" }}${if (hidden.size > 5) " and more" else ""}."
        if (hiddenCells) left += Xlsx.HIDDEN
        if (parts.all { it.endsWith("\n(empty)") }) throw Refused("“${budget.name}” has no words or numbers in it that aren't hidden.")
    }

    // ---- slides ----

    private fun slides(x: Xml, parts: MutableList<String>) {
        var n = 0; val hidden = mutableListOf<Int>(); val bare = mutableListOf<Int>()
        x.inside { if (x.name == "page") {
            n++
            if (hides("drawing-page", x)) { hidden += n; parts += Documents.mark("Slide $n") + Documents.HIDDEN_SLIDE; return@inside }
            val out = StringBuilder(); val notes = StringBuilder()
            fun shapes() { x.inside { when {
                x.name == "notes" -> x.inside { if (x.name == "frame" && x.attr("class") != "page-number" && x.attr("class") != "date-time") blocks(x, notes, null, 0) }
                x.name == "frame" -> { val s = StringBuilder(); val title = x.attr("class") == "title"; frame(x, s); if (s.isNotBlank()) out.append(if (title) "# " else "").append(s.trim('\n')).append('\n') }
                x.name == "g" -> shapes()
                x.name == "annotation" -> left += Docx.COMMENTS
                x.name == "forms" || x.prefix == "svg" || x.prefix == "anim" -> Unit
                else -> blocks(x, out, null, 0)
            } } }
            shapes()
            val said = out.toString().trim(); if (said.isEmpty()) bare += n
            roomFor(said.length + notes.length)
            parts += Documents.mark("Slide $n") + said.ifEmpty { "(no words on it)" } + if (notes.isBlank()) "" else "\nNotes: ${notes.trim()}"
        } }
        if (hidden.isNotEmpty()) left += if (hidden.size == 1) "Slide ${hidden[0]} is hidden and left out." else "Slides ${Documents.list(hidden)} are hidden and left out."
        if (bare.isNotEmpty()) left += if (bare.size == 1) "Slide ${bare[0]} has no words." else "Slides ${Documents.list(bare)} have no words."
        if (parts.size == bare.size + hidden.size && parts.none { "\nNotes: " in it }) throw Refused("“${budget.name}” has no words in it.")
    }
    private fun frame(x: Xml, out: StringBuilder) = x.inside { when { x.name == "text-box" -> blocks(x, out, null, 0); x.name == "table" -> table(x, out); else -> Unit } }

    private companion object { val SPACE = Regex("[ \t\r\n]+"); val OWN = setOf("note", "text-box", "list", "table", "hidden-text", "control") }
}

/** The words of an e-book, chapter by chapter in its own order. */
internal class Epub(private val z: Zip, private val budget: Budget) {
    fun read(): Words {
        // Shops lock a book by its parts. Locked fonts alone don't matter: only the words are read.
        z.xml("META-INF/encryption.xml") { x -> x.all { if (x.name == "EncryptionMethod" && x.attr("Algorithm").orEmpty().let { "embedding" !in it && "obfuscation" !in it && "RC" !in it }) throw Refused("“${budget.name}” is locked by the shop it came from: its words can't be read here.") } }
        var opf: String? = null
        z.xml("META-INF/container.xml") { x -> x.all { if (x.name == "rootfile" && opf == null) opf = Documents.path("", x.attr("full-path").orEmpty()) } }
        val at = opf ?: throw Damaged(); val dir = at.substringBeforeLast('/', "")
        val files = HashMap<String, String>(); val order = mutableListOf<String>()
        z.xml(at) { x -> x.all { when (x.name) {
            "item" -> Documents.path(dir, unescaped(x.attr("href").orEmpty().substringBefore('#')))?.let { files[x.attr("id").orEmpty()] = it }
            "itemref" -> order += x.attr("idref").orEmpty()
        } } } ?: throw Damaged()
        var chars = 0; var missing = 0
        val parts = order.distinct().mapNotNull { id ->
            val b = files[id]?.let { z.bytes(it, 10_000_000) }
            if (b == null) { missing++; return@mapNotNull null }
            val said = Html(decoded(b), budget).words().trim(); chars += said.length; if (chars > Budget.CHARS) throw budget.tooLong()
            said.ifEmpty { null } // a cover, a picture page
        }
        if (parts.isEmpty()) throw Refused("“${budget.name}” has no words in it.")
        return Words(Piece.Part, parts.mapIndexed { i, t -> Documents.mark("Part ${i + 1}") + t }, if (missing > 0) listOf(if (missing == 1) "1 chapter is missing from the file." else "$missing chapters are missing from the file.") else emptyList())
    }
    private fun unescaped(href: String) = runCatching { java.net.URLDecoder.decode(href.replace("+", "%2B"), "UTF-8") }.getOrDefault(href)
    private fun decoded(b: ByteArray): String {
        val start = String(b, 0, minOf(b.size, 200), Charsets.ISO_8859_1)
        val cs = when { start.startsWith("ÿþ") -> Charsets.UTF_16LE; start.startsWith("þÿ") -> Charsets.UTF_16BE
            else -> Regex("encoding=[\"']([A-Za-z0-9_-]{1,30})[\"']").find(start)?.let { runCatching { java.nio.charset.Charset.forName(it.groupValues[1]) }.getOrNull() } ?: Charsets.UTF_8 }
        return String(b, cs).removePrefix("\uFEFF")
    }
}

/** The words of a web page: no scripts, nothing fetched, tags only for what they say about lines, headings, lists and tables. */
internal class Html(private val h: String, private val budget: Budget) {
    fun words(): String {
        val out = StringBuilder(); var i = 0; var pre = 0; var cell = false
        val lists = ArrayDeque<Int>() // a numbered one: its last number; -1: dots
        var row = 0 // where the table's row began
        var piece = 0; var gap = false // in a cell: where the words of its paragraph began, and whether another paragraph comes
        fun line() { gap = false; while (out.isNotEmpty() && out.last() == ' ') out.setLength(out.length - 1); if (out.isNotEmpty() && out.last() != '\n') out.append('\n') }
        var up = -1; var after = -1 // where a raised figure began, and where one ended
        fun apart() { if (gap) { gap = false; while (out.length > piece && out.last().isWhitespace()) out.setLength(out.length - 1); if (out.length > piece) out.append(" / ") } }
        fun put(c: Char) { if (!c.isWhitespace()) apart(); if (out.length == after && c.isLetterOrDigit()) out.append(' '); if (pre == 0 && c.isWhitespace() && c != ' ') { if (out.isNotEmpty() && !out.last().isWhitespace()) out.append(' ') } else out.append(c) }
        while (i < h.length) {
            budget.tick(); if (out.length > Budget.CHARS) throw budget.tooLong()
            val c = h[i]
            if (c == '<' && i + 1 < h.length && (h[i + 1].isLetter() || h[i + 1] in "/!?")) {
                if (h.startsWith("<!--", i)) { i = h.indexOf("-->", i + 4).let { if (it < 0) h.length else it + 3 }; continue }
                if (h.startsWith("<![CDATA[", i)) { val e = h.indexOf("]]>", i).let { if (it < 0) h.length else it }; for (k in minOf(i + 9, e) until e) put(h[k]); i = e + 3; continue }
                val e = h.indexOf('>', i); if (e < 0) break
                val closing = h[i + 1] == '/'; val from = if (closing) i + 2 else i + 1; var to = from; while (to < e && to < from + 20 && h[to].isLetterOrDigit()) to++
                val tag = h.substring(from, to).lowercase(); val alone = h[e - 1] == '/'
                i = e + 1
                when (tag) {
                    "script", "style", "head", "svg", "template" -> if (!closing && !alone) { val z = h.indexOf("</$tag", i, ignoreCase = true); i = if (z < 0) h.length else (h.indexOf('>', z).let { if (it < 0) h.length else it + 1 }) }
                    "sup" -> if (!closing) { apart(); up = out.length } else { if (up in 0..out.length && Raised.mark(out, up)) after = out.length; up = -1 }
                    "br" -> { while (out.isNotEmpty() && out.last() == ' ') out.setLength(out.length - 1); out.append('\n') }
                    "h1", "h2", "h3", "h4", "h5", "h6" -> { line(); if (!closing) out.append('\n').append("#".repeat(tag[1] - '0')).append(' '); piece = out.length }
                    "ul", "ol" -> { line(); if (closing) lists.removeLastOrNull() else if (lists.size < 50) lists.addLast(if (tag == "ol") 0 else -1) }
                    "li" -> { line(); if (!closing) { out.append("  ".repeat((lists.size - 1).coerceIn(0, 8))); val n = lists.lastOrNull() ?: -1; if (n < 0) out.append("- ") else { lists[lists.lastIndex] = n + 1; out.append("${n + 1}. ") } }; piece = out.length }
                    "tr" -> { line(); cell = false; row = out.length }
                    "td", "th" -> if (!closing) { if (cell) { while (out.length > row && (out.endsWith(" ") || out.endsWith("\n"))) out.setLength(out.length - 1); out.append(" | ") }; cell = true; piece = out.length; gap = false }
                    "pre" -> { line(); pre = if (closing) 0 else 1 }
                    "p", "div", "hr", "blockquote", "section", "article", "aside", "header", "footer", "nav", "table", "dl", "dt", "dd", "figure", "figcaption", "body", "title" -> if (!cell || tag == "table") { line(); if (tag == "p" || tag == "blockquote" || tag == "table") { if (out.isNotEmpty() && closing) out.append('\n') } ; if (tag == "table") cell = false } else gap = true
                }
            } else if (c == '&') {
                val e = h.substring(i, minOf(i + 13, h.length)).indexOf(';').takeIf { it >= 2 }?.plus(i); val s = if (e == null) null else entity(h.substring(i + 1, e))
                if (s == null) { put('&'); i++ } else { s.forEach { put(it) }; i = e!! + 1 }
            } else { put(c); i++ }
        }
        return out.toString()
    }
    private fun entity(e: String): String? = when {
        e.startsWith("#") -> (if (e.length > 1 && e[1] in "xX") e.drop(2).toIntOrNull(16) else e.drop(1).toIntOrNull())?.takeIf { it in 0x20..0x10FFFF && it !in 0xD800..0xDFFF }?.let { String(Character.toChars(it)) }
        else -> NAMED[e]
    }
    private companion object {
        val NAMED = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "shy" to "", "mdash" to "—", "ndash" to "–", "hellip" to "…", "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”", "sbquo" to "‚", "bdquo" to "„", "laquo" to "«", "raquo" to "»",
            "bull" to "•", "middot" to "·", "deg" to "°", "copy" to "©", "reg" to "®", "trade" to "™", "euro" to "€", "pound" to "£", "yen" to "¥", "cent" to "¢", "sect" to "§", "para" to "¶", "times" to "×", "divide" to "÷", "plusmn" to "±", "frac12" to "½", "frac14" to "¼", "frac34" to "¾", "ensp" to " ", "emsp" to " ", "thinsp" to " ",
            "agrave" to "à", "aacute" to "á", "acirc" to "â", "atilde" to "ã", "auml" to "ä", "aring" to "å", "aelig" to "æ", "ccedil" to "ç", "egrave" to "è", "eacute" to "é", "ecirc" to "ê", "euml" to "ë", "igrave" to "ì", "iacute" to "í", "icirc" to "î", "iuml" to "ï", "ntilde" to "ñ", "ograve" to "ò", "oacute" to "ó", "ocirc" to "ô", "otilde" to "õ", "ouml" to "ö", "oslash" to "ø", "ugrave" to "ù", "uacute" to "ú", "ucirc" to "û", "uuml" to "ü", "szlig" to "ß",
            "Agrave" to "À", "Aacute" to "Á", "Acirc" to "Â", "Auml" to "Ä", "Aring" to "Å", "AElig" to "Æ", "Ccedil" to "Ç", "Egrave" to "È", "Eacute" to "É", "Ecirc" to "Ê", "Ntilde" to "Ñ", "Oacute" to "Ó", "Ocirc" to "Ô", "Ouml" to "Ö", "Oslash" to "Ø", "Uacute" to "Ú", "Uuml" to "Ü")
    }
}
