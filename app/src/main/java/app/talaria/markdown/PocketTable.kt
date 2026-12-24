package app.talaria.markdown

/**
 * #117 Pocket tables: sorting and filtering a table's rows. Only the order and which rows show change: every value
 * stays exactly as written. Rows are named by their place in the table as written.
 */
object PocketTable {
    enum class Dir { Up, Down }

    /** A heading tapped again: up, then down, then back to the order as written. */
    fun next(dir: Dir?): Dir? = when (dir) { null -> Dir.Up; Dir.Up -> Dir.Down; Dir.Down -> null }

    /** A cell's words as read: the Markdown marks taken off, nothing else changed. */
    fun plain(cell: String): String = InlineParser.plain(InlineParser.parse(cell))

    /** Every cell's [plain] words, row by row: worked out once per table, for the filter and the sort. */
    fun plains(t: MdBlock.Table): List<List<String>> = t.rows.map { r -> r.map(::plain) }

    /** The rows that hold [query] in any cell, in any case; all of them for none. [cells]: the table's [plains]. */
    fun matching(t: MdBlock.Table, query: String, cells: List<List<String>> = plains(t)): List<Int> {
        val q = query.trim()
        if (q.isEmpty()) return t.rows.indices.toList()
        return t.rows.indices.filter { r -> cells[r].any { it.contains(q, ignoreCase = true) } }
    }

    /**
     * [rows] by column [col]; as given for no [dir]. A column of numbers that all share one unit ("12%", "£249–310",
     * "1,024") is sorted as numbers; anything else by its words, digits read as numbers ("web-2" before "web-10").
     * Units are never converted. Empty cells go last either way, and equal cells keep their order.
     */
    fun sorted(t: MdBlock.Table, rows: List<Int>, col: Int, dir: Dir?, plains: List<List<String>>? = null): List<Int> {
        if (dir == null) return rows
        val cells = rows.associateWith { r -> (plains?.get(r)?.getOrNull(col) ?: plain(t.rows[r].getOrElse(col) { "" })).trim() }
        val (blank, filled) = rows.partition { blank(cells.getValue(it)) }
        val nums = filled.map { number(cells.getValue(it)) }
        val byNumber = nums.isNotEmpty() && nums.all { it != null } && nums.map { it!!.second }.distinct().size == 1
        val cmp: Comparator<Int> = if (byNumber) compareBy { number(cells.getValue(it))!!.first } else Comparator { a, b -> natural(cells.getValue(a), cells.getValue(b)) }
        return filled.sortedWith(if (dir == Dir.Up) cmp else cmp.reversed()) + blank
    }

    private fun blank(s: String) = s.isEmpty() || s == "-" || s == "–" || s == "—"

    // A sign, a currency, the number, then perhaps "–310" (a range, by where it starts), then its unit.
    private val NUMBER = Regex("^([<>≈~≤≥]?)\\s*([+\\-−±]?)\\s*(\\p{Sc}?)\\s*(\\d[\\d,]*(?:\\.\\d+)?)(?:\\s*[–—-]\\s*\\p{Sc}?(\\d[\\d,]*(?:\\.\\d+)?))?\\+?\\s*(.*)$")

    /**
     * The number a cell starts with, and what it counts (its currency and unit), or null if it isn't one. A "unit" with
     * digits in it means more numbers follow (a version 1.10.0, a date 2024-03-01): not one number, so sorted by words.
     * Nor is a "range" that ends below where it starts ("2024-03" is a month, not 2024 to 3). Two-part versions (1.9,
     * 1.10) are read as decimals.
     */
    private fun number(s: String): Pair<java.math.BigDecimal, String>? {
        val m = NUMBER.matchEntire(s) ?: return null
        val (_, sign, cur, digits, upTo, unit) = m.destructured
        if (unit.any(Char::isDigit)) return null
        val v = digits.replace(",", "").toBigDecimalOrNull() ?: return null
        if (upTo.isNotEmpty() && (upTo.replace(",", "").toBigDecimalOrNull() ?: return null) < v) return null
        return (if (sign == "-" || sign == "−") v.negate() else v) to (cur + "|" + unit.trim().lowercase())
    }

    /** Words in any case, runs of digits by their value; the same rule both ways, so the sort stays consistent. */
    private fun natural(a: String, b: String): Int {
        val x = runs(a); val y = runs(b)
        for (i in 0 until minOf(x.size, y.size)) {
            val p = x[i]; val q = y[i]
            val dp = p[0].isDigit(); val dq = q[0].isDigit()
            val c = when {
                dp && dq -> p.trimStart('0').let { u -> q.trimStart('0').let { v -> if (u.length != v.length) u.length - v.length else u.compareTo(v) } }
                dp != dq -> if (dp) -1 else 1
                else -> p.lowercase().compareTo(q.lowercase())
            }
            if (c != 0) return c
        }
        return x.size - y.size
    }

    private fun runs(s: String): List<String> = Regex("\\d+|\\D+").findAll(s).map { it.value }.toList()
}
