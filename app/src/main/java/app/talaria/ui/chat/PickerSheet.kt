package app.talaria.ui.chat

import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
import app.talaria.ui.agents.dotColor
import app.talaria.ui.agents.reachLine
import app.talaria.ui.common.Ico
import app.talaria.ui.common.PillButton
import app.talaria.ui.common.SectionLabel
import app.talaria.ui.common.SelectChip
import app.talaria.ui.common.Sheet
import app.talaria.ui.common.Spinner
import app.talaria.ui.common.StrokeIcon
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch

/** §5.4: agent section, model section for that agent, thinking effort, Fast, Done. */
@Composable
fun PickerSheet(
    graph: AppGraph, model: ChatModel, agents: List<AgentConfig>, health: Map<String, AgentStatus>,
    onDismiss: () -> Unit, onAskOther: (String) -> Unit,
) {
    app.talaria.ui.agents.ShowsReach(graph, agents.map { it.id }) // #203
    val options by graph.models.options.collectAsState()
    val failedModels by graph.models.failed.collectAsState()
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    var query by remember { mutableStateOf("") }
    LaunchedEffect(model.agentId) { graph.models.reloadWhileOpen(model.agentId) }
    // 1.10.0: each agent's warnings, read once as the picker opens; this picker's own, so none from an earlier read shows.
    val readiness = remember { androidx.compose.runtime.mutableStateMapOf<String, app.talaria.ui.agents.Readiness>() }
    LaunchedEffect(Unit) { agents.forEach { a -> launch { graph.health.readDetailed(a.id)?.let { readiness[a.id] = it } } } }
    val locked = !model.isNew
    val current = agents.firstOrNull { it.id == model.agentId }
    val o = options[model.agentId]
    val entries = ModelCatalog.entries(o)
    // Always first and in full, even while loading, after a failure, or when the agent didn't list it.
    val selected = ModelCatalog.selected(o, model.choice.model, model.choice.provider)
    val activeProvider = ModelCatalog.activeProvider(o, model.choice.model, model.choice.provider)
    val reasoning = entries.firstOrNull { it.model == selected.model && (activeProvider == null || it.provider == activeProvider) }?.reasoning ?: true
    // Only for a model that was chosen (not "the agent's default", which can become another one) and is known to be this chat's; while on, always, to turn it off.
    val fastOffered = ModelCatalog.fast(o, model.choice.model, activeProvider)
    val outerScroll = rememberScrollState()
    val innerScroll = rememberScrollState()

    Sheet(onDismiss) {
        // Pin Thinking effort + Done when enough vertical room remains for a usable model viewport;
        // on short screens (landscape, 2x font, keyboard visible), collapse to a single outer scroll.
        BoxWithConstraints(Modifier.fillMaxWidth().heightIn(max = 620.dp)) {
            val roomPx = constraints.maxHeight
            val minBodyPx = with(LocalDensity.current) { PICKER_BODY_MIN.roundToPx() }
            SubcomposeLayout(Modifier.fillMaxWidth().verticalScroll(outerScroll).testTag("pickerBody")) { c ->
                val loose = c.copy(minHeight = 0, maxHeight = Constraints.Infinity)
                val footer = subcompose("footer") {
                    Column(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("pickerFooter"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.fillMaxWidth().height(1.dp).background(T.lineSoft))
                        if (reasoning) {
                            app.talaria.ui.common.ButtonRow(Modifier.padding(horizontal = 4.dp).selectableGroup(), 8.dp) {
                                Text("Thinking effort", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp, end = 8.dp))
                                // Nothing chosen: nothing is sent, and the agent uses its own setting.
                                listOf(null to "Agent's own", "low" to "Low", "medium" to "Medium", "high" to "High").forEach { (v, label) ->
                                    SelectChip(label, model.choice.effort == v, { model.pickEffort(v) })
                                }
                            }
                        }
                        if (model.choice.fast || fastOffered == true && model.choiceKnown) app.talaria.ui.common.SwitchRow("Fast", if (fastOffered == false) "Not offered for this model now, so it isn't sent." else "Quicker answers. May cost more.", model.choice.fast, "fastSwitch", model::pickFast)
                        PillButton("Done", onDismiss, filled = true, shape = T.row, height = 50.dp, modifier = Modifier.fillMaxWidth().testTag("pickerDone"), fontSize = 15f)
                    }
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
                        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SectionLabel("Agent", Modifier.padding(horizontal = 4.dp))
                            val marks = remember(agents) { app.talaria.ui.common.Signatures.of(agents) }
                            agents.forEach { a ->
                                val sel = a.id == model.agentId
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 60.dp).alpha(if (locked && !sel) (if (T.palette.light) T.palette.fade else 0.45f) else 1f).clip(T.row)
                                        .background(if (sel) T.chosen else Color.Transparent)
                                        .border(1.dp, if (sel) T.goldBorder else T.lineCard, T.row)
                                        .selectable(sel, enabled = !locked || sel, role = Role.RadioButton) { if (!locked) model.pickAgent(a.id) }
                                        .padding(horizontal = 12.dp, vertical = 10.dp).testTag("agent-${a.id}"),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    app.talaria.ui.common.Signature(marks[a.id], dotColor(a, health[a.id]), 14.dp)
                                    Column(Modifier.weight(1f)) {
                                        Text(a.name, color = T.text, fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                        Text("${hostOf(a.baseUrl)} · ${reachLine(a, health[a.id]).short}", color = T.text3, fontFamily = Inter, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        readiness[a.id]?.warnings?.takeIf { it.isNotEmpty() }?.let { w ->
                                            Text(w.joinToString(" · "), color = T.gold, fontFamily = Inter, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("agentWarning-${a.id}"))
                                        }
                                    }
                                    if (sel) StrokeIcon(Ico.check, T.gold, 18.dp)
                                }
                            }
                            val others = if (locked && current != null) agents.filter { it.id != current.id } else emptyList()
                            if (others.isNotEmpty() && current != null) {
                                Column(Modifier.padding(horizontal = 4.dp, vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("This chat lives on ${current.name}.", color = T.text3, fontFamily = Inter, fontSize = 13.sp)
                                    if (others.size == 1) {
                                        val other = others.single()
                                        PillButton("Ask ${other.name} instead", { onAskOther(other.id) }, height = 48.dp, fontSize = 13f, modifier = Modifier.testTag("askOther-${other.id}"))
                                    } else {
                                        Text("Ask another agent instead", color = T.text2, fontFamily = Inter, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                        app.talaria.ui.common.ButtonRow(gap = 8.dp) {
                                            others.forEach { other ->
                                                Row(
                                                    Modifier.heightIn(min = 48.dp).clip(T.chip)
                                                        .border(1.dp, T.lineStrong, T.chip)
                                                        .clickable(role = Role.Button, onClickLabel = "Start a new chat with ${other.name}") { onAskOther(other.id) }
                                                        .padding(horizontal = 14.dp, vertical = 8.dp)
                                                        .testTag("askOther-${other.id}"),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    app.talaria.ui.common.Signature(marks[other.id], dotColor(other, health[other.id]), 12.dp)
                                                    Text(other.name, color = T.text, fontFamily = Inter, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                SectionLabel("Model on ${current?.name ?: ""}", Modifier.padding(horizontal = 4.dp).weight(1f))
                                Text(
                                    if (refreshing) "Refreshing…" else "Refresh models", color = T.text3, fontFamily = Inter, fontSize = 12.5.sp,
                                    modifier = Modifier.clip(T.chip).clickable(enabled = !refreshing, role = Role.Button) {
                                        refreshing = true
                                        scope.launch { graph.models.load(model.agentId, refresh = true); refreshing = false }
                                    }.heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 8.dp),
                                )
                            }
                            Column(
                                Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(T.row).background(T.chosen).border(1.dp, T.goldBorder, T.row)
                                    .semantics(mergeDescendants = true) {}
                                    .padding(horizontal = 12.dp, vertical = 10.dp).testTag("currentModel"),
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(selected.model ?: "Agent’s default model", color = T.text, fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                val note = listOfNotNull("Default".takeIf { selected.isDefault && selected.model != null }, selected.providerName).joinToString(" · ")
                                if (note.isNotEmpty()) Text(note, color = T.text3, fontFamily = Inter, fontSize = 13.sp)
                            }
                            if (o == null && model.agentId in failedModels) {
                                Text("Couldn't load the models from ${current?.name ?: "this agent"}. Tap Refresh models to try again. Sending still uses the chat's model.",
                                    color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, modifier = Modifier.padding(horizontal = 4.dp))
                            } else if (o == null) {
                                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { Spinner(T.text3, 16.dp) }
                            } else if (entries.isEmpty()) {
                                Text("This agent didn't list any models." + if (selected.isDefault) " It will use its default." else "", color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, modifier = Modifier.padding(horizontal = 4.dp))
                            } else {
                                // Agents with many providers list dozens of models: a search box finds one fast.
                                if (entries.size > SEARCH_FROM) {
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 44.dp).background(T.surface2, T.small).border(1.dp, T.lineSoft, T.small)
                                            .padding(start = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(Modifier.weight(1f).padding(end = if (query.isEmpty()) 12.dp else 0.dp), contentAlignment = Alignment.CenterStart) {
                                            if (query.isEmpty()) Text("Search models", color = T.placeholder, fontFamily = Inter, fontSize = 14.5.sp, modifier = Modifier.clearAndSetSemantics { })
                                            androidx.compose.foundation.text.BasicTextField(
                                                query, { query = it }, singleLine = true,
                                                textStyle = androidx.compose.ui.text.TextStyle(fontFamily = Inter, fontSize = 14.5.sp, color = T.text),
                                                cursorBrush = androidx.compose.ui.graphics.SolidColor(T.gold),
                                                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Search models" }.testTag("modelSearch"),
                                            )
                                        }
                                        if (query.isNotEmpty()) app.talaria.ui.common.IconTap(onClick = { query = "" }, label = "Clear search", modifier = Modifier.testTag("clearModelSearch")) {
                                            app.talaria.ui.common.StrokeIcon(app.talaria.ui.common.Ico.cross, T.text3, 14.dp)
                                        }
                                    }
                                }
                                val q = query.trim()
                                val shown = if (q.isEmpty()) entries else entries.filter { it.model.contains(q, true) || it.providerName.contains(q, true) }
                                if (shown.isEmpty()) Text("No model matches “$q”.", color = T.text3, fontFamily = Inter, fontSize = 13.5.sp, modifier = Modifier.padding(4.dp))
                                val byProvider = shown.groupBy { it.provider }
                                val single = byProvider.size == 1 || q.isNotEmpty()
                                byProvider.entries.forEachIndexed { idx, (prov, list) ->
                                    val chosenHere = selected.model != null && activeProvider == prov && list.any { it.model == selected.model }
                                    val stays = idx == 0 || chosenHere // always open: its heading isn't a button
                                    val open = single || stays || expanded[prov] == true
                                    if (!single) {
                                        Box(
                                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small)
                                                .then(if (stays) Modifier.semantics { heading() } else Modifier.clickable(role = Role.Button) { expanded[prov] = !open }.semantics { stateDescription = if (open) "Expanded" else "Collapsed" })
                                                .padding(horizontal = 12.dp),
                                            contentAlignment = Alignment.CenterStart,
                                        ) {
                                            Text(list.first().providerName + if (!open) " · ${list.size}" else "", color = T.text3, fontFamily = Inter, fontSize = 12.5.sp)
                                        }
                                    }
                                    ModelCatalog.statusLine(o, prov)?.let { line ->
                                        Text(if (single && (byProvider.size > 1 || q.isNotEmpty())) "${list.first().providerName}: $line" else line, color = T.text3, fontFamily = Inter, fontSize = 12.5.sp, modifier = Modifier.padding(horizontal = 12.dp).testTag("limit-$prov"))
                                    }
                                    if (open) Column(Modifier.selectableGroup().testTag("provider-$prov")) {
                                        list.forEach { e ->
                                            val sel = selected.model != null && activeProvider == e.provider && e.model == selected.model
                                            Row(
                                                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(T.small).background(if (sel) T.chosenRow else Color.Transparent)
                                                    .selectable(selected = sel, role = Role.RadioButton) { model.pickModel(e.model, e.provider) }.padding(horizontal = 12.dp)
                                                    .testTag("model-${e.model}"),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Text(ModelCatalog.shortName(e.model), color = T.text, fontFamily = Inter, fontSize = 15.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                if (sel) StrokeIcon(Ico.check, T.gold, 18.dp, Modifier.testTag("modelCheck-${e.model}"))
                                            }
                                        }
                                    }
                                }
                            }
                        }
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

fun hostOf(url: String): String {
    val host = url.substringAfter("://").substringBefore('/').substringBefore(':')
    return if (host.all { it.isDigit() || it == '.' }) host else host.substringBefore('.')
}

private const val SEARCH_FROM = 12
private val PICKER_BODY_MIN = 160.dp
