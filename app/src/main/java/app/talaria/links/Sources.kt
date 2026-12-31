package app.talaria.links

import app.talaria.markdown.Inline
import app.talaria.markdown.InlineParser
import app.talaria.markdown.MarkdownParser
import app.talaria.markdown.MdBlock

/** One cited page: what the sources sheet shows and opens. [note] = the reply's own words for it, if it had any; [numbers] = what its text points here with ("[1]"). */
data class Source(val address: WebAddress, val title: String, val note: String? = null, val numbers: List<Int> = emptyList())

/** A finished reply as shown: the text without its trailing sources part, and the pages it cites. */
data class CitedReply(val text: String, val sources: List<Source>, val unlinked: List<String>)

/** [Sources.read], with the last one kept: a reply that just ended is read off the main thread, before the frame that shows it asks. */
class ReadSources {
    private class Last(val answer: String, val pages: Pages, val read: CitedReply)
    @Volatile private var last: Last? = null

    fun read(answer: String, pages: Pages): CitedReply =
        last?.takeIf { it.answer == answer && it.pages == pages }?.read ?: Sources.read(answer, pages).also { last = Last(answer, pages, it) }
}

/**
 * Takes a trailing "Sources: …" paragraph or list out of a finished reply, if every part of it can be read with
 * confidence. Otherwise the text stays exactly as it is. Only pages the reply cites are listed, and no address
 * is ever made up or completed.
 */
object Sources {
    private const val WORD = "(?:sources?|references?|citations?|sources? (?:used|cited)|further reading)"
    private val lead = Regex("^(?:[*_]{1,2})?$WORD(?:[*_]{1,2})?\\s*:(?:[*_]{1,2})?\\s*(.*)$", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val title = Regex("^(?:#{1,6}\\s+)?(?:[*_]{1,2})?$WORD\\s*:?(?:[*_]{1,2})?\\s*:?\\s*#*$", RegexOption.IGNORE_CASE)
    private val item = Regex("^\\s{0,3}(?:(?:[-*+•]|(\\d{1,3})[.)])\\s+|(?=\\[\\d{1,3}]:?\\s))(.*)$")
    private val numbered = Regex("^\\[(\\d{1,3})]:?(?:\\s+|(?=<?https?://))(.*)$", RegexOption.DOT_MATCHES_ALL)
    private val mark = Regex("\\[\\d{1,3}]:?(?:\\s|<?https?://)")
    private val definition = Regex("^\\s{0,3}\\[(\\d{1,3})]:\\s+(<?https?://\\S+)(?:\\s+[\"'(](.*)[\"')])?\\s*$")
    private val rule = Regex("^\\s{0,3}(?:-{3,}|\\*{3,}|_{3,})\\s*$")

    fun read(answer: String, pages: Pages): CitedReply {
        val split = split(answer)
        val entries = split?.let { (text, items) -> read(items.map { if (it.bracketed || "[${it.number}]" in text) it else it.copy(number = null) }, pages) }
        val body = if (entries != null) split.first.trimEnd() else answer
        val inline = inlineCited(body, pages)
        val listed = entries.orEmpty().flatMap { it.sources }
        // As they come in the text; pages with numbers in the order of the list, which is theirs.
        val all = (if (listed.any { it.numbers.isNotEmpty() }) listed + inline else inline + listed).distinctBy { it.address.key }.map { s ->
            val same = listed.filter { it.address.key == s.address.key }
            same.firstOrNull()?.copy(numbers = same.flatMap { it.numbers }.distinct()) ?: s
        }
        return CitedReply(body, all, entries.orEmpty().filter { it.sources.isEmpty() }.map { it.name }.distinctBy { it.lowercase() })
    }

    /** One entry of the sources part. Its number: "[1]" ([bracketed]), or an ordered list's own. */
    private data class Item(val text: String, val number: Int? = null, val bracketed: Boolean = false)

    /** (text before, the entries) when the reply ends in a sources part and has something before it. */
    private fun split(answer: String): Pair<String, List<Item>>? {
        val lines = answer.replace("\r\n", "\n").trimEnd().split('\n')
        val code = BooleanArray(lines.size)
        MarkdownParser.parse(lines.joinToString("\n"), codeAt = { r -> for (i in r) code[i] = true })
        // "[1]: https://…" lines at the end, after a blank line, need no introduction.
        val from = lines.indexOfLast { it.isNotBlank() && !definition.matches(it) } + 1
        val before = lines.take(from).dropLastWhile { it.isBlank() || rule.matches(it) }
        if (from < lines.size && before.isNotEmpty() && lines[from].isBlank() && !code.last() && before.last().trim().let { !title.matches(it) && !lead.matches(it) })
            return before.joinToString("\n") to lines.drop(from).mapNotNull(definition::matchEntire).map { Item("${it.groupValues[2]} ${it.groupValues[3]}", it.groupValues[1].toInt(), true) }
        // The last line that introduces sources, outside code, after a blank line or a heading of its own.
        for (i in lines.indices.reversed()) {
            if (code[i]) return null
            val l = lines[i].trim()
            val isTitle = title.matches(l)
            val rest = if (isTitle) "" else lead.matchEntire(l)?.groupValues?.get(1)
            if (rest == null) continue
            if (i > 0 && lines[i - 1].isNotBlank() && !l.startsWith("#")) return null // in the middle of a paragraph
            val text = lines.subList(0, i).dropLastWhile { it.isBlank() || rule.matches(it) }.joinToString("\n")
            if (text.isBlank()) return null
            val after = lines.subList(i + 1, lines.size)
            val entries = entries(rest, after) ?: return null
            return text to entries
        }
        return null
    }

    private fun entries(first: String, after: List<String>): List<Item>? {
        val out = mutableListOf<Item>()
        val text = StringBuilder(first)
        var number: Int? = null // the ordered list's, of the entry being read
        var inList = false
        var blank = false
        for (l in after) {
            if (l.isBlank()) { blank = true; continue }
            val m = item.matchEntire(l)
            when {
                m != null -> { if (text.isNotBlank()) { if (inList || out.isEmpty()) out += Item(text.toString(), number); text.clear() }; text.append(m.groupValues[2]); number = m.groupValues[1].toIntOrNull(); inList = true }
                blank && (inList || text.isNotBlank()) -> return null // something else follows: not a trailing part
                l.startsWith("#") || l.startsWith(">") || l.startsWith("|") -> return null
                inList -> text.append(' ').append(l.trim())
                else -> { if (text.isNotBlank()) text.append('\n'); text.append(l.trim()) }
            }
            blank = false
        }
        if (text.isNotBlank()) out += Item(text.toString(), number)
        // A paragraph lists its sources with semicolons, one per line, or (only full links) commas.
        val parts = if (inList) out else out.flatMap { p -> p.text.split('\n').flatMap { splitOutsideBrackets(it, ';') } }.map { Item(it) }
        return parts.flatMap { p ->
            // "[1] … [2] …" on one line: each its own. A list's number is only for an entry with no other in it.
            val each = splitAtNumbers(p.text.trim())
            if (numbered.matches(each[0])) each.map { Item(it) } else listOf(if (each.size > 1) Item(p.text) else p)
        }.map { p ->
            val t = p.text.trim().trim(',', ';').trim()
            numbered.matchEntire(t)?.let { Item(it.groupValues[2], it.groupValues[1].toInt(), true) } ?: p.copy(text = t)
        }.filter { it.text.isNotEmpty() }.takeIf { it.isNotEmpty() && it.size <= 60 }
    }

    private fun splitOutsideBrackets(s: String, at: Char): List<String> {
        val out = mutableListOf<String>(); val b = StringBuilder(); var depth = 0
        for (c in s) {
            if (c == '(' || c == '[') depth++ else if (c == ')' || c == ']') depth = maxOf(0, depth - 1)
            if (c == at && depth == 0) { out += b.toString(); b.clear() } else b.append(c)
        }
        return out + b.toString()
    }

    /** [s] cut before each "[2] " in it, but not one in round brackets. */
    private fun splitAtNumbers(s: String): List<String> {
        val out = mutableListOf<String>(); var from = 0; var depth = 0
        for (i in s.indices) when (s[i]) {
            '(' -> depth++
            ')' -> depth = maxOf(0, depth - 1)
            '[' -> if (depth == 0 && i > from && (s[i - 1].isWhitespace() || s[i - 1] in ",;") && mark.matchesAt(s, i)) { out += s.substring(from, i); from = i }
        }
        return out + s.substring(from)
    }

    private data class Entry(val name: String, val sources: List<Source>)

    /** Null unless every entry is understood and at least one has an address. */
    private fun read(entries: List<Item>, pages: Pages): List<Entry>? {
        val read = entries.flatMap { e ->
            val r = readEntry(e.text, pages) ?: return null
            if (e.number == null) r else r.mapIndexed { i, one -> Entry(if (i == 0 && one.sources.isEmpty()) "[${e.number}] ${one.name}" else one.name, one.sources.map { it.copy(numbers = listOf(e.number)) }) }
        }
        return read.takeIf { r -> r.any { it.sources.isNotEmpty() } }
    }

    private fun readEntry(raw: String, pages: Pages): List<Entry>? {
        val found = mutableListOf<Pair<WebAddress, String?>>()
        val left = StringBuilder()
        fun walk(nodes: List<Inline>) {
            for (n in nodes) when (n) {
                is Inline.Link -> found += n.address to InlineParser.plain(n.children).takeIf { !n.auto }
                is Inline.Text -> left.append(n.text)
                is Inline.Bold -> walk(n.children)
                is Inline.Italic -> walk(n.children)
                is Inline.Strike -> walk(n.children)
                is Inline.Code -> left.append(n.text)
                Inline.Break -> left.append(' ')
            }
        }
        walk(InlineParser.parse(raw, pages))
        // Joining words and punctuation between addresses, and a shortened address nobody can open.
        // Never judged by a shortened copy: what doesn't fit here is too much to take out of the reply.
        if (left.length > 400) return null
        val words = WebAddress.plain(left.toString(), Int.MAX_VALUE)
        val unread = (Addresses.full.findAll(words) + Addresses.bare.findAll(words)).map { it.value }.toList()
        if (unread.any { !Addresses.elided(it) }) return null // an address we can't vouch for: leave the whole part alone
        var name = words
        unread.forEach { name = name.replace(it, " ") }
        name = name.replace(Regex("\\b(?:and|via)\\s*$", RegexOption.IGNORE_CASE), "").replace(Regex("[\\s—–\\-:,;|•.…]+$"), "").replace(Regex("^[\\s—–\\-:,;|•.…]+"), "")
            .replace(Regex("\\s+(?:and|&|,)\\s+(?:and|&|,)\\s+"), " and ").replace(Regex("\\s+"), " ").trim()
        // Prose rather than a name: not a plain list of sources.
        if (name.length > MAX_NAME || Regex("[.!?]\\s+\\p{Lu}\\p{L}+ \\p{L}+").containsMatchIn(name)) return null
        if (found.isEmpty()) {
            if (name.isEmpty() || name.length > MAX_UNLINKED) return null
            // "TechPowerUp, Reddit": several names in one go.
            return (if ('(' in name) listOf(name) else name.split(Regex(",\\s+(?:and\\s+)?"))).filter { it.isNotBlank() }.map { Entry(it.trim(), emptyList()) }
        }
        val sources = found.map { (a, label) -> source(a, label, name, pages) }.distinctBy { it.address.key }
        return listOf(Entry(name, sources))
    }

    private fun source(a: WebAddress, label: String?, name: String, pages: Pages): Source {
        fun usable(s: String?) = s?.let { WebAddress.plain(it) }?.takeIf { it.any(Char::isLetter) && !looksLikeAddress(it) }
        val page = pages.find(a)
        val to = page?.address ?: a
        val title = page?.title ?: usable(label) ?: usable(name) ?: to.site
        val words = listOfNotNull(usable(label), usable(name)).distinct().filter { it != title }.joinToString(" · ")
        return Source(to, title, words.ifEmpty { null })
    }

    private fun looksLikeAddress(s: String) = "://" in s || Regex("^[\\w.-]+\\.[a-z]{2,24}(/\\S*)?$", RegexOption.IGNORE_CASE).matches(s)

    /**
     * Links in the text that are citations: to a page the turn's steps returned, or, when the steps aren't known
     * (a model that searches on its provider's side leaves no step in Hermes), a Markdown link whose label only
     * names its public site. Other links ("my router", "the manual") stay links, but aren't called sources.
     */
    private fun inlineCited(text: String, pages: Pages): List<Source> {
        if ("http" !in text && pages.isEmpty) return emptyList()
        val out = mutableListOf<Source>()
        fun walk(nodes: List<Inline>) {
            for (n in nodes) when (n) {
                is Inline.Link -> {
                    val page = pages.find(n.address)
                    if (page != null) out += Source(page.address, page.title ?: page.address.shown)
                    else if (!n.auto && n.address.isPublicSite && n.address.isNamedBy(InlineParser.plain(n.children))) out += Source(n.address, n.address.shown)
                }
                is Inline.Bold -> walk(n.children)
                is Inline.Italic -> walk(n.children)
                is Inline.Strike -> walk(n.children)
                else -> Unit
            }
        }
        fun block(b: MdBlock) {
            when (b) {
                is MdBlock.Paragraph -> walk(InlineParser.parse(b.text, pages))
                is MdBlock.Heading -> walk(InlineParser.parse(b.text, pages))
                is MdBlock.ListBlock -> b.items.forEach { walk(InlineParser.parse(it.text, pages)) }
                is MdBlock.Quote -> b.blocks.forEach(::block)
                is MdBlock.Table -> (listOf(b.header) + b.rows).forEach { r -> r.forEach { walk(InlineParser.parse(it, pages)) } }
                is MdBlock.Code, MdBlock.Rule -> Unit
            }
        }
        MarkdownParser.parse(text).forEach(::block)
        return out
    }

    private const val MAX_NAME = 100
    private const val MAX_UNLINKED = 100
}
