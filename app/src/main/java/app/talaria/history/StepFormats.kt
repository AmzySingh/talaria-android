package app.talaria.history

import app.talaria.api.HermesJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/** A task's plan as its last `todo_list` row has it (recorded from a real Hermes). */
data class Plan(val items: List<Item>, val done: Int, val of: Int) {
    data class Item(val text: String, val status: String, val nested: Boolean)

    companion object {
        /** Null for anything but a whole, readable plan row: a stored-elsewhere result, an error, no list. */
        fun parse(text: String): Plan? {
            val o = runCatching { HermesJson.parseToJsonElement(text.trim()).jsonObject }.getOrNull() ?: return null
            val todos = o["todos"] as? JsonArray ?: return null
            val items = todos.mapNotNull { it as? JsonObject }.map { t ->
                Item(t.str("content").orEmpty(), t.str("status").orEmpty(), t.str("parent") != null)
            }
            val s = o["summary"] as? JsonObject
            val total = (s?.get("total") as? JsonPrimitive)?.intOrNull ?: items.size
            val cancelled = (s?.get("cancelled") as? JsonPrimitive)?.intOrNull ?: items.count { it.status == "cancelled" }
            val completed = (s?.get("completed") as? JsonPrimitive)?.intOrNull ?: items.count { it.status == "completed" }
            if (items.isEmpty()) return null
            return Plan(items, completed, (total - cancelled).coerceAtLeast(0))
        }

        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    }
}

/** A real diff from a `patch` step, and whether it may be coloured (section 2 and surprises 1-3 of the proof). */
object Diff {
    /** The diff of a successful patch, or null: anything else stays as it is. */
    fun of(tool: String, result: String): String? {
        if (tool != "patch") return null
        val o = runCatching { HermesJson.parseToJsonElement(result.trim()).jsonObject }.getOrNull() ?: return null
        if ((o["success"] as? JsonPrimitive)?.booleanOrNull != true) return null
        return (o["diff"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    enum class Kind { Added, Removed, Context, Header }
    /** An added or removed line's place in the text as it is shown. */
    data class Span(val from: Int, val to: Int, val kind: Kind)

    /**
     * Where [shown] (a step's text as the phone shows it: the diff, then the rest such as lint) has the added and removed
     * lines of a successful patch's diff whose counts all fit. It stops at the first line [shown] doesn't have as the diff
     * has it (a shortened or trimmed end): nothing else is ever coloured. Empty: none.
     */
    fun spans(tool: String, raw: String, shown: String): List<Span> {
        val ls = of(tool, raw)?.let(::lines) ?: return emptyList()
        val out = ArrayList<Span>()
        var pos = 0
        for ((i, line) in ls.withIndex()) {
            // The shown text's end is trimmed (a \r, spaces): so may the diff's last line be.
            val l = if (i == ls.lastIndex) line.copy(text = line.text.trimEnd()) else line
            val end = pos + l.text.length
            if (end > shown.length || !shown.startsWith(l.text, pos) || (end < shown.length && shown[end] != '\n')) break
            if (l.kind == Kind.Added || l.kind == Kind.Removed) out += Span(pos, end, l.kind)
            pos = end + 1
        }
        return out
    }
    data class Line(val text: String, val kind: Kind)

    /**
     * READ-16: one file's [diff] for reading, with the places of its added and removed lines: without the two lines that name the
     * file, and "Line 12" for `@@ -12,4 +12,6 @@`. A diff whose counts don't fit is left as it is (but for the names it begins with).
     */
    fun reading(diff: String): Pair<String, List<Span>> {
        val text = diff.trimEnd('\n')
        val ls = lines(text) ?: return Pair(if (text.startsWith("--- ") && text.substringAfter('\n', "").startsWith("+++ ")) text.substringAfter('\n').substringAfter('\n', "") else text, emptyList())
        val out = StringBuilder(); val spans = ArrayList<Span>()
        for (l in ls) {
            if (l.kind == Kind.Header && (l.text.startsWith("--- ") || l.text.startsWith("+++ "))) continue
            if (out.isNotEmpty()) out.append('\n')
            val from = out.length
            // A deleted file has no line there any more: where it was.
            out.append(if (l.kind == Kind.Header) hunk.find(l.text)?.let { h -> "Line " + h.groupValues[3].let { if (it == "0") h.groupValues[1] else it } } ?: l.text else l.text)
            if (l.kind == Kind.Added || l.kind == Kind.Removed) spans += Span(from, out.length, l.kind)
        }
        return out.toString() to spans
    }

    private val hunk = Regex("""^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@""")

    /**
     * Lines with their kind, or null when the counts don't all fit: then nothing is coloured. A hunk header says how many
     * old and new lines follow; only lines counted that way are taken for added or removed (a removed `-- x` isn't a header).
     */
    fun lines(diff: String): List<Line>? {
        val src = diff.split('\n').let { if (it.lastOrNull() == "") it.dropLast(1) else it }
        val out = ArrayList<Line>(src.size)
        var old = 0; var new = 0; var hunks = 0
        for (l in src) {
            if (old > 0 || new > 0) {
                when {
                    l.startsWith("\\") -> out += Line(l, Kind.Header)
                    l.startsWith(" ") || l.isEmpty() -> { if (old == 0 || new == 0) return null; old--; new--; out += Line(l, Kind.Context) }
                    l.startsWith("-") -> { if (old == 0) return null; old--; out += Line(l, Kind.Removed) }
                    l.startsWith("+") -> { if (new == 0) return null; new--; out += Line(l, Kind.Added) }
                    else -> return null
                }
                continue
            }
            val h = hunk.find(l)
            if (h != null) { old = h.groupValues[2].ifEmpty { "1" }.toIntOrNull() ?: return null; new = h.groupValues[4].ifEmpty { "1" }.toIntOrNull() ?: return null; hunks++; out += Line(l, Kind.Header); continue }
            // Between hunks only headers: anything else (an added file without @@, glued lines) isn't a diff we can vouch for.
            if (l.startsWith("\\") || l.startsWith("--- ") || l.startsWith("+++ ") || l.startsWith("diff ") || l.startsWith("index ") || l.startsWith("# ") || l.isBlank()) { out += Line(l, Kind.Header); continue }
            return null
        }
        return if (hunks > 0 && old == 0 && new == 0) out else null
    }
}
