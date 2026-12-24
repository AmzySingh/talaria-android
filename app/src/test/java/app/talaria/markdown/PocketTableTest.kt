package app.talaria.markdown

import app.talaria.markdown.PocketTable.Dir
import org.junit.Assert.assertEquals
import org.junit.Test

/** #117 Pocket tables: sorting and filtering change only the order and which rows show, never a value. */
class PocketTableTest {
    private fun table(vararg rows: String) = MdBlock.Table(listOf("Name", "Value"), rows.map { listOf("r", it) })
    private fun col(t: MdBlock.Table, dir: Dir?) = PocketTable.sorted(t, t.rows.indices.toList(), 1, dir).map { t.rows[it][1] }

    @Test fun numbersWithTheSameUnitSortAsNumbers() {
        val t = table("12%", "97%", "5%", "100%", "9.5%")
        assertEquals(listOf("5%", "9.5%", "12%", "97%", "100%"), col(t, Dir.Up))
        assertEquals(listOf("100%", "97%", "12%", "9.5%", "5%"), col(t, Dir.Down))
        // Decimals, thousands, a sign and prices (a range by where it starts): as numbers, not as letters.
        assertEquals(listOf("-3", "1.25", "1.3", "1,024"), col(table("1.3", "1,024", "1.25", "-3"), Dir.Up))
        assertEquals(listOf("£95", "£110–120", "£249–310"), col(table("£249–310", "£95", "£110–120"), Dir.Up))
    }

    @Test fun versionsAndDatesSortByEveryPartNotJustTheFirst() {
        // Review r1: digits after the first number aren't a unit; such cells sort by their words, digits as numbers.
        assertEquals(listOf("1.2.0", "1.9.0", "1.10.0"), col(table("1.2.0", "1.10.0", "1.9.0"), Dir.Up))
        assertEquals(listOf("2023-12-01", "2024-01-01", "2024-03-01"), col(table("2024-03-01", "2024-01-01", "2023-12-01"), Dir.Up))
        assertEquals(listOf("2024-03-01", "2024-01-01", "2023-12-01"), col(table("2024-01-01", "2023-12-01", "2024-03-01"), Dir.Down))
    }

    @Test fun yearMonthDatesSortByTheMonthToo() {
        // Review r2: "2024-03" isn't the range 2024 to 3 (a range never ends below where it starts): sorted by words.
        assertEquals(listOf("2023-12", "2024-01", "2024-03"), col(table("2024-03", "2024-01", "2023-12"), Dir.Up))
        // Real ranges still sort as numbers, by where they start.
        assertEquals(listOf("£95–99", "£110–120", "£249–310"), col(table("£249–310", "£95–99", "£110–120"), Dir.Up))
        // Two-part versions are read as decimals, on purpose: 1.10 is below 1.9.
        assertEquals(listOf("1.10", "1.9"), col(table("1.9", "1.10"), Dir.Up))
    }

    @Test fun mixedUnitsAreNotGuessedAtButStillSortSensibly() {
        // 800 MB and 1.2 GB: no converting units, so the words decide, digits read as numbers ("web-2" before "web-10").
        assertEquals(listOf("web-1", "web-2", "web-10"), col(table("web-10", "web-1", "web-2"), Dir.Up))
        val t = table("1.2 GB", "800 MB", "3 GB")
        val up = col(t, Dir.Up)
        assertEquals(t.rows.map { it[1] }.toSet(), up.toSet())
        assertEquals(up.reversed(), col(t, Dir.Down))
    }

    @Test fun blanksGoLastEitherWayAndTiesKeepTheirOrder() {
        val t = MdBlock.Table(listOf("Host", "Disk"), listOf(listOf("a", "5"), listOf("b", ""), listOf("c", "5"), listOf("d", "—"), listOf("e", "1")))
        fun hosts(dir: Dir?) = PocketTable.sorted(t, t.rows.indices.toList(), 1, dir).map { t.rows[it][0] }
        assertEquals(listOf("e", "a", "c", "b", "d"), hosts(Dir.Up))
        assertEquals(listOf("a", "c", "e", "b", "d"), hosts(Dir.Down))
        assertEquals(listOf("a", "b", "c", "d", "e"), hosts(null)) // as written
    }

    @Test fun aHeadingTapGoesUpThenDownThenBackToAsWritten() {
        assertEquals(Dir.Up, PocketTable.next(null))
        assertEquals(Dir.Down, PocketTable.next(Dir.Up))
        assertEquals(null, PocketTable.next(Dir.Down))
    }

    @Test fun theFilterFindsAnyCellInAnyCaseWithoutItsMarks() {
        val t = MdBlock.Table(listOf("Host", "Note"), listOf(listOf("web-1", "fine"), listOf("**db-1**", "Swap in use"), listOf("cache", "[see](https://ex.test/a)")))
        assertEquals(listOf(1), PocketTable.matching(t, "DB-1"))
        assertEquals(listOf(1), PocketTable.matching(t, "swap"))
        assertEquals(listOf(2), PocketTable.matching(t, "see"))
        assertEquals(listOf(0, 1, 2), PocketTable.matching(t, "  "))
        assertEquals(emptyList<Int>(), PocketTable.matching(t, "nothing like it"))
        // Within what the filter left, sorting still works.
        assertEquals(listOf(1, 0), PocketTable.sorted(t, PocketTable.matching(t, "-1"), 0, Dir.Up))
    }

    @Test fun aMixedColumnSortsTheSameWhateverOrderItStartsIn() {
        // One rule for the whole column: numbers only when every cell shares a unit. Comparing as numbers where two cells
        // happen to share one and by words elsewhere goes round in a circle (1.25% < 1.3% < 1.10 GB < 1.25%).
        val vals = listOf("1.25%", "1.3%", "1.10 GB")
        val perms = listOf(listOf(0, 1, 2), listOf(0, 2, 1), listOf(1, 0, 2), listOf(1, 2, 0), listOf(2, 0, 1), listOf(2, 1, 0))
        val results = perms.map { p -> col(table(*p.map { vals[it] }.toTypedArray()), Dir.Up) }.toSet()
        assertEquals(1, results.size)
    }

    @Test fun aLongColumnSortsWithoutBreakingTheSortsRules() {
        // A comparison that isn't consistent makes Java's sort throw on long lists: mixed numbers and words in one column.
        val vals = (0 until 400).map { i -> when (i % 5) { 0 -> "${i}%"; 1 -> "n/a"; 2 -> "${i / 3}.${i % 7} GB"; 3 -> ""; else -> "x$i" } }
        val t = table(*vals.toTypedArray())
        assertEquals(vals.sorted(), col(t, Dir.Up).sorted())
    }
}
