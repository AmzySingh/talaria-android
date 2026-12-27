package app.talaria.history

import app.talaria.api.HermesJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * #109: one file as a task's `patch` steps recorded it (Hermes v1.0.0 `tools/file_operations_common.py` `PatchResult`, and
 * `tools/patch_parser.py` for V4A). [added]/[removed] are null when the diff can't be counted line by line: nothing is
 * guessed. [lint]: the linter's own words about a problem (agent text, shown as plain text), null when it found none.
 * [movedFrom]: the names it had before.
 */
data class FileChange(val path: String, val kind: Kind, val added: Int?, val removed: Int?, val diff: String, val lint: String?, val movedFrom: List<String> = emptyList()) {
    enum class Kind { Edited, Created, Deleted, Moved }
}

object RecordedChanges {
    /**
     * The files one successful `patch` result changed, each with its own part of the diff. Empty for anything else.
     * Rows are named from the diff's headers (Hermes's `# Moved: a -> b` and `# Deleted: x` lines too) and from
     * `files_created`/`files_deleted`. `files_modified` only matches: Hermes replaces it with the resolved path of every file
     * the patch named, both ends of a move included (file_tools.py `patch_tool`), and on a Docker or SSH backend the headers
     * stay relative while it is absolute. So a path is the same file as another that ends with "/" and it.
     */
    fun of(result: String): List<FileChange> {
        val o = runCatching { HermesJson.parseToJsonElement(result.trim()).jsonObject }.getOrNull() ?: return emptyList()
        if ((o["success"] as? JsonPrimitive)?.booleanOrNull != true) return emptyList()
        fun names(key: String) = (o[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }.orEmpty()
        val p = parse((o["diff"] as? JsonPrimitive)?.contentOrNull.orEmpty())
        val rows = ArrayList<Row>()
        fun find(path: String) = closest(rows, path) { it.path }
        fun row(path: String, kind: FileChange.Kind) = find(path) ?: Row(path, kind).also { rows += it }
        for (s in p.files) {
            val path = s.new ?: s.old ?: continue
            val r = row(path, if (s.new == null) FileChange.Kind.Deleted else if (s.old == null) FileChange.Kind.Created else FileChange.Kind.Edited)
            r.add(s)
        }
        val moves = (p.moves + names("files_modified").filter { " -> " in it }.map { it.substringBefore(" -> ").trim() to it.substringAfter(" -> ").trim() }).distinct()
        for ((from, to) in moves) {
            // Into the new name, once: a moved and edited file is one row.
            val there = find(to)
            val was = find(from)?.takeIf { it !== there }
            // Only named, without Hermes's line in the diff: whether it was also edited isn't known.
            val r = there ?: Row(to, FileChange.Kind.Moved).also { if ((from to to) !in p.moves) it.counted = false; rows += it }
            if (was != null) { rows.remove(was); r.take(was) }
            r.kind = FileChange.Kind.Moved
            r.movedFrom += from
            if (p.moves.contains(from to to) && "# Moved: $from -> $to" !in r.text) r.text.insert(0, "# Moved: $from -> $to\n")
        }
        val sources = moves.map { it.first }
        // Named, but nowhere in the diff (an older Hermes, a diff it couldn't make): listed, not counted.
        fun named(x: String, kind: FileChange.Kind) = find(x) ?: Row(x, kind).also { it.counted = false; rows += it }
        for (x in names("files_created")) if (sources.none { same(it, x) }) named(x, FileChange.Kind.Created).kind = FileChange.Kind.Created
        for (x in names("files_deleted")) if (sources.none { same(it, x) }) named(x, FileChange.Kind.Deleted).kind = FileChange.Kind.Deleted
        for (x in names("files_modified")) if (" -> " !in x && sources.none { same(it, x) }) named(x, FileChange.Kind.Edited)
        lint(o["lint"], rows)
        return rows.map { it.change() }
    }

    /** A task's changes, one per file in the order first changed, under its last name: counts and diffs added up, its last state and lint kept. */
    fun merge(all: List<FileChange>): List<FileChange> {
        // Decided over all the names first, so the order they came in changes nothing: an absolute name goes with the longest
        // relative one it ends with; a second absolute name that fits the same one is another file.
        val names = all.flatMap { it.movedFrom + it.path }.map { it.removePrefix("./") }.distinct(); val relative = names.filterNot { it.startsWith("/") }
        val taken = HashSet<String>()
        val file = names.associateWith { n -> if (n.startsWith("/")) closest(relative, n) { it }?.takeIf(taken::add) ?: n else n }
        // In order: a move takes the file's earlier steps along, and what gets its old name after that is another file.
        val rows = ArrayList<ArrayList<FileChange>>(); val now = HashMap<String, Int>()
        for (c in all) {
            val at = (c.movedFrom + c.path).mapNotNull { now.remove(file.getValue(it.removePrefix("./"))) }.distinct().sorted()
            val i = at.firstOrNull() ?: rows.size.also { rows.add(ArrayList()) }
            at.drop(1).forEach { rows[i].addAll(rows[it]); rows[it].clear() }
            rows[i].add(c); now[file.getValue(c.path.removePrefix("./"))] = i
        }
        return rows.filter { it.isNotEmpty() }.map { cs ->
            val kind = when {
                cs.last().kind == FileChange.Kind.Deleted -> FileChange.Kind.Deleted
                cs.first().kind == FileChange.Kind.Created -> FileChange.Kind.Created
                cs.any { it.kind == FileChange.Kind.Moved } -> FileChange.Kind.Moved
                else -> FileChange.Kind.Edited
            }
            // A step that only moved it says nothing about a problem found before.
            val lint = cs.fold(null as String?) { had, c -> c.lint ?: had.takeIf { c.kind == FileChange.Kind.Moved && c.added == 0 && c.removed == 0 } }
            fun sum(f: (FileChange) -> Int?) = cs.map(f).takeIf { n -> n.all { it != null } }?.sumOf { it!! }
            FileChange(cs.last().path, kind, sum { it.added }, sum { it.removed }, cs.joinToString("\n") { it.diff }.trim('\n'), lint, cs.flatMap { it.movedFrom }.distinct())
        }
    }

    /**
     * One file named two ways: the same path, or an absolute one that ends with "/" and the relative one (on a Docker or SSH
     * backend the diff's names are relative to the task's folder). Two relative or two absolute names are only the same when
     * equal: `README.md` and `docs/README.md` are two files.
     */
    fun same(a: String, b: String): Boolean {
        val x = a.removePrefix("./"); val y = b.removePrefix("./")
        if (x == y) return true
        return x.startsWith("/") != y.startsWith("/") && (if (x.startsWith("/")) x.endsWith("/$y") else y.endsWith("/$x"))
    }

    /** The one [path] names: the same name first, else the longest relative name it ends with. */
    private fun <T> closest(all: List<T>, path: String, name: (T) -> String): T? =
        all.filter { same(name(it), path) }.maxByOrNull { if (name(it).removePrefix("./") == path.removePrefix("./")) Int.MAX_VALUE else minOf(name(it).length, path.length) }

    private class Row(var path: String, var kind: FileChange.Kind) {
        val text = StringBuilder(); var added = 0; var removed = 0; var counted = true; var lint: String? = null
        val movedFrom = ArrayList<String>()
        fun add(s: Seg) { if (text.isNotEmpty()) text.append('\n'); text.append(s.text); added += s.added; removed += s.removed; counted = counted && s.counted }
        fun take(r: Row) { if (r.text.isNotEmpty()) text.insert(0, r.text.toString() + "\n"); added += r.added; removed += r.removed; counted = counted && r.counted; lint = lint ?: r.lint; movedFrom += r.movedFrom + r.path }
        fun change() = FileChange(path, kind, added.takeIf { counted }, removed.takeIf { counted }, capped(text.toString().trimEnd('\n')).let { if (it.isEmpty()) it else it + "\n" }, lint, movedFrom.distinct())
    }

    /** The longest line kept, in characters: a minified file's one line can be megabytes, and a phone lays out every character of a line. */
    const val MAX_LINE = 2_000
    private fun capped(diff: String) = if (diff.length <= MAX_LINE || diff.split('\n').none { it.length > MAX_LINE }) diff
        else diff.split('\n').joinToString("\n") { if (it.length > MAX_LINE) StepOutput.clip(it, MAX_LINE) + " …" else it }

    private class Seg(val old: String?, val new: String?) { val text = StringBuilder(); var added = 0; var removed = 0; var counted = true }
    private class Parsed(val files: List<Seg>, val moves: List<Pair<String, String>>)
    private val hunk = Regex("""^@@ -\d+(?:,(\d+))? \+\d+(?:,(\d+))? @@""")

    /**
     * Each file's part of a diff. A hunk header says how many old and new lines follow: only lines counted that way belong to
     * it, so a removed `--- x` or an added `+++ y` inside one doesn't start another file. An added file from V4A has no hunk
     * header (`--- /dev/null`, `+++ b/x`, then only `+` lines). Counts that don't fit (a glued last line) leave it uncounted.
     */
    private fun parse(diff: String): Parsed {
        val files = ArrayList<Seg>(); val moves = ArrayList<Pair<String, String>>()
        val lines = diff.split('\n').let { if (it.lastOrNull() == "") it.dropLast(1) else it }
        var cur: Seg? = null; var old = 0; var new = 0; var headless = false
        fun path(h: String, side: String) = h.substringBefore('\t').trim().takeUnless { it == "/dev/null" }?.removePrefix(side)?.takeIf { it.isNotBlank() }
        var i = 0
        while (i < lines.size) {
            val l = lines[i]; val s = cur
            if (s != null && (old > 0 || new > 0)) {
                when {
                    l.startsWith("\\") -> Unit
                    l.startsWith("-") -> { old--; s.removed++ }
                    l.startsWith("+") -> { new--; s.added++ }
                    else -> { old--; new-- } // context (a blank line is an empty one)
                }
                if (old < 0 || new < 0) { s.counted = false; old = 0; new = 0 }
                s.text.append(l).append('\n'); i++; continue
            }
            if (s != null && headless && l.startsWith("+")) { s.added++; s.text.append(l).append('\n'); i++; continue }
            headless = false
            val h = hunk.find(l)
            when {
                l.startsWith("--- ") && lines.getOrNull(i + 1)?.startsWith("+++ ") == true -> {
                    val seg = Seg(path(l.removePrefix("--- "), "a/"), path(lines[i + 1].removePrefix("+++ "), "b/"))
                    seg.text.append(l).append('\n').append(lines[i + 1]).append('\n')
                    cur = seg.takeIf { it.old != null || it.new != null }?.also { files += it }
                    headless = seg.old == null; i += 2; continue
                }
                h != null && s != null -> {
                    val o = h.groupValues[1].ifEmpty { "1" }.toIntOrNull(); val n = h.groupValues[2].ifEmpty { "1" }.toIntOrNull()
                    if (o == null || n == null) { s.counted = false; old = 0; new = 0 } else { old = o; new = n } // too big to be true
                    s.text.append(l).append('\n')
                }
                l.startsWith("# Moved: ") && " -> " in l -> { val m = l.removePrefix("# Moved: "); moves += m.substringBefore(" -> ").trim() to m.substringAfter(" -> ").trim(); cur = null }
                // A deleted file too big to read back has this line instead of its diff.
                l.startsWith("# Deleted: ") -> { l.removePrefix("# Deleted: ").trim().takeIf { it.isNotEmpty() }?.let { files += Seg(it, null).also { d -> d.counted = false; d.text.append(l).append('\n') } }; cur = null }
                // "\ No newline at end of file" after a hunk's last line: still that file's (as Diff.lines reads it).
                l.startsWith("\\") && s != null -> s.text.append(l).append('\n')
                l.isBlank() -> Unit // between files
                else -> if (s != null) { s.counted = false; s.text.append(l).append('\n') }
            }
            i++
        }
        if (old > 0 || new > 0) cur?.counted = false
        return Parsed(files, moves.filter { (a, b) -> a.isNotEmpty() && b.isNotEmpty() })
    }

    /** Hermes's `lint`: one result (`{status, output}`) for a single file, or one per path (V4A, by the path the patch named). Only a found problem is kept. */
    private fun lint(e: kotlinx.serialization.json.JsonElement?, rows: List<Row>) {
        val o = e as? JsonObject ?: return
        fun problem(one: JsonObject?): String? {
            if ((one?.get("status") as? JsonPrimitive)?.contentOrNull != "error") return null
            return (one["output"] as? JsonPrimitive)?.contentOrNull?.trim()?.ifBlank { null } ?: "The linter found a problem."
        }
        if (o["status"] is JsonPrimitive) { rows.singleOrNull()?.lint = problem(o); return }
        for ((path, v) in o) {
            val r = closest(rows, path) { it.path } ?: rows.firstOrNull { r -> r.movedFrom.any { same(it, path) } } ?: continue
            problem(v as? JsonObject)?.let { r.lint = it }
        }
    }
}
