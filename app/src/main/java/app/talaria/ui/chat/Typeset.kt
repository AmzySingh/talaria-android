package app.talaria.ui.chat

import app.talaria.run.LogItem
import app.talaria.run.StepStatus

/**
 * 1.11.0 (#117): the work log typeset. Three or more steps in a row of the same tool on files in the same folder fold under
 * that folder; everything else is a line of its own, and nothing moves. Only finished, successful, plain path steps fold:
 * a failure, a step still running, a helper, a note, a thought and the owner's own lines (approvals, answers, steers) stay
 * on their own and end a fold. A label with a space or one cut short ("...") isn't a path for sure, so it doesn't fold.
 */
object Typeset {
    sealed interface Line
    data class One(val item: LogItem) : Line
    /**
     * [id] keeps its open state with the steps' own. It is taken from the first step of the whole run of that tool in that
     * folder (running ones too), so a step before it finishing late, or more steps joining, keep it the same fold.
     */
    data class Fold(val verb: String, val folder: String, val steps: List<LogItem.Tool>, val id: String) : Line

    const val AT_LEAST = 3

    /** Only file steps fold (review r1): a command, a web address or a search pattern can hold a "/" and isn't a file. */
    private val FILE_TOOLS = setOf("read_file", "write_file", "patch", "edit_file")

    fun lines(items: List<LogItem>): List<Line> {
        val out = mutableListOf<Line>()
        var i = 0
        while (i < items.size) {
            val k = runKey(items[i])
            var j = i + 1
            if (k != null) while (j < items.size && runKey(items[j]) == k) j++
            if (k == null) { out += One(items[i]); i = j; continue }
            // In the run [i, j): each stretch of finished, successful steps folds if long enough; a running one stays on its own.
            var a = i; var seg = 0
            while (a < j) {
                if (!done(items[a])) { out += One(items[a]); a++; continue }
                var b = a
                while (b < j && done(items[b])) b++
                if (b - a >= AT_LEAST) {
                    val steps = items.subList(a, b).map { it as LogItem.Tool }
                    out += Fold(steps[0].verb, folder(steps[0].label), steps, "fold:${items[i].id}:${seg++}")
                } else for (x in a until b) out += One(items[x])
                a = b
            }
            i = j
        }
        return out
    }

    fun name(t: LogItem.Tool): String = t.label.substringAfterLast('/')

    /** A file at the root ("/etc"-style "/x") keeps "/" as its folder (review r3). */
    private fun folder(label: String) = label.substringBeforeLast('/').ifEmpty { if (label.startsWith('/')) "/" else "" }

    /** Finished and successful. In history a call with no result row isn't finished, whatever its status says (review r3). */
    private fun done(i: LogItem) = (i as LogItem.Tool).status == StepStatus.Ok && !i.noResult && !i.unsure

    /**
     * The tool and folder of a file step that is done, running or failed. A failure stays in the run (review r2), so a step
     * that was running and then failed doesn't move where the run starts; [done] still keeps it on a line of its own,
     * ending the stretch before it. Anything else (waiting on an approval, another tool, the owner's lines) ends the run.
     */
    private fun runKey(i: LogItem): Pair<String, String>? =
        if (i !is LogItem.Tool || i.status == StepStatus.Waiting || !isPath(i)) null else i.tool to folder(i.label)

    /** A file step whose label is, for sure, the path of a file in a folder. */
    fun isPath(i: LogItem.Tool): Boolean {
        val l = i.label
        return !i.helper && i.tool in FILE_TOOLS && l.none { it.isWhitespace() } && !l.endsWith("...") && "://" !in l && '/' in l && folder(l).isNotEmpty() && name(i).isNotEmpty()
    }
}
