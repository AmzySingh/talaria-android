package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.Goes
import app.talaria.ui.common.Ico
import app.talaria.ui.common.IconTap
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.Sheet
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** A message that goes once the task is done, on one line. A tap reads all of it. */
@Composable
internal fun QueuedChip(text: String, onOpen: () -> Unit, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(T.surface, T.small).border(1.dp, T.lineStrong, T.small).heightIn(min = 40.dp).testTag("queuedChip"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "Read the queued message", onClick = onOpen).padding(start = 12.dp).testTag("queuedOpen"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StrokeIcon(Ico.clock, T.text3, 15.dp)
            Text(text, color = T.text2, fontFamily = Inter, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconTap(onClick = onRemove, label = "Remove queued message", size = 48.dp) { StrokeIcon(Ico.cross, T.text3, 14.dp) }
    }
}

/** #108: what happens to everything queued: it goes as one message, so all of it waits for the same thing. */
fun queuedWords(ifOk: Boolean) = (if (ifOk) Goes.IfOk else Goes.Done).words!!

/** The whole queued message, and the way to take it back into the box. */
@Composable
fun QueuedSheet(text: String, onTakeBack: () -> Unit, onDismiss: () -> Unit, title: String = queuedWords(false), action: String = "Take back and edit") {
    Sheet(onDismiss) {
        Text(title, color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
        SelectionContainer(Modifier.weight(1f, fill = false).heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            Text(text, color = T.text, fontFamily = Inter, fontSize = 15.sp, lineHeight = 22.sp, modifier = Modifier.padding(4.dp).testTag("queuedText"))
        }
        PillButton(action, onTakeBack, height = 48.dp, modifier = Modifier.padding(top = 12.dp).testTag("queuedTakeBack"))
    }
}
