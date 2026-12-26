package app.talaria.ui.chat

// The chat before its first message: what to pick up again, and which agent.

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.run.RunUi
import app.talaria.ui.common.Ico
import app.talaria.ui.common.Spinner
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.list.ChatRow
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T

/**
 * A new chat before its first message (§5.3): the wing, the question, whether the agent can be reached, and one button for its [latest] chat.
 * It scrolls in whatever room the keyboard leaves, so it never covers the agent choice or the box; the wing shows only where all of the rest has room.
 */
@Composable
internal fun EmptyState(agentName: String, reach: app.talaria.ui.agents.ReachLine, onReach: (app.talaria.ui.agents.ReachFix) -> Unit, mark: app.talaria.ui.common.Mark?, color: Color, latest: ChatRow?, runs: List<RunUi>, onOpen: (ChatRow) -> Unit,
                        playbooks: List<app.talaria.chat.Playbook> = emptyList(), onPlaybook: (app.talaria.chat.Playbook) -> Unit = {}) {
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val room = maxHeight
        val tight = room < 420.dp // the keyboard is up
        Layout(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = room)
                .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = if (tight) 6.dp else 24.dp).testTag("emptyState"),
            content = {
                Wings(58.dp, Modifier.semantics { hideFromAccessibility() }, quiet = true)
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("What shall we work on?", style = TextStyle(fontFamily = Inter, fontSize = 23.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp, color = T.text, textAlign = TextAlign.Center))
                    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (mark != null) app.talaria.ui.common.Signature(mark, color, 9.dp) else app.talaria.ui.common.Dot(color, 8.dp)
                        Text(reach.words, color = if (reach.fix == null) T.text3 else T.text2, fontFamily = Inter, fontSize = 13.5.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f, fill = false).testTag("reachLine")) // #203: "ready" only when it is
                    }
                    reach.fix?.let { f -> app.talaria.ui.common.PillButton(f.label, { onReach(f) }, height = 48.dp, modifier = Modifier.padding(top = 10.dp).testTag("reachFix")) }
                    latest?.let { CarryOn(it, agentName, runs, Modifier.padding(top = if (tight) 12.dp else 20.dp)) { onOpen(it) } }
                    if (playbooks.isNotEmpty()) Box(Modifier.fillMaxWidth().padding(top = if (tight) 12.dp else 22.dp)) { PlaybookRows(playbooks, onPlaybook) } // #118: this agent's own
                }
            },
        ) { (wing, rest), c ->
            val words = rest.measure(c.copy(minHeight = 0))
            val drawn = wing.measure(Constraints()); val gap = 18.dp.roundToPx()
            val above = if (drawn.height + gap + words.height <= c.minHeight) drawn.height + gap else 0
            val high = maxOf(c.minHeight, words.height)
            layout(c.maxWidth, high) {
                val top = (high - above - words.height) / 2
                if (above > 0) drawn.place((c.maxWidth - drawn.width) / 2, top)
                words.place(0, top + above)
            }
        }
    }
}

/** The agent's latest chat, one tap away; working or waiting for the owner, it says so as the chat list does. */
@Composable
private fun CarryOn(row: ChatRow, agentName: String, runs: List<RunUi>, modifier: Modifier, onOpen: () -> Unit) = Box(modifier.testTag("recent")) {
    val run = app.talaria.run.rowTask(runs.filter { it.agentId == row.agent.id && it.sessionId == row.session.id && !it.synced && !it.sendFailed })
    Row(
        Modifier.heightIn(min = 48.dp).clip(T.pill).background(T.surface).border(1.dp, T.lineSoft, T.pill)
            .clickable(role = Role.Button, onClickLabel = "Open this chat", onClick = onOpen).padding(horizontal = 16.dp, vertical = 8.dp).testTag("recent-${row.session.id}"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f, fill = false)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Carry on", color = T.text3, fontFamily = Inter, fontSize = 14.sp, maxLines = 1, softWrap = false)
                Text(app.talaria.links.WebAddress.plain(row.title), color = T.text2, fontFamily = Inter, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (run != null && run.phase.active) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (app.talaria.run.waitsForOwner(run)) StrokeIcon(Ico.alert, T.gold, 13.dp) else Spinner(T.gold, 12.dp)
                Text(app.talaria.run.rowWords(run, agentName), color = if (app.talaria.run.asksOwner(run)) T.gold else T.text3, fontFamily = Inter, fontSize = 13.sp, fontWeight = if (app.talaria.run.asksOwner(run)) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        StrokeIcon(Ico.chevronRight, T.text3, 14.dp)
    }
}

/**
 * Which agent a new chat is with: one tap, always in sight until the first message is sent (§5.3). What is wrong with an agent shows on its
 * button; how each is, is always read out. While any of them is asked, all buttons keep the words, and so the places, they had: the row moves
 * once at most, with the last answer, and for a moment after that a tap chooses nobody.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun AgentChoice(agents: List<app.talaria.data.AgentConfig>, health: Map<String, app.talaria.ui.agents.AgentStatus>, chosen: String, onPick: (String) -> Unit) {
    val asking = agents.any { a -> health[a.id].let { it == null || it.rechecking || it.reach == app.talaria.ui.agents.Reach.Checking } }
    val kept = remember { arrayOfNulls<Map<String, String>>(1) }
    val trouble = kept[0]?.takeIf { asking } ?: agents.mapNotNull { a -> // nothing for one that is online or was never heard of
        health[a.id]?.takeIf { it.reach != app.talaria.ui.agents.Reach.Online && it.reach != app.talaria.ui.agents.Reach.Checking }?.let { a.id to app.talaria.ui.agents.reachLine(a, it.copy(rechecking = false)).short }
    }.toMap()
    kept[0] = trouble
    val moved by pausedAfter(trouble)
    Row(
        // As wide as the screen at least: in the middle while they fit, else they scroll.
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp).selectableGroup().testTag("agentChoice"),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
    ) {
        val marks = remember(agents) { app.talaria.ui.common.Signatures.of(agents) }
        agents.forEach { a ->
            val on = a.id == chosen
            val status = app.talaria.ui.agents.reachLine(a, health[a.id]).short
            val shown = trouble[a.id]
            val intoView = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
            LaunchedEffect(on) { if (on) intoView.bringIntoView() }
            Row(
                Modifier.bringIntoViewRequester(intoView).heightIn(min = 48.dp).clip(T.chip)
                    .selectable(on, role = Role.RadioButton) { if (!moved) onPick(a.id) }.testTag("choose-${a.id}")
                    .padding(vertical = 4.dp).background(if (on) T.goldTint else Color.Transparent, T.chip).heightIn(min = 40.dp).padding(horizontal = 15.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                app.talaria.ui.common.Signature(marks[a.id], app.talaria.ui.agents.dotColor(a, health[a.id]), 10.dp)
                Text(a.name, color = if (on) T.text else T.text2, fontFamily = Inter, fontSize = 14.sp, fontWeight = if (on) FontWeight.SemiBold else null, maxLines = 1, softWrap = false,
                    modifier = if (shown == status) Modifier else Modifier.semantics { contentDescription = "${a.name}, $status" })
                if (shown != null) Text(shown, modifier = if (shown == status) Modifier else Modifier.clearAndSetSemantics {}, color = T.text3, fontFamily = Inter, fontSize = 12.sp, maxLines = 1, softWrap = false)
                if (on) StrokeIcon(Ico.check, T.gold, 14.dp)
            }
        }
    }
}
