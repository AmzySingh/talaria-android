package app.talaria.chat

import androidx.compose.runtime.mutableStateMapOf
import app.talaria.AppGraph
import app.talaria.api.ApiException
import app.talaria.run.Failure
import app.talaria.run.ModelLimit
import app.talaria.run.RunTracker
import app.talaria.ui.chat.LOAD_POLL_MS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Working tasks of a chat that say nothing: for how long, what the agent itself reports that may explain it (a limit, other tasks, a model
 * being loaded), and the words for it. Hermes doesn't say why, so nothing is guessed.
 */
class QuietTasks(private val graph: AppGraph, private val chat: WhichChat) {
    /** By task: minutes without a sign from it; 0 = a little while. */
    private val silent = mutableStateMapOf<String, Int>()
    private val looks = HashMap<String, Int>()
    /** The limit the agent reported when the task was sent: the same one later is old news. */
    private val limitBefore = HashMap<String, String?>()
    /**
     * #54: the agent had several tasks in progress when this one went quiet, so replies may be slower. Looked at once per task.
     * Hermes's live count of what its API works on (queued, running, waiting for an approval, stopping) is said as it is:
     * this task may or may not still be one of them, so no "other" tasks are counted. Said only for the silence it was seen in.
     */
    private val inProgress = mutableStateMapOf<String, Int>()
    /** Agents whose `/switch/status` answered anything but a status (404, unreachable): not asked again while this chat is open. */
    private val noSwitch = HashSet<String>()

    // ---- what the agent reported when a task was sent

    /** What is reported now about [provider], for [sentUnder]. */
    fun limitNow(provider: String?): String? = ModelCatalog.limit(graph.models.options.value[chat.agentId], provider)?.raw
    fun sentUnder(task: String, limit: String?) { limitBefore[task] = limit }
    /** The same for a task sent elsewhere, once it is known what it goes out with. */
    fun sentElsewhere(t: RunTracker) {
        if (!t.asksModel && t.localId !in limitBefore) limitBefore[t.localId] = ModelCatalog.limitOf(t.state.value, graph.models.options.value[chat.agentId])?.raw
    }

    // ---- the silence

    fun end(task: String) { silent.remove(task) }
    suspend fun watch(task: String) {
        silent.remove(task); inProgress.remove(task) // a silence begun again: what was seen in the last one isn't news
        delay(10_000); silent[task] = 0; look(task); lookBusy(task)
        delay(50_000); look(task)
        delay(60_000)
        var min = 2
        while (true) { silent[task] = min++; delay(60_000) }
    }

    /** At most twice per task: asking makes Hermes ask its provider. */
    private suspend fun look(task: String) {
        val n = looks[task] ?: 0
        if (n < 2) { looks[task] = n + 1; graph.models.look(chat.agentId) }
    }
    /** Whether the limits are to be asked for now that [task] has failed: once, as the reset time is only there. */
    fun lookAtEnd(task: String): Boolean = looks.put("end-$task", 1) == null

    private suspend fun lookBusy(task: String) {
        if (task in graph.busyLooked) return
        val h = try { graph.client(chat.agentId)?.healthDetailed() } catch (_: ApiException) { null } ?: return
        graph.busyLooked += task // an answered look counts, with or without the count in it
        val n = h.activeApiRuns ?: return
        if (n > 1 && silent.containsKey(task)) inProgress[task] = n
    }

    /** What to say about the silence, and whether to offer Stop. */
    fun words(task: String, limit: ModelLimit?): Pair<String, Boolean>? {
        val min = silent[task] ?: return null
        val new = limit != null && (looks[task] ?: 0) > 0 && limit.raw != limitBefore[task]
        return when {
            new && limit!!.resetsAtMs != null -> "${limit.provider}'s limit is reached until ${Failure.moment(limit.resetsAtMs)}. Stop to choose another model." to true
            new -> "${limit!!.provider} reports a limit. Stop to choose another model." to true
            inProgress[task] != null && min < 2 -> "${chat.agent?.name ?: "The agent"} has ${inProgress[task]} tasks in progress, so replies may be slower." to false
            min >= 2 -> ("No reply yet ($min min)." + (limit?.let { " ${it.provider} reported a limit earlier." } ?: "")) to false
            else -> null
        }
    }

    // ---- a model being loaded (#142)

    /**
     * While a task only thinks, asks the agent's model switcher every [LOAD_POLL_MS]; [onLoading] gets the label of the
     * model being loaded, or null. Only for a provider with its own address ([ModelCatalog.switchable]); the first answer that
     * isn't a status ends it for good, and the line stays as it was.
     */
    suspend fun watchLoad(provider: String?, onLoading: (String?) -> Unit) {
        val id = chat.agentId
        if (id in noSwitch || !ModelCatalog.switchable(graph.models.options.value[id], provider)) return
        val client = graph.client(id) ?: return
        while (true) {
            val status = try { client.switchStatus() } catch (e: CancellationException) { throw e } catch (_: Exception) { noSwitch += id; onLoading(null); return }
            onLoading(status.loading?.takeIf { it.isNotBlank() }?.let(ModelCatalog::loadLabel))
            delay(LOAD_POLL_MS)
        }
    }
}
