package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.ui.common.Ico
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.common.coversTaps
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/**
 * Where the parts of an approval stand in the window, as they were laid out last. A new one for each prompt as it looks,
 * and for the card and the desk, so nothing measured of one is ever taken for another.
 */
class InView {
    /** The end of the command shows in whatever it scrolls in, and where it is. */
    internal var endShows by mutableStateOf(false)
    internal var endAt by mutableFloatStateOf(Float.MAX_VALUE)
    /** The bottom of what has to be in view of the card's own buttons. Null: it has none (now). */
    internal var buttons by mutableStateOf<Float?>(null)
    /** Each piece of the command: its top, and its lines. */
    internal val tops = mutableStateMapOf<Int, Float>()
    internal val laid = mutableStateMapOf<Int, TextLayoutResult>()
    /** A file change in the command's place: where it begins, and as it is laid out. */
    internal var changeAt by mutableFloatStateOf(0f)
    internal var change by mutableStateOf<LaidChange?>(null)
    /** What the strip's two buttons do: the card's own, under its own rules. [toEnd]: on the full screen, down to the command's end and the buttons. */
    internal var deny: () -> Unit = {}
    internal var open: () -> Unit = {}
    internal var toEnd: () -> Unit = {}

    internal fun cutBy(bottom: Float) = buttons?.let { it > bottom + 1f } == true
    /** Its end is somewhere below, and nobody knows where. [laid] false: not even its start is laid out yet. */
    internal fun endUnknown(laid: Boolean = true) { endShows = false; if (laid) endAt = END_UNKNOWN }
    /** The command's end can be seen now, with nothing of ours over it. */
    internal fun endIn(clearTo: Float) = endShows && endAt <= clearTo
    /** How many lines of the command, as they are drawn, aren't whole above [y]. Of a long file change none is said until all are counted. */
    internal fun linesBelow(y: Float): Int = change?.let { if (it.whole) it.rowsBelow(y - changeAt) else 0 } ?: laid.entries.sumOf { (n, l) -> val top = tops[n]; if (top == null) 0 else (0 until l.lineCount).count { top + l.getLineBottom(it) > y + 1f } }
}

/** For [InView.endAt]: below everything, but not "not measured yet". */
internal const val END_UNKNOWN = 1e9f

/** This is the command's last piece: says when its last line shows, whole, in all that it scrolls in. */
internal fun Modifier.endOf(place: InView) = composed {
    val line = with(LocalDensity.current) { 8.dp.toPx() } // enough of the line to have read it
    onGloballyPositioned { c ->
        val end = c.positionInWindow().y + c.size.height; val seen = c.boundsInWindow()
        place.endAt = end
        place.endShows = seen.height >= minOf(line, c.size.height.toFloat()) && seen.height > 0f && seen.bottom >= end - 1f
    }
}

/**
 * The card's own buttons, or the first [dp] of what opened in their place: once this is in view, the strip has nothing to add. A hair of
 * their edge may still be cut: buttons that look whole aren't covered (a tap on their Deny would land on the strip).
 */
internal fun Modifier.buttonsOf(place: InView, dp: Int? = null) = composed {
    val density = LocalDensity.current; val most = with(density) { dp?.dp?.roundToPx() } ?: Int.MAX_VALUE; val edge = with(density) { 4.dp.toPx() }
    onGloballyPositioned { c -> place.buttons = c.positionInWindow().y + minOf(c.size.height, most) - edge }
}

/**
 * Over the card, not under it: it takes no room of its own, so its coming and going never moves what it is about. As tall as it needs to be, never
 * squeezed ([onHeight]); and not placed at all (nothing to see, to touch or to hear) where that doesn't fit. [held]: a finger is on it.
 */
@Composable
internal fun CutStrip(place: InView, onDesk: Boolean, below: () -> Int, answer: Answering, deny: Boolean, held: MutableState<Boolean>, onHeight: (Int) -> Unit, modifier: Modifier) = Layout(
    {
        StripCard(place, onDesk, below, answer, deny, Modifier.pointerInput(Unit) {
            try {
                awaitPointerEventScope { while (true) held.value = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed } }
            } finally { held.value = false }
        })
    },
    modifier,
) { (strip), c ->
    val p = strip.measure(c.copy(minHeight = 0, maxHeight = Constraints.Infinity))
    onHeight(p.height)
    if (p.height > c.maxHeight) layout(0, 0) { } else layout(p.width, p.height) { p.place(0, 0) }
}

/** The card's own buttons are below the edge: how much more there is, the way to all of it (or, on the full screen, to its end), and Deny. Never an Allow. */
@Composable
private fun StripCard(place: InView, onDesk: Boolean, below: () -> Int, answer: Answering, deny: Boolean, modifier: Modifier) = Column(
    modifier.testTag("cutStrip").fillMaxWidth().background(T.bg).background(T.surface3, STRIP).border(1.5.dp, T.askBorder, STRIP).coversTaps().padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 14.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    val lines by remember(place) { derivedStateOf(below) }
    if (lines > 0) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        StrokeIcon(Ico.down, T.text2, 15.dp)
        Text(if (lines == 1) "1 more line" else "$lines more lines", color = T.text2, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.testTag("cutLines"))
    }
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onDesk) AnswerButton("read", "Go to the end", answer, Modifier.weight(1.7f).fillMaxHeight(), tag = "stripEnd") { place.toEnd() }
        else AnswerButton("read", "Read it all and decide", answer, Modifier.weight(1.7f).fillMaxHeight(), tag = "stripRead") { place.open() }
        if (deny) AnswerButton("deny", "Deny", answer, Modifier.weight(1f).fillMaxHeight(), color = T.fail, tag = "stripDeny") { place.deny() }
    }
}
private val STRIP = RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp)
