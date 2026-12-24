package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.chat.DetailRow
import app.talaria.chat.ReplyDetails
import app.talaria.ui.common.Ico
import app.talaria.ui.common.SectionLabel
import app.talaria.ui.common.Sheet
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/** #102: who answered a reply, how fast and how long it took, and its tokens. Only the rows with something to say; READ-18: the two totals first, the rest once asked for. */
@Composable
fun ReplyDetailsSheet(details: ReplyDetails, onDismiss: () -> Unit) {
    val totals = remember(details) { details.totals() }
    val sections = remember(details) { details.sections() }
    var more by rememberSaveable { mutableStateOf(false) }
    Sheet(onDismiss) {
        Text("Reply details", color = T.heading, fontFamily = Inter, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, bottom = 10.dp).semantics { heading() })
        Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()).testTag("replyDetails"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (totals.isNotEmpty()) Rows(totals)
            if (totals.isNotEmpty() && sections.isNotEmpty()) Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button) { more = !more }.semantics { stateDescription = if (more) "Expanded" else "Collapsed" }.padding(horizontal = 4.dp).testTag("moreNumbers"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("More numbers", color = T.text2, fontFamily = Inter, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f, fill = false))
                StrokeIcon(if (more) Ico.chevronUp else Ico.chevronDown, T.text3, 16.dp)
            }
            if (more || totals.isEmpty()) sections.forEach { section ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionLabel(section.title, Modifier.padding(horizontal = 4.dp).semantics { heading() })
                    Rows(section.rows)
                    section.note?.let { Text(it, color = T.text3, fontFamily = Inter, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(horizontal = 4.dp)) }
                }
            }
        }
    }
}

@Composable
private fun Rows(rows: List<DetailRow>) = Column(Modifier.fillMaxWidth().border(1.dp, T.lineCard, T.row).padding(horizontal = 12.dp, vertical = 4.dp)) {
    rows.forEachIndexed { i, row ->
        if (i > 0) Box(Modifier.fillMaxWidth().heightIn(min = 1.dp).background(T.lineSoft))
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(vertical = 8.dp).semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(row.label, color = T.text2, fontFamily = Inter, fontSize = 14.5.sp, modifier = Modifier.weight(1f))
            // As wide as the label's half, so that every value ends at the same edge.
            Text(row.value, color = T.text, fontFamily = Inter, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.End, modifier = Modifier.weight(1f).testTag("detailValue"))
        }
    }
}
