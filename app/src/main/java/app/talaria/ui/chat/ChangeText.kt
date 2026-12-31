package app.talaria.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.api.ProposedChange.Kind
import app.talaria.api.ProposedChange.Line
import app.talaria.ui.theme.Mono
import app.talaria.ui.theme.Palette

// The lines of a file change, laid out in pieces. A change can have 40,000 characters: laid out in one go that is felt when the card comes, so
// only its start is, and the rest beside the frame ([ChangeLayout]). Until that is done nobody knows where its end is, and nothing says so.

/** Some lines of a change, laid out together and one stop for a screen reader. Where something lies between two lines a new one begins. */
internal class ChangePiece(val lines: List<Line>) {
    private val shown by lazy { lines.map { if (it.kind == Kind.Gap) GAP else asInACommand(it.text) } }
    /** Each line with what is done to it, which otherwise only its sign and its colour say. */
    val spoken: String by lazy { lines.indices.joinToString("\n") { i -> listOfNotNull(said(lines[i].kind), shown[i].ifBlank { null }).joinToString(", ") } }

    fun styled(p: Palette): AnnotatedString = buildAnnotatedString {
        for ((i, l) in lines.withIndex()) {
            if (i > 0) append('\n')
            val from = length
            append(if (l.kind == Kind.Gap) AnnotatedString(GAP) else withMarks(shown[i], l.text))
            if (l.kind == Kind.Same || l.kind == Kind.Hint) addStyle(SpanStyle(color = p.text3), from, length)
            if (l.kind == Kind.Gap) addStyle(SpanStyle(color = p.amber), from, length)
            if (l.kind == Kind.Name) addStyle(SpanStyle(fontWeight = FontWeight.Bold), from, length)
        }
    }

    companion object {
        const val GAP = "⋯ the middle isn't shown ⋯"
        private fun said(k: Kind) = when (k) { Kind.Added -> "Added"; Kind.Removed -> "Removed"; Kind.Same -> "Unchanged"; else -> null }

        /** So few that a screen reader gets past them, and none so long that it is one endless stop. The last few lines are their own: a stop there shows the end. */
        fun of(lines: List<Line>): List<ChangePiece> {
            val most = maxOf(LINES, lines.size / 20); val chars = maxOf(CHARS, lines.sumOf { it.text.length } / 20)
            val out = ArrayList<ChangePiece>(); var part = ArrayList<Line>(); var n = 0
            fun close() { if (part.isNotEmpty()) out += ChangePiece(part); part = ArrayList(); n = 0 }
            for ((i, l) in lines.withIndex()) {
                val gap = l.kind == Kind.Gap || lines.getOrNull(i - 1)?.kind == Kind.Gap
                if (gap || (l.rule && out.size < RULED) || part.size >= most || n >= chars || (i == lines.size - LAST && lines.size > most)) close()
                part += l; n += l.text.length
            }
            close()
            return out
        }
        private const val LINES = 24
        private const val CHARS = 1_200
        private const val LAST = 6
        private const val RULED = 60 // a patch can name a thousand files: from here on only a thin line parts them
    }
}

/** One piece as laid out. [top]: where it begins in the whole; [room]: over its text, where something lies between it and the one above. */
internal class LaidPiece(val piece: ChangePiece, val text: TextLayoutResult, val top: Int, val room: Int, val height: Int) {
    /** The first row of each line, as far as it is laid out. */
    private val rows: IntArray = run {
        val chars = text.layoutInput.text.text; val at = ArrayList<Int>(); var from = 0
        while (true) { at += text.getLineForOffset(from); from = chars.indexOf('\n', from) + 1; if (from == 0) break }
        at.toIntArray()
    }
    fun rowsBelow(y: Float) = (0 until text.lineCount).count { top + room + text.getLineBottom(it) > y + 1f }

    fun draw(on: DrawScope, look: ChangeLayout) = with(on) {
        val p = look.palette
        if (room > 0 && piece.lines[0].rule) drawRect(p.lineSoft, Offset(0f, look.gap), Size(size.width, look.thin))
        for ((i, row) in rows.withIndex()) {
            val l = piece.lines[i]; val above = text.getLineTop(row) + room; val below = text.getLineBottom((rows.getOrNull(i + 1) ?: text.lineCount) - 1) + room
            if (l.rule && i > 0) drawRect(p.lineSoft, Offset(0f, above), Size(size.width, look.thin))
            val sign = when (l.kind) { Kind.Added -> look.plus; Kind.Removed -> look.minus; else -> continue }
            drawRect(if (l.kind == Kind.Added) p.added else p.removed, Offset(0f, above), Size(size.width, below - above))
            drawText(sign, topLeft = Offset((look.gutter - sign.size.width) / 2f, above))
        }
        drawText(text, topLeft = Offset(look.gutter.toFloat(), room.toFloat()))
    }
}

/** [whole]: this is all of it, so its end is known, and how many rows there are. */
internal class LaidChange(val width: Int, val pieces: List<LaidPiece>, val whole: Boolean) {
    val height = pieces.lastOrNull()?.let { it.top + it.height } ?: 0
    /** Its last row, which has to have been on the screen. */
    val lastRow = pieces.lastOrNull()?.text?.let { t -> (t.getLineBottom(t.lineCount - 1) - t.getLineTop(t.lineCount - 1)).toInt() } ?: 0
    fun rowsBelow(y: Float) = pieces.sumOf { if (it.top >= y) it.text.lineCount else if (it.top + it.height <= y) 0 else it.rowsBelow(y) }
}

/** A change in the look of now, for whatever width it gets. A short one is laid out at once; of a long one the start, more than any screen shows. */
internal class ChangeLayout(val pieces: List<ChangePiece>, val palette: Palette, private val measurer: TextMeasurer, density: Density) {
    private val style = TextStyle(fontFamily = Mono, fontSize = 12.5.sp, lineHeight = 19.sp, color = palette.text, textDirection = TextDirection.Ltr,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)) // every row as high as the next, wherever a piece begins
    private fun sign(s: String, color: Color) = measurer.measure(s, style.copy(color = color, fontWeight = FontWeight.Bold))
    val plus = sign("+", palette.ok)
    val minus = sign("−", palette.fail)
    val gutter = with(density) { maxOf(20.sp.roundToPx(), plus.size.width) }
    val gap = with(density) { 5.dp.toPx() }
    val thin = with(density) { 1.dp.toPx() }
    private val right = with(density) { 10.dp.roundToPx() }
    private val between = (2 * gap + thin).toInt()

    /** As it is shown. */
    var now by mutableStateOf<LaidChange?>(null)
        private set
    private var full by mutableStateOf<LaidChange?>(null)
    private var start: LaidChange? = null

    /** For the measuring of [width]. */
    fun at(width: Int): LaidChange {
        val l = full?.takeIf { it.width == width } ?: start?.takeIf { it.width == width } ?: lay(width, AT_ONCE) { }.also { start = it }
        if (now !== l) now = l
        return l
    }

    /** All of it, beside the frame. [goOn] throws when it isn't wanted any more. */
    fun all(width: Int, goOn: () -> Unit): LaidChange = lay(width, Int.MAX_VALUE, goOn)
    fun show(l: LaidChange) { full = l }

    private fun lay(width: Int, atMost: Int, goOn: () -> Unit): LaidChange {
        val room = Constraints(maxWidth = (width - gutter - right).coerceAtLeast(1))
        val out = ArrayList<LaidPiece>(); var top = 0; var left = atMost
        for (piece in pieces) {
            if (left <= 0) return LaidChange(width, out, whole = false)
            goOn()
            val text = piece.styled(palette); val cut = text.length > left
            val laid = measurer.measure(if (cut) text.subSequence(0, left) else text, style, constraints = room)
            val byGap = piece.lines[0].kind == Kind.Gap || out.lastOrNull()?.piece?.lines?.last()?.kind == Kind.Gap
            val over = if (piece.lines[0].rule) between else if (byGap) gap.toInt() else 0
            out += LaidPiece(piece, laid, top, over, over + laid.size.height)
            top += over + laid.size.height; left -= text.length + 1
            if (cut) return LaidChange(width, out, whole = false)
        }
        return LaidChange(width, out, whole = true)
    }

    private companion object {
        /** Characters: over a hundred rows on a phone. */
        const val AT_ONCE = 6_000
    }
}
