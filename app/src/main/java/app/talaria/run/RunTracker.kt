package app.talaria.run

import app.talaria.api.Refusals
import app.talaria.data.Drafts
import app.talaria.api.ApiException
import app.talaria.api.ApiException.Kind
import app.talaria.api.HermesClient
import app.talaria.api.MessageDto
import app.talaria.api.Prompt
import app.talaria.api.RunEvent
import app.talaria.api.RunStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** What the run needs from the rest of the app. Injected so tests can drive it against a fake server. */
interface RunHost {
    /** May the run follow its stream now (app visible, or the foreground service is running)? */
    val foreground: StateFlow<Boolean>
    /** Is the app actually on screen? "Can't reach" only counts time the user is looking (§6.3). */
    val visible: StateFlow<Boolean> get() = foreground
    /** #223: on screen, and not behind the app lock. */
    val looking: kotlinx.coroutines.flow.Flow<Boolean> get() = visible
    fun now(): Long
    fun boot(): Boot = Boot("", System.nanoTime() / 1_000_000)
    /** The message as it goes to the agent; null if something attached to it is gone from the phone. */
    suspend fun input(state: RunUi): kotlinx.serialization.json.JsonElement? = kotlinx.serialization.json.JsonPrimitive(state.userText)
    /** #181: raw attachment bytes for [state], kept in memory across clean deferrals so automatic retries can re-persist them before posting. */
    suspend fun readAttachments(state: RunUi): List<Pair<app.talaria.attach.Attached, ByteArray>>? = emptyList()
    /** #181: re-persists exact attachment bytes to disk before an automatic retry posts, so lost responses and restarts remain recoverable. */
    suspend fun restoreAttachments(items: List<Pair<app.talaria.attach.Attached, ByteArray>>) {}
    /** The agent has it, and that is saved: what was attached needn't be kept any longer to send it. */
    fun delivered(state: RunUi) {}
    /** #204: what a message goes out with in a chat whose own model wasn't known when it was sent; [ask] gets that from the agent (null: it names none). */
    suspend fun ownChoice(state: RunUi, effort: String?, ask: suspend () -> String?): ModelChoice = ModelChoice(ask(), null, effort)
    /** The chat was just made for a task: its turn to say the chat's model, before any pick made in it ([app.talaria.chat.ChatPicks.firstTurn]). Null: that is out of date. */
    fun firstTurn(agentId: String, sessionId: String): (() -> Unit)? = {}
    suspend fun persist(state: RunUi)
    suspend fun forget(state: RunUi)
    /** The questions of the other tasks the app knows of in this chat. */
    fun otherQuestions(state: RunUi): Set<String> = emptySet()
    /** The task is over: puts what [rows] (null: unreadable) don't hold of its reply in a safe place, before its record goes. */
    suspend fun keepReply(state: RunUi, rows: List<MessageDto>?) {}
    /** #223: what was added to the task is saved as [state] has it. */
    suspend fun saveAdded(state: RunUi) {}
    /** #223: what was added to an earlier, failed task of this chat and may still reach the agent in this one: its own from here on. */
    suspend fun leftAdded(state: RunUi): List<app.talaria.history.AddedWords> = emptyList()
    fun settled(tracker: RunTracker) {}
    /** #193: it is about to be let go of ([settled] follows): how it ended is known from here on, so its row never lacks it. */
    fun ending(state: RunUi) {}
}

/** Less than the 24 h the agent knows a key for. */
private const val KEY_MS = 23L * 3600 * 1000

/** So many tries in a row before a task is given up in the background: after a long sleep the time alone says nothing. */
private const val GIVE_UP_TRIES = 4

/** So many long sleeps start those tries again; after more of them they add up, or a phone that naps all night would never give up. */
private const val SLEEPS = 3

/** A Stop nobody waits for is tried this often while the agent (or something in between) answers it with anything but yes or no: about 4 minutes. */
private const val STOP_TRIES = 20

/** The status is asked this often for the questions in a lost part of the stream, for each time the stream is opened. */
private const val GAP_TRIES = 5

/** #223: how far back is looked for what the agent read while nothing was followed. */
private const val REOPENED_ROWS = 100

/** An event read this much later than the agent sent it was missed when it happened: its own time counts, not the reading's. */
private const val LATE_MS = 5_000L

/** The phone's running clock, sleep included: never set back, and new with every start of the phone. */
class Boot(val id: String, val elapsedMs: Long)

/** The model choice a send carries (and locks onto a new chat). [fast] (#159) was chosen for this very model and provider: with another one it is off. */
@kotlinx.serialization.Serializable
data class ModelChoice(val model: String?, val provider: String?, val effort: String?, val fast: Boolean = false) {
    fun sameModel(o: ModelChoice) = model == o.model && provider == o.provider
    /** With this model instead; Fast stays only if it is the same one. */
    fun at(model: String, provider: String?) = copy(model = model, provider = provider).let { it.copy(fast = fast && it.sameModel(this)) }
    /** Fast off sends nothing, as before there was one: the agent's own setting then counts (Hermes reads `false` as "never fast"). */
    fun options(): JsonObject? = if (effort == null && !fast) null else kotlinx.serialization.json.buildJsonObject {
        effort?.let { put("reasoning", kotlinx.serialization.json.buildJsonObject { put("effort", kotlinx.serialization.json.JsonPrimitive(it)) }) }
        if (fast) put("fast", kotlinx.serialization.json.JsonPrimitive(true))
    }
}

data class Timing(
    /** #57: how long undo send waits. */
    val undoMs: Long = 5_000,
    val sendBackoffMs: List<Long> = listOf(1_000, 2_000, 4_000),
    val reconnectBackoffMs: List<Long> = listOf(1_000, 2_000, 4_000, 8_000, 15_000),
    val pollMs: Long = 3_000,
    val unknownPollMs: Long = 15_000,
    val unreachableAfterMs: Long = 120_000,
    val caughtUpShowMs: Long = 1_500,
    val caughtUpSettleMs: Long = 400,
    /** How long "is restarting" (503) is waited out before the send is reported as not sent (§7.11). */
    val restartWaitMs: Long = 5 * 60_000,
    /** #204: how long the agent gets for each small answer that a message waits for (its chat's model, its list of models). */
    val askMs: Long = 10_000,
    /** Off screen and failing this long: stop trying until the app is opened (no all-night service). */
    val backgroundGiveUpMs: Long = 15 * 60_000,
    /** A stream that stayed open this long was alive though the task said nothing: longer than its read timeout, so keepalives came. */
    val steadyMs: Long = 60_000,
    /** More than this between two failed tries off screen (the longest pause and a connection timing out are less): the phone slept. */
    val asleepMs: Long = 2 * 60_000,
    /** The reply isn't in the history yet: ask again after these. Few and growing, never a loop. */
    val answerGapsMs: List<Long> = listOf(300, 900, 2_500, 7_000),
    /** The same for a stopped or failed task, which often has no reply at all. */
    val endedGapsMs: List<Long> = listOf(600),
    /** A run the agent has just spoken of isn't there yet: asked again after these. */
    val confirmGapsMs: List<Long> = listOf(500, 1_000, 2_000, 4_000),
    /** #223: at least this between two looks at whether the agent has read what was added. */
    val lookGapMs: Long = 2_000,
    /** #181: automatic retry pauses when Hermes defers a run for concurrent context compression (~150 s across 6 retries). */
    val compressRetryMs: List<Long> = listOf(10_000L, 15_000L, 20_000L, 30_000L, 30_000L, 45_000L),
)

/**
 * Drives one run (§6): send with an idempotency key, follow the SSE stream, reconnect with
 * `Last-Event-ID`, fall back to status polling, and reload the transcript at the end.
 * All state lives in [state]; transitions are in [RunReducer].
 */
class RunTracker(
    private val initial: RunUi,
    /** Looked up on every call, so an edited agent address/key takes effect and never leaks to the old host. */
    private val clientFor: () -> HermesClient?,
    private val host: RunHost,
    private val scope: CoroutineScope,
    private val timing: Timing = Timing(),
    choice: ModelChoice = ModelChoice(null, null, null),
    idempotencyKey: String = UUID.randomUUID().toString(),
    /** Part of the request a replay must repeat exactly: null for a send an older version of the app posted. */
    val instructions: String? = null,
    /** Where this send may go. An address changed since then gets nothing until the owner sends it again. */
    @Volatile var address: String? = null,
    /** The finished task this one's words were queued behind, by its id. */
    val after: String? = null,
    asksModel: Boolean = false,
) {
    // Lock order: saveLock, then RunQueue's queueLock, never the other way round (stopLock is only ever taken alone).

    @Volatile var idempotencyKey: String = idempotencyKey
        internal set

    /** What it goes out with. While it [asksModel], only the effort of it is known. */
    @Volatile var choice: ModelChoice = choice
        private set
    /** #204: sent before the phone knew the chat's own model: the agent is asked for that first, and nothing is posted before it has said. */
    @Volatile var asksModel: Boolean = asksModel
        private set
    @Volatile private var asked = asksModel
    /** The agent has said the chat's model for it: [choice] is the chat's own, not something picked. */
    val toldModel: Boolean get() = asked && !asksModel
    /** WRITE-3: tried again, it goes with what its chat shows now. Only while nothing has left: its key means one content (docs/SENDING.md, rule 2). */
    fun goWith(now: ModelChoice, asks: Boolean = false) {
        if (posted) return
        if (asks) { choice = now; asked = true; asksModel = true; return set { it.copy(requestedModel = null, requestedProvider = null) } }
        if (now.model == null || asksModel && now.provider == null) { choice = choice.copy(effort = now.effort); return } // it asks for the chat's model and that one's provider itself
        choice = if (now.model == choice.model) now.copy(provider = now.provider ?: choice.provider) else now; asksModel = false
        set { it.copy(requestedModel = choice.model, requestedProvider = choice.provider) }
    }

    private val _state = MutableStateFlow(initial)
    val state: StateFlow<RunUi> = _state.asStateFlow()
    val localId: String get() = initial.localId

    private val kicks = Channel<Unit>(Channel.CONFLATED)
    private val retryCancels = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null
    @Volatile private var currentSource: EventSource? = null
    private var lostSinceMs: Long? = null
    private var bgLostSinceMs: Long? = null
    private var bgTries = 0
    private var bgLastMs = 0L
    private var bgSleeps = 0
    /** #181: in-memory payload & raw bytes so an automatic compression retry can re-persist attachments to AttachStore before posting. */
    @Volatile private var sentInput: kotlinx.serialization.json.JsonElement? = null
    @Volatile private var sentFiles: List<Pair<app.talaria.attach.Attached, ByteArray>>? = null
    /** True only for a freshly submitted run in this process (never a run restored via [startFollow]). */
    @Volatile private var freshSend = false
    /** Stop was requested at any point during this run: never auto-retry. */
    @Volatile private var stopRequested = false
    /** Pending or future automatic compression retry was cancelled by the user or a newer send. */
    @Volatile private var retryCancelled = false
    /** #181: Cancel was explicitly ordered for an automatic compression retry; kept across failed-send recovery and restart to suppress final notices. */
    @Volatile var cancelRetryOrdered = false
        private set
    /** #181: suppresses a premature or cancelled failure notice on settle. */
    @Volatile var suppressNotice = false
        private set

    @Volatile var postedBoot: String? = null
    @Volatile var postedAt: Long = 0

    private val saveLock = kotlinx.coroutines.sync.Mutex()
    @Volatile private var forgotten = false

    /** The exact prompt an answer is for: another command under the same id is another one. [command] null: settled before this phone saw it. */
    private data class Exact(val id: String, val generation: Int?, val kind: Prompt.Kind, val command: String?) {
        constructor(p: Prompt) : this(p.id, p.generation, p.kind, p.command)
        fun covers(p: Prompt) = id == p.id && (generation == null || p.generation == null || generation == p.generation) && kind == p.kind && (command == null || command == p.command)
    }
    /** An answer on its way ([answer] as it goes to the agent), and what [came] of it. */
    class OnItsWay(val answer: String) { val came = kotlinx.coroutines.CompletableDeferred<Result>() }

    /** Prompts with an answer on its way, whatever sent it: a choice, Skip or own words, on any screen. */
    private val answering = java.util.concurrent.ConcurrentHashMap<Exact, OnItsWay>()
    /** For a screen that opens meanwhile. */
    fun onItsWay(p: Prompt): OnItsWay? = answering[Exact(p)]

    /** Prompts the agent has taken an answer to, or said are settled. */
    private val over = java.util.concurrent.ConcurrentHashMap.newKeySet<Exact>()
    /** The agent names only its id: what stands under it now, or what was there last. */
    private fun settled(e: RunEvent.PromptSettled) {
        val any = Exact(e.promptId ?: return, e.generation, e.kind, null)
        val now = state.value.prompts.filter(any::covers)
        if (now.isNotEmpty()) now.forEach { over += Exact(it) } else if (over.none { it.id == any.id && it.kind == any.kind && (it.generation == null || any.generation == null || it.generation == any.generation) }) over += any
    }

    /** A status answer may have left the agent before the owner's own answer got there: without the questions that are [over] since. */
    private fun unanswered(st: RunStatus): RunStatus {
        if (over.isEmpty()) return st
        val left = st.pending_controls.filterNot { o -> Prompt.parse(o)?.let { p -> over.any { it.covers(p) } } == true }
        if (left.size == st.pending_controls.size) return st
        return st.copy(pending_controls = left, status = if (st.status == "waiting_for_approval" && left.none { Prompt.parse(it)?.kind == Prompt.Kind.Approval }) "running" else st.status)
    }

    /** Counts up with every sign that the agent can be reached for this task. */
    private val reached = MutableStateFlow(0)
    private var stopJob: Job? = null
    /** Why the last Stop failed. */
    @Volatile private var stopFailure: ApiException? = null
    private var gapJob: Job? = null

    /** Guards the hand-off between "accepted", "retry wait/handoff" and "stop/cancel requested" so exactly one side acts. */
    private val stopLock = Any()
    private var accepted = false
    private var stopAfterStart = false
    /** #181: true while waiting in the compression retry backoff before committing to the next POST. */
    private var retryWaiting = false
    /** #181: number of automatic compression retries committed so far (0 = initial send, >= 1 = auto-retry). */
    private var retryAttempt = 0
    /** #181: true while waiting on or posting an automatic compression retry (keeps background working notice bound to this chat). */
    val isRetryingCompression: Boolean
        get() = synchronized(stopLock) { retryWaiting || (retryAttempt > 0 && !accepted) }
    /** The request has left the phone at least once (it may have arrived). */
    @Volatile var posted = false
        internal set
    /** Stop was tapped and the agent hasn't confirmed it yet: kept until then, also across restarts. */
    @Volatile var stopOrdered = false
        private set

    /** The send failed on its own since the app started (the owner didn't stop it): worth telling when nobody was looking. */
    @Volatile var justFailed = false
        private set

    /** "Send after it finishes" (see [RunQueue]). */
    private val runQueue = RunQueue()

    /** Only ever the address this was sent to: another one gets neither the message nor anything about its task. A removed agent is like one that can't be reached. */
    private val client: HermesClient
        get() {
            val c = clientFor() ?: throw ApiException(ApiException.Kind.Network, said = "agent removed")
            if (elsewhere(c)) throw ApiException(ApiException.Kind.Network, code = "address_changed")
            return c
        }
    private fun elsewhere(c: HermesClient) = address != null && c.baseUrl.toString().trimEnd('/') != address

    private fun set(f: (RunUi) -> RunUi) = _state.update(f)

    /** Start a new run: create the chat if needed, then POST /v1/runs and follow it. */
    fun startSend(stop: Boolean = false, retryCancelled: Boolean = false) {
        job?.cancel()
        stopOrdered = stop
        stopRequested = stop
        cancelRetryOrdered = retryCancelled
        freshSend = true
        suppressNotice = false
        justFailed = false
        sentInput = null
        sentFiles = null
        while (retryCancels.tryReceive().isSuccess) { /* drain stale signal */ }
        synchronized(stopLock) {
            this.retryCancelled = retryCancelled
            stopAfterStart = stop
            accepted = false
            retryWaiting = false
            retryAttempt = 0
        }
        set {
            it.copy(
                phase = RunPhase.Sending, sendFailed = false, maybe = false, tooOld = false, error = null,
                stopping = stop,
                hadPrompt = false, observedWork = false, observedStop = false, historyIncomplete = false,
                startedAtMs = if (it.startedAtMs == 0L) host.now() else it.startedAtMs,
            )
        }
        job = scope.launch { runLifecycle() }
    }

    /** Restored after a restart as a failed send: wait for the user to retry or discard it. */
    fun markFailed(stop: Boolean = false, retryCancelled: Boolean = false) {
        stopOrdered = stop
        stopRequested = stop
        cancelRetryOrdered = retryCancelled
        synchronized(stopLock) {
            this.retryCancelled = retryCancelled
            stopAfterStart = stop
        }
        set { it.copy(sendFailed = true, maybe = posted, tooOld = over(), phase = RunPhase.Sending, error = RunError.NotSent) }
    }

    /** Re-attach to a run we already know about (app restart, chat reopened). */
    fun startFollow(stop: Boolean = false, retryCancelled: Boolean = false) {
        freshSend = false
        stopRequested = stop
        cancelRetryOrdered = retryCancelled
        suppressNotice = false
        synchronized(stopLock) {
            this.retryCancelled = retryCancelled
            accepted = true
            retryWaiting = false
            retryAttempt = 0
        }
        job?.cancel()
        if (stop) stopUnattended() // ordered before the app was killed
        job = scope.launch { follow(); finish(notify = !cancelRetryOrdered) }
    }

    /** #181: cancel any pending, in-flight, or future automatic compression retry and fall back cleanly. */
    fun cancelRetry() {
        val stopRunId: String?
        val shouldStopPending: Boolean
        synchronized(stopLock) {
            retryCancelled = true
            val s = state.value
            if (!retryWaiting && (retryAttempt > 0 || s.deferredAttempts > 0) && s.outcome == null && !s.sendFailed) {
                stopRequested = true
                stopOrdered = true
                cancelRetryOrdered = true
                if (!accepted) {
                    stopAfterStart = true
                    stopRunId = null
                    shouldStopPending = true
                } else {
                    stopRunId = s.runId
                    shouldStopPending = false
                }
            } else {
                stopRunId = null
                shouldStopPending = false
            }
        }
        retryCancels.trySend(Unit)
        if (shouldStopPending || stopRunId != null) {
            scope.launch { runCatching { save() } }
            set { if (it.outcome == null && !it.sendFailed) it.copy(stopping = true) else it }
        }
        if (stopRunId != null) {
            stopUnattended() // nobody waits for its answer: "Cancelled" has been said
        }
        kick()
    }

    /** Reconnect now: app came to the foreground, the network changed, or the user tapped Retry. */
    fun kick() { kicks.trySend(Unit) }

    /** Drop the current stream (it may be dead after the network changed) and resume from the last seq. */
    fun forceReconnect() {
        currentSource?.cancel()
        kick()
    }

    fun cancel() { job?.cancel(); stopJob?.cancel(); gapJob?.cancel(); lookJob?.cancel() }

    // ---------------------------------------------------------------- sending

    /**
     * #181: send and follow, quietly retrying when Hermes defers the run for concurrent context compression with zero work done.
     * Each retry uses a fresh idempotency key (only after the prior run reached terminal `failed` with zero output) and preserves
     * the exact message, attachments, model, effort, agent and session.
     */
    private fun cancelledBeforePost(): Boolean = synchronized(stopLock) {
        (stopAfterStart && !accepted) || (retryCancelled && retryAttempt > 0 && !accepted)
    }

    private fun restoreCompressingFallback(savedError: RunError.Failed, savedEndedAt: Long, undoAttempt: Boolean = false) {
        set {
            it.copy(
                phase = RunPhase.Finishing,
                outcome = RunPhase.Failed,
                endedAtMs = savedEndedAt,
                stopping = false,
                deferredAttempts = if (undoAttempt) (it.deferredAttempts - 1).coerceAtLeast(0) else it.deferredAttempts,
                error = savedError.copy(retried = false),
                conn = Conn.Live,
            )
        }
    }

    private suspend fun runLifecycle() {
        var compressRetries = state.value.deferredAttempts
        var retryFallback: Pair<RunError.Failed, Long>? = null
        while (true) {
            if (!send(retryFallback)) return
            follow()
            val s = state.value
            val err = s.error as? RunError.Failed
            val canRetry = freshSend &&
                s.cleanlyDeferred &&
                !stopRequested &&
                !retryCancelled &&
                timing.compressRetryMs.isNotEmpty()
            if (!canRetry) {
                val suppress = cancelRetryOrdered || (retryCancelled && (compressRetries > 0 || err?.why == Why.Compressing))
                finish(notify = !suppress)
                return
            }
            if (compressRetries >= timing.compressRetryMs.size) {
                set { it.copy(error = err!!.copy(retried = true)) }
                finish()
                return
            }
            val wait = timing.compressRetryMs[compressRetries]
            val attempt = compressRetries + 1
            val savedError = err!!
            val savedEndedAt = s.endedAtMs ?: host.now()
            val cancelledBeforeWait = synchronized(stopLock) {
                if (retryCancelled || stopRequested) {
                    true
                } else {
                    retryWaiting = true
                    accepted = false
                    stopAfterStart = false
                    false
                }
            }
            if (cancelledBeforeWait) {
                val suppress = cancelRetryOrdered || (retryCancelled && (compressRetries > 0 || err.why == Why.Compressing))
                finish(notify = !suppress)
                return
            }
            set {
                it.copy(
                    phase = RunPhase.Sending,
                    outcome = null,
                    runId = null,
                    lastSeq = -1,
                    endedAtMs = null, repliedAtMs = null,
                    runStartedAtMs = null,
                    firstTextAtMs = null,
                    polling = false,
                    progressAt = null,
                    statusTool = null,
                    lastSignMs = null,
                    hadPrompt = false,
                    observedWork = false,
                    observedStop = false,
                    historyIncomplete = false,
                    conn = Conn.Live,
                    error = RunError.Compressing(host.now() + wait, attempt = attempt, maxAttempts = timing.compressRetryMs.size),
                )
            }
            if (waitForCompressRetry(wait) || retryCancelled || stopRequested) {
                synchronized(stopLock) { retryWaiting = false }
                restoreCompressingFallback(savedError, savedEndedAt)
                finish(notify = false)
                return
            }
            awaitForeground()
            val cancelledAtHandoff = synchronized(stopLock) {
                retryWaiting = false
                if (retryCancelled || stopRequested) {
                    true
                } else {
                    idempotencyKey = UUID.randomUUID().toString()
                    posted = false
                    postedBoot = null
                    postedAt = 0
                    accepted = false
                    stopAfterStart = false
                    retryAttempt++
                    false
                }
            }
            if (cancelledAtHandoff) {
                restoreCompressingFallback(savedError, savedEndedAt)
                finish(notify = false)
                return
            }
            compressRetries++
            retryFallback = savedError to savedEndedAt
            set { it.copy(phase = RunPhase.Sending, sendFailed = false, maybe = false, tooOld = false, error = null, deferredAttempts = compressRetries) }
        }
    }

    private suspend fun waitForCompressRetry(ms: Long): Boolean {
        if (retryCancelled || stopRequested) return true
        if (ms <= 0L) return retryCancelled || stopRequested
        return withTimeoutOrNull(ms) { retryCancels.receive(); true } == true || retryCancelled || stopRequested
    }

    private suspend fun send(retryFallback: Pair<RunError.Failed, Long>? = null): Boolean {
        val s0 = state.value
        var sessionId = s0.sessionId
        try {
            if (retryFallback != null && cancelledBeforePost()) {
                throw ApiException(Kind.BadRequest, code = "stopped_before_send")
            }
            // #181: before persisting or posting a compression retry, re-persist exact attachment bytes back into AttachStore
            // so lost responses, manual same-key retries, and process restarts can all replay the exact request.
            if (retryFallback != null) {
                sentFiles?.takeIf { it.isNotEmpty() }?.let { host.restoreAttachments(it) }
            }
            // Saved before anything is posted: a restart replays this exact send with the same key and chat id.
            save()
            if (retryFallback == null && s0.files.isNotEmpty() && sentFiles == null) {
                sentFiles = host.readAttachments(s0)
            }
            val message = sentInput ?: host.input(s0)?.also { sentInput = it } ?: throw ApiException(ApiException.Kind.BadRequest, code = "attachment_gone")
            if (sessionId == null) {
                val planned = s0.plannedSessionId ?: newSessionId().also { id -> set { it.copy(plannedSessionId = id) } }
                save()
                val session = try {
                    withRetries { client.createSession(id = planned) }
                } catch (e: ApiException) {
                    // Our earlier attempt created it and the reply was lost.
                    if (e.kind == Kind.Conflict && e.code == "session_exists") client.getSession(planned) else throw e
                }
                sessionId = session.id
                val turn = host.firstTurn(s0.agentId, session.id) // before its screen knows the chat: what is picked there from now on goes after this
                try {
                    set { it.copy(sessionId = session.id) }
                    save()
                    if (turn != null) choice.model?.let { m ->
                        // Lock the chat's model so it sticks (Relay #849). A failed lock never blocks the send.
                        try { withRetries { client.lockModel(session.id, m, choice.provider, choice.options()) } }
                        catch (e: ApiException) { if (e.code == "stopped_before_send" || e.code == "address_changed") throw e }
                    }
                } finally { turn?.invoke() }
            }
            if (asksModel && !posted) {
                // Only a read: it can be asked again. No answer: nothing has left, and it says so. A chat the agent has no record of goes on as before.
                val chat = sessionId
                choice = host.ownChoice(state.value, choice.effort) {
                    try { withRetries { withTimeoutOrNull(timing.askMs) { client.getSession(chat) } ?: throw ApiException(Kind.Network) }.model } catch (e: ApiException) { if (e.kind == Kind.NotFound && e.fromAgent) null else throw e }
                }
                set { it.copy(requestedModel = choice.model, requestedProvider = choice.provider) }
                asksModel = false // last: a save in between asks again. Saved with the choice before anything is posted (mayHaveLeft): a replay names the same one
            }
            var leftAt: Long? = null // #221: when this send first left, if it is this one
            val started = withRetries {
                // From here on the agent may have it, unless this try plainly didn't get there.
                val before = posted
                // Looked at before every single try: the phone may have slept for a day between two of them.
                if (keyTooOld()) throw ApiException(ApiException.Kind.BadRequest, code = "key_too_old")
                if (!posted) {
                    if (cancelledBeforePost()) throw ApiException(Kind.BadRequest, code = "stopped_before_send")
                    mayHaveLeft()
                    if (cancelledBeforePost()) {
                        // Cancelled while persisting "may have left", before any HTTP byte left the phone.
                        posted = false; postedBoot = null; postedAt = 0; stopOrdered = false
                        set { it.copy(stopping = false) }
                        runCatching { save() }
                        throw ApiException(Kind.BadRequest, code = "stopped_before_send")
                    }
                }
                if (!before) leftAt = host.now()
                try { client.startRun(message, sessionId, idempotencyKey, choice.model, choice.provider, choice.options(), instructions) }
                catch (e: ApiException) { if (!before && Refusals.run(e)) { posted = false; save() }; throw e }
            }
            if (s0.files.isNotEmpty() && started.replayed) confirmRun(started.accepted.run_id)
            // #221: an answer the agent had given already: one of the earlier tries was the one that arrived.
            val sentAt = if (started.replayed) leftAt else host.now()
            val stopNow = synchronized(stopLock) {
                set { it.copy(sentAtMs = sentAt, runId = started.accepted.run_id, phase = RunPhase.Running, requestedModel = choice.model, error = null) }
                accepted = true
                stopAfterStart
            }
            // The agent has it: a full phone doesn't change that. What was attached stays until it can be saved.
            if (try { save(); true } catch (_: java.io.IOException) { false }) host.delivered(state.value)
            if (stopNow) stopUnattended()
            host.leftAdded(state.value).takeIf { it.isNotEmpty() }?.let { left -> set { it.copy(added = left + it.added) } }
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (e.code == "stopped_before_send" && (retryCancelled || stopRequested) && retryFallback != null) {
                restoreCompressingFallback(retryFallback.first, retryFallback.second, undoAttempt = true)
                finish(notify = false)
                return false
            }
            justFailed = e.code != "stopped_before_send"
            failSend(if (e.code in listOf("stopped_before_send", "address_changed", "key_too_old", "attachment_gone")) RunError.NotSent else sendError(e))
        } catch (e: Exception) {
            if (retryFallback != null && !posted && e is java.io.IOException) {
                // Storage full while preparing an automatic retry before anything left the phone: fall back cleanly.
                restoreCompressingFallback(retryFallback.first, retryFallback.second, undoAttempt = true)
                finish(notify = false)
                return false
            }
            justFailed = true
            failSend(RunError.NotSent)
        }
        return false
    }

    /** Staged: a replay that meets the first POST still being worked on is answered 202 even if that is then refused. Its run is a 404 then. */
    private suspend fun confirmRun(id: String) {
        for (wait in timing.confirmGapsMs) {
            try { withRetries { client.runStatus(id) }; return } catch (e: ApiException) { if (!(e.fromAgent && e.status == 404)) throw e }
            delay(wait)
        }
        throw ApiException(ApiException.Kind.Server, code = "not_admitted") // may have arrived: the owner's retry asks again, with the same key
    }

    /** Saved as failed before the screen offers anything: taken back and killed at once, it must not send itself at the next start. */
    private suspend fun failSend(error: RunError) {
        sentInput = null
        sentFiles = null
        fun failed(s: RunUi) = s.copy(sendFailed = true, maybe = posted, tooOld = over(), stopping = false, error = error)
        withContext(kotlinx.coroutines.NonCancellable) {
            saveLock.withLock {
                try {
                    if (!forgotten) host.persist(failed(state.value))
                } catch (_: java.io.IOException) { // a full phone: it stays as it is on screen
                } finally {
                    set(::failed)
                }
            }
        }
    }

    /** From here on the agent may have it. Saved first: no byte leaves before that is known after a kill. */
    private suspend fun mayHaveLeft() {
        val b = host.boot()
        postedBoot = b.id; postedAt = b.elapsedMs; posted = true
        try { save() } catch (e: java.io.IOException) { posted = false; throw e }
    }

    /** The agent knows a key for 24 h. Counted on the running clock, so no change of the phone's time can stretch it. */
    private fun keyTooOld(): Boolean = posted && host.boot().let { it.id != postedBoot || it.elapsedMs - postedAt !in 0..KEY_MS }
    /** It may have arrived, and can't be tried again: its key is too old, or the agent is elsewhere now. */
    private fun over(): Boolean = keyTooOld() || (posted && clientFor()?.let { elsewhere(it) } == true)
    /** Saves are serialised and always write the latest state; nothing is saved once the run is forgotten. */
    internal suspend fun save() = saveLock.withLock { if (!forgotten) host.persist(state.value) }

    private fun newSessionId() = "api_${host.now() / 1000}_${UUID.randomUUID().toString().replace("-", "").take(8)}"

    private fun sendError(e: ApiException): RunError = when {
        e.kind == Kind.Unauthorized -> RunError.KeyRejected
        e.kind == Kind.Conflict && e.code == "permission_denied" -> RunError.ReadOnly
        e.kind == Kind.RateLimited && e.code == "rate_limit_exceeded" -> RunError.Busy
        e.kind == Kind.RateLimited -> RunError.RateLimited(e.retryAfterS?.let { host.now() + it * 1000 })
        e.kind == Kind.Unavailable -> RunError.Restarting(null) // gave up waiting: no automatic retry any more
        e.keyUnreadable -> RunError.KeyUnreadable
        e.kind == Kind.Network -> RunError.Unreachable
        else -> RunError.NotSent
    }

    /**
     * Retry the SAME request (same idempotency key): network errors up to 3 times with backoff;
     * 503 "restarting" keeps retrying after Retry-After (§7.11) while the card says so.
     */
    private suspend fun <T> withRetries(block: suspend () -> T): T {
        var attempt = 0
        var restartSince: Long? = null
        // Once it may have arrived, a Stop doesn't end the tries (same key): the run id has to come, to be able to stop it.
        while (true) {
            if (!posted && cancelledBeforePost()) throw ApiException(Kind.BadRequest, code = "stopped_before_send")
            try {
                return block().also { set { s -> if (s.error is RunError.Restarting || s.error is RunError.Compressing) s.copy(error = null) else s } }
            } catch (e: ApiException) {
                val retryAfter = e.retryAfterS?.coerceIn(1, 60)?.times(1000)
                // Stopped while the agent was restarting: nothing was admitted, so just don't send it.
                if (!posted && cancelledBeforePost()) throw ApiException(Kind.BadRequest, code = "stopped_before_send")
                val since = restartSince ?: waited().also { restartSince = it }
                if (e.kind == Kind.Unavailable && waited() - since < timing.restartWaitMs) {
                    val wait = (retryAfter ?: 5_000).coerceAtLeast(2_000)
                    set { it.copy(error = RunError.Restarting(host.now() + wait)) }
                    delayOrKick(wait)
                    continue
                }
                if (e.kind == Kind.Unavailable) restartSince = null
                val canRetry = (e.kind == Kind.Network && e.code != "address_changed") || (e.kind == Kind.RateLimited && retryAfter != null && retryAfter <= 5_000)
                if (!canRetry || attempt >= timing.sendBackoffMs.size) throw e
                delay(retryAfter ?: timing.sendBackoffMs[attempt])
                attempt++
            }
        }
    }

    // ---------------------------------------------------------------- following

    private sealed interface StreamEnd {
        data object Terminal : StreamEnd
        data object Gone : StreamEnd // 404: the stream expired
        data object Unauthorized : StreamEnd
        /** [steady]: it was open for long ([Timing.steadyMs]) and only quiet. [key]: the phone couldn't read the agent's key, so nothing was asked. */
        data class Lost(val progressed: Boolean, val retryAfterMs: Long?, val steady: Boolean = false, val key: Boolean = false) : StreamEnd
        /** The phone fell behind and its queue filled: the stream was let go, the connection is fine. */
        data object Behind : StreamEnd
    }

    private sealed interface Sse {
        /** [dateMs]: when the agent answered, by its own clock (to the second). */
        data class Open(val dateMs: Long?) : Sse
        data class Event(val id: String?, val data: String) : Sse
        data object Closed : Sse
        data class Failure(val status: Int?, val retryAfterS: Long?) : Sse
    }

    private suspend fun follow() {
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
                delayOrKick(wait)
                continue
            }
            when (val end = streamOnce(runId, s.lastSeq)) {
                StreamEnd.Terminal -> break
                StreamEnd.Gone -> set { it.copy(polling = true, historyIncomplete = true) }
                StreamEnd.Behind -> Unit // taken up again at once from the last event applied, as after a dropped stream
                StreamEnd.Unauthorized -> {
                    set { it.copy(error = RunError.KeyRejected, conn = Conn.Reconnecting) }
                    parkIfHopeless()
                    delayOrKick(timing.reconnectBackoffMs.last())
                }
                is StreamEnd.Lost -> {
                    if (end.progressed || end.steady) { backoff = 0; bgLostSinceMs = null }
                    if (end.steady) lostSinceMs = null // lost just now, not when an earlier stream was
                    markLost(end.key)
                    parkIfHopeless()
                    runCatching { client.evictIdleConnections() }
                    val wait = end.retryAfterMs ?: timing.reconnectBackoffMs[backoff.coerceAtMost(timing.reconnectBackoffMs.lastIndex)]
                    backoff++
                    delayOrKick(wait)
                }
            }
        }
    }

    private suspend fun streamOnce(runId: String, fromSeq: Int): StreamEnd {
        // Bounded: a phone that can't keep up lets the stream go and takes it up again from what it applied, never holding a whole answer twice.
        val channel = Channel<Sse>(STREAM_QUEUE)
        val behind = java.util.concurrent.atomic.AtomicBoolean()
        val listener = object : EventSourceListener() {
            private fun put(m: Sse) { val r = channel.trySend(m); if (r.isFailure && !r.isClosed) { behind.set(true); channel.close() } }
            override fun onOpen(eventSource: EventSource, response: Response) { put(Sse.Open(response.headers.getDate("Date")?.time)) }
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) { put(Sse.Event(id, data)) }
            override fun onClosed(eventSource: EventSource) { put(Sse.Closed); channel.close() }
            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                put(Sse.Failure(response?.code, response?.header("Retry-After")?.trim()?.toLongOrNull()))
                runCatching { response?.close() }
                channel.close()
            }
        }
        val source = try { client.openEvents(runId, fromSeq, listener) } catch (e: ApiException) { return StreamEnd.Lost(false, null, key = e.keyUnreadable) }
        currentSource = source
        var progressed = false
        var openedAt: Long? = null
        var aheadMs: Long? = null
        fun lost(retryAfterMs: Long? = null) = StreamEnd.Lost(progressed, retryAfterMs, steady = openedAt?.let { waited() - it >= timing.steadyMs } == true)
        val wasLost = state.value.conn == Conn.Reconnecting
        val toolsBefore = state.value.toolCount
        try {
            var held: Sse? = null // taken while gathering words, not one of them
            while (true) {
                val msg = held ?: channel.receiveCatching().getOrNull() ?: break
                held = null
                when (msg) {
                    is Sse.Open -> {
                        openedAt = waited()
                        aheadMs = msg.dateMs?.let { it - host.now() }; agentAheadMs = aheadMs
                        reached.update { it + 1 }
                        clearLost(progress = false)
                        lookAtAdded(REOPENED_ROWS) // what the stream missed, or a restart
                        if (wasLost) scope.launch { announceCaughtUp(toolsBefore) }
                    }
                    is Sse.Event -> {
                        if (!progressed) { lostSinceMs = null; bgLostSinceMs = null }
                        val now = host.now()
                        val (seq, event, sentMs) = RunEvent.parse(msg.data, now)
                        val at = happenedAt(sentMs, aheadMs, now)
                        val effectiveSeq = seq ?: msg.id?.toIntOrNull()
                        if (event is RunEvent.Delta) {
                            // Words already waiting go in with it: the answer is copied once, not once per word.
                            val words = mutableListOf<Pair<Int?, RunEvent.Delta>>(effectiveSeq to event)
                            while (true) {
                                val more = channel.tryReceive().getOrNull() ?: break
                                val (q, d) = (more as? Sse.Event)?.let { e -> RunEvent.parse(e.data, now).let { (q, ev) -> (q ?: e.id?.toIntOrNull()) to ev } } ?: (null to null)
                                if (d !is RunEvent.Delta) { held = more; break }
                                words += q to d
                            }
                            set { RunReducer.applyText(it, words, now, at) }
                        } else {
                            val seen = if (event is RunEvent.PromptRequest) event.copy(prompt = event.prompt.let { p ->
                                p.copy(
                                    receivedAtMs = if (p.serverTimed && aheadMs != null) at else p.receivedAtMs, // on this phone's clock, as its end will be
                                    observedElapsedMs = if (p.kind == Prompt.Kind.Approval) elapsedMs() else p.observedElapsedMs,
                                )
                            }) else event
                            if (event is RunEvent.PromptSettled) settled(event)
                            val known = state.value.prompts
                            set { MessageClock.ended(it, StepClock.timed(RunReducer.apply(it, effectiveSeq, seen, now, at), seen, sentMs, aheadMs, now), sentMs, aheadMs, now) }
                            if (event is RunEvent.ToolStarted) lookAtAdded() // the reply before this step is saved by now, and with it what the agent read
                            if (event is RunEvent.ReplayTruncated) { gapJob?.cancel(); gapJob = scope.launch { afterTheGap(runId, known) } }
                        }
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
            return if (behind.get()) StreamEnd.Behind else lost()
        } finally {
            if (currentSource === source) currentSource = null
            source.cancel()
        }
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
            val st = try { client.runStatus(runId) } catch (_: ApiException) { null }
            if (st == null) {
                if (++tries < GAP_TRIES) delay(timing.reconnectBackoffMs[(tries - 1).coerceAtMost(timing.reconnectBackoffMs.lastIndex)])
                else { reached.first { it != opened }; tries = 0 }
                continue
            }
            // The agent lost the task itself: status checks say so and offer Continue, as before.
            if (st.status == "unknown") { set { it.copy(polling = true) }; currentSource?.cancel() }
            else set { RunReducer.afterTheGap(it, unanswered(st), known, host.now()) }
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
        val st = client.runStatus(runId)
        val before = state.value
        set { RunReducer.applyStatus(it, unanswered(st), host.now()).copy(conn = if (it.conn == Conn.Reconnecting) Conn.Live else it.conn) }
        reached.update { it + 1 }
        if (before.conn == Conn.Reconnecting) lookAtAdded(REOPENED_ROWS) else if (state.value.statusTool.let { it != null && it != before.statusTool }) lookAtAdded() // another step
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

    private suspend fun awaitForeground() {
        if (host.foreground.value) return
        lostSinceMs = null // only count time the user is looking
        host.foreground.first { it }
    }

    private suspend fun delayOrKick(ms: Long) {
        withTimeoutOrNull(ms) { kicks.receive() }
    }

    // ---------------------------------------------------------------- finishing

    private suspend fun finish(notify: Boolean = true) {
        sentInput = null
        sentFiles = null
        suppressNotice = !notify
        val s = state.value
        val sessionId = s.sessionId
        var transcript = sessionId?.let { transcript(it, 4) }
        // The history may be a moment behind the end of the stream. Until it holds the reply, what was streamed stays.
        var check = transcript?.let { rows -> unlessOdd(AnswerCheck.Result.There) { AnswerCheck.inRows(app.talaria.data.DeferredRows.withoutDuplicates(rows, s), s, host.otherQuestions(s)) } }
        val gaps = if (s.outcome == RunPhase.Done) timing.answerGapsMs else timing.endedGapsMs
        for (gap in gaps) {
            if (sessionId == null || check == null || check == AnswerCheck.Result.There) break
            if (state.value.queued != null) break // a waiting message isn't held up: what was streamed is kept anyway
            delay(gap)
            val again = transcript(sessionId, 1) ?: continue
            transcript = again
            check = unlessOdd(AnswerCheck.Result.There) { AnswerCheck.inRows(app.talaria.data.DeferredRows.withoutDuplicates(again, s), s, host.otherQuestions(s)) }
        }
        endAdded(sessionId, transcript)
        if (s.outcome == RunPhase.Done && !s.expired && s.readable.isBlank() && transcript != null && unlessOdd(false) { AnswerCheck.nothingIn(app.talaria.data.DeferredRows.withoutDuplicates(transcript, s), s, host.otherQuestions(s)) })
            set { it.copy(error = RunError.Failed(null, Why.Empty)) }
        // Its record goes whatever happens here: with rows that can't be read, what was streamed is kept as it is.
        unlessOdd(Unit) { try { host.keepReply(state.value, transcript) } catch (e: CancellationException) { throw e } catch (e: Exception) { host.keepReply(state.value, null) } }
        saveLock.withLock { forgotten = true; set(::endedAdded); host.forget(state.value.copy(transcript = transcript)) } // stop re-attaching before anyone sees it as finished. With its history: what was queued starts after its last row, and hides nothing above it.
        if (!suppressNotice) unlessOdd(Unit) { host.ending(state.value.copy(transcript = transcript)) }
        set { it.copy(phase = it.outcome ?: RunPhase.Done, transcript = transcript, synced = true, conn = Conn.Live) }
        host.settled(this)
    }

    /**
     * A history row these checks can't make sense of must not leave the task never finished (its record kept, re-followed at
     * every start): it counts as [fallback], and what was streamed is kept as for any reply the history doesn't show.
     */
    private inline fun <T> unlessOdd(fallback: T, check: () -> T): T = try { check() } catch (e: CancellationException) { throw e } catch (e: Exception) { fallback }

    // ---------------------------------------------------------------- what was added (#223)

    private val lookLock = Any()
    private var lookJob: Job? = null
    private var lookRows = 0
    private var lookedAtMs: Long? = null

    /**
     * Has the agent read what was added? No event says so: the chat's newest rows do. Asked only while something is unread, when
     * a step begins or the stream is back; one at a time, [Timing.lookGapMs] apart, and never with the app away or locked (then when it is back).
     */
    private fun lookAtAdded(rows: Int = app.talaria.history.AddedRows.LOOK_ROWS): Unit = synchronized(lookLock) {
        if (state.value.added.none { it.open }) return
        lookRows = maxOf(lookRows, rows)
        if (lookJob != null) return
        lookJob = scope.launch {
            while (true) {
                lookedAtMs?.let { at -> delay((timing.lookGapMs - (waited() - at)).coerceIn(0, timing.lookGapMs)) }
                host.looking.first { it }
                val n = synchronized(lookLock) { lookRows.also { lookRows = 0; if (it == 0) lookJob = null } }
                if (n == 0) return@launch
                val s = state.value
                if (s.outcome != null || s.added.none { it.open }) continue // its end looks for itself
                lookedAtMs = waited()
                val got = try { client.messages(s.sessionId ?: continue, limit = n, toolPreviewChars = app.talaria.history.AddedRows.PREVIEW).data } catch (_: ApiException) { continue } // the next step asks again
                val asked = questions(s)
                set { if (it.outcome == null) RunReducer.settled(it, got, questions = asked) else it }
                if (state.value.added != s.added) saveAdded()
            }
        }
    }

    /** What this phone asked in the chat in other tasks. */
    private fun questions(s: RunUi): Set<String> = unlessOdd(emptySet()) { host.otherQuestions(s.copy(startedAtMs = 0)) }

    private suspend fun saveAdded() = saveLock.withLock { if (!forgotten) host.saveAdded(state.value) }

    /** The task is over: what the agent read stands in the chat; for the rest, only a chat that surely lacks it says that it wasn't delivered. */
    private suspend fun endAdded(sessionId: String?, rows: List<MessageDto>?) {
        fun open() = state.value.added.filter { it.open }
        if (open().isEmpty()) return
        val asked = questions(state.value)
        set { s -> s.copy(added = s.added.map { if (it.open) it.copy(until = untilOf(s)) else it }) }
        rows?.let { r -> set { RunReducer.settled(it, r, questions = asked) } } // a row without its reply: that may be saved in a moment
        // Handed back by Hermes itself: said as before (§6.4).
        state.value.pendingSteer?.let { back -> set { s -> s.copy(added = s.added.filterNot { it.open && app.talaria.history.AddedRows.holds(back, it.words) }) } }
        if (open().isEmpty() || sessionId == null || rows == null || !host.looking.first()) return // away or locked: the chat looks when it is opened
        delay(timing.endedGapsMs.firstOrNull() ?: 0) // the end can be told a moment before the last rows are saved
        val back = try { app.talaria.history.AddedRows.back(client, sessionId, open()) } catch (_: ApiException) { null } ?: return
        set { s0 ->
            val s = RunReducer.settled(s0, back, over = true, questions = asked)
            val end = app.talaria.history.AddedRows.ended(s.added, back) { s.addedIsOver(it) }
            s.copy(
                added = end.all,
                pendingSteer = (listOfNotNull(s.pendingSteer) + end.lost.map { it.words }).takeIf { it.isNotEmpty() }?.joinToString("\n\n"),
            )
        }
    }

    /** Whatever is still unknown is settled when the chat's history is read next; how its task ended is kept for that. */
    private fun endedAdded(s: RunUi) = s.copy(added = s.added.map { if (it.open && it.over == null) it.copy(over = s.addedIsOver(it), until = it.until ?: untilOf(s)) else it })
    /** When the task ended, as the chat's history says its times (the phone's clock, but for less than half a minute), and a little: more if the agent's clock isn't known. */
    private fun untilOf(s: RunUi): Long = (s.endedAtMs ?: host.now()).let { at -> agentAheadMs?.let { MessageClock.here(at + it, it) + 10_000 } ?: (at + 120_000) }
    private var agentAheadMs: Long? = null

    /** The canonical transcript: tool rows, images and details the thin feed lacked. Null if it couldn't be read. */
    private suspend fun transcript(sessionId: String, attempts: Int): List<MessageDto>? {
        for (attempt in 0 until attempts) {
            try {
                return client.messages(sessionId, limit = 100).data
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt < attempts - 1) delayOrKick(timing.reconnectBackoffMs[attempt.coerceAtMost(timing.reconnectBackoffMs.lastIndex)])
            }
        }
        return null
    }

    // ---------------------------------------------------------------- user actions

    /** Busy: an answer to that same question is still on its way. Nothing was sent. */
    enum class Result { Ok, Gone, Failed, Busy }

    suspend fun stop(): Result = stop(keep = false)

    /**
     * A Stop whose answer nobody waits for (tapped while the message was being sent, before a restart, or "Cancel" on an
     * automatic retry): it never lapses in silence. It stays "Stopping…" and is tried again, with growing pauses, for as long
     * as the agent can't be reached; answered with anything but yes or no too often, the owner is told ([dropStop]).
     */
    private fun stopUnattended() {
        stopJob?.cancel()
        stopJob = scope.launch {
            var tries = 0; var refused = 0
            while (true) {
                if (stop(keep = true) != Result.Failed || !stopOrdered) return@launch
                val e = stopFailure
                if (e?.kind != Kind.Network && ++refused >= STOP_TRIES) return@launch dropStop(undone = true)
                delay(maxOf(timing.reconnectBackoffMs[tries.coerceAtMost(timing.reconnectBackoffMs.lastIndex)], (e?.retryAfterS ?: 0).coerceIn(0, 60) * 1000))
                tries++
                host.foreground.first { it } // nothing is asked while nothing is followed
                state.first { it.outcome != null || (it.conn != Conn.Reconnecting && !it.parked) }
                if (state.value.outcome != null || !stopOrdered) return@launch
            }
        }
    }

    /** The task goes on without being stopped, and the order is forgotten, on the phone too: a restart doesn't carry it out later. [undone]: it is still to be said. */
    private suspend fun dropStop(undone: Boolean) {
        synchronized(stopLock) { stopOrdered = false; cancelRetryOrdered = false; retryCancelled = false } // its end is news again; [stopRequested] still rules out a retry
        set { if (undone && it.outcome == null) RunReducer.stopUndone(it) else it.copy(stopping = false) }
        try { save() } catch (_: java.io.IOException) { }
    }

    /** [keep]: the order stands when it fails: nobody waits for the answer. */
    private suspend fun stop(keep: Boolean): Result {
        stopOrdered = true
        stopRequested = true
        var wasWaiting = false
        val runId = synchronized(stopLock) {
            if (retryWaiting) {
                wasWaiting = true
                retryCancelled = true
                null
            } else if (!accepted) {
                stopAfterStart = true
                null
            } else {
                state.value.runId
            }
        }
        if (wasWaiting) {
            retryCancels.trySend(Unit)
            kick()
            return Result.Ok
        }
        scope.launch { runCatching { save() } } // known again after a restart
        if (runId == null) {
            // Still being accepted: the sender stops it the moment it has a run id (or doesn't send it).
            set { it.copy(stopping = true, stopUndone = false) }
            kick() // wake a restart wait so this takes effect now
            return Result.Ok
        }
        set { it.copy(stopping = true, stopUndone = false) }
        // Runs in the tracker's own scope so leaving the screen can't strand the button on "Stopping…".
        return scope.async { stopNow(runId, keep) }.await()
    }

    private suspend fun stopNow(runId: String, keep: Boolean = false): Result {
        return try {
            // Stopping twice is stopping once: a dead connection is worth a second try. A run that isn't there yet is asked again for a moment.
            val gaps = timing.confirmGapsMs.iterator()
            var lost = false
            var r: JsonObject
            while (true) {
                try { r = client.stop(runId); break } catch (e: ApiException) {
                    if (e.kind == Kind.Network && e.code != "address_changed" && !lost) { lost = true; delay(300) }
                    else if (e.fromAgent && e.status == 409 && e.code == "not_found" && gaps.hasNext()) delay(gaps.next())
                    else throw e
                }
            }
            val status = r["status"]?.toString()?.trim('"')
            if (status != null && status != "stopping") {
                runCatching { client.runStatus(runId) }.getOrNull()?.let { st -> set { RunReducer.applyStatus(it, unanswered(st), host.now()) } }
            }
            stopOrdered = false
            kick()
            Result.Ok
        } catch (e: ApiException) {
            // Only Hermes's own word: a 404 page from something in between proves nothing.
            if (e.fromAgent && ((e.status == 409 && e.code != "permission_denied") || (e.status == 404 && e.code == "run_not_found"))) {
                // Already over, or not stoppable right now (e.g. unknown): the status decides what to show.
                stopOrdered = false
                set { it.copy(polling = true, stopping = false) }
                kick()
                try { save() } catch (_: java.io.IOException) { } // or a later restart would still stop it
                Result.Gone
            } else {
                stopFailure = e
                if (!keep) dropStop(undone = false) // the owner is told, and can tap again
                Result.Failed
            }
        }
    }

    /** In the tracker's own scope: leaving the screen can't cut it off halfway. */
    suspend fun approve(prompt: Prompt, choice: String, agentName: String = "the agent"): Result = scope.async { approveNow(prompt, choice, agentName) }.await()

    /** The same running clock used to timestamp approval arrivals. */
    fun elapsedMs(): Long = host.boot().elapsedMs

    private fun pending(p: Prompt) = state.value.prompts.any { Exact(it) == Exact(p) }

    private suspend fun approveNow(prompt: Prompt, choice: String, agentName: String): Result =
        respond(prompt, choice, approvalLine(choice, ApprovalKind.of(prompt.command, prompt.description), agentName)) { runId -> client.approve(runId, prompt, choice) }

    /** [shown] is what "You answered" says; [answer] goes to Hermes exactly as it is. Empty = skipped. */
    suspend fun answer(prompt: Prompt, answer: String, shown: String = answer): Result = scope.async { answerNow(prompt, answer, shown) }.await()

    private suspend fun answerNow(prompt: Prompt, answer: String, shown: String): Result =
        respond(prompt, answer, if (answer.isEmpty()) "You skipped the question" else "You answered: $shown") { runId -> client.clarify(runId, prompt, answer) }

    /** One answer to a prompt (an approval or a question), [line] said as "you" once it's in. */
    private suspend fun respond(prompt: Prompt, answer: String, line: String, post: suspend (runId: String) -> kotlinx.serialization.json.JsonObject): Result {
        val runId = state.value.runId ?: return Result.Failed
        // Never act on a card that was settled, expired or replaced between drawing and tapping.
        val key = Exact(prompt)
        val sent = OnItsWay(answer)
        if (answering.putIfAbsent(key, sent) != null) return Result.Busy // one answer per prompt, from whichever screen
        var came = Result.Failed
        try {
            came = try {
                if (!pending(prompt)) Result.Gone else {
                    val r = post(runId)
                    over += key
                    if (r["status"]?.toString()?.contains("already_resolved") == true) {
                        set { RunReducer.removePrompt(it, prompt, host.now()) } // someone else answered first: don't claim it
                        refreshStatus(runId)
                        Result.Gone
                    } else {
                        val no = prompt.kind == Prompt.Kind.Approval && answer == "deny"
                        set { RunReducer.addYou(RunReducer.removePrompt(it, prompt, host.now()), line).let { n -> if (no) RunReducer.refused(n, prompt.id, line) else if (prompt.kind == Prompt.Kind.Approval) RunReducer.allowed(n, prompt.id) else n } }
                        Result.Ok
                    }
                }
            } catch (e: ApiException) {
                respondFailed(runId, prompt, e)
            }
            return came
        } finally {
            answering.remove(key); sent.came.complete(came)
        }
    }

    private suspend fun respondFailed(runId: String, prompt: Prompt, e: ApiException): Result =
        if (Refusals.promptGone(e)) {
            // Stale or already settled (answered elsewhere, timed out): drop the card quietly.
            set { RunReducer.removePrompt(it, prompt, host.now()) }
            refreshStatus(runId)
            Result.Gone
        } else Result.Failed

    /**
     * #159: reads the task's status once, to know what it asks now (Android had closed the app: nothing is followed until it is
     * opened). False: it couldn't be read.
     */
    suspend fun look(): Boolean = scope.async {
        val runId = state.value.runId ?: return@async false
        val st = try { client.runStatus(runId) } catch (e: ApiException) { return@async e.kind == Kind.NotFound && e.code == "run_not_found" }
        set { RunReducer.applyStatus(it, unanswered(st), host.now()) }
        true
    }.await()

    private suspend fun refreshStatus(runId: String) {
        runCatching { client.runStatus(runId) }.getOrNull()?.let { st -> set { RunReducer.applyStatus(it, unanswered(st), host.now()) } }
    }

    /** "Add to current task": posted at most once, whatever happens. There is no key, so a second time would be a second addition. */
    suspend fun steer(one: app.talaria.data.Addition, after: Long? = null): Drafts.Added {
        val runId = state.value.runId ?: return Drafts.Added.No
        return try {
            client.steer(runId, one.words)
            // The task ended before this answer came, and handed the words back: they wait there, once that end is saved. Until then the addition keeps them.
            if (state.value.pendingSteer?.let { app.talaria.history.AddedRows.holds(it, one.words.trim()) } == true)
                return if (withTimeoutOrNull(30_000) { state.first { it.synced } } != null) Drafts.Added.Back else Drafts.Added.Maybe
            // Hermes takes the ends off. Accepted, not read: that is only known from the chat's history.
            set { RunReducer.added(it, app.talaria.history.AddedWords(one.id, one.words.trim(), one.atMs, localId, after, asked = one.taskText)) }
            // The task may have ended meanwhile, and be let go of: then the chat settles it.
            saveLock.withLock { if (forgotten) set(::endedAdded); host.saveAdded(state.value) }
            Drafts.Added.Yes
        } catch (e: ApiException) {
            if (Refusals.steer(e)) Drafts.Added.No else Drafts.Added.Maybe
        }
    }

    enum class Queued { Yes, Ended, Failed }

    /**
     * "Send after it finishes": appended to anything queued, in one write with what [write] takes it from. Under the save lock: an ended task is never written again, and nothing is half queued.
     * [onlyIfOk] (#108, "Only if successful"): for the first; what is added to it goes as one message with it, so it keeps the first's.
     */
    suspend fun queueWith(text: String, onlyIfOk: Boolean = false, write: suspend (queued: String, ifOk: Boolean) -> Boolean): Queued = runQueue.queueWith(text, onlyIfOk, write)

    /** What became of words that were to be taken out of the queue. Only [Removed] ones are the owner's to have back: [Taken] ones went on when the task ended (sent, or kept back), [Gone] ones weren't there any more. */
    enum class Cleared { Removed, Taken, Gone, NotSaved }

    /** What the chip shows, and nothing that is being queued behind it: saved first, then gone. [Cleared.NotSaved]: it is still there. */
    suspend fun clearQueue(shown: String? = state.value.queued): Cleared = runQueue.clearQueue(shown)

    /** The queued words, taken out in one write with where they go. Null: there are none, or (and then they stay queued) it couldn't be written. */
    suspend fun withdrawQueue(write: suspend (words: String) -> Boolean): String? = runQueue.withdrawQueue(write)

    /** The owner takes it back or throws it away, after any write of it that is already on its way. It has been let go of before: nothing about it is written any more. What was queued went with it, so nothing is left to remove or take back. */
    suspend fun removed(write: suspend () -> Boolean): Boolean = saveLock.withLock { if (forgotten) true else write().also { if (it) runQueue.drop() } }

    enum class Ended { Yes, NotYet, Unreachable, Unknown }

    /**
     * Stops this task and waits until the agent itself confirms it ended. Anything else is reported as it is:
     * no answer, still running, or a task the agent no longer knows about.
     */
    suspend fun stopAndConfirm(timeoutMs: Long = 30_000): Ended {
        if (stop() == Result.Failed) return Ended.Unreachable
        var lastFailed = false
        withTimeoutOrNull(timeoutMs) {
            while (true) {
                val s = state.value
                if (s.outcome != null || s.sendFailed) break
                s.runId?.let { id ->
                    try {
                        val st = client.runStatus(id)
                        lastFailed = false
                        set { RunReducer.applyStatus(it, unanswered(st), host.now()) }
                    } catch (e: ApiException) { lastFailed = e.kind == Kind.Network || e.kind == Kind.Unavailable }
                }
                if (state.value.outcome != null || state.value.phase == RunPhase.Unknown) break
                kick()
                delay(500)
            }
        }
        val s = state.value
        return when {
            s.outcome != null -> if (s.expired) Ended.Unknown else Ended.Yes
            // Never admitted: there is no task. Any other failed send may have reached the agent.
            s.sendFailed -> if (!s.maybe) Ended.Yes else if (s.error == RunError.Unreachable) Ended.Unreachable else Ended.Unknown
            s.phase == RunPhase.Unknown -> Ended.Unknown
            lastFailed -> Ended.Unreachable
            else -> Ended.NotYet
        }
    }

    /** Called once when the run ends: hands over the queued text exactly once. */
    fun takeQueued(onTaken: () -> Unit = {}): String? = runQueue.takeQueued(onTaken)

    /** "Agent restarted mid-task" → Continue: acknowledge the lost execution. */
    suspend fun resolveUnknown(): Result {
        val s = state.value
        val runId = s.runId ?: return Result.Failed
        val admission = s.admissionId
        val generation = s.generation
        if (admission == null || generation == null) { refreshStatus(runId); return Result.Failed }
        return try {
            client.resolveUnknown(runId, admission, generation)
            set { it.copy(phase = RunPhase.Running, polling = true) }
            kick()
            Result.Ok
        } catch (e: ApiException) {
            refreshStatus(runId)
            kick()
            if (e.kind == Kind.Conflict || e.kind == Kind.NotFound) Result.Gone else Result.Failed
        }
    }

    private var closing: Job? = null
    /** [closeRestarted] is at it; it gives up after some tries. */
    val closes: Boolean get() = closing?.isActive == true
    /** DEC-8: words were sent after a restart stopped this task. It is closed as soon as the agent answers again, so that they go: nobody has to tap for it. */
    fun closeRestarted() {
        if (closing?.isActive == true) return
        closing = scope.launch {
            for (n in 0 until CLOSE_TRIES) {
                if (state.value.phase != RunPhase.Unknown || (n > 0 && state.value.queued == null) || resolveUnknown() != Result.Failed) return@launch
                delay(timing.reconnectBackoffMs[n.coerceAtMost(timing.reconnectBackoffMs.lastIndex)])
                host.foreground.first { it } // nothing is asked while nothing is followed
                state.first { it.phase != RunPhase.Unknown || (it.conn != Conn.Reconnecting && !it.parked) }
            }
        }
    }

    // ---------------------------------------------------------------- queue

    /**
     * "Send after it finishes": the queued words and their hand-over, exactly once, when the run ends. Its own lock, taken
     * inside the save lock where both are held. Inner: it changes the tracker's state and saves it.
     */
    private inner class RunQueue {
        private val queueLock = Any()
        private var queueTaken = false
        /** What was in it then. */
        private var taken: String? = null

        /** See [RunTracker.queueWith]. */
        suspend fun queueWith(text: String, onlyIfOk: Boolean, write: suspend (queued: String, ifOk: Boolean) -> Boolean): Queued = saveLock.withLock {
            val (next, ifOk) = synchronized(queueLock) { if (forgotten || queueTaken) return Queued.Ended else state.value.let { listOfNotNull(it.queued, text).joinToString("\n\n") to (if (it.queued != null) it.queuedIfOk else onlyIfOk) } }
            if (!write(next, ifOk)) return Queued.Failed
            synchronized(queueLock) { set { it.copy(queued = next, queuedIfOk = ifOk) } }
            Queued.Yes
        }

        /** See [RunTracker.clearQueue]. */
        suspend fun clearQueue(shown: String?): Cleared = if (shown == null) Cleared.Gone else withContext(kotlinx.coroutines.NonCancellable) { // a screen that goes meanwhile doesn't cut it in two
            saveLock.withLock {
                fun startsWith(q: String?) = q != null && (q == shown || q.startsWith(shown + "\n\n"))
                val without = { s: RunUi -> (if (s.queued == shown) null else s.queued?.removePrefix(shown + "\n\n")).let { q -> s.copy(queued = q, queuedIfOk = q != null && s.queuedIfOk) } }
                val next = synchronized(queueLock) {
                    if (queueTaken) return@withLock if (startsWith(taken)) Cleared.Taken else Cleared.Gone
                    if (!startsWith(state.value.queued)) return@withLock Cleared.Gone // a second tap, or taken back into the box meanwhile
                    without(state.value)
                }
                if (!forgotten) try { host.persist(next) } catch (_: java.io.IOException) { return@withLock Cleared.NotSaved }
                synchronized(queueLock) { set(without) } // not taken meanwhile: that needs the save lock too
                Cleared.Removed
            }
        }

        /** See [RunTracker.removed]. */
        fun drop() = synchronized(queueLock) { set { it.copy(queued = null, queuedIfOk = false) } }

        /** See [RunTracker.withdrawQueue]. */
        suspend fun withdrawQueue(write: suspend (words: String) -> Boolean): String? = saveLock.withLock {
            val q = synchronized(queueLock) { if (forgotten || queueTaken) null else state.value.queued } ?: return null
            // Once the lock is had, one step that can't be cut in two: words written where they go leave the queue, even if the
            // screen that asked goes meanwhile (otherwise they'd be in the box and sent too). Waiting for the lock still can be.
            withContext(kotlinx.coroutines.NonCancellable) {
                if (!write(q)) null else { synchronized(queueLock) { set { it.copy(queued = null, queuedIfOk = false) } }; q }
            }
        }

        /** See [RunTracker.takeQueued]. */
        fun takeQueued(onTaken: () -> Unit): String? = synchronized(queueLock) {
            queueTaken = true
            taken = state.value.queued
            // Marked as on its way before it disappears from the state, so nobody sees a moment with nothing to come.
            state.value.queued.also { if (it != null) onTaken() }.also { set { s -> s.copy(queued = null) } }
        }
    }

    companion object {
        /** Stream events waiting to be applied, at most. */
        const val STREAM_QUEUE = 512
        private const val CLOSE_TRIES = 20

        /** What was tapped, not what holds from now on: that can be changed on the agent itself. */
        fun approvalLine(choice: String, kind: ApprovalKind, agentName: String) = when (choice) {
            "once" -> "You allowed it once"
            "session" -> if (kind == ApprovalKind.Script) "You allowed any script in this chat" else "You allowed this kind in this chat"
            "always" -> "You chose to always allow ${if (kind == ApprovalKind.Script) "any script" else "this kind"} on $agentName"
            "deny" -> "You denied it"
            else -> "You chose: $choice"
        }
    }
}
