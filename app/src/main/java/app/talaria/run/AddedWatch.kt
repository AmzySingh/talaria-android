package app.talaria.run

import app.talaria.api.ApiException
import app.talaria.api.HermesClient
import app.talaria.api.MessageDto
import app.talaria.history.AddedRows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What was added to a running task (#223): whether the agent has read it yet, and what became of it when the task is over. */
internal class AddedWatch(
    private val state: MutableStateFlow<RunUi>,
    private val client: () -> HermesClient,
    private val host: RunHost,
    private val timing: Timing,
    private val scope: CoroutineScope,
    /** Saves what [state] has of it, unless the task has been let go of. */
    private val save: suspend () -> Unit,
) {
    /** How far the agent's clock is ahead of the phone's, as its stream last said; null: not known. */
    var agentAheadMs: Long? = null
    private val lookLock = Any()
    private var lookJob: Job? = null
    private var lookRows = 0
    private var lookedAtMs: Long? = null

    fun cancel() { lookJob?.cancel() }

    /**
     * Has the agent read what was added? No event says so: the chat's newest rows do. Asked only while something is unread, when
     * a step begins or the stream is back; one at a time, [Timing.lookGapMs] apart, and never with the app away or locked (then when it is back).
     */
    fun look(rows: Int = AddedRows.LOOK_ROWS): Unit = synchronized(lookLock) {
        if (state.value.added.none { it.open }) return
        lookRows = maxOf(lookRows, rows)
        if (lookJob != null) return
        lookJob = scope.launch {
            while (true) {
                lookedAtMs?.let { at -> delay((timing.lookGapMs - (host.boot().elapsedMs - at)).coerceIn(0, timing.lookGapMs)) }
                host.looking.first { it }
                val n = synchronized(lookLock) { lookRows.also { lookRows = 0; if (it == 0) lookJob = null } }
                if (n == 0) return@launch
                val s = state.value
                if (s.outcome != null || s.added.none { it.open }) continue // its end looks for itself
                lookedAtMs = host.boot().elapsedMs
                val got = try { client().messages(s.sessionId ?: continue, limit = n, toolPreviewChars = AddedRows.PREVIEW).data } catch (_: ApiException) { continue } // the next step asks again
                val asked = questions(s)
                state.update { if (it.outcome == null) RunReducer.settled(it, got, questions = asked) else it }
                if (state.value.added != s.added) save()
            }
        }
    }

    /** What this phone asked in the chat in other tasks. */
    private fun questions(s: RunUi): Set<String> = unlessOdd(emptySet()) { host.otherQuestions(s.copy(startedAtMs = 0)) }

    /** The task is over: what the agent read stands in the chat; for the rest, only a chat that surely lacks it says that it wasn't delivered. */
    suspend fun end(sessionId: String?, rows: List<MessageDto>?) {
        fun open() = state.value.added.filter { it.open }
        if (open().isEmpty()) return
        val asked = questions(state.value)
        state.update { s -> s.copy(added = s.added.map { if (it.open) it.copy(until = untilOf(s)) else it }) }
        rows?.let { r -> state.update { RunReducer.settled(it, r, questions = asked) } } // a row without its reply: that may be saved in a moment
        // Handed back by Hermes itself: said as before (§6.4).
        state.value.pendingSteer?.let { back -> state.update { s -> s.copy(added = s.added.filterNot { it.open && AddedRows.holds(back, it.words) }) } }
        if (open().isEmpty() || sessionId == null || rows == null || !host.looking.first()) return // away or locked: the chat looks when it is opened
        delay(timing.endedGapsMs.firstOrNull() ?: 0) // the end can be told a moment before the last rows are saved
        val back = try { AddedRows.back(client(), sessionId, open()) } catch (_: ApiException) { null } ?: return
        state.update { s0 ->
            val s = RunReducer.settled(s0, back, over = true, questions = asked)
            val end = AddedRows.ended(s.added, back) { s.addedIsOver(it) }
            s.copy(
                added = end.all,
                pendingSteer = (listOfNotNull(s.pendingSteer) + end.lost.map { it.words }).takeIf { it.isNotEmpty() }?.joinToString("\n\n"),
            )
        }
    }

    /** Whatever is still unknown is settled when the chat's history is read next; how its task ended is kept for that. */
    fun ended(s: RunUi) = s.copy(added = s.added.map { if (it.open && it.over == null) it.copy(over = s.addedIsOver(it), until = it.until ?: untilOf(s)) else it })
    /** When the task ended, as the chat's history says its times (the phone's clock, but for less than half a minute), and a little: more if the agent's clock isn't known. */
    private fun untilOf(s: RunUi): Long = (s.endedAtMs ?: host.now()).let { at -> agentAheadMs?.let { MessageClock.here(at + it, it) + 10_000 } ?: (at + 120_000) }
}
