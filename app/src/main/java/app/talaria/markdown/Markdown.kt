package app.talaria.markdown

import app.talaria.links.Addresses
import app.talaria.links.Pages
import app.talaria.links.WebAddress

/** The small markdown subset answers use (§7.4): headings, lists, emphasis, code, links, tables, quotes. */
sealed interface MdBlock {
    data class Heading(val level: Int, val text: String, val severity: Severity? = null) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class ListBlock(val ordered: Boolean, val items: List<ListItem>, val start: Int = 1) : MdBlock
    data class Code(val lang: String?, val text: String) : MdBlock
    data class Quote(val blocks: List<MdBlock>) : MdBlock
    data class Table(val header: List<String>, val rows: List<List<String>>, val end: List<Boolean> = emptyList()) : MdBlock {
        /** Right-aligned columns: marked so, or holding only numbers, prices and the like. */
        fun alignEnd(c: Int): Boolean = end.getOrElse(c) { false } || (c > 0 && rows.mapNotNull { numberish(it.getOrElse(c) { "" }) }.let { v -> v.isNotEmpty() && v.all { it } })

        internal companion object {
            /** Whether a cell is a number, a price or the like. Null: it says nothing of its column (empty, or a dash). */
            fun numberish(cell: String): Boolean? = cell.trim().takeIf { it.isNotEmpty() && it != "-" && it != "–" && it != "—" }?.let(NUMBERISH::matches)
            private val NUMBERISH = Regex("[*_~≈<>≤≥+±\\-−]*[\\p{Sc}]?\\s?\\d[\\d.,]*\\+?(?:\\s?[–—-]\\s?[\\p{Sc}]?\\d[\\d.,]*\\+?)?\\s?(?:%|[\\p{Sc}]|[a-zA-Zµ°]{1,4}(?:/[a-z]{1,2})?)?[*_]*")
        }
    }
    data object Rule : MdBlock
}

data class ListItem(val text: String, val depth: Int, val checked: Boolean? = null, val ordered: Boolean = false, val number: Int? = null)

enum class Severity { Critical, High, Medium, Low }

/** The first line of a code block: how far in it is, its marks and its language. */
internal class Fence private constructor(val indent: Int, private val marks: String, val lang: String?) {
    /** Only the marks alone (as many, or more) end the block: "```bash" inside it is one of its lines. */
    fun closedBy(line: String): Boolean = line.trim().let { it.length >= marks.length && it.all { c -> c == marks[0] } }

    companion object {
        // After ``` no other ` on the line: "```docker ps```" is code within text.
        private val first = Regex("^(\\s*)(?:(`{3,})([^`]*)|(~{3,})(.*))$")
        fun open(line: String): Fence? = first.matchEntire(line)?.let { m ->
            val (indent, ticks, a, tildes, b) = m.destructured
            Fence(indent.length, ticks + tildes, (a + b).trim().takeWhile { !it.isWhitespace() }.ifEmpty { null })
        }
    }
}

object MarkdownParser {
    private val heading = Regex("^(#{1,6})[ \\t]+(.*)$")
    private val bullet = Regex("^(\\s*)([-*+])\\s+(.*)$")
    private val ordered = Regex("^(\\s*)(\\d{1,9})[.)]\\s+(.*)$")
    private val severity = Regex("^(critical|high|medium|low)\\s*:\\s*(.*)$", RegexOption.IGNORE_CASE)
    private val task = Regex("^\\[([ xX])]\\s+(.*)$")
    private val note = Regex("^\\[!(note|tip|important|warning|caution)]\\s*$", RegexOption.IGNORE_CASE)

    /**
     * [headingAt]: told the line (counted from 0) of each top-level heading, in order (the outline places them by it).
     * [codeAt]: the lines of each top-level code block, its marks too.
     * [cutAt]: told each line where the text can be cut in two, and how many blocks are above it: read by itself, what begins there
     * gives the same blocks, and nothing that still comes after the end of the text changes those above ([GrowingReply]).
     */
    fun parse(src: String, codeAt: ((IntRange) -> Unit)? = null, cutAt: ((line: Int, blocks: Int) -> Unit)? = null, headingAt: ((Int) -> Unit)? = null): List<MdBlock> {
        val lines = src.replace("\r\n", "\n").split('\n')
        onLines?.invoke(lines.size)
        return parseLines(lines, codeAt = codeAt, headingAt = headingAt, cutAt = cutAt)
    }

    /** Told how many lines are read, each time (tests: not all of a long reply again for every word that comes in). */
    @Volatile internal var onLines: ((Int) -> Unit)? = null

    /** Quotes inside quotes, at most: each is another level of parsing and of drawing. Deeper `>` stay as text. */
    private const val MAX_QUOTES = 8

    /** Outside code a tab at a line's start is four spaces (so lists nest), any other tab one. */
    private fun untabbed(line: String): String {
        if ('\t' !in line) return line
        val text = line.trimStart()
        return line.substring(0, line.length - text.length).replace("\t", "    ") + text.replace('\t', ' ')
    }

    private fun indent(line: String) = line.length - line.trimStart().length

    /** [line] without up to [width] of its indentation: what a code block's own place in a list adds to its lines. */
    private fun outdented(line: String, width: Int): String {
        var at = 0
        var left = width
        while (at < line.length && left > 0) {
            if (line[at] == ' ') left-- else if (line[at] == '\t' && left >= 4) left -= 4 else break
            at++
        }
        return line.substring(at)
    }

    /**
     * Where the block [f] opened on line [at] ends, and whether a closing line is there. Under a list item ([inside]: the least
     * its lines are indented, 0 for none) it also ends with the item, so an unclosed one can't take the rest of the reply.
     * Lines further out are the code's own (what "<<EOF" writes) if its closing marks come after them, before a next item or
     * block. [step]: the outermost item's number, 0 for a bullet. After a number a "- " at the edge is no next item.
     */
    private fun codeEnd(lines: List<String>, at: Int, f: Fence, inside: Int, step: Int): Pair<Int, Boolean> {
        fun out(l: String) = l.isNotBlank() && indent(l) < inside
        val loose = lines.getOrNull(at + 1)?.let(::out) == true // the code isn't indented like its marks: only the next step's number ends it then
        var listed = false // a numbered list of the code's own
        var left = -1 // the first line further out
        for (j in at + 1 until lines.size) {
            val l = lines[j]
            if (f.closedBy(l)) {
                // Marks at the edge too: they open a new block instead after an empty line, or if a paragraph or heading had already ended the item.
                val closes = left < 0 || indent(l) >= inside || lines[left - 1].isNotBlank() && lines[j - 1].isNotBlank() && lines.subList(left, j).none { it.startsWith("##") }
                return if (closes) j to true else left to false
            }
            if (loose) {
                val n = if (out(l)) ordered.matchEntire(l)?.groupValues?.get(2)?.toInt() else null
                if (n != null && !listed && step > 0 && n == step + 1) return j to false
                listed = listed || n != null
                continue
            }
            if (left < 0 && !out(l)) continue
            if (left < 0) left = j
            if (Fence.open(l) != null) return left to false
            // A list line at the edge is the code's own too (what "<<EOF" writes) if the block's closing marks still come, indented as
            // the item is and with nothing of the item after them; else it is the next item, and the marks were left out.
            if (out(l) && (ordered.matches(l) || bullet.matches(l) && (step == 0 || indent(l) >= 2))) return lines.closedLater(j, f, inside)?.let { it to true } ?: (left to false)
        }
        return (if (left >= 0) left else lines.size) to false
    }

    /**
     * The first marks from [from] on, if they close [f]: as far in as its item is, and what comes next is out of the item. With
     * nothing after them (yet) they may be the next item's own block coming in, so a step never turns into code meanwhile.
     */
    private fun List<String>.closedLater(from: Int, f: Fence, inside: Int): Int? {
        val at = (from until size).firstOrNull { Fence.open(this[it]) != null } ?: return null
        val next = (at + 1 until size).firstOrNull { this[it].isNotBlank() } ?: return null
        return at.takeIf { f.closedBy(this[at]) && indent(this[at]) >= inside && indent(this[next]) < inside }
    }

    private fun parseLines(
        raw: List<String>, quotes: Int = 0, codeAt: ((IntRange) -> Unit)? = null, headingAt: ((Int) -> Unit)? = null, cutAt: ((Int, Int) -> Unit)? = null,
    ): List<MdBlock> {
        val lines = raw.mapTo(ArrayList(raw.size), ::untabbed)
        val out = mutableListOf<MdBlock>()
        var i = 0
        val para = StringBuilder()
        // How far in each list item is that what comes next can belong to, outermost first: also after a block under an item.
        val parents = mutableListOf<Int>()
        val counts = IntArray(4) // the last number at each level, for a list that goes on after such a block
        var unclosed = false // code under a list item ended without its closing marks: they may still come, however far on
        fun flushPara() {
            if (para.isNotBlank()) out += MdBlock.Paragraph(para.toString().trim())
            para.clear()
        }
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            val levels = parents.size
            if (trimmed.isNotEmpty()) while (parents.isNotEmpty() && indent(line) < parents.last() + 2) parents.removeAt(parents.lastIndex)
            val b = bullet.matchEntire(line)
            val o = ordered.matchEntire(line)
            if (trimmed.isNotEmpty() && (b == null && o == null || isRule(line))) for (d in parents.size until counts.size) counts[d] = 0 // something else: the list is over
            // Nothing from above reaches this line: it is at the edge, no list goes on in it, and no paragraph is open or a table ends that one. It is
            // whole (and so is a table's second line), so what is above is over.
            if (cutAt != null && !unclosed && i < lines.lastIndex && trimmed.isNotEmpty() && indent(line) == 0 && b == null && o == null && !isRule(line) &&
                (para.isEmpty() || i + 1 < lines.lastIndex && isTable(lines, i) && Fence.open(line) == null && heading.matchEntire(trimmed) == null)) cutAt(i, out.size + if (para.isNotBlank()) 1 else 0)
            // fenced code
            val f = Fence.open(line)?.takeIf { it.indent <= 3 || parents.isNotEmpty() }
            if (f != null) {
                flushPara()
                val (end, closed) = codeEnd(lines, i, f, parents.lastOrNull()?.plus(2) ?: 0, counts[0])
                out += MdBlock.Code(f.lang, raw.subList(i + 1, end).joinToString("\n") { outdented(it, f.indent) }.trimEnd('\n'))
                if (!closed) unclosed = true
                val next = if (closed) end + 1 else end
                codeAt?.invoke(i until next)
                i = next
                continue
            }
            if (trimmed.isEmpty()) { flushPara(); i++; continue }
            val hm = heading.matchEntire(trimmed)
            if (hm != null) {
                flushPara()
                val text = headingWords(hm.groupValues[2])
                val sev = severity.matchEntire(text)
                out += if (sev != null) MdBlock.Heading(hm.groupValues[1].length, sev.groupValues[2],
                    Severity.valueOf(sev.groupValues[1].lowercase().replaceFirstChar { it.uppercase() }))
                else MdBlock.Heading(hm.groupValues[1].length, text)
                headingAt?.invoke(i)
                i++
                continue
            }
            // Right under text it is a line too, as is the "====" under a title.
            if (isRule(line) || para.isNotEmpty() && trimmed.length >= 3 && trimmed.all { it == '=' }) { flushPara(); out += MdBlock.Rule; i++; continue }
            // table: header row, separator row, body rows
            if (isTable(lines, i)) {
                flushPara()
                val header = cells(trimmed)
                val rows = mutableListOf<List<String>>()
                val marks = cells(lines[i + 1].trim())
                i += 2
                while (i < lines.size) { rows += row(lines[i], header.size) ?: break; i++ }
                out += MdBlock.Table(header, rows, List(header.size) { c -> marks.getOrElse(c) { "" }.let { it.endsWith(":") && !it.startsWith(":") } })
                continue
            }
            if (trimmed.startsWith(">") && quotes < MAX_QUOTES) {
                flushPara()
                val inner = mutableListOf<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    inner += raw[i].trimStart().removePrefix(">").removePrefix(" ")
                    i++
                }
                note.matchEntire(inner[0])?.let { m -> inner[0] = "**${m.groupValues[1].lowercase().replaceFirstChar { it.uppercase() }}**" }
                out += MdBlock.Quote(parseLines(inner, quotes + 1))
                continue
            }
            // Right under text a number can be the text's ("in\n2024. Then"), but not where a list item's own text ends.
            if ((b != null || o != null) && (para.isEmpty() || b != null || o?.groupValues?.get(2) == "1" || parents.size < levels)) {
                flushPara()
                val isOrdered = b == null
                val items = mutableListOf<ListItem>()
                val words = StringBuilder() // the last item's
                fun settle() { if (items.isNotEmpty()) items[items.lastIndex] = items.last().copy(text = words.toString()) }
                while (i < lines.size) {
                    val l = lines[i]
                    val bm = bullet.matchEntire(l)
                    val om = ordered.matchEntire(l)
                    val m = if (isOrdered) (om ?: bm) else (bm ?: om)
                    if (m != null && isRule(l)) break // "* * *" is a line, not an item
                    // At the top level a different list type starts a new list.
                    val otherTop = m != null && m.groupValues[1].length < 2 && (if (isOrdered) om == null else bm == null)
                    if (m != null && !otherTop) {
                        settle()
                        val at = m.groupValues[1].length
                        while (parents.isNotEmpty() && at < parents.last()) parents.removeAt(parents.lastIndex)
                        if (parents.isEmpty() || at >= parents.last() + 2) parents += at
                        val text = m.groupValues[3]
                        val t = task.matchEntire(text)
                        val isNum = m === om
                        val depth = (parents.size - 1).coerceAtMost(3)
                        for (d in depth + 1 until counts.size) counts[d] = 0
                        // Every step written "1.": counted on, also after a block between them.
                        val number = if (isNum) m.groupValues[2].toIntOrNull()?.let { if (it == 1) counts[depth] + 1 else it } else null
                        if (number != null) counts[depth] = number else if (depth == 0) counts[0] = 0
                        items += ListItem("", depth, t?.let { it.groupValues[1] != " " }, isNum, number)
                        words.clear()
                        if (Fence.open(text) != null) { lines[i] = " ".repeat(m.groups[3]!!.range.first) + text; break } // "1. ```bash": the block is under it
                        words.append((t?.groupValues?.get(2) ?: text).trimEnd())
                        i++
                    } else if (l.isNotBlank() && l.startsWith("  ") && items.isNotEmpty()) {
                        if (Fence.open(l) != null || isTable(lines, i) || l.trim().startsWith(">") && !l.trim().startsWith(">=") && quotes < MAX_QUOTES) break // a block of its own
                        // lazy continuation of the previous item; two spaces at a line's end keep the line break
                        words.append(if (lines[i - 1].endsWith("  ")) '\n' else ' ').append(l.trim())
                        i++
                    } else if (l.isBlank() && i + 1 < lines.size && (bullet.matches(lines[i + 1]) || ordered.matches(lines[i + 1])) && !isRule(lines[i + 1])) {
                        i++ // loose list
                    } else break
                }
                settle()
                out += MdBlock.ListBlock(isOrdered, items, items.first().number ?: 1)
                continue
            }
            if (para.isNotEmpty()) para.append('\n')
            para.append(line.trim())
            i++
        }
        flushPara()
        return out
    }

    // By hand rather than by pattern: a repeated group on a very long line can overflow the stack.
    private fun isRule(line: String): Boolean {
        if (line.takeWhile { it == ' ' }.length > 3) return false
        if ("**" in line && line.trim().any { it.isWhitespace() }) return false // "* **" is an item whose bold is still coming in
        val t = line.filterNot { it.isWhitespace() }
        return t.length >= 3 && t[0] in "-*_" && t.all { it == t[0] }
    }

    /** A heading's words without the closing marks, which come after a space ("## C#" keeps its own). */
    internal fun headingWords(s: String): String {
        val t = s.trimEnd()
        val words = t.trimEnd('#')
        return if (words.isEmpty() || words.last().isWhitespace()) words.trimEnd() else t
    }

    /** A line with bars, then one of dashes with as many columns. */
    private fun isTable(lines: List<String>, i: Int): Boolean {
        val under = lines.getOrNull(i + 1)?.trim() ?: return false
        if ('|' !in lines[i] || '|' !in under || under.any { it !in "|:- " }) return false
        val marks = cells(under)
        return marks.all { m -> m.removePrefix(":").removeSuffix(":").let { it.isNotEmpty() && it.all { c -> c == '-' } } } && marks.size == cells(lines[i]).size
    }

    /** The cells of a table's row, as many as it has [columns]. Null: the line isn't one, and the table ends above it. */
    internal fun row(line: String, columns: Int): List<String>? = if ('|' !in line) null else cells(untabbed(line)).let { r -> List(columns) { r.getOrElse(it) { "" } } }

    private val bar = Regex("(?<!\\\\)\\|")
    private fun cells(row: String): List<String> =
        row.trim().removePrefix("|").removeSuffix("|").split(bar).map { it.trim().replace("\\|", "|") }
}

/** Inline spans, resolved by the renderer into an AnnotatedString. */
sealed interface Inline {
    data class Text(val text: String) : Inline
    data class Bold(val children: List<Inline>) : Inline
    data class Italic(val children: List<Inline>) : Inline
    data class Strike(val children: List<Inline>) : Inline
    data class Code(val text: String) : Inline
    /** [auto] = the text was the address itself, so there is no label to show. */
    data class Link(val children: List<Inline>, val address: WebAddress, val auto: Boolean = false) : Inline
    data object Break : Inline
}

object InlineParser {
    /**
     * [pages] are what the turn's steps returned: a bare address matching one becomes a link to it. While a reply
     * is still streaming ([complete] = false) an address touching the end may still be growing, so it stays text.
     */
    fun parse(s: String, pages: Pages = Pages.None, complete: Boolean = true): List<Inline> { onRead?.invoke(s); return parse(s, pages, complete, 0) }

    /** Told each text that is read (tests: a finished paragraph once, not again for every word after it). */
    @Volatile internal var onRead: ((String) -> Unit)? = null

    private fun parse(s: String, pages: Pages, complete: Boolean, depth: Int): List<Inline> {
        if (depth > MAX_DEPTH) return listOf(Inline.Text(s))
        val out = mutableListOf<Inline>()
        val starts = bareStarts(s)
        var noStar = 0
        var noUnderscore = 0
        val codes = HashMap<Int, Int>()
        val buf = StringBuilder()
        fun flush() { if (buf.isNotEmpty()) { out += Inline.Text(buf.toString()); buf.clear() } }
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' && i + 1 < s.length && s[i + 1] in ESCAPABLE -> { buf.append(s[i + 1]); i += 2 }
                c == '\n' -> { flush(); out += Inline.Break; i++ }
                c == '<' && lineBreak.matchAt(s, i) != null -> { flush(); out += Inline.Break; i += lineBreak.matchAt(s, i)!!.value.length }
                c == '&' && ENTITIES.keys.any { s.startsWith(it, i) } -> ENTITIES.entries.first { s.startsWith(it.key, i) }.let { (code, char) -> buf.append(char); i += code.length }
                c == '`' -> {
                    var ticks = 1
                    while (i + ticks < s.length && s[i + ticks] == '`') ticks++
                    val end = near(s, "`".repeat(ticks), i + ticks)
                    if (end > 0) { flush(); out += Inline.Code(s.substring(i + ticks, end).trim()); i = end + ticks }
                    else { buf.append(s, i, i + ticks); i += ticks }
                }
                (c == '*' || c == '_') && s.startsWith("$c$c", i) -> {
                    var end = if (opensPair(s, i, c)) mark(s, "$c$c", i + 2, codes) else -1
                    while (end > 0) {
                        // "**bold *italic***": the closing pair is the last two of the run of markers.
                        while (end + 2 < s.length && s[end + 2] == c) end++
                        // "TALARIA__DB__HOST": within a word they are its own.
                        if (c == '*' || end + 2 >= s.length || !s[end + 2].isLetterOrDigit()) break
                        end = mark(s, "$c$c", end + 2, codes).let { if (it >= i + SPAN) -1 else it }
                    }
                    if (end > i + 2) { flush(); out += Inline.Bold(parse(s.substring(i + 2, end), pages, complete || end + 2 < s.length, depth + 1)); i = end + 2 }
                    else { buf.append("$c$c"); i += 2 }
                }
                c == '~' && s.startsWith("~~", i) -> {
                    val end = mark(s, "~~", i + 2, codes)
                    if (end > i + 2) { flush(); out += Inline.Strike(parse(s.substring(i + 2, end), pages, complete || end + 2 < s.length, depth + 1)); i = end + 2 }
                    else { buf.append("~~"); i += 2 }
                }
                (c == '*' || c == '_') && i >= (if (c == '*') noStar else noUnderscore) && i + 1 < s.length && !s[i + 1].isWhitespace() &&
                    (c == '*' || i == 0 || !s[i - 1].isLetterOrDigit()) -> {
                    val end = closing(s, c, i + 1, minOf(s.length, i + SPAN), codes)
                    if (end > i + 1) { flush(); out += Inline.Italic(parse(s.substring(i + 1, end), pages, complete || end + 1 < s.length, depth + 1)); i = end + 1 }
                    else {
                        // No closing mark in the whole reach: don't look again for the marks just after this one.
                        if (c == '*') noStar = i + SPAN / 2 else noUnderscore = i + SPAN / 2
                        buf.append(c); i++
                    }
                }
                c == '!' && s.startsWith("[", i + 1) && findClose(s, i + 1).let { it > 0 && s.startsWith("(", it + 1) && closeParen(s, it + 1) > 0 } -> i++ // a picture: its link says what it is
                c == '[' -> {
                    val close = findClose(s, i)
                    if (close > 0 && close + 1 < s.length && s[close + 1] == '(') {
                        val urlEnd = closeParen(s, close + 1)
                        if (urlEnd > 0) {
                            val target = s.substring(close + 2, urlEnd).trim().removeSurrounding("<", ">").let { if (it.contains(" \"") || it.contains(" '")) it.substringBefore(' ') else it }
                            val label = parse(s.substring(i + 1, close), pages, true, depth + 1).let(::withoutLinks)
                            val a = WebAddress.parse(unescaped(target))
                            flush()
                            if (a != null) out += Inline.Link(label, pages.find(a)?.address ?: a) else out += label
                            i = urlEnd + 1
                        } else { buf.append(c); i++ }
                    } else { buf.append(c); i++ }
                }
                // <https://…>
                c == '<' && Addresses.full.matchAt(s, i + 1)?.let { s.getOrNull(it.range.last + 1) == '>' && WebAddress.parse(unescaped(it.value)) != null } == true -> {
                    val raw = Addresses.full.matchAt(s, i + 1)!!.value
                    val text = unescaped(raw)
                    val a = WebAddress.parse(text)!!
                    flush(); out += Inline.Link(listOf(Inline.Text(text)), pages.find(a)?.address ?: a, auto = true); i += raw.length + 2
                }
                (c == 'h' || c == 'H') && (i == 0 || !s[i - 1].isLetterOrDigit()) && Addresses.full.matchAt(s, i) != null -> {
                    val raw = Addresses.trimEnd(Addresses.full.matchAt(s, i)!!.value)
                    val text = unescaped(raw)
                    val growing = !complete && mayGrow(s, i + raw.length)
                    val a = if (growing || Addresses.elided(text) || s.startsWith("…", i + raw.length) || s.startsWith("...", i + raw.length)) null else WebAddress.parse(text)
                    if (a != null) { flush(); out += Inline.Link(listOf(Inline.Text(text)), pages.find(a)?.address ?: a, auto = true) } else buf.append(text)
                    i += maxOf(1, raw.length).also { if (raw.isEmpty()) buf.append(c) }
                }
                c.isLetterOrDigit() && bareAt(s, i, starts) != null -> {
                    val raw = bareAt(s, i, starts)!!
                    val own = Addresses.trimEnd(raw)
                    val text = unescaped(own)
                    val growing = !complete && mayGrow(s, i + raw.length)
                    val cut = Addresses.elided(raw) || s.startsWith("…", i + raw.length)
                    val a = if (growing || cut) null else pages.findBare(text)?.address ?: Addresses.clearlyWeb(text)
                    if (a != null) { flush(); out += Inline.Link(listOf(Inline.Text(text)), a, auto = true) } else buf.append(text)
                    i += own.length
                }
                else -> { buf.append(c); i++ }
            }
        }
        flush()
        return out
    }

    /** "my\_page" in an address is my_page, as it is in text. */
    private fun unescaped(address: String): String = if ('\\' !in address) address else buildString {
        var i = 0
        while (i < address.length) { if (address[i] == '\\' && address.getOrNull(i + 1).let { it != null && it in ESCAPABLE }) i++; append(address[i]); i++ }
    }

    /** Whether an address up to [end] can still go on: nothing is after it yet, or only an escaped mark ("my\_"). */
    private fun mayGrow(s: String, end: Int) = end >= s.length || s[end] == '\\' && (end until s.length).all { s[it] in ESCAPABLE }

    private fun findClose(s: String, open: Int): Int {
        var depth = 0
        for (j in open until minOf(s.length, open + SPAN)) {
            when (s[j]) {
                '[' -> depth++
                ']' -> { depth--; if (depth == 0) return j }
            }
        }
        return -1
    }

    /** The bracket closing the one at [open]; addresses may contain balanced pairs, but no spaces outside a title. */
    private fun closeParen(s: String, open: Int): Int {
        var depth = 0
        for (j in open until minOf(s.length, open + 4200)) when (s[j]) {
            '(' -> depth++
            ')' -> { depth--; if (depth == 0) return j }
            '\n' -> return -1
        }
        return -1
    }

    /** Where bare addresses begin. Found once per string, so long texts stay cheap. */
    private fun bareStarts(s: String): Map<Int, String> = if ('/' !in s || '.' !in s) emptyMap() else Addresses.bare.findAll(s).associate { it.range.first to it.value }
    private fun bareAt(s: String, i: Int, starts: Map<Int, String>): String? = starts[i]

    /** A link's label can't hold another link. */
    private fun withoutLinks(nodes: List<Inline>): List<Inline> = nodes.flatMap { n ->
        when (n) {
            is Inline.Link -> n.children
            is Inline.Bold -> listOf(Inline.Bold(withoutLinks(n.children)))
            is Inline.Italic -> listOf(Inline.Italic(withoutLinks(n.children)))
            is Inline.Strike -> listOf(Inline.Strike(withoutLinks(n.children)))
            else -> listOf(n)
        }
    }

    /** How far a closing mark is looked for. Without a limit, thousands of unclosed marks would each read the whole text. */
    private const val SPAN = 4200
    private fun near(s: String, mark: String, from: Int): Int {
        for (j in from..minOf(s.length - mark.length, from + SPAN)) if (s.startsWith(mark, j)) return j
        return -1
    }

    /** As [near], but not inside `code`, whose stars are its own. */
    private fun mark(s: String, mark: String, from: Int, codes: MutableMap<Int, Int>): Int {
        var j = from
        while (j <= minOf(s.length - mark.length, from + SPAN)) { val past = pastCode(s, j, codes); if (past > j) j = past else if (s.startsWith(mark, j)) return j else j++ }
        return -1
    }

    /**
     * Past the code that begins at [j], or past marks there that begin none (without a pair, or escaped); [j] itself if there are
     * none. [codes] keeps what was found: marks without a pair are looked for once, not again for every star before them.
     */
    private fun pastCode(s: String, j: Int, codes: MutableMap<Int, Int>): Int = when {
        s[j] == '\\' && j + 1 < s.length && (s[j + 1] == '`' || s[j + 1] == '\\') -> j + 2
        s[j] != '`' -> j
        else -> codes.getOrPut(j) {
            var ticks = 1
            while (j + ticks < s.length && s[j + ticks] == '`') ticks++
            val end = near(s, "`".repeat(ticks), j + ticks)
            if (end > 0) end + ticks else j + ticks
        }
    }

    /** Whether the two marks at [i] can open bold: not before a space, and `__` not within a word. */
    private fun opensPair(s: String, i: Int, c: Char) = i + 2 < s.length && !s[i + 2].isWhitespace() && (c == '*' || i == 0 || !s[i - 1].isLetterOrDigit())

    /** The single [c] that closes one, before [far]; two of them ("**bold**", or a lone "**") are stepped over. */
    private fun closing(s: String, c: Char, from: Int, far: Int, codes: MutableMap<Int, Int>): Int {
        var pairs = true // until one isn't closed: then none after it is
        var j = from
        while (j < far) {
            val past = pastCode(s, j, codes)
            if (past > j) { j = past; continue }
            if (s[j] != c) { j++; continue }
            if (j + 1 < s.length && s[j + 1] == c) {
                val end = if (pairs && opensPair(s, j, c)) mark(s, "$c$c", j + 2, codes).also { if (it < 0) pairs = false } else -1
                j = if (end > 0) end + 2 else j + 2
                continue
            }
            if (!s[j - 1].isWhitespace() && (c == '*' || j + 1 >= s.length || !s[j + 1].isLetterOrDigit())) return j
            j++
        }
        return -1
    }

    private const val MAX_DEPTH = 24
    private const val ESCAPABLE = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"
    private val lineBreak = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
    /** The few a table cell needs; any other stays as written. */
    private val ENTITIES = mapOf("&amp;" to '&', "&lt;" to '<', "&gt;" to '>', "&quot;" to '"', "&#39;" to '\'', "&nbsp;" to ' ')

    fun plain(nodes: List<Inline>): String = buildString {
        for (n in nodes) when (n) {
            is Inline.Text -> append(n.text)
            is Inline.Code -> append(n.text)
            is Inline.Bold -> append(plain(n.children))
            is Inline.Italic -> append(plain(n.children))
            is Inline.Strike -> append(plain(n.children))
            is Inline.Link -> append(plain(n.children))
            Inline.Break -> append('\n')
        }
    }
}
