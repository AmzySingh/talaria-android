package app.talaria.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.talaria.AppGraph
import app.talaria.api.SessionDto
import app.talaria.data.AgentConfig
import app.talaria.run.RunTracker
import app.talaria.ui.common.LocalLocked
import app.talaria.ui.common.LocalToaster
import app.talaria.ui.common.PillButton
import app.talaria.ui.theme.Inter
import app.talaria.ui.theme.T
import kotlinx.coroutines.launch

/**
 * The one way to archive a chat, from the list and from inside it (§7.10). If the app knows a task is running
 * there, it asks first: archiving would leave the task going out of sight.
 */
class Archiver(private val graph: AppGraph, private val actions: ChatActions) {
    private class Ask(val agent: AgentConfig, val session: SessionDto, val task: RunTracker, val hide: (Boolean) -> Unit, val done: () -> Unit, val undone: (SessionDto) -> Unit)
    private var ask by mutableStateOf<Ask?>(null)
    /** "This task is still running" is open: it covers what is beside it (a waiting send's Undo). */
    val asking: Boolean get() = ask != null

    /** [hide] takes the row away while the agent is asked, and brings it back if that fails. */
    fun archive(agent: AgentConfig, session: SessionDto, hide: (Boolean) -> Unit = {}, done: () -> Unit = {}, undone: (SessionDto) -> Unit = {}) {
        val task = graph.runs.running(agent.id, session.id)
        if (task != null) ask = Ask(agent, session, task, hide, done, undone) else now(agent, session, hide, done, undone)
    }

    private fun now(agent: AgentConfig, session: SessionDto, hide: (Boolean) -> Unit, done: () -> Unit, undone: (SessionDto) -> Unit) {
        hide(true)
        graph.scope.launch { if (actions.close(agent, session, undone)) done() else hide(false) }
    }

    // Leaving the screen must not leave this half done, so it runs in the app's own scope.
    private fun stopFirst(a: Ask) { graph.scope.launch { if (actions.stopAndArchive(a.agent, a.session, a.task, a.undone)) { a.hide(true); a.done() } } }

    @Composable
    fun Dialog() {
        val a = ask ?: return
        if (LocalLocked.current) return
        val queued = a.task.state.collectAsState().value.queued
        AlertDialog(
            onDismissRequest = { ask = null },
            containerColor = T.raised, titleContentColor = T.text, textContentColor = T.text2, shape = T.card,
            title = { Text("This task is still running", fontFamily = Inter, fontWeight = FontWeight.SemiBold, fontSize = 18.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("If you archive the chat, ${a.agent.name} carries on working out of sight, and you won't see its questions or approvals here.", fontFamily = Inter, fontSize = 15.sp)
                    if (queued != null) Text("Your queued message will still be sent if you archive anyway. If you stop the task, it goes back to the message box instead.", fontFamily = Inter, fontSize = 15.sp, modifier = Modifier.testTag("archiveQueued"))
                }
            },
            confirmButton = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton("Stop and archive", { ask = null; stopFirst(a) }, Modifier.fillMaxWidth().testTag("stopAndArchive"), filled = true, height = 48.dp)
                    PillButton("Archive anyway", { ask = null; now(a.agent, a.session, a.hide, a.done, a.undone) }, Modifier.fillMaxWidth().testTag("archiveAnyway"), height = 48.dp)
                    PillButton("Cancel", { ask = null }, Modifier.fillMaxWidth().testTag("archiveCancel"), height = 48.dp)
                }
            },
        )
    }
}

@Composable
fun rememberArchiver(graph: AppGraph): Archiver {
    val toaster = LocalToaster.current
    val a = remember { Archiver(graph, ChatActions(graph, toaster)) }
    a.Dialog()
    return a
}
