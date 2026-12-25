package app.talaria.ui.chat

// One line that is too long, shown so that the part that tells it from the others stays (#191).

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import app.talaria.run.LogItem

/**
 * [whole] on one line; when it doesn't fit, its middle goes and its last [end] characters stay ("/home/me/…/ui/chat/Turns.kt").
 * A screen reader and Find still get all of it. [end] 0: an ordinary line, cut at its end. Never for a command: what an approval
 * asks about is always shown whole.
 */
@Composable
internal fun EndKept(whole: String, end: Int, style: TextStyle, modifier: Modifier = Modifier) {
    if (end == 0) return Text(whole, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)
    BoxWithConstraints(modifier) {
        val measurer = rememberTextMeasurer(); val room = constraints.maxWidth
        val shown = remember(whole, end, style, room, measurer) { cutMiddle(whole, end) { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width <= room } }
        Text(shown, style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, modifier = if (shown == whole) Modifier else Modifier.semantics { text = AnnotatedString(whole) })
    }
}

/** As much of [s] as [fits], cut in its middle, its last [end] characters whole; if those alone are too long, they are cut in theirs ("…/Conversa…Test.kt"). */
internal fun cutMiddle(s: String, end: Int, fits: (String) -> Boolean): String {
    if (fits(s)) return s
    val front = s.dropLast(end); val last = s.takeLast(end)
    // Two halves of what stays of the front; never half of a character made of two.
    fun keep(n: Int): String {
        val a = front.take(n / 2).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
        val b = front.takeLast(n - n / 2).let { if (it.firstOrNull()?.isLowSurrogate() == true) it.drop(1) else it }
        return "$a…$b$last"
    }
    if (!fits(keep(0))) return if (end > 0) "…" + cutMiddle(last, 0) { fits("…$it") } else "…"
    var lo = 0; var hi = (front.length - 1).coerceAtLeast(0)
    while (lo < hi) { val mid = (lo + hi + 1) / 2; if (fits(keep(mid))) lo = mid else hi = mid - 1 }
    return keep(lo)
}

/** How much of the end of a step's label must stay: a file step's "/name.kt". 0: a command, or anything that isn't a path for sure. */
internal fun nameLength(t: LogItem.Tool): Int = if (Typeset.isPath(t)) Typeset.name(t).length + 1 else 0
