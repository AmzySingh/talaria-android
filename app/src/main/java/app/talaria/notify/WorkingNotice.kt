package app.talaria.notify

import app.talaria.data.AgentConfig
import app.talaria.run.RunError
import app.talaria.run.RunPhase
import app.talaria.run.RunRegistry
import app.talaria.run.askWords
import app.talaria.run.asksOwner
import app.talaria.run.waitsForOwner
import app.talaria.ui.chat.liveLineText
import app.talaria.ui.common.tasksWords
import kotlinx.coroutines.flow.StateFlow

/** What the working notice says of the tasks under way (§8). The service posts it ([RunService]). */
class WorkingNotice(private val runs: RunRegistry, private val agents: StateFlow<List<AgentConfig>>, private val names: ChatNames) {
    /**
     * As the service counts working: a task parked or after a restart waits for the owner, not the agent. One task: its state and
     * chat, then the agent and its step (in the chat's own words), and Stop. Several: how many need the owner and how many work,
     * with the oldest one's clock. With app lock on, [Notifier.Working.shown] keeps it generic.
     */
    fun now(): Notifier.Working {
        val retrying = runs.trackers.value.filter { it.isRetryingCompression }.mapTo(HashSet()) { it.localId }
        val live = runs.states.value.filter {
            it.outcome == null && !it.sendFailed &&
                (it.runId != null || it.error is RunError.Compressing || it.localId in retrying) &&
                !it.parked && it.phase != RunPhase.Unknown
        }
        val agentNames = live.mapNotNull { r -> agents.value.firstOrNull { it.id == r.agentId }?.name }.distinct()
        val first = live.firstOrNull()
        val oldest = live.filter { it.startedAtMs > 0 }.minOfOrNull { it.startedAtMs } ?: 0
        // No task at work yet, or not any more, but the service still runs for one: being sent, or its reply being fetched.
        if (live.isEmpty()) runs.states.value.firstOrNull { pending(it) }?.let { s ->
            val name = agents.value.firstOrNull { it.id == s.agentId }?.name ?: return@let
            return Notifier.Working(
                if (s.outcome == null) "Sending to $name…" else "Getting the reply from $name…",
                "$name is restarting".takeIf { s.outcome == null && s.error is RunError.Restarting }, s.startedAtMs, s.agentId, s.sessionId)
        }
        return when {
            agentNames.isEmpty() || first == null -> Notifier.Working("Talaria")
            // A tap shows all of them, not the first one's chat. In the words of the bar and the sheet it opens. Changes only as a
            // task starts or stops waiting, or ends.
            live.size > 1 -> live.filter { asksOwner(it) }.let { asking ->
                Notifier.Working(tasksWords(live), asking.singleOrNull()?.let { "${names.chat(it.agentId, it.sessionId, it.userText)} is waiting" },
                    startedAtMs = oldest, tasks = true, needsYou = asking.isNotEmpty())
            }
            else -> {
                val name = agentNames.first()
                val title = names.chat(first.agentId, first.sessionId, first.userText)
                val isCompressing = first.error is RunError.Compressing || (first.runId == null && first.localId in retrying)
                val asks = asksOwner(first)
                val waited = !asks && waitsForOwner(first) // when the connection was lost: not working either
                val state = if (asks) askWords(first) else if (waited) "Reconnecting" else if (first.stopping) "Stopping" else "Working"
                val step = if (asks) "$name is waiting for you" else if (waited) "$name was waiting for you" else if (first.stopping) name
                    else shortened(name + " · " + if (isCompressing) "Shortening this chat…" else liveLineText(first), 80)
                val address = runs.trackers.value.firstOrNull { it.localId == first.localId }?.address
                val stop = if (address != null && first.sessionId != null && !first.stopping) {
                    if (isCompressing) Notifier.Stop(address, first.runId.orEmpty(), title, localId = first.localId, cancel = true)
                    else first.runId?.let { Notifier.Stop(address, it, title, localId = first.localId) }
                } else null
                Notifier.Working("$state · $title", step, oldest, first.agentId, first.sessionId, stop, needsYou = asks)
            }
        }
    }
}
