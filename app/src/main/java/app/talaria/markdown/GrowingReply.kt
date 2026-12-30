package app.talaria.markdown

/**
 * A reply that comes in word by word, read without going through all of it each time. What is above a line where the text can be cut
 * ([MarkdownParser.parse]) is over: those blocks are kept, and only the rest is read again. The result is always what the whole text read at once gives.
 * A block that didn't change stays the same object, so that what is drawn from it is not drawn again.
 */
internal class GrowingReply {
    private var text = ""
    private var blocks: List<MdBlock> = emptyList()

    /** The blocks that are over, and where in [text] the open rest begins. They hold for any text that is the same up to [sure]. */
    private val done = ArrayList<MdBlock>()
    private var from = 0
    private var sure = 0

    /** The open rest is a table: its rows are kept too. */
    private var table: Rows? = null

    /** The blocks of [now], which most often is the last text with something after it. [complete]: it is all there, so all of it is read. */
    fun read(now: String, complete: Boolean = false): List<MdBlock> {
        if (complete || !now.regionMatches(0, text, 0, sure)) { done.clear(); from = 0; sure = 0; table = null }
        val open = if (complete) MarkdownParser.parse(now) else openRest(now)
        text = now
        blocks = done + open.mapIndexed { i, b -> kept(done.size + i, b) }
        return blocks
    }

    /** [b], or what was in its place if that is the same. */
    private fun kept(at: Int, b: MdBlock): MdBlock = blocks.getOrNull(at)?.takeIf { it == b } ?: b

    private fun openRest(now: String): List<MdBlock> {
        table?.let { t ->
            val block = kept(done.size, t.read(now))
            if (!t.over) return listOf(block) + if (t.next < now.length && t.last == null) MarkdownParser.parse(now.substring(t.next)) else emptyList()
            done += block
            from = t.next
            sure = lineEnd(now, from)
            table = null
        }
        var line = -1
        var above = 0
        val rest = now.substring(from)
        val read = MarkdownParser.parse(rest, cutAt = { l, n -> line = l; above = n })
        if (line < 0) return read
        for (i in 0 until above) done += kept(done.size, read[i])
        repeat(line) { from = lineEnd(now, from) }
        sure = lineEnd(now, from)
        val open = read.subList(above, read.size)
        // Once its second line is whole: until then it may still turn out to be none.
        if (now.indexOf('\n', sure) >= 0) (open.firstOrNull() as? MdBlock.Table)?.let { t -> table = Rows(t, lineEnd(now, sure)).also { it.read(now) } }
        return open
    }

    /** Where the line after the one at [at] begins, or the text's end. */
    private fun lineEnd(s: String, at: Int) = s.indexOf('\n', at).let { if (it < 0) s.length else it + 1 }

    /** The rows of the table [first], from the text's place [next] on. */
    private inner class Rows(private val first: MdBlock.Table, var next: Int) {
        private var whole = 0
        private var rows: List<List<String>> = first.rows

        /** The last row, still coming in. */
        var last: List<String>? = null; private set

        /** A whole line that is no row follows: it ends at [next]. */
        var over = false; private set

        fun read(now: String): MdBlock.Table {
            val all = ArrayList(rows.subList(0, whole))
            last = null
            over = false
            while (next < now.length) {
                val end = now.indexOf('\n', next)
                val row = MarkdownParser.row(now.substring(next, if (end < 0) now.length else end).removeSuffix("\r"), first.header.size)
                MarkdownParser.onLines?.invoke(1)
                if (end < 0) { last = row; row?.let { all += same(all.size, it) }; break }
                if (row == null) { over = true; break }
                all += same(all.size, row)
                next = end + 1
                whole = all.size
            }
            sure = next
            rows = all
            return first.copy(rows = all)
        }

        private fun same(at: Int, row: List<String>) = rows.getOrNull(at)?.takeIf { it == row } ?: row
    }
}
