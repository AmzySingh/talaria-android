package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.data.Addition
import app.talaria.ui.common.ButtonRow
import app.talaria.ui.common.PillButton
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

// Words of the owner that didn't get where they were meant to go, or may not have. Nothing here sends them by itself.

/** Words that may have reached the task. Nothing here sends them again, and they go back nowhere by themselves. */
@Composable
fun MaybeAdded(a: Addition, onCopied: () -> Unit, onDismiss: () -> Unit) {
    val copy = rememberGuardedCopy(onCopied)
    Column(
        Modifier.fillMaxWidth().background(T.surface, T.small).border(1.dp, T.lineStrong, T.small).padding(12.dp).testTag("maybeAdded"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("This may have been added to the task. Check its answer.", color = T.text, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
        Text(a.words, color = T.text2, fontFamily = Inter, fontSize = 13.5.sp, maxLines = 6, overflow = TextOverflow.Ellipsis)
        ButtonRow(gap = 8.dp) {
            PillButton("Copy", { copy(a.words) }, height = 44.dp)
            PillButton("Dismiss", onDismiss, height = 44.dp, modifier = Modifier.testTag("dismissAdded"))
        }
    }
}

@Composable
internal fun UndeliveredChip(text: String, onRead: () -> Unit, onSend: () -> Unit, onDismiss: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(T.surface, T.small).border(1.dp, T.lineStrong, T.small).padding(12.dp).testTag("undeliveredChip"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Didn't reach the agent in time. Send now?", color = T.text, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
        Text(text, color = T.text2, fontFamily = Inter, fontSize = 13.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "Read the whole message", onClick = onRead).wrapContentHeight(Alignment.CenterVertically).testTag("undeliveredOpen"))
        ButtonRow(gap = 8.dp) {
            PillButton("Send now", onSend, filled = true, fill = T.gold, height = 44.dp)
            PillButton("Dismiss", onDismiss, height = 44.dp)
        }
    }
}

/**
 * #108: a follow-up queued "If it succeeds" whose task didn't. Never sent by itself: read it in full, send it
 * as it is, edit it in the box, or let it go. Its words are the owner's own, shown as plain text.
 */
@Composable
internal fun HeldCard(text: String, onRead: () -> Unit, onSend: () -> Unit, onEdit: () -> Unit, onDismiss: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(T.surface, T.small).border(1.dp, T.lineStrong, T.small).padding(12.dp).testTag("heldCard"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Not sent: the task didn't succeed", color = T.text, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.semantics { heading() })
        Text(text, color = T.text2, fontFamily = Inter, fontSize = 13.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "Read your follow-up", onClick = onRead).wrapContentHeight(Alignment.CenterVertically).testTag("heldOpen"))
        ButtonRow(gap = 8.dp) {
            // #191: the owner asked for it not to go after a failure: sending it is possible, not the button that stands out.
            PillButton("Edit", onEdit, height = 48.dp, modifier = Modifier.testTag("heldEdit"))
            PillButton("Send anyway", onSend, height = 48.dp, modifier = Modifier.testTag("heldSend"))
            PillButton("Dismiss", onDismiss, height = 48.dp, modifier = Modifier.testTag("heldDismiss"))
        }
    }
}

/** §7.7: the question closed before this answer was confirmed. Never sent by itself. */
@Composable
internal fun ClosedAnswerCard(text: String, total: Int, onUse: () -> Unit, onDiscard: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(T.surface, T.small).border(1.dp, T.lineStrong, T.small).padding(12.dp).testTag("closedAnswer"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("That question has closed. Your answer wasn't confirmed:" + if (total > 1) " (1 of $total)" else "", color = T.text, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
        Text(text, color = T.text2, fontFamily = Inter, fontSize = 13.5.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        ButtonRow(gap = 8.dp) {
            PillButton("Use as new message", onUse, filled = true, height = 44.dp, modifier = Modifier.testTag("useAnswer"))
            PillButton("Discard", onDiscard, height = 44.dp, modifier = Modifier.testTag("discardAnswer"))
        }
    }
}
