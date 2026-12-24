package app.talaria.history

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * #185: OpenAI / Codex models sometimes leave their own citation markers in a reply, between Private Use Area characters:
 * `U+E200` opens one, `U+E202` separates its parts, `U+E201` closes it (`U+E200 cite U+E202 turn1view4 U+E201`). The app's font
 * draws those as letters with accents, so they read as gibberish. Only for what the agent wrote: the owner's own words are never cleaned.
 */
object ReplyMarkers {
    private const val FIRST = '\uE200'
    private const val LAST = '\uE206'

    /** A whole marker, or (while streaming) one still being written at the very end. Neither crosses a line. */
    private val MARKER = Regex("\uE200([^\uE201\n]{1,500})\uE201|[\uE200-\uE206]")
    private val MARKER_OR_UNCLOSED = Regex("\uE200([^\uE201\n]{1,500})\uE201|\uE200[^\uE201\n]{0,500}\\z|[\uE200-\uE206]")
    private const val ENTITY = "entity\uE202"
    private const val PUNCTUATION = ",.;:!?"
    private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

    /** [text] without the markers. An entity marker leaves its display name. [streaming]: the reply is still coming, so an unclosed marker at its end is hidden too. */
    fun clean(text: String, streaming: Boolean = false): String {
        if (text.none { it in FIRST..LAST }) return text
        val out = StringBuilder(text.length)
        val cuts = mutableListOf<Int>() // where something was taken out, in [out]
        var from = 0
        for (m in (if (streaming) MARKER_OR_UNCLOSED else MARKER).findAll(text)) {
            out.append(text, from, m.range.first)
            from = m.range.last + 1
            val name = m.groups[1]?.value?.takeIf { it.startsWith(ENTITY) }?.let { entityName(it.substring(ENTITY.length)) }
            if (name != null) out.append(name) else cuts += out.length
        }
        out.append(text, from, text.length)
        // Only where something was taken out: the spaces it leaves. Everything else (lines, indentation, code) stays as it was.
        for (c in cuts.asReversed()) {
            val p = minOf(c, out.length)
            var s = p; while (s > 0 && out[s - 1] == ' ') s--
            var e = p; while (e < out.length && out[e] == ' ') e++
            if (s == p && e == p) continue
            val end = e == out.length || out[e] == '\n' || out[e] in PUNCTUATION // "logs. " at a line's end, "word ."
            val indent = s < p && (s == 0 || out[s - 1] == '\n') // never a line's indentation
            when {
                indent -> if (e > p) out.delete(p, e)
                end -> out.delete(s, e)
                s < p && e > p -> out.replace(s, e, " ") // "word  word"
            }
        }
        return out.toString()
    }

    /** `["type","Display Name",...]`: the display name (itself without markers), or null. */
    private fun entityName(json: String): String? = runCatching { Json.parseToJsonElement(json) }.getOrNull()?.takeIf(::valid)
        .let { (it as? JsonArray)?.getOrNull(1) as? JsonPrimitive }?.takeIf { it.isString }?.content?.let { clean(it) }?.takeIf { it.isNotBlank() }

    /** Valid JSON as the issue asks: the parser also takes words without quotes (`[city,"Paris"]`) as values. */
    private fun valid(e: JsonElement): Boolean = when (e) {
        is JsonArray -> e.all(::valid)
        is JsonObject -> e.values.all(::valid)
        is JsonPrimitive -> e.isString || e.content == "true" || e.content == "false" || e.content == "null" || NUMBER.matches(e.content)
    }

    /**
     * The last place from [from] (exclusive) to [k] (inclusive) where [text] can be cleaned in two parts with the same result as
     * cleaning it whole, or null. There, no marker crosses (every opener before it is closed, ended by a line, or too far back
     * to be one), and both neighbours are ordinary characters, so the spacing rules on either side see the same text.
     */
    internal fun splitBefore(text: CharSequence, from: Int, k: Int): Int? {
        fun plain(c: Char) = c != ' ' && c != '\n' && c !in FIRST..LAST
        var at = minOf(k, text.length - 1)
        while (at > from) {
            if (!plain(text[at - 1]) || !plain(text[at])) { at--; continue }
            val o = (at - 1 downTo maxOf(from, at - 502)).firstOrNull { text[it] == '\uE200' } ?: return at
            if ((o + 1 until at).any { text[it] == '\uE201' || text[it] == '\n' }) return at
            at = o // inside a marker that may still close: only before it
        }
        return null
    }
}

/**
 * #185: a reply as it streams. [raw]: exactly as it came (a marker can be split between pieces). The part before [at] is cleaned
 * once, into [settled]: a long reply isn't cleaned again from its start with every piece, only its last part.
 */
data class StreamedText(val raw: String = "", val at: Int = 0, val settled: String = "") {
    fun add(more: String): StreamedText {
        val all = raw + more
        if (all.length - at <= SETTLE_AFTER) return copy(raw = all)
        // A place near the end where cleaning in two parts is the same as cleaning the whole (ReplyMarkers.splitsAt).
        val k = ReplyMarkers.splitBefore(all, at, all.length - 1) ?: return copy(raw = all)
        return StreamedText(all, k, settled + ReplyMarkers.clean(all.substring(at, k)))
    }

    /** What the owner reads. [streaming]: an unclosed marker at the end is one still being written, so it is hidden. */
    fun shown(streaming: Boolean = true): String = settled + ReplyMarkers.clean(raw.substring(at), streaming)

    private companion object { const val SETTLE_AFTER = 2048 }
}
