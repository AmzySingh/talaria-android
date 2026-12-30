package app.talaria.markdown

/** What is known of a table that may still be growing, so that a new row doesn't mean looking at all of them again. */
internal class TableReading {
    private var header: List<String>? = null

    /** The rows looked at for good: all but the last, which may still be coming in. */
    private var seen = 0
    private var last: List<String>? = null
    private var said = BooleanArray(0)
    private var allNumbers = BooleanArray(0)

    /** For each column of [t] what [MdBlock.Table.alignEnd] says. */
    fun ends(t: MdBlock.Table): List<Boolean> {
        if (header !== t.header || seen > 0 && t.rows.getOrNull(seen - 1) !== last) {
            header = t.header
            seen = 0
            said = BooleanArray(t.header.size)
            allNumbers = BooleanArray(t.header.size) { true }
        }
        while (seen < t.rows.size - 1) {
            val row = t.rows[seen++]
            t.header.indices.forEach { c -> numberish(row, c)?.let { said[c] = true; if (!it) allNumbers[c] = false } }
        }
        last = t.rows.getOrNull(seen - 1)
        return t.header.indices.map { c ->
            val end = t.rows.lastOrNull()?.let { numberish(it, c) }
            t.end.getOrElse(c) { false } || c > 0 && (said[c] || end != null) && allNumbers[c] && end != false
        }
    }

    /** A column that has said no stays one that isn't: its cells aren't looked at any more. */
    private fun numberish(row: List<String>, c: Int): Boolean? = if (c == 0 || !allNumbers[c]) null else MdBlock.Table.numberish(row.getOrElse(c) { "" })
}
