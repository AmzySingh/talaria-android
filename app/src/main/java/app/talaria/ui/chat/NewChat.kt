package app.talaria.ui.chat

// The chat before its first message: what to pick up again, and which agent.

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.run.RunUi
import app.talaria.ui.common.Ico
import app.talaria.ui.common.Spinner
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.draw.clipToBounds
import app.talaria.ui.list.ChatListModel
import app.talaria.ui.list.ChatRow
/** A new chat before its first message: what to pick up again, secondary to the box (§5.3). */
@Composable
internal fun EmptyState(agentName: String, reach: app.talaria.ui.agents.ReachLine, onReach: (app.talaria.ui.agents.ReachFix) -> Unit, mark: app.talaria.ui.common.Mark?, color: Color, recent: List<ChatRow>, runs: List<RunUi>, onOpen: (ChatRow) -> Unit,
                        playbooks: List<app.talaria.chat.Playbook> = emptyList(), onPlaybook: (app.talaria.chat.Playbook) -> Unit = {}) {
    // Scrolls in whatever room the keyboard leaves, so it never covers the agent choice or the box.
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
    val room = maxHeight
    val tight = room < 420.dp // the keyboard is up
    Column(
        Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).heightIn(min = room)
            .padding(start = 20.dp, end = 20.dp, top = if (tight) 4.dp else 12.dp, bottom = if (tight) 6.dp else 40.dp).testTag("emptyState"),
        verticalArrangement = Arrangement.spacedBy(if (tight) 12.dp else 22.dp, Alignment.CenterVertically),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (mark != null) app.talaria.ui.common.Signature(mark, color, 12.dp) else app.talaria.ui.common.Dot(color, 8.dp)
                Text(reach.words, color = if (reach.fix == null) T.text3 else T.text2, fontFamily = Inter, fontSize = 15.sp, modifier = Modifier.weight(1f, fill = false).testTag("reachLine")) // #203: "ready" only when it is
            }
            reach.fix?.let { f -> app.talaria.ui.common.PillButton(f.label, { onReach(f) }, height = 48.dp, modifier = Modifier.testTag("reachFix")) }
            Text("What shall we work on?", style = TextStyle(fontFamily = Inter, fontSize = if (tight) 22.sp else 30.sp, lineHeight = if (tight) 27.sp else 36.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.6).sp, color = T.text))
        }
        PlaybookRows(playbooks, onPlaybook) // #118: this agent's own
        // As many as there is room for at this text size; the rest stay out of the way of the keyboard.
        val roomy = room / androidx.compose.ui.platform.LocalDensity.current.fontScale
        val shown = recent.take(((roomy - 96.dp) / 60.dp).toInt().coerceIn(0, RECENT))
        if (shown.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("recent")) {
            Text("Pick up where you left off", color = T.text3, fontFamily = Inter, fontSize = 13.sp)
            shown.forEach { row ->
                // The same "Working" mark as the home list.
                val run = app.talaria.run.rowTask(runs.filter { it.agentId == row.agent.id && it.sessionId == row.session.id && !it.synced && !it.sendFailed })
                val working = run != null && run.phase.active
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.card).background(T.surface).border(1.dp, T.lineCard, T.card)
                        .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Open this chat") { onOpen(row) }
                        .padding(horizontal = 16.dp, vertical = 10.dp).testTag("recent-${row.session.id}"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(app.talaria.links.WebAddress.plain(row.title), color = T.text, fontFamily = Inter, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (working) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (app.talaria.run.waitsForOwner(run!!)) StrokeIcon(Ico.alert, T.gold, 13.dp) else Spinner(T.gold, 12.dp)
                            Text(app.talaria.run.rowWords(run, agentName), color = T.gold, fontFamily = Inter, fontSize = 13.sp, fontWeight = if (app.talaria.run.asksOwner(run)) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Text(if (working) "now" else ChatListModel.timeLabel(row.session.activityEpoch), color = T.text3, fontFamily = Inter, fontSize = 12.sp)
                }
            }
        }
    }
    }
}

/** Which agent a new chat is with: one tap, always in sight until the first message is sent (§5.3). */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun AgentChoice(agents: List<app.talaria.data.AgentConfig>, health: Map<String, app.talaria.ui.agents.AgentStatus>, chosen: String, onPick: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 2.dp).selectableGroup().testTag("agentChoice"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val marks = remember(agents) { app.talaria.ui.common.Signatures.of(agents) }
        agents.forEach { a ->
            val on = a.id == chosen
            val status = app.talaria.ui.agents.reachLine(a, health[a.id]).short
            val intoView = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
            LaunchedEffect(on) { if (on) intoView.bringIntoView() }
            Row(
                Modifier.bringIntoViewRequester(intoView).heightIn(min = 48.dp).clip(T.chip).background(if (on) T.goldTint else T.surface)
                    .border(1.dp, if (on) T.gold else T.line, T.chip)
                    .selectable(on, role = androidx.compose.ui.semantics.Role.RadioButton) { onPick(a.id) }
                    .padding(horizontal = 14.dp, vertical = 5.dp).testTag("choose-${a.id}"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                app.talaria.ui.common.Signature(marks[a.id], app.talaria.ui.agents.dotColor(a, health[a.id]), 13.dp)
                Column {
                    Text(a.name, color = if (on) T.gold else T.text, fontFamily = Inter, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
                    Text(status, color = T.text3, fontFamily = Inter, fontSize = 12.sp, maxLines = 1, softWrap = false)
                }
                if (on) StrokeIcon(Ico.check, T.gold, 15.dp)
            }
        }
    }
}
