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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.Hidden
import app.talaria.ui.common.ButtonRow
import app.talaria.ui.common.PillButton
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** An approval ran out while nobody was there, by Hermes's own word on that step. [more]: how many like it, this one included. A tap only fills the box. */
@Composable
internal fun MissedCard(command: String, more: Int, onAsk: () -> Unit, onDismiss: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(T.raised, T.card).border(1.dp, T.lineStrong, T.card).padding(14.dp).testTag("missedCard"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("You missed this request. It wasn't run." + if (more > 1) " (1 of $more)" else "", style = cardTitle, modifier = Modifier.semantics { heading() })
        if (command.isNotBlank()) {
            // Only its start: what isn't shown is said, and it is never called exact.
            var cut by remember(command) { mutableStateOf(false) }
            val all = remember(command) { commandPieces(Hidden.marked(command)).size }
            Column(Modifier.fillMaxWidth().background(T.codeBg, T.code).border(1.dp, T.lineSoft, T.code).semantics { contentDescription = if (cut || all > MISSED_LINES) "Start of the command" else "The command" }.testTag("missedCommand").padding(horizontal = 12.dp, vertical = 10.dp)) {
                CommandPieces(command, Modifier, maxLines = MISSED_LINES) { cut = true }
                if (all > MISSED_LINES) Text("+${all - MISSED_LINES} more", color = T.text2, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.testTag("missedMore"))
            }
        }
        ButtonRow(gap = 8.dp) {
            PillButton("Ask me again", onAsk, height = 48.dp, shape = T.small, modifier = Modifier.testTag("askAgain"))
            Text("Dismiss", color = T.text2, fontFamily = Inter, fontSize = 14.sp, modifier = Modifier.heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "Dismiss the missed request", onClick = onDismiss)
                .padding(horizontal = 14.dp).wrapContentHeight().testTag("dismissMissed"))
        }
    }
}

private const val MISSED_LINES = 6
