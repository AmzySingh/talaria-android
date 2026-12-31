package app.talaria.api

import app.talaria.api.ProposedChange.Kind
import app.talaria.api.ProposedChange.Line
import java.security.MessageDigest

/**
 * A patch the agent wrote itself ("*** Begin Patch", "*** Update File: …"), read as Hermes v1.1.2 reads it (`tools/builtin/files/v4a.py`).
 *
 * Hermes sends its text beside the command without the two marks that say where it begins and ends, and passes over some lines without a word:
 * what is outside the marks, before the first heading, or after a "Delete File". Drawn in colour such a line would show a change that isn't
 * made. So a patch has lines here only if every one of them is applied, to exactly the files Hermes names; else it is null: the plain command.
 */
internal object PatchText {
    /** What Python takes for a space. */
    private const val S = """[\s\p{Z}\u001C-\u001F\u0085]"""
    private val blank = Regex("$S*")
    private val edges = Regex("^$S+|$S+$")
    private val begin = Regex("""\*\*\*$S*Begin$S+Patch$S*""")
    private val end = Regex("""\*\*\*$S*End$S+Patch$S*""")
    private val single = Regex("""^\*\*\*$S*(Update|Add|Delete)$S+File:$S*([^\n]+)""")
    private val move = Regex("""^\*\*\*$S*Move$S+File:$S*([^\n]+?)$S*->$S*([^\n]+)""")
    private val stars = Regex("""^\*\*\*$S*""")
    /** Hermes's own line over a command it had to cut (`guards.py`). It is of the whole patch, as it will be applied. */
    private val measured = Regex("""full patch: (\d{1,9}) bytes, sha256 ([0-9a-f]{64})""")
    /** Where Hermes hid a secret. Its mask can stand for several lines, a heading among them, so what the patch does isn't known. */
    private val masked = Regex("""(?m)^.{2,}\*\*\*|\[REDACTED""")
    private const val NO_NEWLINE = "\\ No newline at end of file"

    /** [sent]: the command after its first line. [drawn]: the lines Hermes sent for drawing, without the "@@" line it made up. [path]: its files. */
    fun lines(sent: String, drawn: List<String>, path: String): List<Line>? {
        if (drawn.any { it.isEmpty() || it[0] !in "+- " }) return null
        val cut = measured.matchEntire(sent.substringBefore('\n'))
        val text = if (cut == null) sent.takeIf { asDrawn(it) == drawn && !masked.containsMatchIn(it) } else putTogether(drawn, cut.groupValues[1].toInt(), cut.groupValues[2])
        return text?.let { applied(it, path) }
    }

    /** What Hermes makes of a patch for drawing. */
    private fun asDrawn(patch: String) = patch.split('\n').filter { it != "*** Begin Patch" && it != "*** End Patch" }
        .map { if (it.isNotEmpty() && it[0] in "+- ") it else " $it" }

    /**
     * The whole patch again from what is drawn of it, if it is that one to the byte: only then is it known what stood where Hermes left the marks
     * out. A secret that Hermes hides, or a patch written in another way, gives none.
     */
    private fun putTogether(drawn: List<String>, size: Int, sha256: String): String? {
        val own = drawn.map { l -> l.drop(1).takeIf { l[0] == ' ' && (it.startsWith("***") || it.startsWith("@@") || it == NO_NEWLINE) } ?: l }
        for (rows in listOf(own, own.map { if (it == " ") "" else it }).distinct()) for (last in listOf("", "\n")) {
            val patch = "*** Begin Patch\n" + rows.joinToString("\n") + "\n*** End Patch" + last
            val bytes = patch.toByteArray()
            if (bytes.size != size) continue
            if (MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } == sha256) return patch
        }
        return null
    }

    private fun applied(patch: String, path: String): List<Line>? {
        val all = patch.split('\n')
        val to = all.indexOfFirst(end::matches).let { if (it < 0) all.size else it }
        val from = all.subList(0, to).indexOfLast(begin::matches) + 1
        // The mark before [from] and the one at [to] are none of the patch; anything else out there is passed over.
        if (all.indices.any { (it < from - 1 || it > to) && !blank.matches(all[it]) }) return null
        val out = ArrayList<Line>(); val named = ArrayList<String>(); val moved = ArrayList<String>()
        var doing: String? = null // what is being done to the file that is open; none is after a deletion
        for (l in all.subList(from, to)) {
            val one = single.find(l); val two = if (one == null) move.find(l) else null
            if (one != null || two != null) {
                if (one != null) named += one.groupValues[2] else moved += two!!.groupValues.drop(1)
                doing = one?.groupValues?.get(1)?.takeIf { it != "Delete" }
                out += Line(Kind.Name, l.replaceFirst(stars, ""), out.isNotEmpty())
                continue
            }
            out += when {
                // An empty line Hermes passes over, and so it does with one of blanks where nothing is changed.
                blank.matches(l) -> Line(if (l.isEmpty() || doing != "Update") Kind.Hint else Kind.Loose, l.removePrefix(" "), false)
                doing == null -> return null
                l[0] == '+' -> Line(Kind.Added, l.drop(1), false)
                l.startsWith("@@") || l == NO_NEWLINE -> Line(Kind.Hint, l, false)
                // Of a new file only the added lines are written. And a line with stars that is no heading may have been one before Hermes
                // took out what can't be seen.
                doing == "Add" || l.startsWith("***") || l[0] == '\\' -> return null
                l[0] == '-' -> Line(Kind.Removed, l.drop(1), false)
                else -> Line(Kind.Loose, if (l[0] == ' ') l.drop(1) else l, false)
            }
        }
        return out.takeIf { sameFiles(named + moved, path) }
    }

    /** The headings name exactly the files of Hermes's [path], each once and in its order: the moved ones last. */
    private fun sameFiles(names: List<String>, path: String): Boolean {
        val files = path.split(", ")
        return files.size == names.size && files.distinct().size == files.size && names.zip(files).all { (n, file) -> isFile(n.replace(edges, ""), file) }
    }
    private fun isFile(name: String, file: String): Boolean {
        if (!file.startsWith("/") || ", " in name) return false
        val inside = name.removePrefix("./")
        return if (name.startsWith("/")) name == file else inside.isNotEmpty() && file.endsWith("/$inside")
    }
}
