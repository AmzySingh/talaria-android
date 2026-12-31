package app.talaria.run

import app.talaria.data.ActiveRun
import app.talaria.data.AgentConfig
import app.talaria.api.MessageDto
import app.talaria.data.AppStore
import app.talaria.data.chatKey
import app.talaria.api.HermesClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Every run the app is following, across all chats and agents. Outlives screens so a task keeps
 * going while you browse, feeds "Working · N steps" in the list, and re-attaches after a restart.
 */
class RunRegistry(
    private val scope: CoroutineScope,
    private val store: AppStore,
    private val clients: (String) -> HermesClient?,
    override val foreground: StateFlow<Boolean>,
    private val timing: Timing = Timing(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val agents: () -> List<AgentConfig> = { emptyList() },
    override val visible: StateFlow<Boolean> = foreground,
    private val kept: app.talaria.data.KeptReplies? = null,
    private val deferred: app.talaria.data.DeferredRows? = null,
    private val added: app.talaria.data.AddedMessages? = null,
    private val locked: () -> StateFlow<Boolean> = { MutableStateFlow(false) },
    private val attached: app.talaria.attach.AttachStore? = null,
    /** 0.0.9: where the pictures of a message stay once the agent has it. */
    private val sent: app.talaria.attach.SentPictures? = null,
    private val bootNow: () -> Boot = { Boot("", System.nanoTime() / 1_000_000) },
    /** Whether agents are told of answer cards, for what is sent from now on. */
    private val cards: () -> Boolean = { false },
    /** The same for a suggestion of what to type next. */
    private val suggests: () -> Boolean = { false },
) : RunHost {
    override val looking: kotlinx.coroutines.flow.Flow<Boolean> get() = combine(visible, locked()) { seen, lock -> seen && !lock }
    private val _trackers = MutableStateFlow<List<RunTracker>>(emptyList())
    val trackers: StateFlow<List<RunTracker>> = _trackers.asStateFlow()
    /** The provider of a model chosen without one, when only one offers it (set by AppGraph from the catalog; only recorded, not sent). */
    var providerOf: (agentId: String, model: String) -> String? = { _, _ -> null }
    /** Reads an agent's list of models if there is none yet (set by AppGraph): it says who offers a model. */
    var loadModels: suspend (agentId: String) -> Unit = {}
    /** See [RunHost.firstTurn] (set by AppGraph: the chat's picks). */
    var turnIn: (agentId: String, sessionId: String) -> (() -> Unit)? = { _, _ -> {} }
    override fun firstTurn(agentId: String, sessionId: String) = turnIn(agentId, sessionId)
    /** A choice as it is sent (set by AppGraph from the catalog: [app.talaria.chat.ModelCatalog.sendable]). */
    var sendable: (agentId: String, choice: ModelChoice) -> ModelChoice = { _, c -> c }

    /** Which chats are on screen, by the screen that shows them: one screen can only ever take back its own mark. */
    private val shown = java.util.concurrent.ConcurrentHashMap<Any, String>()
    fun show(owner: Any, chatKey: String) { shown[owner] = chatKey; archived.remove(chatKey) }
    fun hide(owner: Any) { shown.remove(owner) }
    fun isShown(chatKey: String): Boolean = shown.containsValue(chatKey)
    fun shownBy(chatKey: String): List<Any> = shown.filterValues { it == chatKey }.keys.toList()

    /** Chats archived since the app started, and whether a task ended in them after that: off the list, nothing in them waits to be read. */
    private val archived = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    fun archived(chatKey: String) { archived[chatKey] = false }
    /** Something ended in this chat now: is it off the list? Then its mark comes only once it is there again, as for a task ([unarchived]). */
    fun endedOffTheList(chatKey: String): Boolean = archived.computeIfPresent(chatKey) { _, _ -> true } != null
    /** On the list again. True: a task ended in it meanwhile. */
    fun unarchived(chatKey: String): Boolean = archived.remove(chatKey) == true

    /**
     * #193: how the tasks that end just now ended, by chat, until storage has it ([AppStore.setEnded]) and a little longer: a
     * row goes from working to finished in one step, never by way of its old place. [whyFailed]: the reason in the app's words.
     */
    val justEnded = MutableStateFlow<Map<String, app.talaria.data.Ending>>(emptyMap())
    var whyFailed: (RunUi) -> String? = { null }
    /** The chat was deleted (set by AppGraph): the end of a task in it is no news. */
    var isDeleted: (agentId: String, sessionId: String) -> Boolean = { _, _ -> false }
    /** For whoever is looking: what happens to the tasks this moment. */
    val moments = Moments()
    override fun happened(moment: Moment) = moments.tell(moment)

    override fun ending(state: RunUi) {
        val key = chatKey(state.agentId, state.sessionId ?: return)
        if (read(key)) return
        val how = endingOf(state, clock(), whyFailed)
        justEnded.update { it + (key to how) }
        if (answeredNow(state, clock())) happened(Moment.Answered(key))
    }
    /** On screen only while the app is: a chat left open when the app was put away hasn't been read. */
    private fun read(chatKey: String) = isShown(chatKey) && visible.value

    var onSettled: (RunTracker) -> Unit = {}
    /** A task's own end said that words didn't reach it, once its record has been seen to. Also with its chat closed. */
    var onUndelivered: (RunUi) -> Unit = {}
    /** How many tasks have ended since the app started. It only grows, so nobody looking now and then misses one (HLT-1). */
    val endedCount = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    val states: StateFlow<List<RunUi>> = _trackers.flatMapLatest { list ->
        if (list.isEmpty()) flowOf(emptyList()) else combine(list.map { it.state }) { it.toList() }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /**
     * The tasks as the chat list, its rows and the "needs you" bar see them: without the words being streamed (only the steps
     * taken), so a reply's every word doesn't redraw the list and the app around the chat (review P1).
     */
    val quietStates: StateFlow<List<RunUi>> =
        states.map { l -> l.map { it.quiet() } }.distinctUntilChanged()
            .stateIn(scope, SharingStarted.Eagerly, emptyList()) // worked out once for every screen, and there from the first frame

    override fun now(): Long = clock()

    override suspend fun input(state: RunUi): kotlinx.serialization.json.JsonElement? {
        if (state.files.isEmpty()) return kotlinx.serialization.json.JsonPrimitive(state.userText)
        val a = attached ?: return null
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { a.all(state.files)?.let { sent?.going(it); app.talaria.attach.Parts.input(state.userText, it) } }
    }
    override suspend fun readAttachments(state: RunUi): List<Pair<app.talaria.attach.Attached, ByteArray>>? {
        if (state.files.isEmpty()) return emptyList()
        val a = attached ?: return null
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { a.all(state.files) }
    }
    override suspend fun restoreAttachments(items: List<Pair<app.talaria.attach.Attached, ByteArray>>) {
        if (items.isEmpty()) return
        val a = attached ?: return
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { a.restore(items) }
    }
    override fun delivered(state: RunUi) { if (state.files.isNotEmpty()) if (sent != null && state.runId != null) sent.sent(state.agentId, state.sessionId, state.files) else attached?.drop(state.files) }
    override fun boot(): Boot = bootNow()

    /** A message as it will be saved. Nobody sees it, and nothing happens with it, until it is ([app.talaria.data.Drafts.move], then [begin]). */
    fun prepare(
        agent: AgentConfig,
        sessionId: String?,
        text: String,
        choice: ModelChoice,
        files: List<app.talaria.attach.Attached> = emptyList(),
        boundary: String? = if (sessionId == null) app.talaria.data.DeferredRows.SESSION_START else null,
        /** #204: the chat's own model isn't known here ([choice] is only the effort): the agent is asked for it first. */
        asksModel: Boolean = false,
    ): RunTracker {
        clients(agent.id) ?: error("agent ${agent.id} has no client")
        val t = newTracker(
            agent, sessionId, text, choice, files,
            planned = if (sessionId == null) "api_${clock() / 1000}_${UUID.randomUUID().toString().replace("-", "").take(8)}" else null,
            boundary = boundary, asksModel = asksModel,
        )
        return t
    }
    fun begin(t: RunTracker) {
        val s = t.state.value
        val sid = s.sessionId ?: s.plannedSessionId
        if (sid != null) {
            _trackers.value.filter { it !== t && it.state.value.agentId == s.agentId && (it.state.value.sessionId ?: it.state.value.plannedSessionId) == sid }
                .forEach { it.cancelRetry() }
        }
        _trackers.update { it + t }
        t.startSend()
    }
    /** As it is at this moment, a Stop or a queued message included. */
    fun record(t: RunTracker, queued: String? = t.state.value.queued, ifOk: Boolean = queued != null && t.state.value.queuedIfOk): ActiveRun =
        recordOf(t.state.value.copy(queued = queued, queuedIfOk = ifOk), t)!!
    /** The model and effort a message queued behind a task goes out with, by that task's id: what its chat shows (SPEC 7.2), not what the task was sent with. */
    private val nextChoice = java.util.concurrent.ConcurrentHashMap<String, ModelChoice>()
    /** Set as a message is queued behind [t], and again with every pick in its chat. Saved with what is queued, so a restart keeps it. Without a model: that isn't known in its chat, so it goes with [t]'s and this effort. */
    fun queueChoice(t: RunTracker, choice: ModelChoice, /** What a restart finds instead. */ saved: ModelChoice = choice) {
        val before = nextChoice.put(t.localId, choice); val was = nextSaved.put(t.localId, saved)
        if ((before != choice || was != saved) && t.state.value.queued != null) scope.launch { try { t.save() } catch (_: java.io.IOException) { } }
    }
    private val nextSaved = java.util.concurrent.ConcurrentHashMap<String, ModelChoice>()
    /** What was set for it ([queueChoice]); null: it goes as [t] did. Without a model: the agent is asked for the chat's, as [t] has something picked, which it may have refused. */
    fun queuedChoice(t: RunTracker): ModelChoice? = nextChoice[t.localId]?.behind(t)
    private fun ModelChoice.behind(t: RunTracker) = if (model == null && t.toldModel) t.choice.copy(effort = effort) else this
    /** Whether words queued behind [t] are on their way from it: being handed over, or in the task that carries them now, until that has ended or failed to go. */
    fun handedOn(t: RunTracker): Boolean = handoffs.containsKey(t.localId) || _trackers.value.any { it.after == t.localId && it.state.value.outcome == null && !it.state.value.sendFailed }
    /** What has to go from storage with it: the finished task it was queued behind may still be there. */
    fun records(t: RunTracker): Set<String> = setOfNotNull(t.localId, unreplaced[t.localId]?.old)
    fun gone(t: RunTracker) { unreplaced.remove(t.localId); nextChoice.remove(t.localId); nextSaved.remove(t.localId) }

    private fun newTracker(
        agent: AgentConfig,
        sessionId: String?,
        text: String,
        choice: ModelChoice,
        files: List<app.talaria.attach.Attached> = emptyList(),
        planned: String? = null,
        boundary: String? = if (sessionId == null) app.talaria.data.DeferredRows.SESSION_START else null,
        after: String? = null,
        asksModel: Boolean = false,
    ): RunTracker {
        val initial = RunUi(
            localId = UUID.randomUUID().toString(), agentId = agent.id, sessionId = sessionId,
            plannedSessionId = planned, userText = text, files = files, startedAtMs = clock(),
            requestedModel = choice.model, requestedProvider = choice.provider ?: choice.model?.let { providerOf(agent.id, it) },
            deferredBoundary = boundary,
        )
        asked += initial
        born += initial.localId
        while (asked.size > 200) asked.poll()
        return RunTracker(initial, { clients(agent.id) }, this, scope, timing, choice, instructions = FormattingNote.text(cards(), suggests()), address = agent.baseUrl, after = after, asksModel = asksModel)
    }

    /** Retry a failed send with the same idempotency key. [now] (WRITE-3): what its chat shows now, for one that surely hasn't left. */
    fun retry(t: RunTracker, now: ModelChoice? = null, /** The chat's model isn't known there: [t] asks the agent for it first. */ asks: Boolean = false) {
        if (!t.state.value.sendFailed) return // it is on its way: a second tap, or another screen
        if (_trackers.value.none { it === t }) return // taken back into the box in the meantime
        // Uncertain, it only ever goes where it may have arrived.
        if (!t.posted) t.address = agents().firstOrNull { it.id == t.state.value.agentId }?.baseUrl ?: t.address // the owner sends it, to this agent as it is now
        if (now != null) t.goWith(now, asks)
        // A Stop counts for one that may have left. One that surely hasn't was stopped by not being sent, and now the owner wants it sent.
        t.startSend(stop = t.stopOrdered && t.posted, retryCancelled = t.cancelRetryOrdered && t.posted)
    }

    fun forChat(agentId: String, sessionId: String?): List<RunTracker> =
        if (sessionId == null) emptyList() else _trackers.value.filter { it.state.value.agentId == agentId && it.state.value.sessionId == sessionId }

    /**
     * The task the app knows to be running in a chat: sending, working, waiting for an answer, reconnecting,
     * parked, or over with a queued message still to go out. A failed send isn't running.
     */
    fun running(agentId: String, sessionId: String): RunTracker? {
        fun listed() = _trackers.value.lastOrNull { t ->
            val s = t.state.value
            s.agentId == agentId && (s.sessionId ?: s.plannedSessionId) == sessionId && !s.sendFailed && (s.outcome == null || (!s.synced && s.queued != null))
        }
        // A hand-off is recorded before the text leaves the finished task, and removed after its successor is
        // listed. Looking at the list on both sides of it therefore can't miss the message.
        return listed() ?: handoffs.values.firstOrNull { it.agentId == agentId && it.sessionId == sessionId }?.from ?: listed()
    }

    fun release(t: RunTracker) {
        t.cancel()
        _trackers.update { list -> list.filterNot { it === t } }
    }

    /** Takes a failed send off the list, once. No if it is being sent again or already gone. Its saved copy is the caller's to remove. */
    fun claimFailed(t: RunTracker): Boolean {
        if (!t.state.value.sendFailed || _trackers.value.none { it === t }) return false
        release(t)
        return true
    }

    /** It couldn't be taken back (storage): it is there again, as failed as it was. */
    fun relist(t: RunTracker) { _trackers.update { l -> if (l.any { it === t }) l else l + t } }

    /** Every task of this app run, also those already let go of: a later one can be over before an earlier one's reply is found. */
    private val asked = java.util.concurrent.ConcurrentLinkedQueue<RunUi>()
    /** Tasks begun since the app started: a restore read again later (after a failed read) may see their records before they are tracked. */
    private val born: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    override fun otherQuestions(state: RunUi): Set<String> = questionsSince(state.agentId, state.sessionId, state.startedAtMs, state.localId)

    /** What other tasks asked in a chat from then on, as far as the app knows. */
    fun questionsSince(agentId: String, sessionId: String?, atMs: Long, except: String): Set<String> =
        (asked + _trackers.value.map { it.state.value }).filter { it.localId != except && it.agentId == agentId && it.sessionId == sessionId && it.startedAtMs >= atMs }
            .mapTo(HashSet()) { it.userText.trim() }

    override suspend fun keepReply(state: RunUi, rows: List<MessageDto>?) {
        val chat = chatKey(state.agentId, state.sessionId ?: return)
        val extra = if (rows != null && state.deferredAttempts > 0) app.talaria.data.DeferredRows.duplicates(rows, state) else emptySet()
        if (extra.isNotEmpty()) deferred?.add(chat, extra)
        val cleanRows = if (extra.isEmpty() || rows == null) rows else rows.filterNot { it.key in extra }
        val (turn, text) = (if (cleanRows == null) null to state.readable else AnswerCheck.unsaved(cleanRows, state, otherQuestions(state)) ?: run {
            // A task that failed before Hermes saved even the question (signed out of its model): the phone's copy is the only one.
            // (Unless its own steps fill the whole page: then the question is only further back.)
            if (state.outcome == RunPhase.Failed && (cleanRows.size < 100 || (cleanRows.first().timestamp ?: Double.MAX_VALUE) * 1000 < state.startedAtMs) && AnswerCheck.question(app.talaria.history.Transcript.turns(cleanRows), state.userText, state.startedAtMs) < 0)
                kept?.save(chat, state.localId, app.talaria.data.KeptReply(state.userText, state.startedAtMs, "", null, repliedAtMs = state.repliedAtMs, sentAtMs = state.sentAtMs))
            return
        })
        if (text.isNotBlank() || (cleanRows == null && state.outcome == RunPhase.Failed)) kept?.save(chat, state.localId, app.talaria.data.KeptReply(state.userText, state.startedAtMs, text, turn, cut = state.outcome != RunPhase.Done, repliedAtMs = state.repliedAtMs, sentAtMs = state.sentAtMs))
    }

    /** The user dropped a failed send: forget it on disk too, so it's never sent on a later launch. */
    fun discard(t: RunTracker) {
        release(t)
        scope.launch { t.removed { records(t).forEach { store.removeRun(it) }; true }; gone(t); attached?.drop(t.state.value.files) }
    }

    /** App start: re-attach to every run that was live when the app was killed (§6.3). */
    suspend fun restore() { try { restoreAll() } finally { restored.complete(Unit) } }
    /** Done once the tasks of before are listed: until then "nothing runs" isn't known. */
    val restored = kotlinx.coroutines.CompletableDeferred<Unit>()

    private suspend fun restoreAll() {
        val records = AppStore.untilRead { store.activeRuns() }.filter { it.localId !in born } // a failed read would otherwise hide every running task until the next start
        // All of them before any starts: each must know where its own part of the chat ends.
        for (r in records) asked += RunUi(localId = r.localId, agentId = r.agentId, sessionId = r.sessionId, userText = r.userText, startedAtMs = r.startedAtMs)
        if (records.isNotEmpty()) added?.loaded()
        for (r in records) {
            if (_trackers.value.any { it.localId == r.localId || (r.runId != null && it.state.value.runId == r.runId) }) continue
            clients(r.agentId) ?: continue
            r.queuedChoice?.let { nextChoice[r.localId] = it; nextSaved[r.localId] = it }
            val agentId = r.agentId
            // Written by an older version of the app: bound to where the agent is now, so that a later edit can't redirect it.
            val here = agents().firstOrNull { it.id == agentId }?.baseUrl
            if (r.runId == null) {
                // Killed before the agent's answer arrived: replay the exact send (same key, same chat id) —
                // unless it had already failed: then it waits for an explicit "Tap to retry".
                val key = r.idempotencyKey ?: continue
                val initial = RunUi(
                    localId = r.localId, agentId = agentId, sessionId = r.sessionId.takeIf { r.sessionCreated },
                    plannedSessionId = r.sessionId.takeIf { !r.sessionCreated }, userText = r.userText, files = r.files,
                    startedAtMs = r.startedAtMs, requestedModel = r.requestedModel, requestedProvider = r.provider, queued = r.queued, queuedIfOk = r.queuedIfOk, unseen = true,
                    deferredAttempts = r.deferredAttempts, deferredBoundary = r.deferredBoundary,
                )
                val t = RunTracker(initial, { clients(agentId) }, this, scope, timing,
                    ModelChoice(r.requestedModel, r.provider, r.effort, r.fast), idempotencyKey = key, instructions = r.instructions, address = r.address ?: here, asksModel = r.asksModel)
                // Written before this was kept (no address either): it may have left, nobody knows when.
                t.posted = r.posted || r.address == null; t.postedBoot = r.postedBoot; t.postedAt = r.postedAt
                // Failed before it is listed: seen for a moment as one being sent, its "Message not sent" notice would be taken back for good.
                if (r.failed) t.markFailed(stop = r.stop, retryCancelled = r.retryCancelled)
                _trackers.update { it + t }
                // Stopped, it is only sent (again) if it may have left, to be able to stop it: the send itself decides that.
                if (!r.failed) t.startSend(stop = r.stop, retryCancelled = r.retryCancelled)
                continue
            }
            // Replay from the start (seq -1) so the work log and streamed text rebuild.
            val initial = RunUi(
                localId = r.localId, agentId = agentId, sessionId = r.sessionId,
                runId = r.runId, userText = r.userText, files = r.files, phase = RunPhase.Running, startedAtMs = r.startedAtMs, sentAtMs = r.sentAtMs,
                requestedModel = r.requestedModel, requestedProvider = r.provider, queued = r.queued, queuedIfOk = r.queuedIfOk, unseen = true,
                deferredAttempts = r.deferredAttempts, deferredBoundary = r.deferredBoundary,
                added = added?.of(chatKey(agentId, r.sessionId)).orEmpty().filter { it.task == r.localId },
            )
            val t = RunTracker(initial, { clients(agentId) }, this, scope, timing, ModelChoice(r.requestedModel, r.provider, r.effort, r.fast), address = r.address ?: here)
            _trackers.update { it + t }
            t.startFollow(stop = r.stop, retryCancelled = r.retryCancelled)
        }
    }

    fun kickAll() = _trackers.value.forEach { it.kick() }
    fun reconnectAll() = _trackers.value.forEach { it.forceReconnect() }

    // ---- RunHost ----
    override suspend fun ownChoice(state: RunUi, effort: String?, ask: suspend () -> String?): ModelChoice {
        fun agent() = agents().firstOrNull { it.id == state.agentId }
        val had = agent(); val chat = state.sessionId
        val model = ask()
        // As the chat was when it was sent: what is picked meanwhile is for the next one.
        var own = (had ?: agent() ?: return ModelChoice(model, null, effort)).choiceOf(chat, model).copy(effort = effort)
        // But for the provider, if it wasn't known then and that very model was picked since.
        if (own.provider.isNullOrBlank()) agent()?.choiceOf(chat, model)?.takeIf { it.model == own.model }?.let { own = own.copy(provider = it.provider) }
        // Its provider is in the agent's list, which may not be here (offline until now, or just started). Still not: none is named (SPEC 7.2).
        if (own.model != null && own.provider.isNullOrBlank()) withTimeoutOrNull(timing.askMs) { loadModels(state.agentId) }
        val c = sendable(state.agentId, own)
        // Remembered as with every send, unless the owner picked something meanwhile: that is newer.
        if (had != null && chat != null) try {
            store.updateAgent(state.agentId) { a ->
                if (a.lastModel != had.lastModel || a.fastChats[chat] != had.fastChats[chat]) a
                else a.copy(lastModel = c.model ?: a.lastModel, lastProvider = if (c.model == null) a.lastProvider else c.provider).withChosen(chat, c)
            }
        } catch (_: java.io.IOException) { } // a full phone forgets what was chosen last, and nothing else
        return c
    }
    override suspend fun persist(state: RunUi) {
        val sessionId = state.sessionId ?: state.plannedSessionId ?: return
        if (state.synced) return
        val t = _trackers.value.firstOrNull { it.localId == state.localId } ?: return // let go of: nothing about it is written any more
        val record = recordOf(state, t) ?: return
        // The swap couldn't be written earlier: do it with this first save, or a restart would send the message again.
        val old = unreplaced[state.localId]
        if (old == null) store.putRun(record) else { store.replaceRun(old.old, record, old.undelivered); unreplaced.remove(state.localId) }
    }

    override suspend fun saveAdded(state: RunUi) { added?.change(chatKey(state.agentId, state.sessionId ?: return)) { its(state, it) } }
    private fun its(state: RunUi, all: List<app.talaria.history.AddedWords>) = all.filterNot { it.task == state.localId } + state.added

    override suspend fun leftAdded(state: RunUi): List<app.talaria.history.AddedWords> {
        val a = added ?: return emptyList(); val chat = chatKey(state.agentId, state.sessionId ?: return emptyList())
        a.loaded()
        fun waits(w: app.talaria.history.AddedWords) = w.open && w.over == false && w.task != state.localId
        if (a.of(chat).none(::waits)) return emptyList()
        a.change(chat) { l -> l.map { if (waits(it)) it.copy(task = state.localId, state = app.talaria.history.AddedWords.State.Left, over = null, until = null) else it } }
        return a.of(chat).filter { it.open && it.task == state.localId }
    }

    /** The end of a task is one write, with what was added to it. */
    private suspend fun withAdded(state: RunUi, write: suspend (Pair<String, List<app.talaria.history.AddedWords>>?) -> Unit) {
        val chat = state.sessionId?.let { chatKey(state.agentId, it) }
        if (added == null || chat == null || (state.added.isEmpty() && added.of(chat).none { it.task == state.localId })) write(null)
        else added.change(chat, write = { write(chat to it) }) { its(state, it) }
    }

    private fun recordOf(state: RunUi, t: RunTracker?): ActiveRun? {
        val sessionId = state.sessionId ?: state.plannedSessionId ?: return null
        return ActiveRun(
            runId = state.runId, sessionId = sessionId, agentId = state.agentId,
            userText = state.userText, startedAtMs = state.startedAtMs, sentAtMs = state.sentAtMs, requestedModel = state.requestedModel,
            localId = state.localId, idempotencyKey = t?.idempotencyKey, sessionCreated = state.sessionId != null,
            provider = t?.choice?.provider, effort = t?.choice?.effort, fast = t?.choice?.fast == true, queued = state.queued, queuedIfOk = state.queued != null && state.queuedIfOk, queuedChoice = nextSaved[state.localId]?.takeIf { state.queued != null }, failed = state.sendFailed,
            instructions = t?.instructions, address = t?.address, stop = t?.stopOrdered == true, posted = t?.posted == true, postedBoot = t?.postedBoot, postedAt = t?.postedAt ?: 0, files = state.files,
            retryCancelled = t?.cancelRetryOrdered == true, deferredAttempts = state.deferredAttempts, deferredBoundary = state.deferredBoundary, asksModel = t != null && (t.asksModel || (t.toldModel && state.requestedModel == null)), // told only after [state] was read: it asks again
        )
    }

    /** Follow-ups whose finished task is still in storage because the swap failed, by follow-up id: that task, and the words that didn't reach it. */
    private class Unreplaced(val old: String, val undelivered: Pair<String, String>?)
    private val unreplaced = java.util.concurrent.ConcurrentHashMap<String, Unreplaced>()

    /** A queued message on its way from a finished task to the one that will carry it, by the finished task's id. */
    private class Handoff(val agentId: String, val sessionId: String, val from: RunTracker)
    private val handoffs = java.util.concurrent.ConcurrentHashMap<String, Handoff>()
    /** The follow-up created when a run with queued text ends, by the finished task's id; started by [settled]. */
    private val nextRun = java.util.concurrent.ConcurrentHashMap<String, RunTracker>()


    /**
     * The run ended. If it had a queued follow-up, the finished record is *replaced* by the follow-up in
     * one storage write, so a kill at any moment leaves either the old run (re-attaches, shows its end)
     * or the new pending send (replays) — never neither.
     */
    override suspend fun forget(state: RunUi) {
        val t = _trackers.value.firstOrNull { it.localId == state.localId }
        val sid = state.sessionId
        // #108: "Only if successful" and it didn't finish cleanly (or nobody knows how it ended): kept for the owner, not sent.
        val hold = state.queuedIfOk && !state.clean
        // On its way either way (to the next task, or kept back in the chat): a delete meanwhile finds it.
        val queued = t?.takeQueued { if (sid != null) handoffs[state.localId] = Handoff(state.agentId, sid, t) }
        val with = nextChoice.remove(state.localId); nextSaved.remove(state.localId)
        val held = queued?.takeIf { hold }?.let { q -> sid?.let { chatKey(state.agentId, it) to q } }
        val agent = agents().firstOrNull { it.id == state.agentId }
        // Words that didn't reach it (§6.4) go with its record, in the one write: kept for that chat until sent or dismissed.
        // A swap to this one that was never written carries its own.
        val carried = unreplaced.remove(state.localId)?.undelivered?.second
        val undelivered = listOfNotNull(carried, state.pendingSteer).takeIf { it.isNotEmpty() }?.let { w -> sid?.let { chatKey(state.agentId, it) to w.joinToString("\n\n") } }
        var handedOn = false
        try {
            if (t != null && queued != null && !hold && sid != null && agent != null) {
                val nextBoundary = state.transcript?.lastOrNull()?.key // no rows prove nothing: a task just ran in this chat
                val goes = with?.behind(t)
                val next = newTracker(agent, sid, queued, goes ?: t.choice, boundary = nextBoundary, after = t.localId, asksModel = goes != null && goes.model == null).also { n -> if (t.address != null) n.address = t.address } // what was queued for one machine never goes to another
                // Storage that can't be written must not swallow the message: the successor still goes out, and
                // if its own save fails too it stays on screen as "Not sent".
                try { recordOf(next.state.value, next)?.let { r -> withAdded(state) { store.replaceRun(state.localId, r, undelivered, it) }; delivered(state) } } catch (_: java.io.IOException) { unreplaced[next.localId] = Unreplaced(state.localId, undelivered) }
                nextRun[state.localId] = next
                handedOn = true
            } else {
                // A full phone: its record stays, and the next start rebuilds the words with it (docs/SENDING.md).
                try { withAdded(state) { store.removeRun(state.localId, undelivered, held, it) }; delivered(state) } catch (_: java.io.IOException) { }
            }
        } finally {
            if (!handedOn) handoffs.remove(state.localId)
        }
    }

    /**
     * It ended in the open chat just after the owner had left, before Android said the app was away ([settled] took it as read):
     * unread after all, as if it had ended a second later. Not when they are back already.
     */
    fun endedUnseen(tracker: RunTracker) {
        val s = tracker.state.value
        val key = chatKey(s.agentId, s.sessionId ?: return)
        if (!isShown(key) || read(key) || tracker.suppressNotice) return // not shown: marked when it ended
        if (archived.computeIfPresent(key) { _, _ -> true } != null) return // off the list meanwhile
        scope.launch { try { if (!isDeleted(s.agentId, s.sessionId)) store.setEnded(key, endingOf(s, clock(), whyFailed)) } catch (_: java.io.IOException) { } } // a full phone: only the mark is missing
    }

    override fun settled(tracker: RunTracker) {
        val s = tracker.state.value
        val key = s.sessionId?.let { chatKey(s.agentId, it) }
        if (key != null) {
            val told = justEnded.value[key]
            val news = !read(key) && !tracker.suppressNotice
            scope.launch {
                try { if (news && !isDeleted(s.agentId, s.sessionId.orEmpty()) && archived.computeIfPresent(key) { _, _ -> true } == null) store.setEnded(key, told ?: endingOf(s, clock(), whyFailed)) }
                finally { if (news) kotlinx.coroutines.delay(STORED_MS); justEnded.update { if (told != null && it[key] === told) it - key else it } }
            }
        }
        endedCount.update { it + 1 }
        if (s.pendingSteer != null) onUndelivered(s)
        onSettled(tracker)
        // A "Send after it finishes" message goes out as a new run in the same chat.
        // Started synchronously, so the next run is registered before anyone looks for the chat's live task.
        nextRun[tracker.localId]?.let { next ->
            _trackers.update { it + next }
            next.startSend()
            nextRun.remove(tracker.localId)
        }
        handoffs.remove(tracker.localId) // only now that its successor is listed
        // A screen that shows this task keeps its own hold on it until the reply is in its history, whatever happens here.
        if (key == null || !isShown(key)) release(tracker)
    }

}

/**
 * A task as [RunRegistry.quietStates] gives it: nothing that changes as it streams or polls. Of the answer only whether there
 * is one (the tasks sheet says "Writing the answer…"), of `progress_at` only whether the agent sends it (1.10.0 review).
 */
fun RunUi.quiet(): RunUi = copy(answer = answer.trimStart().take(1), streamed = app.talaria.history.StreamedText(), lastSeq = -1, commentary = "", transcript = null, idSeq = 0, lastSignMs = null,
    progressAt = progressAt?.let { 0.0 }, log = log.filter { it is LogItem.Tool })

/** What storage was told is on every screen by then. */
private const val STORED_MS = 500L

/**
 * #193: how a task ended, for its chat's row. One whose end nobody saw says only that it finished. #145: and how many of its requests
 * ran out, told from its history as it was read at the end; when in doubt, none.
 */
internal fun endingOf(s: RunUi, now: Long, why: (RunUi) -> String?): app.talaria.data.Ending {
    val at = s.endedAtMs ?: now
    return when {
        s.expired -> app.talaria.data.Ending(app.talaria.data.Ending.How.Finished, at).missing(s)
        s.outcome == RunPhase.Cancelled -> app.talaria.data.Ending(app.talaria.data.Ending.How.Stopped, at)
        s.outcome == RunPhase.Done && s.error !is RunError.Failed -> app.talaria.data.Ending(app.talaria.data.Ending.How.Finished, at, firstLine(app.talaria.history.AnswerCards.plain(s.finalText, on = false))).missing(s)
        else -> app.talaria.data.Ending(app.talaria.data.Ending.How.Failed, at, why(s)?.let { app.talaria.links.WebAddress.plain(it, LINE_CHARS) }?.trimEnd('.', '…', ' ')?.ifBlank { null })
    }
}

private fun app.talaria.data.Ending.missing(s: RunUi): app.talaria.data.Ending = runCatching {
    val all = app.talaria.data.DeferredRows.withoutDuplicates(s.transcript.orEmpty(), s)
    val rows = app.talaria.history.MissedApprovals.taskRows(all, s.userText, if (s.expired) "" else s.finalText, s.startedAtMs, (s.sentAtMs ?: s.startedAtMs) + CLOCKS_MS)
    copy(approvals = app.talaria.history.MissedApprovals.of(rows).size, questions = app.talaria.history.MissedQuestions.count(rows))
}.getOrDefault(this)

/** The phone's clock and the agent's may differ this much (as AnswerCheck has it). */
private const val CLOCKS_MS = 120_000L
private const val LINE_CHARS = 160
private val LINE_MARKS = Regex("^\\s*(?:(?:#{1,6}|>|[-*+]|\\d{1,3}[.)])\\s+)+")

/** A reply's first line with words in it, as it is read: without Markdown's marks, on one line, not too long. */
internal fun firstLine(text: String): String? = text.take(4_000).lineSequence()
    .filterNot { it.trimStart().startsWith("```") }
    .map { app.talaria.links.WebAddress.plain(app.talaria.markdown.InlineParser.let { p -> p.plain(p.parse(it.replace(LINE_MARKS, ""))) }, LINE_CHARS) }
    .firstOrNull { l -> l.any(Char::isLetterOrDigit) }
