package app.talaria.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.chat.ChatModel
import app.talaria.chat.ModelCatalog
import app.talaria.data.AgentConfig
import app.talaria.ui.agents.AgentStatus
import app.talaria.ui.agents.Readiness
import app.talaria.ui.agents.ShowsReach
import app.talaria.ui.agents.dotColor
import app.talaria.ui.agents.reachLine
import app.talaria.ui.common.ButtonRow
import app.talaria.ui.common.Ico
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.SectionLabel
import app.talaria.ui.common.SelectChip
import app.talaria.ui.common.Sheet
import app.talaria.ui.common.Signature
import app.talaria.ui.common.Signatures
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.common.SwitchRow
import app.talaria.ui.common.Warning
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch

/** §5.4: (in a new chat the agents,) the models used last, all of the agent's, whom else to ask, thinking, Fast, Done. */
@Composable
fun PickerSheet(
    graph: AppGraph, model: ChatModel, agents: List<AgentConfig>, health: Map<String, AgentStatus>,
    onDismiss: () -> Unit, onAskOther: (String) -> Unit,
) {
    ShowsReach(graph, agents.map { it.id }) // #203
    val options by graph.models.options.collectAsState()
    val failedModels by graph.models.failed.collectAsState()
    val scope = rememberCoroutineScope()
    // What was done with the list of models: kept here, as the app lock takes the sheet away and brings it back.
    var refreshing by remember { mutableStateOf(false) }
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    /** The agent whose list a tap on Refresh couldn't read: the old one still shows. */
    var notRefreshed by remember { mutableStateOf<String?>(null) }
    val query = remember(model.agentId) { mutableStateOf("") }
    LaunchedEffect(model.agentId) { graph.models.reloadWhileOpen(model.agentId) }
    // 1.10.0: each agent's warnings, read once as the picker opens; this picker's own, so none from an earlier read shows.
    val readiness = remember { mutableStateMapOf<String, Readiness>() }
    LaunchedEffect(Unit) { agents.forEach { a -> launch { graph.health.readDetailed(a.id)?.let { readiness[a.id] = it } } } }
    val locked = !model.isNew
    val current = agents.firstOrNull { it.id == model.agentId }
    val listed = ListedModels(options[model.agentId], model.choice)
    val outerScroll = rememberScrollState()
    val innerScroll = rememberScrollState()

    Sheet(onDismiss) {
        // Pin Thinking + Done when enough vertical room remains for a usable model viewport;
        // on short screens (landscape, 2x font, keyboard visible), collapse to a single outer scroll.
        BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = 620.dp)) {
            val roomPx = constraints.maxHeight
            val minBodyPx = with(LocalDensity.current) { PICKER_BODY_MIN.roundToPx() }
            SubcomposeLayout(Modifier.fillMaxWidth().verticalScroll(outerScroll).testTag("pickerBody")) { c ->
                val loose = c.copy(minHeight = 0, maxHeight = Constraints.Infinity)
                val footer = subcompose("footer") {
                    PickerFooter(model, listed, onDismiss) { if (locked) OtherAgents(current, agents, onAskOther) }
                }.first().measure(loose)
                val left = roomPx - footer.height
                val pin = roomPx != Constraints.Infinity && left >= minBodyPx
                val body = subcompose("body") {
                    Column(
                        Modifier.fillMaxWidth()
                            .then(if (pin) Modifier.verticalScroll(innerScroll) else Modifier)
                            .testTag("pickerScroll"),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (locked) Column(Modifier.padding(horizontal = 4.dp)) {
                            Text("Model for this chat", color = T.text, fontFamily = Inter, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                            Warnings(model.agentId, readiness[model.agentId])
                        }
                        if (!locked) AgentRows(agents, model.agentId, health, readiness, model::pickAgent)
                        val recent = ModelCatalog.recent(listed.options, current?.recent.orEmpty())
                        if (recent.isNotEmpty()) RecentModels(recent, model, listed.activeProvider, onDismiss)
                        AllModels(
                            listed, current?.name, failed = model.agentId in failedModels, notRefreshed = notRefreshed == model.agentId, refreshing, expanded, query,
                            onRefresh = {
                                refreshing = true; notRefreshed = null
                                val asked = model.agentId
                                scope.launch { graph.models.load(asked, refresh = true); refreshing = false; notRefreshed = asked.takeIf { it in graph.models.failed.value } }
                            },
                            onPick = { model.pickModel(it.model, it.provider) },
                        )
                    }
                }.first().measure(if (pin) c.copy(minHeight = 0, maxHeight = left) else loose)
                layout(c.maxWidth, body.height + footer.height) {
                    body.place(0, 0)
                    footer.place(0, body.height)
                }
            }
        }
    }
}

/** [others]: whom else to ask. */
@Composable
private fun PickerFooter(model: ChatModel, listed: ListedModels, onDismiss: () -> Unit, others: @Composable () -> Unit) {
    // Only for a model that was chosen (not "the agent's default", which can become another one) and is known to be this chat's; while on, always, to turn it off.
    val fastOffered = ModelCatalog.fast(listed.options, model.choice.model, listed.activeProvider)
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("pickerFooter"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(T.lineSoft))
        others()
        if (listed.reasoning) {
            ButtonRow(Modifier.padding(horizontal = 4.dp).selectableGroup(), 8.dp) {
                Text("Thinking", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(top = 14.dp, end = 8.dp))
                // Nothing chosen: nothing is sent, and the agent uses its own setting.
                LEVELS.forEach { (v, label) ->
                    SelectChip(label, model.choice.effort == v, { model.pickEffort(v) }, height = 48.dp)
                }
            }
        }
        if (model.choice.fast || fastOffered == true && model.choiceKnown) SwitchRow(
            "Fast", if (fastOffered == false) "Not offered for this model now, so it isn't sent." else "Quicker answers. May cost more.",
            model.choice.fast, "fastSwitch", model::pickFast,
        )
        PillButton("Done", onDismiss, filled = true, shape = T.row, height = 50.dp, modifier = Modifier.fillMaxWidth().testTag("pickerDone"), fontSize = 15f)
    }
}

/** A new chat's agent, to choose. */
@Composable
private fun AgentRows(agents: List<AgentConfig>, chosen: String, health: Map<String, AgentStatus>, readiness: Map<String, Readiness>, onPick: (String) -> Unit) {
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionLabel("Agent", Modifier.padding(horizontal = 4.dp))
        val marks = remember(agents) { Signatures.of(agents) }
        agents.forEach { a ->
            val sel = a.id == chosen
            Row(
                Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(T.row)
                    .background(if (sel) T.chosen else Color.Transparent)
                    .border(1.dp, if (sel) T.goldBorder else T.lineCard, T.row)
                    .selectable(sel, role = Role.RadioButton) { onPick(a.id) }
                    .padding(horizontal = 12.dp, vertical = 10.dp).testTag("agent-${a.id}"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Signature(marks[a.id], dotColor(a, health[a.id]), 14.dp)
                Column(Modifier.weight(1f)) {
                    Text(a.name, color = T.text, fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text("${hostOf(a.baseUrl)} · ${reachLine(a, health[a.id]).short}", color = T.text3, fontFamily = Inter, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Warnings(a.id, readiness[a.id])
                }
                if (sel) StrokeIcon(Ico.check, T.gold, 18.dp)
            }
        }
    }
}

/** WRITE-4: one tap, model and thinking together, and the sheet closes. Under All models it stays open. */
@Composable
private fun RecentModels(recent: List<ModelCatalog.Companion.Recent>, model: ChatModel, activeProvider: String?, onDismiss: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SectionLabel("Recent", Modifier.padding(horizontal = 4.dp))
        Column(Modifier.selectableGroup().testTag("recentModels")) {
            recent.forEachIndexed { i, r ->
                val on = model.choiceKnown && model.choice.model == r.choice.model && activeProvider == r.choice.provider && (!r.reasoning || model.choice.effort == r.choice.effort)
                val level = if (r.reasoning) LEVELS.firstOrNull { it.first == r.choice.effort }?.second ?: r.choice.effort else null
                val after = listOfNotNull(level, r.providerName).joinToString("") { " · $it" }
                if (i > 0) ModelDivider()
                ModelRow(ModelCatalog.shortName(r.choice.model!!), after, on, Modifier.testTag("recent-$i")) { model.pickRecent(r.choice); onDismiss() }
            }
        }
    }
}

private val LEVELS = listOf(null to "Agent's own", "low" to "Low", "medium" to "Medium", "high" to "High")

@Composable
private fun Warnings(agent: String, r: Readiness?) {
    r?.warnings?.takeIf { it.isNotEmpty() }?.let { w ->
        Warning(w.joinToString(" · "), Modifier.testTag("agentWarning-$agent"), maxLines = 2)
    }
}

/** A chat stays with its agent: another one is asked in a chat of its own. */
@Composable
private fun OtherAgents(current: AgentConfig?, agents: List<AgentConfig>, onAskOther: (String) -> Unit) {
    val others = agents.filter { it.id != current?.id }
    if (current == null || others.isEmpty()) return
    ButtonRow(Modifier.padding(horizontal = 4.dp), 0.dp) {
        Text("This chat is with ${current.name}.", color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, modifier = Modifier.heightIn(min = 48.dp).wrapContentHeight().padding(end = 6.dp))
        others.forEach { o ->
            Text("Ask ${o.name} instead", color = T.gold, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.heightIn(min = 48.dp).clip(T.small).clickable(role = Role.Button, onClickLabel = "Start a new chat with ${o.name}") { onAskOther(o.id) }
                    .wrapContentHeight().padding(horizontal = 6.dp).testTag("askOther-${o.id}"))
        }
    }
}

fun hostOf(url: String): String {
    val host = url.substringAfter("://").substringBefore('/').substringBefore(':')
    return if (host.all { it.isDigit() || it == '.' }) host else host.substringBefore('.')
}

private val PICKER_BODY_MIN = 160.dp
