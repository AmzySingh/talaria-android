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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.api.Prompt
import app.talaria.chat.ChatModel
import app.talaria.run.RunTracker
import app.talaria.ui.common.ButtonRow
import app.talaria.ui.common.PillButton
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/**
 * #153: offered once Hermes has confirmed a Deny. Fixed words, made on the phone: nothing is asked of Hermes or any model, and
 * nothing is read from the command (no host, no risk). A tap only puts one in the box, after anything there; it sends nothing.
 */
val DENY_FOLLOW_UPS = listOf(
    "Don't run that. Explain what it would do and why it's needed, then wait for me.",
    "Don't run that. Find another way to do this that doesn't need it.",
    "Stop here and tell me what you've done so far.",
)

/** #153: Hermes confirmed this Deny (not failed, settled elsewhere or timed out) and nothing else is asked now. */
internal fun offerFollowUps(model: ChatModel, tracker: RunTracker, p: Prompt) {
    if (tracker.state.value.prompts.isEmpty()) model.deniedFollowUp = p.id to p.generation
}

/** #153: the suggestions, each shown whole. A tap puts it in the message box; nothing is sent, allowed or worked out from it. */
@Composable
internal fun DenyFollowUps(onUse: (String) -> Unit, onWrite: () -> Unit, onDismiss: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(T.surface, T.small).border(1.dp, T.lineStrong, T.small).padding(12.dp).testTag("denyFollowUps"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Denied. Say what to do instead?", color = T.text, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.semantics { heading() })
        Text("A tap puts it in the message box for you to check. Nothing is sent.", color = T.text2, fontFamily = Inter, fontSize = 12.5.sp)
        DENY_FOLLOW_UPS.forEachIndexed { i, t ->
            Text(t, color = T.text, fontFamily = Inter, fontSize = 13.5.sp,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).border(1.dp, T.lineTap, T.small)
                    .clickable(role = Role.Button, onClickLabel = "Put in the message box") { onUse(t) }
                    .padding(horizontal = 12.dp, vertical = 8.dp).wrapContentHeight(Alignment.CenterVertically).testTag("denyFollowUp-$i"))
        }
        ButtonRow(gap = 8.dp) {
            PillButton("Write it myself", onWrite, height = 48.dp, modifier = Modifier.testTag("denyFollowUpWrite"))
            PillButton("Dismiss", onDismiss, height = 48.dp, modifier = Modifier.semantics { contentDescription = "Dismiss suggestions" }.testTag("denyFollowUpDismiss"))
        }
    }
}
