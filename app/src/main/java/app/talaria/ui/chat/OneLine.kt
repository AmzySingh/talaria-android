package app.talaria.ui.chat

// One line that is too long, shown so that the part that tells it from the others stays (#191).

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.ModelCatalog
import app.talaria.run.LogItem
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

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

/**
 * #191: "Local · claude-sonnet-5-5 · High · Fast" in the [room] the top bar has for it. Without room for all of it the effort and
 * Fast (#159, as chosen; first, so it is never cut) go under the names; then the model gives way: first its "claude-", then its middle, as its end is what differs. The agent's name takes
 * what the model leaves, and at least 45%. [model] null: it isn't known (yet), and [unknown] ([unknownShort]) says what is. A screen reader always
 * gets the whole names.
 */
@Composable
internal fun AgentAndModel(agent: String, model: String?, unknown: String, unknownShort: String, effort: String?, fast: Boolean, room: Dp) {
    val style = TextStyle(fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    val measurer = rememberTextMeasurer(); val density = LocalDensity.current
    val full = model?.let { ModelCatalog.shortName(it) } ?: unknown
    val chosen = effort?.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercaseChar() }
    val end = listOfNotNull(chosen, "Fast".takeIf { fast }).joinToString("") { " · $it" }
    val (name, shown) = remember(agent, full, unknownShort, end, room, measurer) {
        fun wide(s: String) = measurer.measure(s, style, softWrap = false, maxLines = 1).size.width.toFloat()
        val px = with(density) { (room - GAP * 2 - 2.dp).toPx() } - wide("·")
        val short = if (model == null) unknownShort else full.removePrefix("claude-").ifEmpty { full }
        val whole = listOf(full + end, short + end).firstOrNull { wide(agent) + wide(it) <= px }
        val name = if (whole != null) wide(agent) else minOf(wide(agent), maxOf(px * 0.45f, px - wide(short)))
        name to (whole ?: if (wide(full) <= px - name) full else cutMiddle(short, 0) { wide(it) <= px - name })
    }
    val below = !shown.endsWith(end)
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(GAP)) {
            Text(agent, style = style, color = T.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = with(density) { name.toDp() } + 1.dp))
            Text("·", style = style, color = T.text3)
            Text(shown, style = style, color = T.text2, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("pickerModel").semantics { text = AnnotatedString(listOfNotNull(full, chosen?.let { "$it thinking" }?.takeIf { !below }, "Fast".takeIf { fast && !below }).joinToString(", ")) })
        }
        if (below) Text(listOfNotNull("Fast".takeIf { fast }, chosen?.let { "$it thinking" }).joinToString(" · "), color = T.text3, fontFamily = Inter, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("pickerEffort"))
    }
}

private val GAP = 3.dp // as wide as a space; "Homelab · sonnet-5-5" fits on a 360 dp phone

/** How much of the end of a step's label must stay: a file step's "/name.kt". 0: a command, or anything that isn't a path for sure. */
internal fun nameLength(t: LogItem.Tool): Int = if (Typeset.isPath(t)) Typeset.name(t).length + 1 else 0
