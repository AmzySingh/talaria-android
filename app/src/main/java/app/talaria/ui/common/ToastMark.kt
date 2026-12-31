package app.talaria.ui.common

import androidx.compose.animation.core.EaseOut
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import app.talaria.ui.theme.T

/** A small picture before the words of a toast. It says nothing the words don't. */
enum class ToastMark(val ms: Int) {
    /** "Saved", of an answer: a bookmark slips into its place. */
    Bookmark(240),
    /** "Copied": two sheets part. */
    Paper(200),
}

/**
 * The [words] with their [mark] before them, from the first frame where it stays: only its picture moves. Without it where they then wouldn't
 * have one line. The words have room of [PAD] on their left, which the mark stands in.
 */
@Composable
internal fun Marked(mark: ToastMark, news: JustNow?, modifier: Modifier, words: @Composable () -> Unit) {
    val move = rememberMovement(mark.name, mark.ms, news)
    Layout({ words(); Mark(mark, move) }, modifier) { (text, picture), room ->
        val shift = (SIZE + GAP).roundToPx()
        val fits = !room.hasBoundedWidth || text.maxIntrinsicWidth(Constraints.Infinity) + shift <= room.maxWidth
        val said = text.measure(if (fits && room.hasBoundedWidth) room.copy(minWidth = 0, maxWidth = room.maxWidth - shift)
            else room.copy(minWidth = 0))
        val drawn = if (fits) picture.measure(Constraints()) else null
        layout(said.width + if (fits) shift else 0, said.height) {
            said.placeRelative(if (fits) shift else 0, 0)
            drawn?.placeRelative(PAD.roundToPx(), (said.height - drawn.height) / 2)
        }
    }
}

@Composable
private fun Mark(mark: ToastMark, move: Movement) {
    val ink = T.bg; val paper = T.text
    Spacer(Modifier.size(SIZE).testTag("toastMark").drawWithCache {
        val k = size.width / 24f
        val line = Stroke(1.8f * k, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val bookmark = Path().apply {
            moveTo(6 * k, 3 * k)
            lineTo(18 * k, 3 * k)
            lineTo(18 * k, 21 * k)
            lineTo(12 * k, 17 * k)
            lineTo(6 * k, 21 * k)
            close()
        }
        onDrawBehind {
            val left = 1 - EaseOut.transform(move.at) // of the way to its place
            when (mark) {
                ToastMark.Bookmark -> translate(top = -5.dp.toPx() * left) {
                    clipRect(bottom = size.height * (1 - 0.75f * left)) {
                        drawPath(bookmark, ink, style = Fill)
                        drawPath(bookmark, ink, style = line)
                    }
                }
                ToastMark.Paper -> {
                    sheet(4 * k, k, ink, line)
                    translate(-4.dp.toPx() * left, -4.dp.toPx() * left) { sheet(8 * k, k, paper, Fill); sheet(8 * k, k, ink, line) }
                }
            }
        }
    })
}

private fun DrawScope.sheet(at: Float, k: Float, color: Color, style: androidx.compose.ui.graphics.drawscope.DrawStyle) =
    drawRoundRect(color, Offset(at, at), Size(12 * k, 14 * k), CornerRadius(2 * k), style)

/** What the words keep free on their left. */
internal val PAD = 16.dp
private val SIZE = 19.dp
private val GAP = 9.dp
