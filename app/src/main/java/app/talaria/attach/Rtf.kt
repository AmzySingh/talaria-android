package app.talaria.attach

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/** The words of an RTF file. It is a text with commands in groups; what a command it doesn't know says is passed over. */
internal class Rtf(private val b: ByteArray, private val budget: Budget) {
    private enum class To { Words, Nothing, Fonts, Edge, Note }
    private class Group(var to: To, var out: StringBuilder, var skip: Int = 1, var font: Int = -1, var hidden: Boolean = false, var deleted: Boolean = false, var up: Int = 0) {
        fun copy() = Group(to, out, skip, font, hidden, deleted, up)
    }
    private val left = LinkedHashSet<String>()
    private val body = StringBuilder(); private val edges = LinkedHashSet<String>()
    private val fonts = HashMap<Int, Charset>(); private val names = HashMap<Int, StringBuilder>()
    private val raised = Raised()
    private var usual = page(1252)
    private var heading = 0; private var table = false; private var paragraph = 0

    fun read(): Words {
        val stack = ArrayDeque<Group>(); var g = Group(To.Words, body); var i = 0; var star = false; var notes = 0
        var form = 0; var set = 25; var usually = 0 // a box to tick, or a list to choose from: which, what it is set to (25: nothing said), and what else
        val bytes = ByteArrayOutputStream() // letters in an old code page: two can make one sign
        fun put(s: String) {
            if (g.to == To.Nothing || g.to == To.Fonts || s.isEmpty()) return
            if (g.deleted) { if (s.isNotBlank()) left += Docx.DELETED; return }
            if (g.hidden) { if (s.isNotBlank()) left += Docx.HIDDEN; return }
            raised.put(g.out, Signs.shown(names[g.font]?.toString(), s) { left += Signs.LEFT }, g.up > 0, g.up < 0); if (g.out.length > Budget.CHARS) throw budget.tooLong()
        }
        fun flush() { if (bytes.size() > 0) { put(String(bytes.toByteArray(), fonts[g.font] ?: usual)); bytes.reset() } }
        /** The end of a paragraph: only now is it known whether it was a heading. */
        fun end() {
            if (g.to == To.Words && g.out === body) {
                if (heading in 1..9 && body.length > paragraph && body.substring(paragraph).isNotBlank()) body.insert(paragraph, "\n" + "#".repeat(minOf(heading, 6)) + " ")
                body.append('\n'); paragraph = body.length
                if (body.length > Budget.CHARS) throw budget.tooLong()
            } else put("\n")
        }
        while (i < b.size) {
            budget.tick()
            when (val c = b[i].toInt().toChar()) {
                '{' -> { flush(); if (stack.size >= 1_000) throw Damaged(); stack.addLast(g); g = g.copy(); star = false; i++ }
                '}' -> { flush(); i++
                    val was = g; g = stack.removeLastOrNull() ?: throw Damaged()
                    if (was.to == To.Edge && g.to != To.Edge) was.out.toString().trim().let { if (it.isNotEmpty()) edges += it }
                    if (was.to == To.Note && g.to != To.Note) put(" [note ${++notes}: ${was.out.toString().trim()}] ")
                    if (form > 0 && was.to == To.Nothing && g.to != To.Nothing) { if (form == 1) put(if ((if (set == 25) usually else set) != 0) "☒" else "☐") else left += Signs.LEFT; form = 0; set = 25; usually = 0 }
                    if (stack.isEmpty()) { if (COMMANDS.replace(String(b, i, minOf(b.size - i, 200_000), Charsets.ISO_8859_1), "").isNotEmpty()) left += AFTER; break } // the end: a reader shows nothing of what stands after it
                }
                '\r', '\n' -> i++
                '\\' -> {
                    i++; if (i >= b.size) break
                    val n = b[i].toInt().toChar()
                    if (n == '\'') { val v = if (i + 2 < b.size) hex(b[i + 1]) * 16 + hex(b[i + 2]) else -1; if (v < 0) throw Damaged(); if (g.to != To.Nothing) bytes.write(v); i += 3; continue }
                    flush()
                    if (!(n in 'a'..'z' || n in 'A'..'Z')) {
                        i++
                        when (n) { '\\', '{', '}' -> put(n.toString()); '~' -> put(" "); '_' -> put("-"); '*' -> star = true; '\r', '\n' -> end() }
                        continue
                    }
                    val from = i; while (i < b.size && i < from + 32 && (b[i].toInt().toChar().let { it in 'a'..'z' || it in 'A'..'Z' })) i++
                    val word = String(b, from, i - from, Charsets.ISO_8859_1)
                    val minus = i < b.size && b[i] == '-'.code.toByte(); if (minus) i++
                    val digits = i; while (i < b.size && i < digits + 10 && b[i] in '0'.code.toByte()..'9'.code.toByte()) i++
                    val value = if (i > digits) String(b, digits, i - digits, Charsets.ISO_8859_1).toLongOrNull()?.let { if (minus) -it else it }?.coerceIn(-1_000_000_000, 1_000_000_000)?.toInt() else null
                    if (i < b.size && b[i] == ' '.code.toByte()) i++
                    val on = value != 0
                    when (word) {
                        "bin" -> i = (i.toLong() + (value ?: 0).coerceAtLeast(0)).coerceAtMost(b.size.toLong()).toInt()
                        "fonttbl" -> g.to = To.Fonts
                        "header", "headerl", "headerr", "headerf", "footer", "footerl", "footerr", "footerf" -> { g.to = To.Edge; g.out = StringBuilder() }
                        "footnote" -> if (g.to != To.Nothing) { g.to = To.Note; g.out = StringBuilder() }
                        "annotation" -> { g.to = To.Nothing; left += Docx.COMMENTS }
                        in ELSEWHERE -> g.to = To.Nothing
                        "shptxt" -> { g.to = To.Words; g.out = body } // the words in a drawn box, though the box itself is passed over
                        "ansicpg" -> value?.let { usual = page(it) }
                        "mac" -> usual = page(10000)
                        "f" -> g.font = value ?: -1
                        "fcharset" -> if (g.to == To.Fonts) { if (value == 2) fonts[g.font] = Charsets.ISO_8859_1 else CHARSETS[value]?.let { fonts[g.font] = page(it) } }
                        "plain" -> { g.hidden = false; g.deleted = false; g.up = 0 }
                        "super" -> g.up = if (on) 1 else 0
                        "sub" -> g.up = if (on) -1 else 0
                        "nosupersub" -> g.up = 0
                        "up" -> g.up = if ((value ?: 6) >= 4) 1 else 0 // less is only moved a little
                        "dn" -> g.up = if ((value ?: 6) >= 4) -1 else 0
                        "fftype" -> form = value ?: 0
                        "ffres" -> set = value ?: 25
                        "ffdefres" -> usually = value ?: 0
                        "v" -> g.hidden = on
                        "deleted" -> g.deleted = on
                        "uc" -> g.skip = (value ?: 1).coerceIn(0, 20)
                        "u" -> if (value != null) {
                            put((value and 0xFFFF).toChar().toString())
                            // For readers that don't know the sign: something else instead, passed over here.
                            var n2 = g.skip
                            while (n2 > 0 && i < b.size) { val k = b[i].toInt().toChar(); if (k == '{' || k == '}') break
                                if (k == '\\') { if (i + 1 < b.size && b[i + 1] == '\''.code.toByte()) i += 4 else break } else i++
                                if (k != '\r' && k != '\n') n2-- }
                        }
                        "pard" -> { heading = 0; table = false }
                        "intbl" -> table = true
                        "outlinelevel" -> heading = (value ?: 9) + 1
                        "par", "sect", "page" -> if (table && g.out === body) put(" / ") else end()
                        "line" -> put(if (table && g.out === body) " / " else "\n")
                        "cell", "nestcell" -> { while (body.endsWith(" / ")) body.setLength(body.length - 3); put(" | ") }
                        "row", "nestrow" -> { if (g.to == To.Words && body.endsWith(" | ")) body.setLength(body.length - 3); end(); table = false }
                        "tab" -> put("\t")
                        "emdash" -> put("—"); "endash" -> put("–"); "bullet" -> put("•")
                        "lquote" -> put("‘"); "rquote" -> put("’"); "ldblquote" -> put("“"); "rdblquote" -> put("”")
                        "emspace", "enspace", "qmspace" -> put(" ")
                        else -> if (star) g.to = To.Nothing
                    }
                    star = false
                }
                else -> { if (g.to == To.Words || g.to == To.Edge || g.to == To.Note) bytes.write(c.code and 0xFF) else if (g.to == To.Fonts && c != ';') names.getOrPut(g.font) { StringBuilder() }.let { if (it.length < 40) it.append(c) }; i++ }
            }
        }
        if (stack.isNotEmpty()) throw Damaged() // cut off
        if (edges.isNotEmpty()) body.append('\n').append(Documents.mark("At the top or foot of the pages")).append(edges.joinToString("\n"))
        return Words(null, listOf(body.toString()), left.toList())
    }

    private fun hex(c: Byte) = Character.digit(c.toInt().toChar(), 16).let { if (it < 0) -1_000 else it }

    private companion object {
        val COMMANDS = Regex("\\\\[a-zA-Z]+-?[0-9]* ?|\\\\[^a-zA-Z]|[\\{\\}\\s\\x00]") // all that is no letter of the text
        const val AFTER = "There is more after the end of the text: it is left out."
        val ELSEWHERE = setOf("colortbl", "stylesheet", "info", "pict", "object", "objdata", "fldinst", "listtable", "listoverridetable", "rsidtbl", "themedata", "colorschememapping", "latentstyles", "datastore", "xmlnstbl", "nonshppict", "shprslt", "revtbl",
            "atnid", "atnauthor", "atntime", "atnicn", "atnref", "atrfstart", "atrfend", "atndate", "atnparent", "bkmkstart", "bkmkend", "tc", "xe", "private", "generator", "mmathPr", "filetbl", "ftnsep", "ftnsepc", "ftncn", "aftnsep", "aftnsepc", "aftncn", "upr", "falt", "panose", "formfield", "sp", "docvar", "userprops", "wgrffmtfilter", "background")
        val CHARSETS = mapOf(0 to 1252, 77 to 10000, 128 to 932, 129 to 949, 130 to 1361, 134 to 936, 136 to 950, 161 to 1253, 162 to 1254, 163 to 1258, 177 to 1255, 178 to 1256, 186 to 1257, 204 to 1251, 222 to 874, 238 to 1250)
        fun page(n: Int): Charset = listOf("windows-$n", when (n) { 932 -> "Shift_JIS"; 936 -> "GBK"; 949 -> "EUC-KR"; 950 -> "Big5"; 65001 -> "UTF-8"; 10000 -> "x-MacRoman"; else -> "Cp$n" }, "windows-1252", "ISO-8859-1").firstNotNullOf { runCatching { Charset.forName(it) }.getOrNull() }
    }
}
