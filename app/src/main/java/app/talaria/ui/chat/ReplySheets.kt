package app.talaria.ui.chat

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.talaria.AppGraph
import app.talaria.chat.ChatModel
import app.talaria.data.AgentConfig
import app.talaria.history.Turn
import app.talaria.run.RunTracker
import app.talaria.run.RunUi
import app.talaria.ui.common.LocalToaster

/** What the buttons of a reply open: its details, its recorded changes, a second opinion, its steps and what they gave. */
@Composable
internal fun ReplySheets(
    graph: AppGraph, model: ChatModel, agents: List<AgentConfig>, agent: AgentConfig?, live: List<Pair<RunTracker, RunUi>>, turns: List<Turn>, beside: ProjectBeside?, over: MutableState<ChatOverlay?>,
    onAskOther: (agentId: String, prefill: String?) -> Unit,
) {
    var overlay by over
    val toaster = LocalToaster.current
    // Kept while one of its files is open: closing that goes back to the same place in the list.
    val changesAt = remember(overlay is ChatOverlay.Changes || overlay is ChatOverlay.Change) { LazyListState() }
    (overlay as? ChatOverlay.Details)?.let { ReplyDetailsSheet(it.details) { overlay = null } }
    (overlay as? ChatOverlay.Changes)?.let { o -> ChangesSheet(o.changes, onOpen = { overlay = ChatOverlay.Change(it, o.changes) }, onDismiss = { overlay = null }, state = changesAt) }
    (overlay as? ChatOverlay.Change)?.let { o -> ChangeSheet(o.change, agent?.name ?: "the agent", onCopied = { toaster.show("Copied") }, onDismiss = { overlay = ChatOverlay.Changes(o.from) }, from = o.from, onGo = { overlay = ChatOverlay.Change(it, o.from) }) }
    (overlay as? ChatOverlay.Opinion)?.let { o ->
        /** Once, however fast it is tapped, and only to an agent that is still there. */
        fun once(to: String, go: () -> Unit) { if (overlay === o && !graph.locked.value && graph.agents.value.any { it.id == to }) { overlay = null; go() } }
        SecondOpinionSheet(o.ask, agents, agent, beside?.let { b -> ProjectBeside(b.name, b.chat) { text -> once(b.chat.agentId) { b.put(text) } } },
            onNew = { a, text, justQuestion -> once(a) { onAskOther(a, text); if (justQuestion && o.ask.hadFiles) toaster.explain(NOT_INCLUDED) } }, onDismiss = { overlay = null })
    }
    (overlay as? ChatOverlay.FullStep)?.let { o -> val step = o.step
        val (text, cutFrom) = remember(step, model.history) { model.stepOutput(step) }
        val row = remember(step, model.history) { model.stepRow(step) }
        StepOutputSheet(step, text, cutFrom, agent?.name ?: "the agent", onCopied = { toaster.show("Copied") }, onDismiss = { overlay = o.from }, row = row, find = (o.from as? ChatOverlay.Results)?.ask?.words.orEmpty().trim())
    }
    // READ-2: kept while one of its steps is open in full, as the list of changes is.
    val stepsAt = remember(overlay is ChatOverlay.Steps || (overlay as? ChatOverlay.FullStep)?.from is ChatOverlay.Steps) { LazyListState() }
    (overlay as? ChatOverlay.Steps)?.let { o ->
        val now = stepsNow(model, turns, o.ask, last = live.isEmpty())
        StepsSheet(now, o.failedOnly, onFailedOnly = { overlay = o.copy(failedOnly = it) }, isStepOpen = { model.stepIsOpen(now.turn, it) }, onToggleStep = { model.toggleStep(now.turn, it) },
            onShowAll = { overlay = ChatOverlay.FullStep(it, o) }, onDismiss = { overlay = null }, state = stepsAt)
    }
    // #117 (7): the matching lines of that task's step results, from what the phone has; a step opens in full as from the log.
    (overlay as? ChatOverlay.Results)?.ask?.let { a ->
        MatchingResultsSheet(a, output = { model.stepOutput(it) }, onOpen = { overlay = ChatOverlay.FullStep(it, ChatOverlay.Results(a)) }, onDismiss = { overlay = null })
    }
}

internal const val NOT_INCLUDED = "What you attached isn't included. Add it again if it's needed."
