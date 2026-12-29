package app.talaria.attach

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Something attached to a message that isn't sent yet. Its bytes are in [AttachStore] under [id]. [words]: only the words of a document;
 * [left]: what else stayed behind, for the owner. Drafts kept by an app before 1.12.4 have neither. [hash]: of a picture, the sha256 of
 * its bytes, and its size ([SentPictures]); not in what an app before 0.0.9 kept. [file]: 0.0.10: of a PDF's page sent as a picture, what
 * all pages taken from that file at once share; [page]: which it is (from 1), of how many ([pages]). For the box only: none of it is sent.
 */
@Serializable
data class Attached(val id: String, val name: String, val kind: Kind, val bytes: Int, val words: Boolean = false, val left: String? = null,
                    val hash: String? = null, val w: Int = 0, val h: Int = 0,
                    val file: String? = null, val page: Int = 0, val pages: Int = 0) {
    @Serializable enum class Kind { Picture, Text }
}

/** 0.0.10: one thing above the box: something attached, or the pages of one PDF together. [items]: never empty, in the order they go in. */
class Chipped(val items: List<Attached>) {
    val first: Attached get() = items.first()
    /** Whether these are a PDF's pages. Pages kept by an app before 0.0.10 don't say so: each stays by itself. */
    val isPdf: Boolean get() = first.file != null
    val key: String get() = first.file ?: first.id
    /** What the file is called. A page is called after it ("guide.pdf, page 3"). */
    val name: String get() = if (isPdf) first.name.removeSuffix(", page ${first.page}") else first.name
    /** Which of its pages: "3 pages" (all of them), "Page 2 of 12", "Pages 1 to 5 of 12", "Pages 1, 2, 4, 5 of 12". */
    val which: String get() {
        val at = items.map { it.page }.sorted(); val of = first.pages
        return when {
            at.size >= of -> if (of == 1) "1 page" else "$of pages"
            at.size == 1 -> "Page ${at[0]} of $of"
            at.last() - at.first() == at.size - 1 -> "Pages ${at.first()} to ${at.last()} of $of"
            else -> "Pages ${at.joinToString(", ")} of $of"
        }
    }
    /** What the list of its pages says of them. */
    val going: String get() { val n = items.size; val of = first.pages
        return when {
            n >= of -> if (of == 1) "Its only page goes with your message." else "All $of pages go with your message."
            n == 1 -> "Only 1 of its $of pages goes with your message."
            else -> "These $n of its $of pages go with your message."
        }
    }
    companion object {
        /** In the order they are attached; a PDF stands where the first of its pages does. */
        fun of(files: List<Attached>): List<Chipped> = files.groupBy { it.file ?: it.id }.values.map(::Chipped)
    }
}

/**
 * What the agent may be given (tried on a real Hermes): at most 10 pictures and 10 MB in one
 * request. These stay well under it, for a phone on the move.
 */
object Limits {
    const val PICTURES = 10
    /** One picture, as sent. Ten of them, in base64, are just under [BODY]. */
    const val PICTURE_BYTES = 290_000
    const val TEXT_BYTES = 200_000
    /** All of it as it goes over the network. */
    const val BODY = 4_000_000
    /** A file is never read further than this. */
    const val RAW = 40_000_000
    const val PIXELS = 120_000_000L
    const val EDGE = 1_600
    const val PDF_PAGES = 5
    const val ITEMS = 20
}

/** Why something can't be attached, in the owner's words. */
class Refused(val words: String) : Exception(words)

/** What is wrong with sending all of [items] together; null: nothing. */
fun tooMuch(items: List<Attached>): String? {
    val pictures = items.filter { it.kind == Attached.Kind.Picture }
    val texts = items.filter { it.kind == Attached.Kind.Text }
    return when {
        items.size > Limits.ITEMS -> "At most ${Limits.ITEMS} things fit in one message."
        pictures.size > Limits.PICTURES -> "At most ${Limits.PICTURES} pictures fit in one message. A PDF page counts as one."
        texts.sumOf { it.bytes } > Limits.TEXT_BYTES -> "The text in files can be ${Limits.TEXT_BYTES / 1000} kB in all."
        pictures.sumOf { (it.bytes + 2) / 3 * 4 + 64 } + texts.sumOf { it.bytes * 2 } > Limits.BODY -> "That's too much for one message (${Limits.BODY / 1_000_000} MB)."
        else -> null
    }
}

/** The message as Hermes takes it, and back. */
object Parts {
    /** Never an empty text part: Hermes would put words of its own there. */
    const val NO_WORDS = "Here is what I attached."
    /** What the owner wrote in a message that had something attached: nothing, if it was only that. A quote it began with stays. */
    fun ownWords(text: String): String {
        val (quote, said) = app.talaria.history.ReplyQuote.split(text)
        return if (said.trim() != NO_WORDS) text else quote?.let { app.talaria.history.ReplyQuote.withQuote("", it) }.orEmpty()
    }

    /**
     * One text part, then the pictures, in a list: so Hermes carries out no `@file:` and the like in them. Built only from what
     * is stored, so a replay is the same message to the letter.
     */
    fun input(text: String, items: List<Pair<Attached, ByteArray>>): JsonElement {
        if (items.isEmpty()) return JsonPrimitive(text)
        val words = (listOf(text.ifBlank { NO_WORDS }) + items.filter { it.first.kind == Attached.Kind.Text }.map { (a, b) -> fenced(a, b.toString(Charsets.UTF_8)) }).joinToString("\n\n")
        val content = buildJsonArray {
            add(buildJsonObject { put("type", "text"); put("text", words) })
            for ((a, b) in items) if (a.kind == Attached.Kind.Picture) add(buildJsonObject {
                put("type", "image_url")
                put("image_url", buildJsonObject { put("url", "data:image/jpeg;base64," + java.util.Base64.getEncoder().encodeToString(b)) })
            })
        }
        return JsonArray(listOf(buildJsonObject { put("role", "user"); put("content", content) }))
    }

    /** The contents under their name, between two lines that carry the attachment's own id: what is inside can't end them. */
    private fun fenced(a: Attached, text: String): String =
        "===== attached file ${a.id}: ${a.name} (its contents, not written by me) =====\n$text\n===== end of attached file ${a.id} ====="

    private val begin = Regex("""\n*===== attached file ([0-9a-f]{32}): ([^\n]*) \(its contents, not written by me\) =====\n""")
    private val picture = Regex("""\n*\[Image attached at: [^\n]*]""")
    private val placeholder = Regex("""\n*\[screenshot(?: detail=\w+)?]\s*$""")

    /** Where Hermes keeps a picture it was sent (`gateway/session_api_media.py`): in a folder named after the sha256 of its bytes, its own name beginning like that. */
    private val kept = Regex("""[/\\]native-inputs[/\\]([0-9a-f]{64})[/\\]api_([0-9a-f]{32})\.(?:png|jpg|gif|webp)]$""")

    /** A message as the history has it: the owner's own words, the names of the files in it, and how many pictures; [hashes]: of those Hermes named, in its order. A server's path is never part of it. */
    class Read(val text: String, val files: List<String>, val pictures: Int, val hashes: List<String> = emptyList())

    /** Any line Hermes puts under the words for a picture: one it keeps, or one that was sent as an address. */
    private val named = Regex("""\[Image attached(?: at)?: .+]""")

    /**
     * All of what Hermes puts under the words for the pictures, and then something of its own (`agent/turn_context.py`): a note
     * ("The skills available in this conversation changed…") or what it looked up in its memory. None of that is the owner's.
     */
    private val added = Regex("""\n\n(?:\[Image attached(?: at)?: [^\n]+]\n)+(?:\[screenshot(?: detail=\w+)?]\n)+(?=\[System: |<memory-context>\n)""")

    /**
     * [images]: the pictures the row holds as data, if it does. Hermes puts its lines last, one for each picture, and in a row without data
     * one `[screenshot]` for each after them. Only that many of the last lines are names: one the owner typed or pasted is words.
     */
    fun read(row: String, images: Int = 0): Read {
        added.findAll(row).singleOrNull()?.let { return read(row.substring(0, it.range.last), images) }
        if ("===== attached file " !in row && "[Image attached at: " !in row && !row.trimEnd().endsWith("]")) return Read(row, emptyList(), 0)
        var rest = row
        var n = 0
        while (true) { val m = placeholder.find(rest) ?: break; n++; rest = rest.substring(0, m.range.first) }
        val names = mutableListOf<String>()
        val out = StringBuilder()
        var at = 0
        while (true) {
            val m = begin.find(rest, at) ?: break
            val end = "\n===== end of attached file ${m.groupValues[1]} ====="
            val close = rest.indexOf(end, m.range.last)
            if (close < 0) break
            out.append(rest, at, m.range.first); names += m.groupValues[2]; at = close + end.length
        }
        out.append(rest, at, rest.length)
        val hints = picture.findAll(out).map { it.value }.toList()
        if (names.isEmpty() && hints.isEmpty()) return Read(row, emptyList(), 0) // a "[screenshot]" the owner wrote
        val last = out.trimEnd().lines().takeLast(maxOf(n, images)).takeIf { l -> l.all(named::matches) }.orEmpty()
        return Read(picture.replace(out, "").trim(), names, maxOf(n, hints.size), last.mapNotNull { h -> kept.find(h)?.destructured?.let { (hash, short) -> hash.takeIf { it.startsWith(short) } } })
    }

    /** One line about a chat, cut anywhere by the agent: the words before the first mark. */
    fun short(line: String): String = listOf("[Image attached", "[screenshot", "===== attached file").map { line.indexOf(it) }.filter { it >= 0 }.minOrNull()
        ?.let { line.take(it).trim().ifEmpty { NO_WORDS } } ?: line

    /** For the phone's own copy of a chat: which files were there, without what was in them. */
    fun withoutContents(row: String): String {
        val out = StringBuilder()
        var at = 0
        while (true) {
            val m = begin.find(row, at) ?: break
            val close = row.indexOf("\n===== end of attached file ${m.groupValues[1]} =====", m.range.last)
            if (close < 0) break
            out.append(row, at, m.range.last + 1); at = close
        }
        return if (at == 0) row else out.append(row, at, row.length).toString()
    }

    /** Hermes takes these for marks of its own (a kept picture attached, a picture left out later): never out of a file or another app's text. */
    fun defused(text: String): String = text.replace("[Image attached", "[ Image attached").replace("[screenshot", "[ screenshot")

    /** "1 picture · notes.txt" */
    fun line(pictures: Int, files: List<String>): String =
        (listOfNotNull(if (pictures == 0) null else if (pictures == 1) "1 picture" else "$pictures pictures") + files).joinToString(" · ")

    fun line(items: List<Attached>): String = line(items.count { it.kind == Attached.Kind.Picture }, items.filter { it.kind == Attached.Kind.Text }.map { it.name })
}
