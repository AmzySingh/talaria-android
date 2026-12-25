package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.history.Plan
import app.talaria.ui.common.Ico
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** "Plan · 3 of 7 done" for a finished or reopened task; a tap shows the list. [stopped]: as it was when the task ended without finishing. */
@Composable
fun PlanCard(plan: Plan, stopped: Boolean, /** READ-2: at the top of the steps it is what was asked for. */ startsOpen: Boolean = false) {
    var open by rememberSaveable { mutableStateOf(startsOpen) }
    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.card).background(T.surface).border(1.dp, T.lineSoft, T.card)
        .clickable(role = Role.Button, onClickLabel = if (open) "Hide the plan" else "Show the plan") { open = !open }
        .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }.padding(horizontal = 12.dp, vertical = 10.dp).testTag("plan"),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Plan · ${plan.done} of ${plan.of} done" + if (stopped) " when it stopped" else "", color = T.text2, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            StrokeIcon(if (open) Ico.chevronUp else Ico.chevronDown, T.text2, 18.dp,
                Modifier.testTag(if (open) "planChevronUp" else "planChevronDown"))
        }
        if (open) plan.items.forEach { i ->
            val (mark, word) = when (i.status) { "completed" -> "✓" to "done"; "in_progress" -> "•" to "in progress"; "cancelled" -> "–" to "cancelled"; else -> "○" to "to do" }
            Row(Modifier.padding(start = if (i.nested) 18.dp else 0.dp).semantics(mergeDescendants = true) { stateDescription = word }, verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(mark, color = if (i.status == "completed") T.ok else T.text3, fontFamily = Inter, fontSize = 14.sp)
                Text(i.text, color = if (i.status == "completed" || i.status == "cancelled") T.text3 else T.text, fontFamily = Inter, fontSize = 14.sp,
                    textDecoration = if (i.status == "cancelled") TextDecoration.LineThrough else null)
            }
        }
    }
}
