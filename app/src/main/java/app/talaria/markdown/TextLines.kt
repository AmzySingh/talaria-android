package app.talaria.markdown

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.text.TextLayoutResult

/**
 * 0.0.9: the pieces of text of one row of the chat, as they are laid out now. At another width they wrap anew: a line that was somewhere is found again
 * by its last letter. Nothing here is state: who asks, asks while the row is measured or placed.
 */
class TextLines {
    internal class Piece { var at: LayoutCoordinates? = null; var text: TextLayoutResult? = null }
    internal val pieces = ArrayList<Piece>()

    /** How far [p] begins under the row's top. Null: not on the screen, or in a window of its own. */
    private fun top(row: LayoutCoordinates, p: Piece): Float? = p.at?.takeIf { it.isAttached && p.text != null && it.findRootCoordinates() === row.findRootCoordinates() }?.let { row.localPositionOf(it, Offset.Zero).y }

    /** Somewhere in the row: [gap] under the line that ends with the letter [last] of [piece], or under the row's top; and what comes [next] begins [span] under it (null: the text's own next line). */
    inner class Place internal constructor(private val piece: Piece?, private val last: Int, private val gap: Float, private val next: Piece?, private val span: Float?) {
        /** How far under the row's top that is now, in a row [high]. What isn't text between two pieces is taken to change evenly. */
        fun now(row: LayoutCoordinates, high: Int): Float? {
            val from = if (piece == null) 0f else {
                val t = piece.text ?: return null
                (top(row, piece) ?: return null) + t.getLineBottom(t.getLineForOffset(last.coerceIn(0, t.layoutInput.text.length)))
            }
            if (span == null || span <= 0f) return from + gap
            val to = if (next == null) high.toFloat() else top(row, next) ?: return from + gap
            return from + if (to > from) gap * (to - from) / span else gap
        }
    }

    /** The place [y] under the top of a row [high], by the last line that ends above it. */
    fun find(row: LayoutCoordinates, y: Float, high: Int): Place {
        var best: Piece? = null; var line = 0; var from = 0f
        val tops = pieces.mapNotNull { p -> top(row, p)?.let { p to it } }
        for ((p, top) in tops) {
            if (top >= y) continue
            val t = p.text!!; var n = t.getLineForVerticalPosition(y - top)
            if (top + t.getLineBottom(n) > y + 0.5f) n--
            if (n >= 0 && top + t.getLineBottom(n) > from) { best = p; line = n; from = top + t.getLineBottom(n) }
        }
        val t = best?.text
        val last = if (t == null) 0 else maxOf(t.getLineEnd(line, visibleEnd = true) - 1, t.getLineStart(line))
        if (t != null && line < t.lineCount - 1) return Place(best, last, y - from, null, null)
        val next = tops.filter { it.first !== best && it.second >= from - 0.5f }.minByOrNull { it.second }
        return Place(best, last, y - from, next?.first, (next?.second ?: high.toFloat()) - from)
    }
}

/** Those of the chat's row being drawn. */
val LocalTextLines = compositionLocalOf<TextLines?> { null }

/** A piece of text of that row, for as long as it is there. */
@Composable
internal fun rememberPiece(): TextLines.Piece? {
    val lines = LocalTextLines.current ?: return null
    val piece = remember(lines) { TextLines.Piece() }
    DisposableEffect(lines, piece) { lines.pieces += piece; onDispose { lines.pieces -= piece } }
    return piece
}
