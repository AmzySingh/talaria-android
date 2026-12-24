package app.talaria.attach

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** What the parts of something are called when the owner is asked which of them to send. */
enum class Piece(val one: String, val many: String) { Page("page", "pages"), Slide("slide", "slides"), Sheet("sheet", "sheets"), Part("part", "parts") }

/**
 * The words of a document. In parts where it has them ([piece]: slides, sheets, chapters), each under its own mark; [left]: what stays
 * behind besides pictures and charts, in the owner's words.
 */
class Words(val piece: Piece?, val parts: List<String>, val left: List<String>)

/** Not what it says it is, or only a part of it. Told as "damaged". */
internal class Damaged : Exception()

/**
 * How much work one stranger's file may cause. [beat] says that it is still going, and throws once nobody waits for it any more.
 */
internal class Budget(val name: String, private val beat: () -> Unit = {}, millis: Long = 30_000) {
    private val end = System.nanoTime() + millis * 1_000_000
    private var ticks = 0
    private var unpacked = 0L
    private var chars = 0L
    fun tick() { if (++ticks and 0x3FF == 0) look() }
    fun look() { beat(); if (System.nanoTime() > end) throw Refused("“$name” takes too long to read on this phone.") }
    fun unpacked(n: Int) { unpacked += n; if (unpacked > TOTAL) throw tooBig(); look() }
    /** Letters read out of the file, each counted once, as they come: nothing is gathered first and refused after. */
    fun read(n: Int) { chars += n; if (chars > CHARS) throw tooLong() }
    fun tooBig() = Refused("“$name” is too big to be read safely.")
    fun tooLong() = Refused("“$name” has far too much text in it. Save the part you need as a file of its own.")
    companion object {
        /** Unpacked: one part, all that is read of a file, and how many times its packed size a part may be. Pictures in it are never unpacked. */
        const val PART = 30_000_000L; const val TOTAL = 60_000_000L; const val RATIO = 300
        const val PARTS = 10_000
        const val DEPTH = 200
        /** Text kept while reading: far more than can be sent, so that the owner can choose from it. */
        const val CHARS = 4_000_000
    }
}

/**
 * A zip in memory, read by its own list at the end (as Office reads it), one part at a time and only the parts asked for. Nothing is ever
 * written, so a name in it is only a name.
 */
internal class Zip(private val b: ByteArray, private val budget: Budget) {
    private class Entry(val name: String, val flags: Int, val method: Int, val crc: Long, val packed: Long, val at: Long)
    private val entries = LinkedHashMap<String, Entry>()
    /** As written in the file. */
    val names: List<String> get() = entries.values.map { it.name }

    private fun u16(i: Long): Int { if (i < 0 || i > b.size - 2) throw Damaged(); val k = i.toInt(); return (b[k].toInt() and 0xFF) or ((b[k + 1].toInt() and 0xFF) shl 8) }
    private fun u32(i: Long): Long = u16(i).toLong() or (u16(i + 2).toLong() shl 16)
    private fun u64(i: Long): Long = (u32(i) or (u32(i + 4) shl 32)).also { if (it < 0) throw Damaged() }

    init {
        var end = b.size - 22L
        while (end >= 0 && end > b.size - 22L - 65_536 && u32(end) != 0x06054b50L) end--
        if (end < 0 || u32(end) != 0x06054b50L) throw Damaged()
        var count = u16(end + 10).toLong(); var size = u32(end + 12); var at = u32(end + 16)
        if (count == 0xFFFFL || size == 0xFFFFFFFFL || at == 0xFFFFFFFFL) if (end >= 20 && u32(end - 20) == 0x07064b50L) { // a big one's own way of counting
            val z = u64(end - 12); if (u32(z) != 0x06064b50L) throw Damaged()
            count = u64(z + 32); size = u64(z + 40); at = u64(z + 48); end = z
        }
        if (count > Budget.PARTS) throw Refused("“${budget.name}” has too many parts to be read safely.")
        val shift = end - size - at // something was put before the zip
        if (count > 0 && u32(at) != 0x02014b50L) at += shift
        val front = if (at == end - size) shift.coerceAtLeast(0) else 0
        repeat(count.toInt()) {
            budget.tick()
            if (u32(at) != 0x02014b50L) throw Damaged()
            val nameLen = u16(at + 28); val extra = u16(at + 30)
            var packed = u32(at + 20); var offset = u32(at + 42); val full = u32(at + 24)
            if (at + 46 + nameLen + extra > b.size) throw Damaged()
            val name = String(b, (at + 46).toInt(), nameLen, Charsets.UTF_8).replace('\\', '/').trimStart('/')
            if (packed == 0xFFFFFFFFL || offset == 0xFFFFFFFFL) {
                var e = at + 46 + nameLen; val stop = e + extra
                while (e + 4 <= stop) {
                    val len = u16(e + 2)
                    if (u16(e) == 1) { var v = e + 4; if (full == 0xFFFFFFFFL) v += 8; if (packed == 0xFFFFFFFFL) { packed = u64(v); v += 8 }; if (offset == 0xFFFFFFFFL) offset = u64(v) }
                    e += 4 + len
                }
            }
            if (!name.endsWith("/") && entries.put(name.lowercase(), Entry(name, u16(at + 8), u16(at + 10), u32(at + 16), packed, offset + front)) != null) throw Damaged() // two of one name: which is meant?
            at += 46 + nameLen + extra + u16(at + 32)
        }
    }

    operator fun contains(name: String) = name.lowercase() in entries

    /** Null: there is no such part. */
    fun open(name: String): InputStream? {
        val e = entries[name.lowercase()] ?: return null
        if (e.flags and 1 != 0) throw locked(budget.name)
        if (u32(e.at) != 0x04034b50L) throw Damaged()
        val from = e.at + 30 + u16(e.at + 26) + u16(e.at + 28)
        if (e.packed > b.size || from + e.packed > b.size) throw Damaged()
        val raw: InputStream = when (e.method) {
            0 -> b.inputStream(from.toInt(), e.packed.toInt())
            8 -> object : InflaterInputStream(NONE, Inflater(true).apply { setInput(b, from.toInt(), e.packed.toInt()) }, 1) {
                private var over = false
                override fun fill() { if (over) throw java.io.EOFException(); over = true; inf.setInput(ByteArray(1)) } // the one byte more this kind of zip wants at its end
                override fun close() { inf.end() }
            }
            else -> throw Damaged()
        }
        return Counted(raw, e.packed, e.crc)
    }

    /** A small part as a whole. */
    fun bytes(name: String, max: Int = 1_000_000): ByteArray? = open(name)?.use { s -> Reader.capped(s, max, tooBig = { budget.tooBig() }) { budget.look() } }

    /** An XML part, then what is left of it to its end: only there is it known that nothing in it was changed on the way. Null: there is no such part. */
    fun <T> xml(name: String, use: (Xml) -> T): T? = open(name)?.use { s -> use(Xml(s, budget)).also { val rest = ByteArray(8192); while (s.read(rest) >= 0) budget.look() } }

    private inner class Counted(private val s: InputStream, private val packed: Long, private val crc: Long) : InputStream() {
        private var n = 0L; private val sum = CRC32(); private val one = ByteArray(1)
        override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        override fun read(to: ByteArray, off: Int, len: Int): Int {
            val got = s.read(to, off, len)
            if (got < 0) { if (sum.value != crc) throw Damaged(); return -1 }
            n += got; sum.update(to, off, got); budget.unpacked(got)
            if (n > Budget.PART || (n > 1_000_000 && n / Budget.RATIO > packed)) throw budget.tooBig()
            return got
        }
        override fun close() = s.close()
    }
    private companion object { val NONE = ByteArray(0).inputStream() }
}

internal fun locked(name: String) = Refused("“$name” is protected with a password. Save a copy without one and attach that.")

/**
 * A walk through one XML part, from tag to tag. Nothing outside it is ever fetched and nothing in it can grow: one with a DOCTYPE is refused
 * (no office file has one), so no entity but the five of XML exists.
 */
internal class Xml(input: InputStream, private val budget: Budget) {
    private val p: XmlPullParser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }.newPullParser().apply { setInput(input, null) }
    init { while (true) { val e = p.nextToken(); if (e == XmlPullParser.START_TAG) break; if (e == XmlPullParser.DOCDECL || e == XmlPullParser.END_DOCUMENT) throw Damaged() } }

    /** Of the tag it stands on, without its prefix. */
    val name: String get() = p.name
    val prefix: String get() = p.prefix.orEmpty()
    fun attr(local: String): String? { for (i in 0 until p.attributeCount) if (p.getAttributeName(i) == local) return p.getAttributeValue(i); return null }
    /** `r:id` and the like, next to a plain `id`. */
    fun ref(local: String = "id"): String? { for (i in 0 until p.attributeCount) if (p.getAttributeName(i) == local && p.getAttributeNamespace(i).orEmpty().contains("relationships", ignoreCase = true)) return p.getAttributeValue(i); return null }
    fun on(local: String): Boolean = attr(local).let { it == "1" || it == "true" || it == "on" }
    /** `<w:x/>` is on, `<w:x w:val="0"/>` off. */
    fun flag(): Boolean = attr("val").let { it != "0" && it != "false" && it != "off" }

    private fun next(): Int { budget.tick(); return p.next().also { if (p.depth > Budget.DEPTH) throw Damaged() } }

    /** What is in the tag it stands on: [tag] at each one in it, which may walk through that one; what it leaves is passed over. Ends at its end. */
    fun inside(text: (String) -> Unit = {}, tag: () -> Unit) {
        val d = p.depth
        while (true) when (next()) {
            XmlPullParser.END_TAG -> if (p.depth == d) return
            XmlPullParser.TEXT -> text(p.text)
            XmlPullParser.START_TAG -> { val at = p.depth; tag(); while (!(p.eventType == XmlPullParser.END_TAG && p.depth == at)) if (next() == XmlPullParser.END_DOCUMENT) throw Damaged() }
            XmlPullParser.END_DOCUMENT -> throw Damaged()
        }
    }
    /** All tags in it, at any depth. */
    fun all(tag: () -> Unit) { inside { tag(); if (p.eventType == XmlPullParser.START_TAG) all(tag) } }
    fun text(): String { val s = StringBuilder(); fun walk() { inside({ s.append(it) }) { walk() } }; walk(); return s.toString() }
}

/** Reads the words out of documents, on the phone and with what Android has. What a file is, its bytes say. */
object Documents {
    enum class Kind { Docx, Xlsx, Pptx, Odt, Ods, Odp, Epub, Rtf }

    fun kind(b: ByteArray): Kind? {
        if (starts(b, "{\\rtf")) return Kind.Rtf
        if (!starts(b, "PK\u0003\u0004")) return null
        return try { Budget("file", millis = 5_000).let { kind(Zip(b, it), it) } } catch (_: Exception) { null }
    }
    private fun starts(b: ByteArray, s: String) = b.size >= s.length && s.indices.all { b[it].toInt().toChar() == s[it] }

    private fun kind(z: Zip, budget: Budget): Kind? {
        val type = z.takeIf { "mimetype" in it }?.bytes("mimetype", 200)?.toString(Charsets.UTF_8)?.trim().orEmpty()
        return when {
            type == "application/epub+zip" -> Kind.Epub
            "opendocument.text" in type -> Kind.Odt
            "opendocument.spreadsheet" in type -> Kind.Ods
            "opendocument.presentation" in type -> Kind.Odp
            "_rels/.rels" in z -> office(z, budget)?.let { when { it.startsWith("word/", true) -> Kind.Docx; it.startsWith("xl/", true) && it.endsWith(".xml", true) -> Kind.Xlsx; it.startsWith("ppt/", true) -> Kind.Pptx; else -> null } }
            else -> null
        }
    }
    private fun office(z: Zip, budget: Budget): String? = links(z, "", budget).firstOrNull { it.type == "officeDocument" }?.target?.takeIf { it in z }

    /** The words of [f]. Throws [Refused] with what to do about it when it can't. */
    fun read(f: RawFile, beat: () -> Unit = {}): Words {
        val budget = Budget(f.name, beat)
        val words = try {
            val kind = kind(f.bytes) ?: throw Damaged()
            if (kind == Kind.Rtf) Rtf(f.bytes, budget).read() else {
                val z = Zip(f.bytes, budget)
                when (kind) {
                    Kind.Docx -> Docx(z, budget, office(z, budget)!!).read()
                    Kind.Xlsx -> Xlsx(z, budget, office(z, budget)!!).read()
                    Kind.Pptx -> Pptx(z, budget, office(z, budget)!!).read()
                    Kind.Odt, Kind.Ods, Kind.Odp -> OpenDocument(z, budget, kind).read()
                    else -> Epub(z, budget).read()
                }
            }
        } catch (e: Refused) { throw e
        } catch (_: OutOfMemoryError) { throw Refused("“${f.name}” is too big for this phone.")
        } catch (_: StackOverflowError) { throw damaged(f.name)
        } catch (e: Exception) { throw generateSequence<Throwable>(e) { it.cause }.take(6).filterIsInstance<Refused>().firstOrNull() ?: damaged(f.name) }
        if (words.parts.all { it.isBlank() }) throw Refused("“${f.name}” has no words in it.")
        return if (Signs.LEFT !in words.left && words.parts.any(Signs::nameless)) Words(words.piece, words.parts, words.left + Signs.LEFT) else words
    }
    fun damaged(name: String) = Refused("“$name” is damaged, or only a part of it is there.")

    // ---- shared by the kinds ----

    internal class Link(val id: String, val type: String, val target: String)

    /** What the Office part at [path] points at inside the file ("": the file itself). */
    internal fun links(z: Zip, path: String, budget: Budget): List<Link> {
        val dir = path.substringBeforeLast('/', "")
        val rels = (if (dir.isEmpty()) "" else "$dir/") + "_rels/" + path.substringAfterLast('/') + ".rels"
        val out = mutableListOf<Link>()
        z.xml(rels) { x -> x.inside {
            if (x.name == "Relationship" && x.attr("TargetMode") != "External") path(dir, x.attr("Target").orEmpty())?.let { out += Link(x.attr("Id").orEmpty(), x.attr("Type").orEmpty().substringAfterLast('/'), it) }
        } }
        return out
    }

    /** [target] as seen from the folder [dir]; null when it leads out of the file. */
    internal fun path(dir: String, target: String): String? {
        val out = ArrayList<String>()
        for (s in (if (target.startsWith("/")) target else "$dir/$target").split('/')) when (s) { "", "." -> Unit; ".." -> if (out.isEmpty()) return null else out.removeAt(out.lastIndex); else -> out += s }
        return out.joinToString("/").ifEmpty { null }
    }

    /** The words of a drawn diagram (SmartArt): they stand in a part of their own. */
    internal fun diagram(z: Zip, path: String, budget: Budget): List<String> {
        val out = mutableListOf<String>()
        z.xml(path) { x -> x.all { if (x.name == "p") { val t = StringBuilder(); x.all { if (x.name == "t") t.append(x.text()) }; if (t.isNotBlank()) out += t.toString().trim() } } }
        return out
    }

    /** One row of a table. */
    internal fun row(cells: List<String>): String = cells.joinToString(" | ") { oneLine(it) }

    internal fun oneLine(s: String) = if ('\n' !in s) s.trim() else s.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" / ")

    internal const val HIDDEN_SLIDE = "(hidden, left out)"

    internal fun mark(what: String) = "--- $what ---\n"

    /** Someone else's word for something, short and on one line. */
    internal fun label(s: String): String = Reader.cleanName(s.replace('/', ' ')).let { if (it.length > 40) it.take(38).trimEnd { c -> c.isHighSurrogate() } + "…" else it }

    /** "3", "3 and 7", "3, 5 to 9 and 12". */
    fun list(n: List<Int>): String {
        val runs = mutableListOf<IntRange>()
        for (i in n.sorted()) if (runs.isNotEmpty() && runs.last().last == i - 1) runs[runs.lastIndex] = runs.last().first..i else runs += i..i
        val said = runs.flatMap { if (it.last == it.first + 1) listOf("${it.first}", "${it.last}") else listOf(if (it.first == it.last) "${it.first}" else "${it.first} to ${it.last}") }
        return when { said.size == 1 -> said[0]; said.size > 9 -> said.take(8).joinToString(", ") + " and more"; else -> said.dropLast(1).joinToString(", ") + " and " + said.last() }
    }

    /** What is sent: without what can't be seen or doesn't belong in a text, and no marks Hermes would act on. */
    fun clean(raw: String): String {
        val out = StringBuilder(raw.length); var breaks = 2; var spaces = 0
        fun put(c: Char) {
            when {
                c == '\n' -> { spaces = 0; if (++breaks <= 2) out.append('\n') } // at most one empty line
                c == ' ' || c == '\t' || c == ' ' -> { spaces++; out.append(if (c == '\t') '\t' else ' ') }
                c.isISOControl() -> Unit
                else -> { spaces = 0; breaks = 0; out.append(c) }
            }
        }
        var i = 0
        while (i < raw.length) {
            var c = raw[i++]
            if (c == '\r') { if (i < raw.length && raw[i] == '\n') i++; c = '\n' }
            if (c == '\n' || c == ' ' || c == ' ') { out.setLength(out.length - spaces); put('\n') } else put(c)
        }
        return Parts.defused(app.talaria.chat.Hidden.removed(out.toString())).trimEnd()
    }
}
