package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.api.ApprovalDeadline
import app.talaria.api.Explanation
import app.talaria.api.Prompt
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** Who asks, how long is left, what waits [after] it, and ([withDescription]) why it was held. */
@Composable
internal fun ApprovalHeader(
    p: Prompt, agentName: String, after: Int, next: ApprovalDeadline?, deadline: ApprovalDeadline?, now: Long, expired: Boolean,
    signature: (@Composable () -> Unit)?, withDescription: Boolean, modifier: Modifier = Modifier, open: (() -> Unit)? = null,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                signature?.invoke()
                Text(if (expired) "Approval expired" else "$agentName wants to run this", style = cardTitle, modifier = Modifier.semantics { heading() }.testTag("approvalAgent"))
            }
            if (!expired) Countdown(deadline, now)
            // What waits behind this one, and its time when that is nearly over.
            if (after > 0) {
                val left = next?.let { (it.atElapsedMs - now - 1) / 1000 + 1 }?.takeIf { it in 1..59 }
                Text("$after more after this" + if (left == null) "" else " · Next one: ${if (next?.estimated == true) "about " else ""}${left}s left", color = T.text2, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.keepsHeight().testTag("moreAfter"))
            }
            if (withDescription) AskedBecause(p)
        }
        if (open != null) IconTap(onClick = open, label = "Review on the full screen", modifier = Modifier.padding(start = 2.dp).testTag("deskOpen")) { StrokeIcon(Ico.expand, T.text3, 16.dp) }
    }
}

/** Why it was held, in the agent's own words: the label says that they are the reason, and nothing here judges it. */
@Composable
internal fun AskedBecause(p: Prompt) {
    if (p.description.isNotBlank()) Text(buildAnnotatedString {
        append("Asked because: "); addStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = T.text), 0, length); append(described(p))
    }, style = cardBody, modifier = Modifier.testTag("askedBecause"))
}

/** How long is left, and that no answer is a no. The last minute counts seconds and stands out: gold and bold. No known limit: no number. */
@Composable
private fun Countdown(deadline: ApprovalDeadline?, now: Long) {
    if (deadline == null || deadline.atElapsedMs <= now) {
        val label = if (deadline == null) "Time left unknown" else "May have run out"
        Text(label, color = T.text3, fontFamily = Inter, fontSize = 13.sp)
        return
    }
    val left = (deadline.atElapsedMs - now - 1) / 1000 + 1
    val last = left < 60
    fun many(n: Long, what: String) = if (n == 1L) "1 $what" else "$n ${what}s"
    val about = if (deadline.estimated) "About " else ""
    val then = " left, then it's denied"
    val color = if (last) T.gold else T.text3
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.keepsHeight().semantics(mergeDescendants = true) { contentDescription = about + (if (last) many(left, "second") else many(left / 60, "minute")) + then }.testTag("timeLeft")) {
        StrokeIcon(Ico.clock, color, 13.dp)
        Text(about + (if (last) many(left, "second") else "${left / 60} min") + then, color = color, fontFamily = Inter, fontSize = 13.sp, fontWeight = if (last) FontWeight.SemiBold else FontWeight.Normal)
    }
}

/** As high as it has been in this width: with large letters a line that counts down wraps now in two lines, now in one, and would move the buttons each time. */
private fun Modifier.keepsHeight(): Modifier = composed {
    val most = remember(LocalDensity.current) { intArrayOf(0, 0) } // its width, its height
    layout { line, room ->
        val p = line.measure(room)
        if (most[0] != room.maxWidth) { most[0] = room.maxWidth; most[1] = 0 }
        most[1] = maxOf(most[1], p.height)
        layout(p.width, most[1]) { p.placeRelative(0, 0) }
    }
}

/**
 * #115: a second AI's reading of the command, above it; the command underneath stays what is decided on. Plain text only:
 * it is outside words about a command, so nothing in it is read as markdown or a link. Set apart and quieter than the
 * command, each row at most three lines (the command must stay near the buttons). It opens by saying whose words they are
 * and that they may be wrong, and Risk is always there: one not given says so, never reads as "no risk". Each row is one
 * stop for a screen reader, its label first. The label stands beside its words, above them with large text.
 */
@Composable
internal fun ExplanationRows(e: Explanation, agentName: String, full: Boolean = false) {
    val above = LocalDensity.current.fontScale >= 1.3f
    Column(
        Modifier.fillMaxWidth().background(T.surface3, T.small).padding(horizontal = 10.dp, vertical = 8.dp).testTag("explanation"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("$agentName's AI says (it may be wrong):", color = T.text3, fontFamily = Inter, fontSize = 12.sp, lineHeight = 16.sp,
            modifier = Modifier.semantics { heading() }.testTag("explainCaption"))
        listOf("Does" to e.summary, "Risk" to e.risk.ifBlank { "Not given" }, "Why" to e.why).filter { it.second.isNotBlank() }.forEach { (label, words) ->
            val name: @Composable (Modifier) -> Unit = { m -> Text(label, color = T.text3, fontFamily = Inter, fontSize = 12.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, modifier = m) }
            val said: @Composable (Modifier) -> Unit = { m -> Text(words, style = cardBody, maxLines = if (full) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis, modifier = m) } // #117: the desk has room for all of it
            val row = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag("explainRow")
            if (above) Column(row, verticalArrangement = Arrangement.spacedBy(1.dp)) { name(Modifier); said(Modifier) }
            else Row(row, horizontalArrangement = Arrangement.spacedBy(8.dp)) { name(Modifier.widthIn(min = 38.dp)); said(Modifier.weight(1f)) }
        }
    }
}
