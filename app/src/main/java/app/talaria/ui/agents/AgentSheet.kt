package app.talaria.ui.agents

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.api.ApiException
import app.talaria.api.ModelOptions
import app.talaria.api.Toolset
import app.talaria.chat.ModelCatalog
import app.talaria.data.AgentConfig
import app.talaria.ui.common.Sheet
import app.talaria.ui.common.SheetItem
import app.talaria.ui.common.Spinner
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** What an agent's providers report about their allowance (a limit reached, else how much is spent), one line each. */
fun limitLines(o: ModelOptions?): List<String> = o?.providers.orEmpty().filter { it.authenticated }.mapNotNull { p -> ModelCatalog.statusLine(o, p.slug)?.let { "${p.name ?: p.slug}: $it" } }

fun toolWords(t: Toolset): String = when { !t.enabled -> "Off"; !t.configured -> "On · needs a key"; else -> "On" }

/** What an agent is doing, read when this is opened and never in between. Nothing here changes anything. */
@Composable
fun AgentSheet(graph: AppGraph, agent: AgentConfig, onJobs: () -> Unit, onEdit: () -> Unit, onDismiss: () -> Unit) {
    val agents by graph.agents.collectAsState()
    var status by remember { mutableStateOf<AgentStatus?>(null) }
    var ready by remember { mutableStateOf<Readiness?>(null) }
    var limits by remember { mutableStateOf<List<String>>(emptyList()) }
    var showTools by remember { mutableStateOf(false) }
    LaunchedEffect(agent.id) {
        coroutineScope {
            launch { graph.health.refresh(listOf(agent.id)); status = graph.health.status.value[agent.id] }
            launch { ready = graph.health.readDetailed(agent.id) }
            launch { limits = limitLines(graph.models.look(agent.id)) }
        }
    }
    Sheet(onDismiss) {
        Column(Modifier.heightIn(max = 620.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                app.talaria.ui.common.Signature(remember(agents) { app.talaria.ui.common.Signatures.of(agents) }[agent.id], dotColor(agent, status), 13.dp)
                Text(agent.name, color = T.text, fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            }
            val words = listOfNotNull(
                reachLine(agent, status).short,
                status?.version?.takeIf { it.isNotBlank() }?.let { "Hermes $it" },
                // 1.10.0: the tasks Hermes's API is working on now, not `active_agents` (a status file app tasks don't update).
                ready?.running?.let { if (it == 0) "Idle" else if (it == 1) "1 task running" else if (it > 1) "$it tasks running" else null }?.takeIf { status?.reach == Reach.Online },
            ) + limits
            Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp).testTag("agentStatus").semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ready?.warnings.orEmpty().forEach { Text(it, color = T.gold, fontFamily = Inter, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("agentWarning")) }
                words.forEach { Text(it, color = T.text2, fontFamily = Inter, fontSize = 14.5.sp) }
            }
            if (status?.reach == Reach.KeyRejected) SheetItem("Edit agent", onClick = onEdit)
            SheetItem("Scheduled jobs", onClick = onJobs)
            if (!showTools) SheetItem("Tools") { showTools = true } else Tools(graph, agent)
        }
    }
}

@Composable
private fun Tools(graph: AppGraph, agent: AgentConfig) {
    var list by remember { mutableStateOf<List<Toolset>?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(agent.id) {
        try { list = (graph.client(agent.id) ?: run { failed = "Couldn't read the tools from ${agent.name}."; return@LaunchedEffect }).toolsets().data.sortedBy { !it.enabled } } catch (e: ApiException) {
            failed = when (e.kind) {
                ApiException.Kind.Unauthorized -> "${agent.name} rejected the key."
                ApiException.Kind.NotFound -> "${agent.name} doesn't say which tools it has."
                else -> "Couldn't read the tools from ${agent.name}."
            }
        }
    }
    Text("Tools", color = T.text3, fontFamily = Inter, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp))
    when {
        failed != null -> Text(failed!!, color = T.text2, fontFamily = Inter, fontSize = 14.5.sp, modifier = Modifier.padding(horizontal = 14.dp).testTag("toolsFailed"))
        list == null -> Row(Modifier.padding(14.dp)) { Spinner(T.text3, 16.dp) }
        list!!.isEmpty() -> Text("${agent.name} lists no tools.", color = T.text2, fontFamily = Inter, fontSize = 14.5.sp, modifier = Modifier.padding(horizontal = 14.dp))
        else -> list!!.forEach { t ->
            app.talaria.ui.common.ButtonRow(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = 14.dp, vertical = 5.dp).testTag("tool-${t.name}"), 12.dp) {
                Text(t.label?.takeIf { it.isNotBlank() } ?: t.name, color = T.text, fontFamily = Inter, fontSize = 14.5.sp)
                Text(toolWords(t), color = T.text3, fontFamily = Inter, fontSize = 14.5.sp)
            }
        }
    }
}
