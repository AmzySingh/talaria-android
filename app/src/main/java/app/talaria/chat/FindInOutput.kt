package app.talaria.chat

/** Where in a step's output the words are: [start] counts in the shown text, [chunk] is the piece it begins in. */
data class OutputSpot(val start: Int, val chunk: Int)

object FindInOutput {
    /** More than this nobody steps through; the count then says "or more". */
    const val MAX = 999

    fun spots(text: String, starts: IntArray, words: String): List<OutputSpot> {
        val q = words.trim()
        if (q.isEmpty()) return emptyList()
        val out = ArrayList<OutputSpot>()
        var at = text.indexOf(q, ignoreCase = true)
        while (at >= 0 && out.size < MAX) {
            val n = starts.binarySearch(at).let { if (it >= 0) it else -it - 2 }
            out += OutputSpot(at, n.coerceAtLeast(0))
            at = text.indexOf(q, at + q.length, ignoreCase = true)
        }
        return out
    }

    /** Never as if all of it had been searched when only a part is there. */
    fun words(found: Int, at: Int, shortened: Boolean): String {
        val where = if (shortened) " in the part that's shown" else ""
        return when {
            found == 0 -> "No match$where."
            found >= MAX -> "${at + 1} of $MAX or more$where."
            else -> "${at + 1} of $found$where."
        }
    }
}
