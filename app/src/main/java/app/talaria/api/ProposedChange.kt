package app.talaria.api

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * The change an approval asks for, as Hermes sends it beside the command for a write to a protected file: `file_diff: {path, diff, partial}`
 * (v1.1.2, `tools/builtin/files/guards.py`). Only Hermes's own [path], [partial] and the first word of its command say what is changed and
 * whether all of it is here. The text of the change is the agent's: nothing in it is ever taken for more than a line.
 *
 * Anything that isn't in exactly that form gives none, and the approval shows its plain command.
 */
class ProposedChange private constructor(val path: String, val diff: String, val partial: Boolean, private val patch: Boolean, val lines: List<Line>) {
    enum class Kind {
        Added, Removed, Same,
        /** A line of a patch that names a file. The agent's words, not Hermes's. */
        Name,
        /** Hermes left the middle out here. */
        Gap
    }
    /** [text]: without its marker. [rule]: something lies between this line and the one above it. */
    class Line(val kind: Kind, val text: String, val rule: Boolean)

    enum class HowMany { One, Several, /** The names can't be told apart for sure. */ Unsure }
    /** [names] for the line on top, and the [folder] they are all in; null: the names are whole paths. */
    data class Files(val howMany: HowMany, val names: String, val folder: String?)

    val files: Files = files(path, patch, if (partial) null else lines.sumOf { couldName(it) })

    /** How many lines are added and removed. Null where that would say too little: cut off, several files, or a file that goes. */
    val counts: Pair<Int, Int>? =
        if (partial || files.howMany != HowMany.One || lines.any { it.kind == Kind.Name && deletes.containsMatchIn(it.text) }) null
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
        /** What Hermes (Python) takes for a space. */
        private const val S = """[\s\p{Z}\u001C-\u001F\u0085]"""
        /** How Hermes reads the line of a patch that says what is done to which file (`v4a.py`): "*** Delete File: /a", "*** Move File: /a -> /b". */
        private val name = Regex("""^\*\*\*$S*(?=(?:Update|Add|Delete|Move)$S+File:)""")
        private val deletes = Regex("""^Delete$S""")

        fun parse(e: JsonElement?, command: String): ProposedChange? {
            val o = e as? JsonObject ?: return null
            fun text(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val path = text("path")?.takeIf { it.isNotBlank() && it.length <= MAX_PATH } ?: return null
            val diff = text("diff")?.takeIf { it.length <= MAX } ?: return null
            val partial = (o["partial"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: return null
            // "patch /a, /b" is a patch as the agent wrote it, of one file or several; "patch (replace) /a" and "write_file /a" are one file.
            val patch = command.startsWith("patch ") && !command.startsWith("patch (")
            return ProposedChange(path, diff, partial, patch, lines(diff, partial, patch) ?: return null)
        }

        private fun lines(diff: String, partial: Boolean, patch: Boolean): List<Line>? {
            val all = diff.split('\n')
            if (!hunk.matches(all[0])) return null
            val gap = if (partial) gap(diff, all) ?: return null else -2
            val out = ArrayList<Line>(all.size)
            var rule = false
            for ((i, l) in all.withIndex()) {
                val kind = when {
                    i == gap -> Kind.Gap
                    i == gap - 1 && l.isEmpty() -> continue // cut just after a line
                    l.startsWith("@") -> {
                        // Where one part of a file ends and the next begins. Its numbers are of no use here, and in a patch they are made up.
                        val whole = i != gap - 1 && i != gap + 1
                        if (if (whole) !hunk.matches(l) else l.any { it !in "@-+, 0123456789$CUT" }) return null
                        rule = out.isNotEmpty()
                        continue
                    }
                    l.startsWith("+") -> Kind.Added
                    l.startsWith("-") -> Kind.Removed
                    l.startsWith(" ") -> if (patch && name.containsMatchIn(l.substring(1))) Kind.Name else Kind.Same
                    else -> return null
                }
                out += when (kind) {
                    Kind.Gap -> Line(kind, "", false)
                    Kind.Name -> Line(kind, l.substring(1).replaceFirst(name, ""), out.isNotEmpty())
                    else -> Line(kind, l.substring(1), rule)
                }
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

        /** How many files a line could name, however it is written: a patch never changes more than it has of these. */
        private fun couldName(l: Line): Int = when {
            l.kind == Kind.Name -> if ("->" in l.text) 2 else 1
            l.kind != Kind.Same || !l.text.trimStart().startsWith("***") || l.text.startsWith("*** End of File") -> 0
            "->" in l.text -> 2
            else -> 1
        }

        /**
         * One file or several, from Hermes's path. It joins them by ", ", which a name can hold too; as each begins with "/", the next one can only
         * begin at ", /". [atMost]: how many the patch can name; null: not known, as its middle is missing.
         */
        private fun files(path: String, patch: Boolean, atMost: Int?): Files {
            if (!patch || ", " !in path || atMost == 1) return Files(HowMany.One, path.substringAfterLast('/').ifEmpty { path }, folder(path))
            val each = if (path.startsWith("/")) path.split(Regex(", (?=/)")) else emptyList()
            if (each.size < 2 || (atMost != null && each.size > atMost)) return Files(HowMany.Unsure, path, null)
            val folders = each.mapTo(HashSet(), ::folder)
            if (folders.size != 1 || each.any { ", " in it }) return Files(HowMany.Several, path, null)
            return Files(HowMany.Several, each.joinToString(", ") { it.substringAfterLast('/') }, folders.single())
        }
        private fun folder(path: String): String? = if ('/' in path) path.substringBeforeLast('/').ifEmpty { "/" } else null
    }
}
