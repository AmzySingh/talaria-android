package app.talaria.run

import app.talaria.api.ApiException
import app.talaria.api.ApiException.Kind
import app.talaria.api.HermesClient
import app.talaria.api.Prompt
import app.talaria.api.RunEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.sse.EventSource
import kotlin.coroutines.cancellation.CancellationException

/** So many tries in a row before a task is given up in the background: after a long sleep the time alone says nothing. */
private const val GIVE_UP_TRIES = 4

/** So many long sleeps start those tries again; after more of them they add up, or a phone that naps all night would never give up. */
private const val SLEEPS = 3

/** The status is asked this often for the questions in a lost part of the stream, for each time the stream is opened. */
private const val GAP_TRIES = 5

/** #223: how far back is looked for what the agent read while nothing was followed. */
private const val REOPENED_ROWS = 100

/** An event read this much later than the agent sent it was missed when it happened: its own time counts, not the reading's. */
private const val LATE_MS = 5_000L

/**
 * Follows a task the agent has accepted until it is over: its event stream, taken up again from the last event applied, or its status
 * where there is no stream (any more); how long the agent is out of reach, and when to stop trying in the background.
 */
internal class RunFollower(
    private val state: MutableStateFlow<RunUi>,
    /** Only ever the address the task runs at; throws an [ApiException] if there is none. */
    private val client: () -> HermesClient,
    private val host: RunHost,
    private val timing: Timing,
    private val scope: CoroutineScope,
    private val answers: PromptAnswers,
    private val added: AddedWatch,
    /** Waits so long, or until something says to try again now. */
    private val pause: suspend (ms: Long) -> Unit,
) {
    @Volatile private var currentSource: EventSource? = null
    private var lostSinceMs: Long? = null
    private var bgLostSinceMs: Long? = null
    private var bgTries = 0
    private var bgLastMs = 0L
    private var bgSleeps = 0
    /** Counts up with every sign that the agent can be reached for this task. */
    private val reached = MutableStateFlow(0)
    private var gapJob: Job? = null

    private fun set(f: (RunUi) -> RunUi) = state.update(f)

    /** Lets the open stream go: it may be dead after the network changed. */
    fun dropStream() { currentSource?.cancel() }
    /** Ends what goes on beside [follow]. */
    fun cancel() { gapJob?.cancel() }

    private sealed interface StreamEnd {
        data object Terminal : StreamEnd
        data object Gone : StreamEnd // 404: the stream expired
        data object Unauthorized : StreamEnd
        /** [steady]: it was open for long ([Timing.steadyMs]) and only quiet. [key]: the phone couldn't read the agent's key, so nothing was asked. */
        data class Lost(val progressed: Boolean, val retryAfterMs: Long?, val steady: Boolean = false, val key: Boolean = false) : StreamEnd
        /** The phone fell behind and its queue filled: the stream was let go, the connection is fine. */
        data object Behind : StreamEnd
    }

    /** Until the task is over, or it has no run to follow. */
    suspend fun follow() {
        var backoff = 0
        var not404s = 0
        while (state.value.outcome == null) {
            awaitForeground()
            val s = state.value
            val runId = s.runId ?: return
            if (s.polling || s.phase == RunPhase.Unknown) {
                when (val r = pollOnce(runId)) {
                    PollResult.Ok -> { backoff = 0; not404s = 0; clearLost() }
                    PollResult.Gone -> {
                        not404s++
                        if (not404s >= 3) { set { RunReducer.expired(it, host.now()) }; break }
                    }
                    is PollResult.Failed -> {
                        not404s = 0 // three in a row, not three in all
                        if (r.e.kind == Kind.Unauthorized) set { it.copy(error = RunError.KeyRejected, conn = Conn.Reconnecting) } else markLost(r.e.keyUnreadable)
                        parkIfHopeless()
                    }
                }
                if (state.value.outcome != null) break
                val wait = if (state.value.phase == RunPhase.Unknown) timing.unknownPollMs
                else if (state.value.conn == Conn.Reconnecting) timing.reconnectBackoffMs[backoff.coerceAtMost(timing.reconnectBackoffMs.lastIndex)].also { backoff++ }
                else timing.pollMs
                pause(wait)
                continue
            }
            when (val end = streamOnce(runId, s.lastSeq)) {
                StreamEnd.Terminal -> break
                StreamEnd.Gone -> set { it.copy(polling = true, historyIncomplete = true) }
                StreamEnd.Behind -> Unit // taken up again at once from the last event applied, as after a dropped stream
                StreamEnd.Unauthorized -> {
                    set { it.copy(error = RunError.KeyRejected, conn = Conn.Reconnecting) }
                    parkIfHopeless()
                    pause(timing.reconnectBackoffMs.last())
                }
                is StreamEnd.Lost -> {
                    if (end.progressed || end.steady) { backoff = 0; bgLostSinceMs = null }
                    if (end.steady) lostSinceMs = null // lost just now, not when an earlier stream was
                    markLost(end.key)
                    parkIfHopeless()
                    runCatching { client().evictIdleConnections() }
                    val wait = end.retryAfterMs ?: timing.reconnectBackoffMs[backoff.coerceAtMost(timing.reconnectBackoffMs.lastIndex)]
                    backoff++
                    pause(wait)
                }
            }
        }
    }

    private suspend fun streamOnce(runId: String, fromSeq: Int): StreamEnd {
        val stream = EventStream()
        val source = try { client().openEvents(runId, fromSeq, stream) } catch (e: ApiException) { return StreamEnd.Lost(false, null, key = e.keyUnreadable) }
        currentSource = source
        var progressed = false
        var openedAt: Long? = null
        var aheadMs: Long? = null
        fun lost(retryAfterMs: Long? = null) = StreamEnd.Lost(progressed, retryAfterMs, steady = openedAt?.let { waited() - it >= timing.steadyMs } == true)
        val wasLost = state.value.conn == Conn.Reconnecting
        val toolsBefore = state.value.toolCount
        try {
            while (true) {
                val msg = stream.next() ?: break
                when (msg) {
                    is Sse.Open -> {
                        openedAt = waited()
                        aheadMs = msg.dateMs?.let { it - host.now() }; added.agentAheadMs = aheadMs
                        reached.update { it + 1 }
                        clearLost(progress = false)
                        added.look(REOPENED_ROWS) // what the stream missed, or a restart
                        if (wasLost) scope.launch { announceCaughtUp(toolsBefore) }
                    }
                    is Sse.Event -> {
                        if (!progressed) { lostSinceMs = null; bgLostSinceMs = null }
                        val now = host.now()
                        val (seq, event, sentMs) = RunEvent.parse(msg.data, now)
                        val at = happenedAt(sentMs, aheadMs, now)
                        val effectiveSeq = seq ?: msg.id?.toIntOrNull()
                        if (event is RunEvent.Delta) {
                            val words = stream.words(effectiveSeq to event, now)
                            set { RunReducer.applyText(it, words, now, at) }
                        } else applyEvent(runId, effectiveSeq, event, now, at, sentMs, aheadMs)
                        progressed = true
                        if (event is RunEvent.Terminal) return StreamEnd.Terminal
                    }
                    Sse.Closed -> return if (state.value.outcome != null) StreamEnd.Terminal else lost()
                    is Sse.Failure -> return when (msg.status) {
                        404 -> StreamEnd.Gone
                        401, 403 -> StreamEnd.Unauthorized
                        503, 429 -> lost(msg.retryAfterS?.coerceIn(1, 60)?.times(1000))
                        else -> lost() // opening alone isn't progress (keeps the give-up timer honest)
                    }
                }
            }
            return if (stream.behind) StreamEnd.Behind else lost()
        } finally {
            if (currentSource === source) currentSource = null
            source.cancel()
        }
    }

    /** Anything but words. [at], [sentMs], [aheadMs]: see [happenedAt]. */
    private fun applyEvent(runId: String, seq: Int?, event: RunEvent, now: Long, at: Long, sentMs: Long?, aheadMs: Long?) {
        val seen = if (event is RunEvent.PromptRequest) event.copy(prompt = event.prompt.let { p ->
            p.copy(
                receivedAtMs = if (p.serverTimed && aheadMs != null) at else p.receivedAtMs, // on this phone's clock, as its end will be
                observedElapsedMs = if (p.kind == Prompt.Kind.Approval) waited() else p.observedElapsedMs,
            )
        }) else event
        if (event is RunEvent.PromptSettled) answers.settled(event, state.value.prompts)
        val known = state.value.prompts
        // Said before the step is seen to be done, so its tick isn't there whole for a frame. Not what is only read later ([happenedAt]).
        if (at == now) {
            val s = state.value
            stepDone(seen, s.log) { RunReducer.apply(s, seq, seen, now, at).log }?.let { host.happened(Moment.StepDone(s.localId, it)) }
        }
        set { MessageClock.ended(it, StepClock.timed(RunReducer.apply(it, seq, seen, now, at), seen, sentMs, aheadMs, now), sentMs, aheadMs, now) }
        if (event is RunEvent.ToolStarted) added.look() // the reply before this step is saved by now, and with it what the agent read
        if (event is RunEvent.ReplayTruncated) { gapJob?.cancel(); gapJob = scope.launch { afterTheGap(runId, known) } }
    }

    /**
     * When something happened, by this phone's clock: now, unless it is read long after (the app was closed, or the phone slept).
     * [aheadMs]: how far the agent's clock is ahead, from the stream's own answer; not known, nothing is worked out from it.
     */
    private fun happenedAt(sentMs: Long?, aheadMs: Long?, now: Long): Long {
        val at = (sentMs ?: return now) - (aheadMs ?: return now)
        return if (now - at > LATE_MS) at.coerceAtLeast(state.value.startedAtMs).coerceAtMost(now) else now
    }

    /**
     * Part of the stream is gone (the agent keeps the last 1,000 events); what follows is read on. A question asked in the lost
     * part is only in the status: asked while the stream is open, a few times for each time it opens, until it answers. [known]: the questions open before the gap; one not listed any more is over.
     */
    private suspend fun afterTheGap(runId: String, known: List<Prompt>) {
        var tries = 0
        while (state.value.outcome == null) {
            host.foreground.first { it }; state.first { !it.parked && it.conn != Conn.Reconnecting }
            val opened = reached.value
            val st = try { client().runStatus(runId) } catch (_: ApiException) { null }
            if (st == null) {
                if (++tries < GAP_TRIES) delay(timing.reconnectBackoffMs[(tries - 1).coerceAtMost(timing.reconnectBackoffMs.lastIndex)])
                else { reached.first { it != opened }; tries = 0 }
                continue
            }
            // The agent lost the task itself: status checks say so and offer Continue, as before.
            if (st.status == "unknown") { set { it.copy(polling = true) }; currentSource?.cancel() }
            else set { RunReducer.afterTheGap(it, answers.unanswered(st), known, host.now()) }
            return
        }
    }

    private suspend fun announceCaughtUp(toolsBefore: Int) {
        delay(timing.caughtUpSettleMs)
        if (state.value.conn != Conn.Live) return // dropped again meanwhile: keep "Reconnecting…"
        val n = (state.value.toolCount - toolsBefore).coerceAtLeast(0)
        set { if (it.conn == Conn.Live) it.copy(conn = Conn.CaughtUp(n)) else it }
        delay(timing.caughtUpShowMs)
        set { if (it.conn is Conn.CaughtUp) it.copy(conn = Conn.Live) else it }
    }

    private sealed interface PollResult {
        data object Ok : PollResult
        data object Gone : PollResult
        data class Failed(val e: ApiException) : PollResult
    }

    private suspend fun pollOnce(runId: String): PollResult = try {
        val st = client().runStatus(runId)
        val before = state.value
        set { RunReducer.applyStatus(it, answers.unanswered(st), host.now()).copy(conn = if (it.conn == Conn.Reconnecting) Conn.Live else it.conn) }
        reached.update { it + 1 }
        if (before.conn == Conn.Reconnecting) added.look(REOPENED_ROWS) else if (state.value.statusTool.let { it != null && it != before.statusTool }) added.look() // another step
        PollResult.Ok
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        // Only Hermes's own word: a 404 page from something in between proves nothing.
        if (e.kind == Kind.NotFound && e.code == "run_not_found") PollResult.Gone else PollResult.Failed(e)
    }

    /**
     * Off screen and failing for a long time (Tailscale off overnight, key rejected, agent gone): stop
     * retrying so the background service can end; carry on when the app is opened again.
     */
    private suspend fun parkIfHopeless() {
        if (host.visible.value) { bgLostSinceMs = null; return }
        val now = waited()
        val since = bgLostSinceMs ?: now.also { bgLostSinceMs = it; bgTries = 0; bgSleeps = 0 }
        // What failed before the phone slept says nothing of now: tried a few times again.
        if (bgTries > 0 && now - bgLastMs > timing.asleepMs && bgSleeps++ < SLEEPS) bgTries = 0
        bgLastMs = now
        if (++bgTries < GIVE_UP_TRIES || now - since < timing.backgroundGiveUpMs) return
        set { it.copy(parked = true) }
        host.visible.first { it }
        bgLostSinceMs = null
        set { it.copy(parked = false) }
    }

    /** Waits are timed on the phone's running clock: a clock or time-zone change can't end or stretch one. */
    private fun waited() = host.boot().elapsedMs

    /** [key]: not the agent but its key on this phone is what can't be reached. */
    private fun markLost(key: Boolean = false) {
        val now = waited()
        if (!host.visible.value) lostSinceMs = null // time off screen doesn't count
        else if (lostSinceMs == null) lostSinceMs = now
        val since = lostSinceMs ?: now
        set {
            it.copy(
                conn = Conn.Reconnecting,
                error = if (now - since >= timing.unreachableAfterMs) (if (key) RunError.KeyUnreadable else RunError.Unreachable) else it.error.takeUnless { e -> e == RunError.Unreachable || e == RunError.KeyUnreadable },
            )
        }
    }

    /** A stream that opens and closes again at once is no news: the give-up timers run on until something arrives. */
    private fun clearLost(progress: Boolean = true) {
        if (progress) { lostSinceMs = null; bgLostSinceMs = null }
        set {
            it.copy(
                conn = if (it.conn == Conn.Reconnecting) Conn.Live else it.conn,
                error = it.error.takeUnless { e -> e == RunError.Unreachable || e == RunError.KeyRejected || e == RunError.KeyUnreadable },
            )
        }
    }

    suspend fun awaitForeground() {
        if (host.foreground.value) return
        lostSinceMs = null // only count time the user is looking
        host.foreground.first { it }
    }
}
