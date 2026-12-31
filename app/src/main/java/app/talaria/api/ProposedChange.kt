package app.talaria.api

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * The change an approval asks for, as Hermes sends it beside the command for a write to a protected file: `file_diff: {path, diff, partial}`
 * (v1.1.2, `tools/builtin/files/guards.py`). Of a write to one file it is Hermes's own comparison of the old file and the new one. Of a patch it is
 * only the agent's text: [PatchText] says when that can be drawn. Which files are changed is taken from Hermes's own [path].
 *
 * Anything that isn't in exactly that form gives none, and the approval shows its plain command.
 */
class ProposedChange private constructor(val path: String, val diff: String, val partial: Boolean, private val patch: Boolean, val lines: List<Line>) {
    enum class Kind {
        Added, Removed,
        /** Hermes compared the files: this line stays as it is. Never of a patch. */
        Same,
        /** A line of a patch without + or −. It says where to change something, and Hermes takes a likely place too: then it is written there. */
        Loose,
        /** The "@@ … @@" of a patch: words to find the place by. */
        Hint,
        /** A line of a patch that names a file. The agent's words, not Hermes's. */
        Name,
        /** Hermes left the middle out here. */
        Gap
    }
    /** [text]: without its marker. [rule]: something lies between this line and the one above it. */
    class Line(val kind: Kind, val text: String, val rule: Boolean)

    /** [names] for the line on top, and the [folder] they are all in; null: the names are whole paths. */
    data class Files(val several: Boolean, val names: String, val folder: String?)
    val files: Files = files(path, patch)

    /** Some lines have neither + nor −, and may be written to the file all the same. */
    val loose: Boolean = lines.any { it.kind == Kind.Loose }

    /** How many lines are added and removed. Null where that would say too little: cut off, a patch, or blank lines that Hermes folded into one. */
    val counts: Pair<Int, Int>? =
        if (partial || patch || lines.any { (it.kind == Kind.Added || it.kind == Kind.Removed) && folded.matches(it.text) }) null
        else lines.count { it.kind == Kind.Added } to lines.count { it.kind == Kind.Removed }

    /** Something in it can't be seen. Worked out once, where the event is read ([app.talaria.run.RunReducer]), not while a frame is drawn. */
    val hidden: Boolean by lazy { app.talaria.chat.Hidden.marked(diff) != diff || app.talaria.chat.Hidden.marked(path) != path }

    override fun equals(other: Any?) = this === other ||
        other is ProposedChange && path == other.path && partial == other.partial && patch == other.patch && diff == other.diff
    override fun hashCode() = 31 * path.hashCode() + diff.hashCode()
    override fun toString() = "ProposedChange(${lines.size} lines)" // never the text: this could end up in a log

    companion object {
        /** Hermes cuts at 40,000 characters, of which one can be two here. */
        private const val MAX = 100_000
        private const val MAX_PATH = 8_000
        private const val CUT = '⋯'
        private val hunk = Regex("""@@ -\d+(,\d+)? \+\d+(,\d+)? @@""")
        /** Three empty lines or more, as Hermes shows them. */
        private val folded = Regex("""⟨\+\d+ blank lines⟩""")
        /** What Hermes writes before the path where it compared the files itself. */
        private val writes = listOf("write_file", "write_file (new file)", "patch (replace)", "patch (replace all occurrences)")

        fun parse(e: JsonElement?, command: String): ProposedChange? {
            val o = e as? JsonObject ?: return null
            fun text(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val path = text("path")?.takeIf { it.isNotBlank() && it.length <= MAX_PATH } ?: return null
            val diff = text("diff")?.takeIf { it.length <= MAX } ?: return null
            val partial = (o["partial"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: return null
            val all = diff.split('\n')
            if (!hunk.matches(all[0])) return null
            // "patch /a, /b": the agent's own patch. Asked first, as a path could begin like the words of a write.
            val patch = command.startsWith("patch $path\n")
            val lines = when {
                patch -> if (partial) null else PatchText.lines(command.removePrefix("patch $path\n"), all.drop(1), path)
                path.startsWith("/") && writes.any { command.startsWith("$it $path\n") } -> compared(diff, all, partial)
                else -> null
            }
            return ProposedChange(path, diff, partial, patch, lines ?: return null)
        }

        /** What Hermes found when it compared the two files. */
        private fun compared(diff: String, all: List<String>, partial: Boolean): List<Line>? {
            val gap = if (partial) gap(diff, all) ?: return null else -2
            val out = ArrayList<Line>(all.size)
            var rule = false
            for ((i, l) in all.withIndex()) {
                val kind = when {
                    i == gap -> Kind.Gap
                    i == gap - 1 && l.isEmpty() -> continue // cut just after a line
                    l.startsWith("@") -> {
                        // Where one part of a file ends and the next begins. Its numbers are of no use here.
                        val whole = i != gap - 1 && i != gap + 1
                        if (if (whole) !hunk.matches(l) else l.any { it !in "@-+, 0123456789$CUT" }) return null
                        rule = out.isNotEmpty()
                        continue
                    }
                    l.startsWith("+") -> Kind.Added
                    l.startsWith("-") -> Kind.Removed
                    l.startsWith(" ") -> Kind.Same
                    else -> return null
                }
                out += if (kind == Kind.Gap) Line(kind, "", false) else Line(kind, l.substring(1), rule)
                rule = false
            }
            return out.takeIf { o -> o.any { it.kind != Kind.Gap } }
        }

        /**
         * Which line is Hermes's own mark: " ⋯", and after it a line that begins with its marker and "⋯". The text of a file can hold the same two
         * lines, but only Hermes's stand in the very middle: it keeps as many characters before them as after.
         */
        private fun gap(diff: String, all: List<String>): Int? {
            var before = 0 // characters before the line
            var best: Int? = null; var least = Int.MAX_VALUE
            val whole = diff.codePointCount(0, diff.length)
            for ((i, l) in all.withIndex()) {
                val next = all.getOrNull(i + 1)
                if (l == " $CUT" && next != null && next.length > 1 && next[0] in "+- @" && next[1] == CUT) {
                    val off = kotlin.math.abs((before - 1) - (whole - before - 5)) // without the line break before " ⋯", and "\n+⋯" after it
                    if (off < least) { least = off; best = i }
                }
                before += l.codePointCount(0, l.length) + 1
            }
            return best
        }

        /** A write is always of one file, whatever its name holds. In a patch the names are certain ([PatchText]), and none has a ", " in it. */
        private fun files(path: String, patch: Boolean): Files {
            val each = if (patch) path.split(", ") else listOf(path)
            val folders = each.mapTo(HashSet()) { it.substringBeforeLast('/').ifEmpty { "/" } }
            if (folders.size > 1) return Files(true, path, null)
            return Files(each.size > 1, each.joinToString(", ") { it.substringAfterLast('/').ifEmpty { it } }, folders.single())
        }
    }
}
