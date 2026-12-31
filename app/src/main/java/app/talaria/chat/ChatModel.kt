package app.talaria.chat

import android.net.Uri
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import app.talaria.AppGraph
import app.talaria.api.ApiException
import app.talaria.api.MessageDto
import app.talaria.api.Prompt
import app.talaria.api.SessionDto
import app.talaria.attach.Attached
import app.talaria.attach.Parts
import app.talaria.attach.tooMuch
import app.talaria.data.Addition
import app.talaria.data.AgentConfig
import app.talaria.data.ChatDraft
import app.talaria.data.DeferredRows
import app.talaria.data.Drafts
import app.talaria.data.KeptReply
import app.talaria.data.Waiting
import app.talaria.data.chatKey
import app.talaria.history.AddedRows
import app.talaria.history.AddedWords
import app.talaria.history.AnswerCards
import app.talaria.links.ReadSources
import app.talaria.history.CardedReply
import app.talaria.history.JobWords
import app.talaria.history.ReplyQuote
import app.talaria.history.StepOutput
import app.talaria.history.Transcript
import app.talaria.history.Turn
import app.talaria.notify.Notifier
import app.talaria.run.LogItem
import app.talaria.run.ModelChoice
import app.talaria.run.RunError
import app.talaria.run.RunPhase
import app.talaria.run.RunTracker
import app.talaria.run.RunUi
import app.talaria.run.Why
import app.talaria.run.clean
import app.talaria.run.ownSteps
import app.talaria.ui.chat.Answering
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * State holder for one chat screen (§5.3, §6, §7). History comes from `/messages` (cache first),
 * live runs from [app.talaria.run.RunRegistry]; when a run ends its transcript is merged in one step.
 */
class ChatModel(
    private val graph: AppGraph,
    private val scope: CoroutineScope,
    private val toaster: Messages,
    agentId: String,
    session: SessionDto?,
    /** A new chat opened with text in the box ("Ask {agent} instead"): drafted apart from an ordinary new chat. */
    private val prefilled: Boolean = false,
    /** How an agent's errors are worded and said. */
    private val errors: ErrorWords = graph.apiErrorWords,
    /** The model it went to before the phone closed the app, and whether the owner had picked that in it ([picked]). */
    chosen: ModelChoice? = null, chosenPicked: Boolean = true,
    /** The agent hadn't answered a pick by then. Whether it took it only its record says: until that is in, the chat's model isn't known, as with one opened by its id. */
    unanswered: Boolean = false,
) {
    /** The history as loaded from the agent, and its paging. */
    private val pages = ChatHistory()
    private val merging = mutableSetOf<String>()
    /** True once live server history (not only cached rows) has been applied to this screen. */
    private var serverSynced = false

    private val chat = WhichChat(graph.agents, agentId, session, prefilled)
    val agentId: String get() = chat.agentId
    val session: SessionDto? get() = chat.session
    val sessionId: String? get() = chat.sessionId
    val agent: AgentConfig? get() = chat.agent
    val chatInfo: SessionDto? get() = chat.info

    /** Counts the owner's own sends, so the screen knows when to jump to the bottom. */
    var sends by mutableStateOf(0)
        private set
    /** The sends the screen has already jumped for: coming back to it from another screen isn't a new one. */
    var sendsShown = 0

    /** Told when the agent took a model picked here. */
    var onModel: (agentId: String, sessionId: String, model: String) -> Unit = { _, _, _ -> }
    /** What the next message goes with (§7.2). */
    private val modelChoice: ChatChoice = ChatChoice(
        graph, chat, toaster, errors,
        tasks = { shownTasks() }, others = { otherScreens().map { it.modelChoice } }, sentHere = { sends > 0 },
        onModel = { a, s, m -> onModel(a, s, m) }, chosen = chosen, chosenPicked = chosenPicked, unanswered = unanswered,
    )
    val choice: ModelChoice get() = modelChoice.choice
    val choiceKnown: Boolean get() = modelChoice.choiceKnown
    val picked: Boolean get() = modelChoice.picked
    val keepsModel: Boolean get() = modelChoice.keepsModel
    val waitsForAgent: Boolean get() = modelChoice.waitsForAgent
    fun sendChoice(): ModelChoice = modelChoice.sendChoice()
    fun pickRecent(c: ModelChoice) = modelChoice.pickRecent(c)
    fun pickModel(model: String, provider: String?) = modelChoice.pickModel(model, provider)
    fun pickEffort(effort: String?) = modelChoice.pickEffort(effort)
    fun pickFast(on: Boolean) = modelChoice.pickFast(on)

    val history: List<MessageDto> get() = pages.history
    /** See [ChatHistory.compactedOffered]. */
    val compactedOffered: Boolean get() = pages.compactedOffered
    val hasOlder: Boolean get() = pages.hasOlder
    var loadingOlder by mutableStateOf(false)
        private set
    var loadingFirst by mutableStateOf(false)
        private set
    var loadError by mutableStateOf<String?>(null)
        private set
    /** The app's returns to the front, as last looked at by this chat (it refreshes on one it hasn't). */
    var lookedAtReturns = graph.returns.value

    /** Local ids of runs started or followed from this screen. */
    private val myRuns = mutableStateListOf<String>()
    /**
     * The tasks this screen shows, held until their reply is in [history]. The app may let go of a finished task at any
     * moment (another screen closing, the chat not marked as shown): what the owner is reading must not go with it.
     */
    private val held = mutableStateMapOf<String, RunTracker>()
    val merged = mutableStateMapOf<String, Boolean>()
    /** Finished runs whose question never showed up in history: their overlay stays as the turn. */
    val liveKept = mutableStateMapOf<String, Boolean>()
    /** DEC-4: of those, whether the agent has the question all the same ([TaskInHistory.hasQuestion]). Missing: not known. */
    val agentHas = mutableStateMapOf<String, Boolean>()
    val meta = mutableStateMapOf<String, TurnMeta>()
    /** By turn, the task whose live row it took the place of on this screen: its reply stays where that stood. */
    val tookOver = HashMap<String, String>()
    /** By turn, the task whose row on this screen it goes on in, for as long as the chat is open. Not a task cut into several turns by words added to it. */
    val rowOf = HashMap<String, String>()
    val sources = ReadSources()
    /** #102: the details of replies this phone saw end, by turn; kept in the cache so they outlive the screen. */
    val details = mutableStateMapOf<String, ReplyDetails>()
    /** What the reader has opened in the turns. */
    private val opened = OpenedInTurns()
    val logOpen get() = opened.logs
    val stepOpen get() = opened.steps
    val failedOnly get() = opened.failedOnly
    val wrapped get() = opened.wrapped
    fun stepIsOpen(turn: String, step: String) = opened.stepIsOpen(turn, step)
    fun toggleStep(turn: String, step: String) = opened.toggleStep(turn, step)
    fun logKey(task: String, part: String?) = opened.logKey(task, part)

    private val draftKey: String get() = chat.box
    /** The ordinary message box. Own-words answers are kept apart ([ownWords]) and never end up here by themselves. */
    var draft: String
        get() = graph.drafts[draftKey].text
        set(v) { if (v.isBlank()) plans.boxEmptied(); graph.drafts.setText(draftKey, v) }
    /** What is attached to the ordinary message, not sent yet. */
    val files: List<Attached> get() = graph.drafts[draftKey].files
    val attaching: Int get() = graph.importer.busy(draftKey)
    /** What was picked with +. It can come back after a Send that was tapped as the picker opened: then it is to be picked again. */
    fun attach(uris: List<Uri>) { onItsWay()?.let { toaster.show("$it Then pick it again.") } ?: graph.importer.add(draftKey, uris) }
    /** The camera's photo is nowhere else, so it is never refused: a message on its way out of the box has changed then, and waits for another Send. */
    fun attachPhoto(f: File) = graph.importer.addPhoto(draftKey, f)
    /** WRITE-13: into the message, never an answer. [letGo]: see [app.talaria.attach.Importer.addPasted]. */
    fun attachPasted(uris: List<Uri>, letGo: () -> Unit) = graph.importer.addPasted(draftKey, uris, letGo)
    /** WRITE-13: why the box takes no picture at this moment; empty: it is locked. Null: it does. Asked as it is pasted, the box may not be drawn anew yet. */
    fun noPicture(): String? = when { graph.locked.value -> ""; answering != null -> "A picture can't go with an answer."; else -> onItsWay() }
    /** Why nothing can be attached at this moment, by whatever way: a message is on its way out of the box. Null: it can. */
    fun onItsWay(): String? = if (holding != null || placing) Drafts.WAIT else graph.drafts.whyNot(draftKey)
    /** 1.12.1 (KEEP-6): a photo kept in Saved, by its note's id. */
    fun attachKept(id: String) = graph.importer.addKept(draftKey) { graph.collected.photoBytes(id) }
    fun detach(a: Attached) = graph.importer.remove(draftKey, a)
    /** 0.0.10: a PDF with all its pages. */
    fun detach(all: List<Attached>) = graph.importer.remove(draftKey, all)
    fun stopAttaching() = graph.importer.cancel(draftKey)
    /** 1.12.4 (#214): a PDF that went in as words, its pages as pictures instead. */
    fun canBePictures(a: Attached) = graph.importer.canBePictures(a)
    fun asPictures(a: Attached) = graph.importer.asPictures(draftKey, a)
    fun picture(a: Attached): ByteArray? = graph.attached.get(a)

    /** What Send does with the words in the box. */
    val plans = SendPlans(::atWork)
    var mode: ComposeMode
        get() = plans.mode
        set(m) { plans.mode = m }
    fun plan(): SendPlan = plans.now()
    /** The task a message could go into or after. */
    private fun atWork(): RunTracker? = activeRun(graph.runs.trackers.value)?.takeIf { it.state.value.error !is RunError.Compressing }

    /** DEC-10: a question's answer, typed in the box. */
    val ownWords = OwnWords(
        chat, graph.drafts, graph.scope, toaster,
        active = { activeRun(graph.runs.trackers.value) }, tasks = { shownTasks() },
        boxEmpty = { draft.isBlank() && files.isEmpty() && attaching == 0 }, onSend = { sends++ },
    )
    val answering: Prompt? get() = ownWords.answering

    /** The last refresh failed and what's shown came from the phone. */
    var showingSaved by mutableStateOf(false)
        private set
    var refreshing by mutableStateOf(false)
        private set

    /** Words that came back unsent. */
    private val returned = ReturnedWords(graph, chat, scope, toaster)
    var undelivered: String?
        get() = returned.undelivered
        set(v) { returned.undelivered = v }
    var heldBack: String?
        get() = returned.heldBack
        set(v) { returned.heldBack = v }
    fun dismissUndelivered() = returned.dismissUndelivered()
    fun dismissHeld() = returned.dismissHeld()
    fun editHeld(onDone: (Drafts.Moved) -> Unit) = returned.editHeld(onDone)

    /** Replies the agent's history doesn't hold. */
    private val keptHere: KeptHere = KeptHere(
        graph, chat, turns = { turnsNow() }, hasOlder = { hasOlder }, tasks = { shownTasks() }, others = { otherScreens().map { it.keptHere } },
    )
    val kept: Map<String, KeptReply> get() = keptHere.replies

    /** #223: what was added to this chat's tasks. */
    val added = AddedToTasks(graph, chat, history = { history }, tasks = { shownTasks() }, onReturned = returned::read)
    private val inHistory = TaskInHistory(pages, rows = { visibleHistory }, turns = { turnsNow() }, addedRows = { added.rows }, otherQuestions = graph.runs::otherQuestions)
    /** CMP-1: approvals that ran out while the owner was away. */
    val missed = MissedHere(graph.store, chat, graph.scope, rows = { visibleHistory })
    /** Working tasks that say nothing. */
    val quiet = QuietTasks(graph, chat)
    /** What came while the app was off screen. */
    val away = SinceAway()

    /** The first message is being saved. */
    private var moving by mutableStateOf(false)
    /** A send is being placed: what the chat holds is about to change hands. */
    val placing: Boolean get() = moving
    /** Sent while the message before it was still being saved ([moving]), so with no task to go after yet: sent once there is one. One at most; its words stay where they are until then. */
    private var behind: (() -> Unit)? = null
    private var behindFrom: From? = null
    val isNew: Boolean get() = session == null && myRuns.isEmpty() && !moving

    // ------------------------------------------------------------ opening

    /** READ-1: the chat was opened on a reply not read yet, and its reader hasn't moved: it stays at that reply's start ([app.talaria.ui.chat.LandOnReply]). */
    var landing by mutableStateOf(false)
    /** That reply's words, once the agent's own rows are in: one that comes after it is not gone to. */
    var landedOn: String? = null
    private var awaits = false // back in the app: that reply may come only with the messages asked for next
    fun land(back: Boolean = false) { landedOn = null; awaits = back; landing = true }
    @Volatile private var moved = false
    /** The reader went somewhere themselves (a scroll, a jump, a message sent, something opened): a landing is over, and the one for opening the chat, if it is still to come, isn't done. */
    fun readerMoved() { moved = true; landing = false; moves++ }
    /** How often: some of those moves are over at once, and nothing else tells of them. */
    var moves = 0; private set
    fun awaited() { if (awaits) { awaits = false; landedOn = null } }

    private fun open(s: SessionDto) {
        val key = chatKey(agentId, s.id)
        graph.runs.show(this, key)
        // The app's scope: opened and straight back is read too.
        val justEnded = key in graph.runs.justEnded.value // the list shows it as unread before storage has it
        graph.scope.launch { if (runCatching { graph.store.takeUnread(key) }.getOrDefault(false) || justEnded) { if (!moved) land() } } // a full phone can't save it: no crash for a mark
        returned.read()
        Notifier.cancel(graph.context, agentId, s.id)
        graph.runs.forChat(agentId, s.id).forEach { take(it) }
        readSaved(s.id)
        refreshLatest()
    }

    /**
     * The saved copy has been read (or there is none to read). Until then a kept reply isn't shown: it could stand in front of
     * the fuller reply the saved copy holds.
     */
    var savedRead by mutableStateOf(session == null)
        private set

    /** What the phone saved of the chat, read off the main thread while the agent is asked. */
    private fun readSaved(sid: String) {
        val a = agentId
        // Another screen of this chat is up (a notification opened over it): this one starts from its rows, not from an
        // empty moment while the disk is read. They are newer than the saved copy, which then isn't used.
        val other = graph.runs.shownBy(chatKey(a, sid)).firstNotNullOfOrNull { o -> (o as? ChatModel)?.takeIf { it !== this && it.savedRead } }
        val copied = other != null && other.history.isNotEmpty()
        if (other != null) { if (copied) { pages.fromCache(other.history); if (other.serverSynced) serverSynced = true }; other.details.forEach { (k, d) -> details.putIfAbsent(k, d) }; savedRead = true }
        scope.launch {
            val (rows, kept) = withContext(graph.cacheIo) { graph.cache.messages(a, sid)?.also(Transcript::readAhead) to graph.cache.details(a, sid) }
            graph.sent.ready()
            savedRead = true
            if (agent == null || agentId != a || sessionId != sid) return@launch // another chat by now, or its agent gone
            // Only before the agent's own rows are in: those are newer than anything saved. A failed ask then shows what was saved.
            if ((copied || rows != null && pages.fromCache(rows)) && history.isNotEmpty() && loadError != null) { loadError = null; showingSaved = true }
            kept.forEach { (k, d) -> if (k !in details) details[k] = d }
            picturesHere()
        }
    }

    /** 0.0.9: the pictures the messages loaded name are this chat's too, also in a copy of the chat they were sent in: they stay as long as it does. */
    private fun picturesHere() {
        val sid = sessionId ?: return
        if (goneThere || graph.sent.known.isEmpty()) return
        graph.sent.seen(agentId, sid, history.filter { it.role == "user" }.flatMap { Parts.read(it.text, it.imageCount).hashes })
    }
    /** The agent has no such chat any more. */
    private var goneThere = false

    /** The last read got no answer from the agent; [cameBack]: how often it had come back when that began. */
    private var unread = false
    private var cameBack = 0
    /** #203: the agent can be reached again, and this chat couldn't be read before it came back: it is, once. */
    fun readAgain(came: Map<String, Int>) { if (unread && !refreshing && (came[agentId] ?: 0) > cameBack) refreshLatest() }

    fun refreshLatest() {
        val sid = sessionId ?: return
        val client = graph.client(agentId) ?: return
        if (refreshing) { lookAgain = true; return } // asked for during one: what came meanwhile may not be in it
        refreshing = true
        cameBack = graph.health.cameBack.value[agentId] ?: 0; unread = false
        loadingFirst = history.isEmpty()
        scope.launch {
            try {
                val look = titleLooks.begin()
                val asked = modelChoice.timesTaken
                val info = try { client.getSession(sid) } catch (_: ApiException) { null } // before the rows: what comes after them isn't seen yet
                pages.pageLock.withLock {
                    val page = client.messages(sid, PAGE).data
                    withContext(Dispatchers.Default) { Transcript.readAhead(page) }
                    graph.sent.ready()
                    applyLatest(page)
                    if (page.size >= PAGE) pages.hasOlder = true
                    pages.offerCompacted(client, sid) // all of the live rows in one page
                }
                loadError = null
                modelChoice.learn(info, asked)
                info?.let { chat.recorded(it); learnTitle(it, look); graph.seen(agentId, sid, it.message_count) }
            } catch (e: ApiException) {
                unread = e.kind == ApiException.Kind.Network
                if (e.noSuchChat) { // deleted elsewhere: its pictures go here too, also those sent before Hermes shortened it (only the saved list names its first part)
                    goneThere = true
                    val a = agentId
                    val first = withContext(graph.cacheIo) { graph.cache.sessions(a) }?.firstOrNull { it.id == sid }?.lineageRootId
                    graph.sent.forgetChats(a, listOfNotNull(sid, first))
                }
                if (history.isEmpty()) loadError = agent?.let { errors.text(it, e) } else showingSaved = true
            } finally {
                loadingFirst = false
                refreshing = false
                if (lookAgain) { lookAgain = false; refreshLatest() }
            }
        }
    }
    private var lookAgain = false

    /** Call with [ChatHistory.pageLock] held. */
    private fun applyLatest(page: List<MessageDto>, limit: Int = PAGE) {
        pages.applyLatest(page, limit)
        serverSynced = true
        showingSaved = false
        sessionId?.let { sid -> val a = agentId; val rows = history; graph.scope.launch(graph.cacheIo) { graph.cache.putMessages(a, sid, rows) } }
        goneThere = false; picturesHere()
        keptHere.settle(); added.settle()
        olderThanTasks = false
        findAgain()
    }

    /** More of the history is here: the tasks that ended without it are looked for again, further back if need be. Until then a failed one's card has no button (DEC-4). */
    private fun findAgain() {
        if (liveKept.isEmpty() || olderThanTasks) return
        val left = shownTasks().filter { liveKept[it.localId] == true && inHistory.turnOf(it.state.value) == null }
        // Once it is known to have the question, a history with a page missing doesn't take that back: "Send again" would do the finished steps twice.
        for (t in left) inHistory.hasQuestion(t.state.value)?.let { if (agentHas[t.localId] != true) agentHas[t.localId] = it }
        onRunStates()
        if (left.any(::hasNoButton)) loadOlder(userAsked = true)
    }
    /** [history] is from before a task that is over ([liveKept]): that its question isn't in it says nothing. */
    private var olderThanTasks = false
    private fun hasNoButton(t: RunTracker) = liveKept[t.localId] == true && agentHas[t.localId] == null && t.state.value.let { it.error != null && it.finishedSteps > 0 }

    /** A page failed to load: stop paging automatically until the user taps retry or the chat reloads. */
    var olderFailed by mutableStateOf(false)

    fun loadOlder(userAsked: Boolean = false) {
        if (loadingOlder || !hasOlder || sessionId == null || (olderFailed && !userAsked)) return
        loadingOlder = true
        scope.launch {
            try { olderFailed = !loadOlderNow(TRANSCRIPT_WINDOW) } finally { loadingOlder = false }
            if (!olderFailed) { picturesHere(); findAgain() }
        }
    }

    // ------------------------------------------------------------ runs

    fun trackers(all: List<RunTracker>): List<RunTracker> =
        (all.filter { it.localId in myRuns } + held.values.filter { h -> h.localId in myRuns && all.none { it.localId == h.localId } }).sortedBy { it.state.value.startedAtMs }
    /** Those this screen shows now. */
    private fun shownTasks(): List<RunTracker> = trackers(graph.runs.trackers.value)

    /** A sheet or dialog covers the chat: nothing under it is seen. Set by the screen. */
    var covered by mutableStateOf(false)
    /** 0.0.9: nothing is asked, looked for or open that needs the whole width: with little height the chat may stand beside the box. Set by the screen. */
    var mayStandBeside by mutableStateOf(false)
    private var ticks: Pair<Pair<String, Int?>, SnapshotStateMap<String, Boolean>>? = null
    /** What is ticked on a question with several answers, kept while an approval takes its card's place. Of one question at a time. */
    fun ticksFor(p: Prompt): SnapshotStateMap<String, Boolean> {
        ticks?.let { (of, t) -> if (of == p.id to p.generation) return t }
        return mutableStateMapOf<String, Boolean>().also { ticks = (p.id to p.generation) to it }
    }
    /** #191: what was tapped on each prompt that still waits, and whether it may not have arrived (the cards' own state, kept while another screen covers them). */
    private val answers = HashMap<Any, Answering>()
    /** For an answer on its way: it outlives this screen. */
    val appScope: CoroutineScope get() = graph.scope
    /** [sent]: an answer that was on its way already when this screen came: its button's name, and what comes of it. */
    fun answerTo(prompt: Any, sent: () -> Pair<String, Deferred<RunTracker.Result>>?) = answers.getOrPut(prompt) {
        val s = sent() ?: return@getOrPut Answering()
        Answering(s.first).also { a -> graph.scope.launch { a.done(s.second.await() != RunTracker.Result.Failed) } }
    }
    fun answersOnlyFor(prompts: List<Any>) { answers.keys.retainAll(prompts.toSet()) }
    /** #117: the approval (its id and generation) pulled up into the decision desk; only a view, never an answer. */
    var desk by mutableStateOf<Pair<String, Int?>?>(null)
    /**
     * #153: the approval (its id and generation) Hermes confirmed denied here: follow-up suggestions are offered for it until one
     * is used, they are dismissed, something is sent or another prompt comes. On this screen only (not saved): only a view.
     */
    var deniedFollowUp by mutableStateOf<Pair<String, Int?>?>(null)
    /** #153: a suggestion goes in the box after anything already there (never over it), for the owner to check. Sends nothing. */
    fun useFollowUp(text: String) { graph.drafts.update(draftKey) { it.copy(text = Drafts.joined(it.text, text)) }; deniedFollowUp = null }

    /** The tasks shown as live turns (running, or over and not yet in [history]), oldest first. */
    fun liveRuns(all: List<RunTracker>, stateOf: (RunTracker) -> RunUi = { it.state.value }): List<Pair<RunTracker, RunUi>> =
        trackers(all).map { it to stateOf(it) }.filter { merged[it.first.localId] != true || it.second.transcript == null || liveKept[it.first.localId] == true }.map { (t, s) -> t to stillUnread(s) }

    /** #223: a finished task's card says "Not read yet" only while the chat's own list does: that one is looked at again, the card's copy isn't. */
    private fun stillUnread(s: RunUi): RunUi {
        if (s.outcome == null || s.added.none { it.state == AddedWords.State.Waiting }) return s
        val waits = added.here.filter { it.task == s.localId && it.state == AddedWords.State.Waiting }.mapTo(HashSet()) { it.id }
        return s.copy(added = s.added.filter { it.state != AddedWords.State.Waiting || it.id in waits })
    }

    /** #181: superseded duplicate user row keys from automatic compression retries in this chat. */
    val hiddenRows: Set<String> get() = chat.key?.let { graph.deferredRows.of(it) }.orEmpty()
    private val visibleHistory: List<MessageDto> get() = hiddenRows.let { hide -> if (hide.isEmpty()) history else history.filterNot { it.key in hide } }

    private val built = BuiltTurns()
    private fun turnsNow(): List<Turn> = AddedRows.marked(built.of(visibleHistory), added.here)

    /** The history turns shown above them. */
    fun shownTurns(live: List<Pair<RunTracker, RunUi>>): List<Turn> {
        val states = live.map { it.second }
        // While a run is live, history rows from its user message on are covered by the overlay.
        val first = states.filter { !it.synced || merged[it.localId] != true }.minByOrNull { it.startedAtMs }
        val turns = AddedRows.notTwice(AddedRows.marked(built.of(inHistory.rowsAbove(first)), added.here), states)
        return if (savedRead) keptHere.shownIn(turns, live.mapTo(HashSet()) { it.first.localId }) else turns
    }

    /** This screen shows [t] from now on, and sees it through to its merge even if the app lets go of it. */
    private fun take(t: RunTracker) {
        if (t.localId !in myRuns) myRuns += t.localId
        if (held.put(t.localId, t) != null) return
        modelChoice.taskHere(t)
        quiet.sentElsewhere(t)
        scope.launch { t.state.first { it.synced }; onRunStates() }
    }

    private fun letGo(t: RunTracker) {
        away.letGo(t.state.value)
        myRuns.remove(t.localId); held.remove(t.localId); liveKept.remove(t.localId); agentHas.remove(t.localId)
        graph.runs.release(t)
    }

    /** The other screens that show this chat. */
    private fun otherScreens(): List<ChatModel> = chat.key?.let { graph.runs.shownBy(it) }.orEmpty().filterIsInstance<ChatModel>().filter { it !== this }

    private fun onRunStates() {
        ownWords.dropSettled()
        // A kept overlay (its question wasn't in history) goes once history catches up, so it isn't shown twice.
        for (t in shownTasks().filter { liveKept[it.localId] == true }) {
            if (inHistory.turnOf(t.state.value) != null) finishMerge(t, t.state.value)
        }
        // Runs started elsewhere for this chat (a queued "send after" message, a restored run) show here too.
        sessionId?.let { sid -> graph.runs.forChat(agentId, sid).forEach { if (merged[it.localId] != true) take(it) } }
        ownWords.lookAtPrompts()
        for (t in shownTasks()) {
            val s = t.state.value
            if (session == null && s.sessionId != null && s.agentId == agentId) adoptSession(s.sessionId, t.choice)
            modelChoice.toldBy(t)
            quiet.sentElsewhere(t)
            if (s.synced && merged[t.localId] != true) mergeRun(t, s)
            // Once, when it failed for a reason a limit may explain: the reset time is only there.
            val why = (s.error as? RunError.Failed)?.why
            if ((why == Why.Limit || why == Why.Down || why == Why.Throttled) && quiet.lookAtEnd(t.localId)) scope.launch { graph.models.look(agentId) }
        }
    }

    private fun noChatYet(t: RunTracker) = t.state.value.let { it.agentId == agentId && it.sessionId == null && it.sendFailed }

    /** Told when a new chat gets its id, so that coming back to this screen comes back to this chat. */
    var onAdopted: (agentId: String, session: SessionDto) -> Unit = { _, _ -> }

    /** [sent]: what its first message went with, and the agent has the chat on. */
    private fun adoptSession(id: String, sent: ModelChoice) {
        // Another message's chat now: one that still has none waits for the next new chat.
        shownTasks().filter { noChatYet(it) }.forEach { myRuns.remove(it.localId); held.remove(it.localId) }
        val typedMeanwhile = draftKey
        val since = modelChoice.startedWith(sent)
        chat.session = SessionDto(id = id, model = choice.model, title = null, last_active = graph.runs.now() / 1000.0)
        graph.runs.show(this, chatKey(agentId, id))
        graph.drafts.move(typedMeanwhile, draftKey)
        modelChoice.keepChoice()
        session?.let { onAdopted(agentId, it) }
        since?.model?.let { modelChoice.pickModel(it, since.provider, withLevel = since.effort != sent.effort, level = since.effort, fast = since.fast) }
    }

    /** The task that waits for the owner, as it is at this moment (what is drawn can be a frame behind). */
    private fun waitsFor(): RunTracker? = current()?.takeIf { t -> t.state.value.let { !it.lost && !it.stopping && it.prompts.isNotEmpty() } }

    /** Dictated words go to the end of the box they were meant for, for review. */
    fun addSpoken(target: Prompt?, said: String) {
        val (quote, old) = ReplyQuote.split(if (target != null) ownWords.answerText(target) else draft) // #55: a quote stays framed at the start
        val kept = old.trimEnd(' ', '\t')
        val text = (if (old.isBlank()) said else if (kept.endsWith('\n')) kept + said else "$kept $said").let { if (quote != null) ReplyQuote.withQuote(it, quote) else it }
        if (target != null) ownWords.setAnswer(target, text) else draft = text
    }

    private fun mergeRun(t: RunTracker, s: RunUi) {
        added.lookedFor(s.added.filter { it.state == AddedWords.State.Left && it.over == false }.map { it.id }) // its end has looked just now
        val transcript = s.transcript
        if (transcript == null) {
            merged[t.localId] = true; liveKept[t.localId] = true
            unread = true; olderThanTasks = true
            if (s.pendingSteer != null || s.queuedIfOk) returned.read()
            return findLater(t)
        }
        if (!merging.add(t.localId)) return
        scope.launch {
            readAhead(transcript)
            val before = pages.pageLock.withLock { Triple(history, pages.rowsLoaded, hasOlder).also { applyLatest(transcript, TRANSCRIPT_WINDOW) } }
            // A long task can push its own question out of the fetched window: page back to find it.
            var tries = 0
            while (inHistory.turnOf(s) == null && hasOlder && tries++ < MAX_RECOVERY_PAGES) { if (!loadOlderNow(TRANSCRIPT_WINDOW)) break }
            if (inHistory.turnOf(s) == null) {
                inHistory.hasQuestion(s)?.let { agentHas[t.localId] = it }
                // Couldn't find it (offline, or an enormous task): keep the old history and show the live turn,
                // so nothing is shown twice. Reopening the chat reloads everything.
                pages.history = before.first; pages.rowsLoaded = before.second; pages.hasOlder = before.third; olderThanTasks = true
            }
            finishMerge(t, s)
            findLater(t)
        }
    }

    /**
     * The links and sources of the reply that just ended, read here and not by the frame it goes on in as a saved one. Before its [rows] join the history:
     * from then on until [finishMerge] no frame may be drawn.
     */
    private suspend fun readAhead(rows: List<MessageDto>) = withContext(Dispatchers.Default) {
        // The last one with an answer: a message that waited for this end may be the newest already.
        val questions = rows.indices.filter { rows[it].role == "user" }.takeLast(2)
        val turn = Transcript.turns(rows.drop(questions.firstOrNull() ?: 0)).lastOrNull { it.answer.isNotBlank() } ?: return@withContext
        sources.read(AnswerCards.read(turn.answer, graph.answerCards.value).words, turn.pages)
    }

    /** A card without a button: the history is read again, a few times; then when the agent or the app comes back. */
    private fun findLater(t: RunTracker) {
        if (hasNoButton(t)) scope.launch { for (gap in READ_AGAIN_MS) { delay(gap); if (!hasNoButton(t)) break; refreshLatest() } }
    }

    /** Returns false if the request failed. */
    @VisibleForTesting
    internal suspend fun loadOlderNow(limit: Int): Boolean = pages.loadOlderNow(limit, { sessionId?.let { sid -> graph.client(agentId)?.let { it to sid } } }, ::renameFirstTurn)

    /** Until its question is loaded, the first turn is named after its oldest row in [before]: with older rows, what was opened in it goes to its new name. */
    private fun renameFirstTurn(before: List<MessageDto>) {
        val hidden = hiddenRows
        val row = before.firstOrNull { !it.hidden && it.key !in hidden && (it.role == "user" || it.role == "assistant") }?.takeIf { it.role == "assistant" } ?: return
        val old = "a-${row.key}"
        if (!opened.knows(old)) return
        val new = Transcript.turns(visibleHistory.takeWhile { it.key != row.key } + row).lastOrNull()?.key?.takeIf { it != old } ?: return
        opened.renamed(old, new)
    }

    private fun finishMerge(t: RunTracker, s: RunUi) {
        val turnKey = inHistory.turnOf(s)
        if (turnKey != null) {
            keptHere.keepIfMissing(turnKey, s)
            val footer = footerOf(s)
            // #223: what was added to the task cuts it into several turns: how it ended is said at the last of them.
            val own = turnsNow().let { l -> l.dropWhile { it.key != turnKey }.let { it.take(1) + it.drop(1).takeWhile { t -> t.added } } }
            val whole = own.size == 1
            val end = own.last().key
            if (!whole) meta[turnKey] = TurnMeta(sentAtMs = s.sentAtMs)
            meta[end] = TurnMeta(
                footer = footer,
                error = s.error?.takeIf { it is RunError.Failed || it is RunError.RateLimited || it is RunError.Unfinished },
                stopped = s.outcome == RunPhase.Cancelled, restartedAfter = s.finishedSteps.takeIf { _ -> s.cutShort },
                workedMs = s.endedAtMs?.let { it - s.startedAtMs }.takeIf { whole },
                liveLog = if (whole) s.log else maxOf(s.log, own.flatMap { it.log }, compareBy { ownSteps(it).size }),
                part = !whole && own.any { it.log.isNotEmpty() },
                provider = ModelCatalog.wentWith(s, graph.models.options.value[agentId]),
                sentAtMs = s.sentAtMs.takeIf { whole }, repliedAtMs = s.repliedAtMs,
            )
            ReplyDetails.of(s, footer)?.let { d ->
                keepDetails(end, d)
                for (o in own.dropLast(1)) d.stepMs.filterKeys { id -> o.log.any { it.id == id } }.takeIf { it.isNotEmpty() }?.let { keepDetails(o.key, ReplyDetails(stepMs = it)) }
            }
            opened.merged(t.localId, own)
            sentAgain.merged(t.localId, end)
            if (s.outcome == RunPhase.Done) whoAnswered(end, s) else countSeen()
            tookOver[end] = t.localId
            if (whole) rowOf[end] = t.localId
            merged[t.localId] = true
            letGo(t)
        } else {
            merged[t.localId] = true // the question isn't in history: keep showing the overlay as the finished turn
            liveKept[t.localId] = true
        }
        if (s.pendingSteer != null || s.queuedIfOk) returned.read()
        added.settle()
    }
    /** What the owner has just seen here is no news, in the list either. */
    private fun countSeen() {
        val sid = sessionId ?: return
        val client = graph.client(agentId) ?: return
        graph.scope.launch { try { graph.seen(agentId, sid, client.getSession(sid).message_count) } catch (_: ApiException) { } }
    }

    /**
     * A finished run's footer, wherever its reply is shown. The run itself says who answered (Hermes's `runtime`, #15):
     * that decides. Only without it is the chat's record asked afterwards (whoAnswered).
     */
    fun footerOf(s: RunUi): Footer {
        val served = s.runtime?.model?.takeIf { it.isNotBlank() }
        val requested = asked(s)
        val other = served != null && requested != null && !sameModel(served, requested)
        return Footer(served ?: requested ?: choice.model, other, s.usage?.tokens, s.usage?.cost, answeredInstead = requested?.takeIf { other })
    }

    private fun keepDetails(turnKey: String, d: ReplyDetails) {
        details[turnKey] = d
        sessionId?.let { sid -> val a = agentId; graph.scope.launch(graph.cacheIo) { graph.cache.putDetails(a, sid, turnKey, d) } }
    }

    /** The model a run was meant to use: the one it named, or the agent's own. */
    private fun asked(s: RunUi): String? = (
        s.requestedModel?.takeIf { it.isNotBlank() } ?: s.runtime?.requested?.model?.takeIf { it.isNotBlank() } ?: graph.models.options.value[agentId]?.model
    )?.takeIf { it.isNotBlank() }

    /** Without the run's own word on it (an older Hermes), the chat's record says which model answered. */
    private fun whoAnswered(turnKey: String, s: RunUi) {
        val sid = sessionId ?: return
        val client = graph.client(agentId) ?: return
        graph.scope.launch { // the owner may leave at once: the count is still the one they saw
            val look = titleLooks.begin()
            val info = try { client.getSession(sid) } catch (_: ApiException) { return@launch }
            chat.recorded(info); learnTitle(info, look)
            graph.seen(agentId, sid, info.message_count) // its own task's rows are no news
            if (activeRun(graph.runs.trackers.value) != null) return@launch // it may be the next task's by now
            if (!s.runtime?.model.isNullOrBlank()) return@launch // the run said who answered
            val served = info.model?.takeIf { it.isNotBlank() } ?: return@launch
            val asked = asked(s) ?: return@launch
            if (sameModel(served, asked)) return@launch
            meta[turnKey]?.let { m -> meta[turnKey] = m.copy(footer = (m.footer ?: Footer(null, false, null, null)).copy(model = served, fallback = true, answeredInstead = asked)) }
            details[turnKey]?.let { keepDetails(turnKey, it.copy(model = served, fallback = true, asked = asked)) }
        }
    }

    val modelOptions get() = graph.models.options

    /** Text that has to be sent again by hand: in the box, unless something else is there. It stays in its bubble too. */
    fun keepInBox(text: String) { if (draft.isBlank()) draft = text }

    /** #108: "Continue from here" only words the follow-up, after anything typed already; the owner sends it (or doesn't). */
    fun continueFromHere() { if (CONTINUE !in draft) draft = Drafts.joined(draft, CONTINUE) }

    /** CMP-1: only words for the box, after anything typed already; the owner sends them (or doesn't). */
    fun askAgain() { if (ASK_AGAIN !in draft) draft = Drafts.joined(draft, ASK_AGAIN) }

    /** DEC-8: the task "Continue from here" was tapped on, until the agent says how it ended. */
    var goingOn by mutableStateOf<String?>(null)
        private set
    /**
     * DEC-8: closes the task a restart stopped, then words the follow-up in the box; sends nothing. The agent had finished it after
     * all: its answer shows, and the box is left alone. [onBox]: the words are there.
     */
    fun goOnAfterRestart(t: RunTracker, onBox: () -> Unit) {
        if (goingOn != null) return
        goingOn = t.localId
        scope.launch {
            try {
                val name = agent?.name ?: "the agent"
                if (t.resolveUnknown() == RunTracker.Result.Failed) return@launch toaster.show("Couldn't reach $name. Try again.")
                val ended = withTimeoutOrNull(RESTART_ENDS_MS) { t.state.first { it.outcome != null } }
                if (ended == null) toaster.show("The task isn't closed yet. Try again.") // it was reached: only its end isn't in
                else if (ended.cutShort) { continueFromHere(); onBox() }
            } finally { goingOn = null }
        }
    }
    /** #55: [quote] of the agent's words at the start of the box, framed as Hermes frames a reply; what's written stays after it. */
    fun askAbout(quote: String) { draft = ReplyQuote.withQuote(draft, quote) }

    /** "Didn't reach the agent in time": sent now. Then it's cleared everywhere. */
    fun sendUndelivered() { undoSend(); val t = undelivered ?: return; dispatch(t, From.Undelivered) } // #57: a waiting send is taken back first
    /** #108: the held follow-up: sent as a message now. */
    fun sendHeld() { undoSend(); val t = heldBack ?: return; dispatch(t, From.Held) }

    // ---- WRITE-9: removed, with Undo (docs/SENDING.md)

    /** The × on the queued chip: [shown] is what it showed, behind [t]. */
    fun removeQueued(t: RunTracker, shown: String) {
        val one = Removed(shown) { boxOf(t) }
        graph.scope.launch {
            when (t.clearQueue(shown)) {
                RunTracker.Cleared.Removed -> graph.removals.tell(listOf(one), toaster)
                RunTracker.Cleared.Taken -> toaster.show(if (t.state.value.let { it.queuedIfOk && !it.clean }) KEPT_BELOW else ALREADY_SENT)
                RunTracker.Cleared.Gone -> Unit
                RunTracker.Cleared.NotSaved -> toaster.show("Couldn't save. Try again.")
            }
        }
    }
    /** The box of [t]'s chat. A new chat's, until this screen has taken in its id: what is typed there moves along then. */
    private fun boxOf(t: RunTracker): String = t.state.value.let { s ->
        if (scope.isActive && sessionId == null && t.localId in myRuns) draftKey
        else s.sessionId?.let { chatKey(s.agentId, it) } ?: Drafts.newChat(s.agentId)
    }
    /** Set while the box is drawn: puts the cursor in it. */
    var toBox: (() -> Unit)? = null
    /** Removed words are back in this chat's box. False: it isn't seen (a sheet is over it, say), or it holds the answer to a question (they are in the message, not in that). */
    fun wordsBack(): Boolean { if (answering != null || covered) return false; return toBox?.invoke() != null }

    // ------------------------------------------------------------ sending (docs/SENDING.md)

    /** The chat's live run, including one still being accepted (no run id yet): further input waits for it. */
    fun activeRun(all: List<RunTracker>): RunTracker? =
        trackers(all).lastOrNull { it.state.value.outcome == null && !it.state.value.sendFailed }

    /** Where the words are until they belong to a message: [Nowhere], they are sent again and stay where they are shown. */
    private enum class From { Box, Undelivered, Held, Nowhere, /** A button of an answer card ([sendCard]): its words belong to no box, and go as a message of their own or not at all. */ Card }

    /** Where the words wait in storage until they are sent: none for the box (it is saved as the box). */
    private fun waiting(from: From, key: String, words: String): Waiting? = when (from) {
        From.Undelivered -> Waiting.Undelivered(key, words)
        From.Held -> Waiting.Held(key, words)
        else -> null
    }
    /**
     * The chat's task for a new message. What was queued goes on as the next task, which this screen may not have taken in yet: the chat has
     * one all the same, and never two side by side. One that is over counts while what waits behind it is still to go out, not if that will be kept back.
     */
    private fun current(): RunTracker? = (activeRun(graph.runs.trackers.value) ?: sessionId?.let { graph.runs.running(agentId, it) })
        ?.takeIf { t -> t.state.value.let { it.error !is RunError.Compressing && !(it.outcome != null && it.queuedIfOk && !it.clean) } }

    /** Composer send (§6.2, §7.7, §7.8). With undo send (#57), it waits first; see [hold]. [seen] (WRITE-2): what Send was drawn to do at the tap, whatever its task has come to since. */
    fun send(seen: SendPlan = plan()) {
        if (cardWait != null) return toaster.show(ONE_WAITS) // the box keeps its words
        if (holding != null) return
        // What can't go (nothing in it, a quote alone, something still being read) says so at once, not after the wait.
        if (agent?.undoSend != true || attaching > 0 || (ReplyQuote.split(draft).second.isBlank() && files.isEmpty()) || seen.goes == Goes.Now && tooLongToAdd(draft.trim())) return dispatch(draft, From.Box, seen)
        // The words stay the box's until the wait is over (SENDING.md: one owner): Undo, leaving the chat or a killed app leave
        // them there, unsent. Only the box as it was when Send was tapped goes; one that changed meanwhile isn't sent.
        deniedFollowUp = null // #153: the owner has said what to do next (Undo leaves the box as it was, without them)
        val was = Triple(agentId, draft, files) // the same box, also when a new chat gets its id meanwhile; another agent's is another one
        holding = graph.undoMs; plans.hold(seen)
        hold = scope.launch {
            // Real time (not the screen's frame clock): the same on a phone, and a test's clock can't skip it.
            val end = System.nanoTime() + graph.undoMs * 1_000_000
            while (true) {
                val left = (end - System.nanoTime()) / 1_000_000
                if (left <= 0) break
                holding = left
                withContext(Dispatchers.Default) { delay(minOf(left, 250)) }
            }
            val goes = plans.release() ?: seen
            holding = null; hold = null
            if (Triple(agentId, draft, files) == was) dispatch(draft, From.Box, goes) else toaster.show("Nothing was sent: the box changed meanwhile.")
        }.also { graph.drafts.leaving(it, { draftKey }, ::undoSend) }
    }
    /** #57: Send was tapped and it's waiting to go: how long is left (ms). Null: nothing is waiting. */
    var holding by mutableStateOf<Long?>(null)
        private set
    private var hold: Job? = null
    /** #57: the words stay in the box, unsent. (Leaving the chat ends the wait too: its scope goes; UndoSendTest.leavingTheChatLeavesItInTheBox.) */
    fun undoSend() { hold?.cancel(); hold = null; holding = null; plans.release(); undoCard() }

    // ---- a tapped button of an answer card (docs/SENDING.md). With the switch off [cardOpen] is null, and nothing here does anything.

    /** Waiting to go: the button's [words], for the card under [reply] in this chat. Nothing else holds them: gone with the screen, they were never sent. [seen]: some of its Undo is on screen. */
    class CardWait internal constructor(internal val agent: String, internal val chat: String, val reply: String, val words: String, internal val seen: () -> Boolean)
    var cardWait by mutableStateOf<CardWait?>(null)
        private set
    /** How long is left (ms). */
    var cardLeft by mutableStateOf(0L)
        private set
    private var cardHold: Job? = null
    private fun undoCard() { cardHold?.cancel(); cardHold = null; cardWait = null }

    /**
     * The newest reply, if it ends with a card whose buttons can be tapped now; else null. Only here is that decided: for what is drawn, for the
     * tap, all through the wait and once more under the lock the message starts under. [starting]: asked there, where [moving] is this message's own.
     */
    fun cardOpen(live: List<Pair<RunTracker, RunUi>>, turns: List<Turn>, starting: Boolean = false): String? =
        if (!graph.answerCards.value) null else replyAtRest(live, turns, starting) { !it.card?.buttons.isNullOrEmpty() }

    /** The newest reply, whole, in a chat where nothing runs, waits or asks, if it [offers] something; else null. For a card's buttons and for the suggestion alike. */
    private fun replyAtRest(live: List<Pair<RunTracker, RunUi>>, turns: List<Turn>, starting: Boolean, offers: (CardedReply) -> Boolean): String? {
        if (agent == null || moving && !starting) return null
        val sid = sessionId ?: return null
        // Working, waiting for an approval or an answer, being sent, with something queued; another screen's too, before this one has taken it in.
        if (activeRun(graph.runs.trackers.value) != null || graph.runs.running(agentId, sid) != null || graph.runs.forChat(agentId, sid).any { it.localId !in myRuns }) return null
        if (undelivered != null || heldBack != null || added.maybeAdded().isNotEmpty() || added.loose(live.map { it.second.localId }).isNotEmpty()) return null
        val last = live.lastOrNull()?.second
        val reply = if (last != null) last.takeIf { it.clean && it.prompts.isEmpty() && liveKept[it.localId] != true }?.finalText
            else turns.lastOrNull()?.takeIf { wholeAtRest(it) && offers(asRead(it.answer.trim())) && agentHasIt(it) }?.answer
        return reply?.trim()?.takeIf { it.isNotEmpty() && offers(asRead(it)) }
    }
    /** The agent's own finished reply, by a history that is up to date. */
    private fun wholeAtRest(t: Turn): Boolean = serverSynced && !showingSaved && t.endsWithAnswer && !t.cut && !t.goesOn && t.notice.isBlank() &&
        meta[t.key].let { it == null || it.error == null && !it.stopped && it.restartedAfter == null }
    /** #193: nothing in this chat runs, waits, asks, or came back unsent: the next chat to read may be offered under it. A send that can still be undone is no reason: leaving takes it back. */
    fun restsHere(live: List<Pair<RunTracker, RunUi>>): Boolean {
        val sid = sessionId ?: return false
        if (agent == null || moving || loadError != null || live.any { (_, s) -> s.outcome == null || s.sendFailed || s.prompts.isNotEmpty() } || graph.runs.running(agentId, sid) != null) return false
        if (missed.maybe) return false
        return undelivered == null && heldBack == null && ownWords.closedAnswers(emptyList()).isEmpty() && added.maybeAdded().isEmpty() && added.loose(live.map { it.second.localId }).isEmpty()
    }
    /** The agent has sent the chat's newest messages: this is its end. */
    val endHere: Boolean get() = serverSynced && !showingSaved && loadError == null
    /** The last one is remembered: it is asked again and again while one waits, and each time the chat is drawn. */
    private var lastRead: Pair<String, CardedReply>? = null
    private fun asRead(reply: String): CardedReply = lastRead?.takeIf { it.first == reply }?.second ?: AnswerCards.read(reply).also { lastRead = reply to it }
    /** The agent has this reply in its own history: one only the phone kept is an offer the agent knows nothing of. */
    private fun agentHasIt(t: Turn): Boolean {
        if (kept.isEmpty()) return true
        looked?.let { (turn, rows, has) -> if (turn === t && rows === history) return has } // the screen asks each time it is drawn, for the same turn
        return turnsNow().any { it.key == t.key && it.answer == t.answer }.also { looked = Triple(t, history, it) }
    }
    private var looked: Triple<Turn, List<MessageDto>, Boolean>? = null
    /** As it is at this moment (what is drawn can be a frame behind). */
    private fun cardOpen(starting: Boolean = false): String? = liveRuns(graph.runs.trackers.value).let { cardOpen(it, shownTurns(it), starting) }
    private fun stands(w: CardWait, starting: Boolean = false) = agentId == w.agent && sessionId == w.chat && cardOpen(starting) == w.reply

    /** A button of the card under [reply] was tapped: always 5 s to undo it, then its [words] go as an ordinary message, never into a task or behind one. The box isn't touched. [seen]: see [CardWait]. */
    fun sendCard(reply: String, words: String, seen: () -> Boolean) {
        if (cardWait != null || holding != null) return toaster.show(ONE_WAITS)
        if (cardOpen() != reply || words !in AnswerCards.read(reply).card?.buttons.orEmpty()) return
        val w = CardWait(agentId, sessionId ?: return, reply, words, seen)
        cardLeft = graph.undoMs; cardWait = w
        cardHold = scope.launch {
            val end = System.nanoTime() + graph.undoMs * 1_000_000 // real time, as in [send]
            var unseen = 0; var shown = false
            while (true) {
                if (!stands(w)) return@launch cardGone()
                // #57's rule: it goes only while its Undo can be seen. Looked at twice, as the button changes rows when a task joins the history; never sent on a look that missed it.
                if (w.seen()) { unseen = 0; shown = true } else if (++unseen > if (shown) 1 else 4) return@launch cardGone(CARD_UNSEEN) // (a slow phone may take a moment to draw it)
                val left = (end - System.nanoTime()) / 1_000_000
                if (left <= 0 && unseen == 0) break
                cardLeft = left.coerceAtLeast(0)
                withContext(Dispatchers.Default) { delay(left.coerceIn(50, 250)) }
            }
            val a = agent ?: return@launch cardGone()
            cardHold = null; cardWait = null
            deniedFollowUp = null
            startRun(a, words, From.Card, words, still = { stands(w, starting = true).also { if (it) sends++ } }) // counted (the chat goes to its end) only once it does go
        }
    }
    /**
     * 0.0.5: what the newest reply suggests to type next, while the box is an ordinary message's with nothing in it, nothing on its way into it and
     * nothing waiting to go; else null. Worked out from the chat each time, never stored: with the reply or the chat, it is gone.
     */
    fun suggestion(live: List<Pair<RunTracker, RunUi>>, turns: List<Turn>): String? {
        if (!graph.suggestNext.value || !graph.drafts.loaded || draft.isNotEmpty() || files.isNotEmpty() || attaching > 0 || holding != null || cardWait != null || answering != null || deniedFollowUp != null) return null
        return replyAtRest(live, turns, starting = false) { it.next != null }?.let { asRead(it).next }
    }
    /** Space, or a tap on its label: the suggestion that was shown becomes the box's words, if it still is one at this moment. Nothing is sent. False: nothing was done. */
    fun useSuggestion(shown: String): Boolean = (liveRuns(graph.runs.trackers.value).let { suggestion(it, shownTurns(it)) } == shown).also { if (it) draft = shown }

    /** What the button was under isn't the newest reply any more, or something else began: nothing goes. */
    fun cardGone(why: String = CARD_GONE) { if (cardWait != null) { undoCard(); toaster.show(why) } }

    /** [seen]: what Send was drawn to do with the box. Words from elsewhere go into the task that runs, if it can take them: the box's choice is never for them. */
    private fun dispatch(words: String, from: From, seen: SendPlan? = null, again: Again? = null) {
        val after = seen?.takeIf { it.ifOk }?.task // the one that has to succeed
        val with = if (from == From.Box) files else emptyList()
        // Also before the first one has arrived: the message never goes without what is on its way into it.
        if (from == From.Box && attaching > 0) { toaster.show("Still reading what you attached."); return }
        // #55: a quote ("Ask about this") alone isn't a message; with one, it stays framed at the start.
        val (quote, said) = ReplyQuote.split(words.trimStart())
        val body = said.trim().ifEmpty {
            if (with.isNotEmpty()) Parts.NO_WORDS else { if (quote != null) toaster.show("Add your question about it."); return }
        }.let { if (quote != null) ReplyQuote.withQuote(it, quote) else it }
        val a = agent ?: return
        if (from == From.Box && words == closing && with.isEmpty()) { // with something attached since, it isn't that message
            current()?.takeIf { it.state.value.lost }?.closeRestarted() // the app may have given up on that; does nothing while it is at it
            return toaster.show(SENDS_ONCE_CLOSED)
        }
        // The task of the message before it is listed only once that is saved: not seen, this would start a second one, in a new chat a second chat.
        if (moving) {
            // Send tapped again: the box as it is now. Anything else has to wait its turn, and says so.
            if (behind != null && !(from == From.Box && behindFrom == From.Box)) toaster.show("Still saving your last message. Please try again.")
            else { behind = { dispatch(words, from, seen, again) }; behindFrom = from }
            return
        }
        // DEC-10: while the task waits for an answer nothing is added to it, whoever sends it; nor does anything leave the box, whatever is chosen for it.
        if (from != From.Held && waitsFor() != null) return ownWords.sayAnswerFirst(from == From.Box)
        // #153 review: every send (the box, /retry, Send now) is the owner saying what to do next: the Deny's suggestions go.
        deniedFollowUp = null
        // #181: sending a new message cancels any pending automatic compression retry in this chat.
        shownTasks().filter { it.state.value.error is RunError.Compressing }.forEach { it.cancelRetry() }
        val live = current()
        // Into a task only if it is the one Send was drawn for; whatever has changed since, the words go after what runs. A held follow-up was for after its task too.
        val goes = seen ?: plans.planFor(live, null)
        val into = from != From.Held && goes.goes == Goes.Now && live != null && live === goes.task && live.state.value.let { it.outcome == null && !it.lost && plans.canAdd(it) }
        if (with.isNotEmpty()) {
            // A running task drops attachments without a word, and the queue carries words only.
            if (live != null) { toaster.explain(if (live.state.value.lost) ATTACHED_AFTER_RESTART else ATTACHED_WAITS); return }
            tooMuch(with)?.let { toaster.explain(it); return }
            val gone = with.filter { !graph.attached.has(it) } // not decrypting up to 10 pictures on the main thread at Send
            if (gone.isNotEmpty()) { gone.forEach { detach(it) }; toaster.explain("${gone.joinToString { it.name }}: no longer on the phone. Add it again."); return }
        }
        val tooLong = with.isEmpty() && into && tooLongToAdd(body)
        // Words in the box stay there for the owner to choose; "Send again" or undelivered words aren't in the box, so they go after it.
        if (tooLong && from == From.Box) { mode = ComposeMode.Queue; toaster.explain("Too long to add to the running task. Tap Send to send it when it's done."); return }
        // #108: the task it was to wait for has ended already (during the undo wait, or just before the tap): judged now. One whose
        // send failed never ran. One still checking its reply (an empty one fails it) is judged by its finish, under its lock.
        val was = after?.state?.value
        val judging = was != null && !was.sendFailed && was.error !is RunError.Compressing && (was.outcome == null || was.clean && !was.synced)
        if (was != null && !judging && !was.clean) { if (with.isEmpty()) keepBack(after!!, body, words, seen?.made) else toaster.explain(ATTACHED_WAITS); return }
        if (judging && with.isNotEmpty()) { toaster.explain(ATTACHED_WAITS); return } // the queue carries words only
        sends++
        when {
            judging && was?.outcome != null -> queueOrSend(after!!, a, body, from, words, ifOk = true, made = seen?.made)
            with.isNotEmpty() -> startRun(a, body, from, words, with, made = seen?.made)
            live == null -> startRun(a, body, from, words, again = again, made = seen?.made)
            // DEC-8: a restart stopped that task, so nothing can be added to it. It is closed, and this goes after it.
            live.state.value.lost -> { queueOrSend(live, a, body, from, words, ifOk = judging, again = again, made = seen?.made); live.closeRestarted() }
            into && !tooLong -> addTo(live, a, body, from, words, again)
            else -> queueOrSend(live, a, body, from, words, ifOk = judging, again = again, made = seen?.made)
        }
    }

    /**
     * Hermes cuts an addition longer than 65,536 characters without a word and answers as if it had it all
     * (tried on a real Hermes). Counted as Hermes (Python) counts: by code point, so an emoji is one.
     */
    private fun tooLongToAdd(body: String) = body.codePointCount(0, body.length) > 65_536

    /** Only the box the owner sent: typed, sent from another screen or something attached meanwhile (also if it is still being read), nothing happens. */
    private fun asItWas(from: From, words: String, with: List<Attached> = emptyList()): (ChatDraft) -> Boolean =
        { from != From.Box || (it.text == words && it.files == with && attaching == 0) }
    private fun taken(from: From): (ChatDraft) -> ChatDraft = { if (from == From.Box) it.copy(text = "", files = emptyList()) else it }
    /** The words went where they were sent, and what was chosen for them ([made], WRITE-2) with them. */
    private fun left(from: From, made: Later? = null) {
        if (made != null) plans.went(made)
        if (from == From.Undelivered) returned.undeliveredGone()
        if (from == From.Held) returned.heldGone()
    }
    private fun why(m: Drafts.Moved) = toaster.explain(if (m == Drafts.Moved.Changed) "Nothing was sent: the box changed meanwhile." else "Not sent: the phone couldn't save it. Nothing is lost.")
    /** Not moved: words from the box say why; words kept outside it that went or grew meanwhile (another screen, a double tap) show as they are now. */
    private fun notMoved(from: From, m: Drafts.Moved) = if (from == From.Box || m == Drafts.Moved.NotSaved) why(m) else returned.read()

    /** #108: "If it succeeds", and [after] didn't: the words leave the box for the kept-back card, in one write. */
    private fun keepBack(after: RunTracker, body: String, words: String, made: Later?) {
        val key = (sessionId ?: after.state.value.sessionId)?.let { chatKey(agentId, it) } ?: return toaster.show("Not sent: the task didn't succeed.")
        graph.scope.launch {
            val moved = graph.drafts.move(draftKey, hold = key to body, asItWas = asItWas(From.Box, words), change = taken(From.Box))
            if (moved == Drafts.Moved.Yes) { left(From.Box, made); returned.read() } else why(moved)
        }
    }

    /** To the running task: saved, posted once, and whatever isn't certain stays as "may have been added". Outlives this screen. */
    private fun addTo(live: RunTracker, a: AgentConfig, body: String, from: From, words: String, again: Again? = null) {
        again?.placing = true
        val s = live.state.value
        val key = (sessionId ?: s.sessionId)?.let { chatKey(agentId, it) } ?: draftKey
        val one = Addition(UUID.randomUUID().toString(), body, s.localId, s.userText, System.currentTimeMillis())
        graph.scope.launch {
            val (moved, r) = graph.drafts.add(key, one, waiting(from, key, words), asItWas(from, words), taken(from)) { live.steer(one, history.mapNotNull { it.numericId }.maxOrNull()) }
            again?.at(live.takeIf { moved == Drafts.Moved.Yes && r != Drafts.Added.No }) // unsure if it was added: not posted again either
            if (moved != Drafts.Moved.Yes) { notMoved(from, moved); return@launch }
            left(from)
            when (r) {
                Drafts.Added.Yes -> { toaster.show("Added to the current task"); added.settle() }
                Drafts.Added.No -> toaster.show("Not added. Your text is back in the box.")
                Drafts.Added.Back -> Unit // the card says it
                else -> graph.settleAddition(live.state.value) // it says so itself, in the chat; unless the task ended while this waited for its answer, and named the words
            }
        }
    }

    /** What was sent from the box and waits there until a task that is over has let go of its queue. */
    private var closing: String? = null

    /** Queue behind [live], or send now if it has already ended and taken its queue. One write either way. [ifOk] (#108): only if [live] finishes cleanly. */
    private fun queueOrSend(live: RunTracker, a: AgentConfig, body: String, from: From, words: String, ifOk: Boolean = false, again: Again? = null, made: Later? = null) {
        again?.placing = true
        modelChoice.keep()
        if (choiceKnown) {
            val c = sendChoice()
            graph.scope.launch { try { graph.store.updateAgent(a.id) { it.used(c) } } catch (_: IOException) { } }
        }
        val told = live.state.value.lost // SENDS_ONCE_CLOSED is said: "Keep this chat open". (Asked now: once that task has ended it isn't "lost" any more.)
        graph.scope.launch {
            var moved = Drafts.Moved.Yes
            // A new chat that gets its id while this waits for its turn has moved the box: then it is that one. "Changed" has written nothing.
            val write: suspend (RunTracker, String, Boolean) -> Boolean = { t, queued, o ->
                modelChoice.queueFor(t)
                do {
                    val key = draftKey
                    moved = graph.drafts.move(key, put = { graph.runs.record(t, queued, o) }, from = waiting(from, key, words), asItWas = asItWas(from, words), change = taken(from))
                } while (moved == Drafts.Moved.Changed && key != draftKey)
                moved == Drafts.Moved.Yes
            }
            var behind = live
            // Over, with something behind it that goes only if it succeeded: that isn't these words' rule. They wait until that has gone on or is kept back.
            val apart = !ifOk && live.state.value.let { (it.outcome != null || it.lost) && it.queued != null && it.queuedIfOk }
            if (apart) {
                if (told) toaster.show(SENDS_ONCE_CLOSED) // that can take as long as the agent is out of reach
                if (from == From.Box) closing = words
                try { live.state.first { it.outcome != null && (!it.clean || it.queued == null) } } finally { if (from == From.Box) closing = null }
            }
            var q = if (apart) RunTracker.Queued.Ended else live.queueWith(body, ifOk) { w, o -> write(live, w, o) }
            if (q == RunTracker.Queued.Ended) {
                // That run already ended: if it was to finish cleanly and didn't, the words are kept back instead.
                if (ifOk && !live.state.value.clean) return@launch keepBack(live, body, words, made)
                // If another task is running in this chat now, go after it instead.
                val sid = sessionId ?: live.state.value.sessionId
                fun following() = sid?.let { graph.runs.forChat(agentId, it) }.orEmpty().lastOrNull { it !== live && it.state.value.outcome == null && !it.state.value.sendFailed }
                // Its queue is just being handed over: the task that carries it is listed in a moment.
                // Left while it waited in the box ("Keep this chat open"): it stays there, and doesn't go behind that one either.
                fun stays() = apart && told && !scope.isActive
                val next = if (stays()) null else following() ?: if ((!apart || live.state.value.clean) && graph.runs.handedOn(live)) withTimeoutOrNull(5_000) { graph.runs.trackers.first { following() != null }; following() } else null
                if (next != null && !stays()) { behind = next; q = next.queueWith(body) { w, o -> write(next, w, o) } }
            }
            if (q != RunTracker.Queued.Ended || !scope.isActive || agent == null) again?.at(behind.takeIf { q == RunTracker.Queued.Yes }, queued = true)
            when (q) {
                RunTracker.Queued.Yes -> left(from, made)
                RunTracker.Queued.Failed -> notMoved(from, moved)
                RunTracker.Queued.Ended -> if (scope.isActive && agent != null) startRun(a, body, from, words, again = again, made = made) // else: nobody is here, and the words are where they were
            }
        }.also { job ->
            // This can wait as long as the agent is out of reach. It is nobody's message any more once the box is another one or this chat was left.
            if (from == From.Box) graph.drafts.leaving(job, { draftKey }, why = { if (live.state.value.let { it.lost && it.phase == RunPhase.Unknown } && !live.closes) NOT_GONE else GOES_ONCE_CLOSED }) { (scope.isActive || !told) && asItWas(from, words)(it) }
        }
    }

    fun startRun(a: AgentConfig, body: String) = startRun(a, body, From.Nowhere, body)

    /** The message is saved and the box emptied in one write, and only then does anything leave the phone. */
    private fun startRun(a: AgentConfig, body: String, from: From, words: String, with: List<Attached> = emptyList(), again: Again? = null, made: Later? = null,
                         /** Asked at the very last moment: no, and nothing is sent. */ still: () -> Boolean = { true }) {
        again?.placing = true
        val key = draftKey
        val deferredBoundary = when {
            sessionId == null -> DeferredRows.SESSION_START
            serverSynced && !showingSaved && liveKept.isEmpty() && shownTasks().none { !it.state.value.sendFailed && merged[it.localId] != true } ->
                history.lastOrNull()?.key ?: DeferredRows.SESSION_START
            else -> null
        }
        // #204: the chat's own model isn't known here yet: never another chat's. The task asks the agent for it, then goes.
        val asks = !choiceKnown && sessionId != null
        val sent = if (asks) modelChoice.knownChoice() else sendChoice()
        val t = graph.runs.prepare(a, sessionId, body, sent, with, boundary = deferredBoundary, asksModel = asks)
        if (asks) modelChoice.asksFor(t.localId)
        if (sessionId == null) modelChoice.planned = t.state.value.plannedSessionId
        modelChoice.keep()
        val boundary = history.lastOrNull()?.key
        val limit = quiet.limitNow(sendChoice().provider)
        val scope = graph.scope // what is sent is remembered also when the screen is left right after Send
        moving = true
        graph.scope.launch {
            var next: (() -> Unit)? = null
            var gone = false
            // One door for all of the app's sends, one at a time: two that waited for the same task to end would else both find nothing running, and work side by side.
            val now = graph.starting.withLock {
                if (!still()) { gone = true; moving = false; return@withLock null }
                current()?.let { moving = false; return@withLock it }
                val moved = try { graph.drafts.move(key, put = { graph.runs.record(t) }, from = waiting(from, key, words), asItWas = asItWas(from, words, with), change = taken(from)) } finally { moving = false; next = behind; behind = null }
                if (moved != Drafts.Moved.Yes) { again?.at(null); notMoved(from, moved); return@launch } // [next] isn't sent either: its words are in the box, after these
                left(from, made)
                inHistory.sentAfter(t.localId, boundary); if (!asks) quiet.sentUnder(t.localId, limit)
                take(t)
                graph.runs.begin(t)
                again?.at(t)
                null
            }
            if (gone) { next = behind; behind = null; toaster.show(CARD_GONE) }
            else if (now != null) { // another one runs by now: after it
                if (sessionId == null) modelChoice.planned = now.state.value.plannedSessionId
                next = behind; behind = null
                if (with.isEmpty()) { queueOrSend(now, a, body, from, words, again = again, made = made); if (now.state.value.lost) now.closeRestarted() } else toaster.explain(ATTACHED_WAITS)
            }
            next?.invoke()
        }.also { graph.drafts.leaving(it, { draftKey }) }
        scope.launch {
            try {
                graph.store.setLastAgent(a.id)
                graph.store.updateAgent(a.id) { it.copy(lastModel = sent.model ?: it.lastModel, lastProvider = if (sent.model == null) it.lastProvider else sent.provider).used(sent) } // never another model's provider
            } catch (_: IOException) { } // a full phone forgets what was chosen last, and nothing else
        }
    }

    /** "Ask {agent} instead": the question goes in this chat's own box. An older unsent one moves to the ordinary new chat, below what is there. */
    fun prefill(text: String) {
        if ((graph.drafts[draftKey].unsent || attaching > 0) && (draft != text || files.isNotEmpty() || attaching > 0)) {
            val there = graph.drafts[Drafts.newChat(agentId)].unsent
            graph.drafts.move(draftKey, Drafts.newChat(agentId))
            toaster.explain("What was in this box now waits in your next new chat with ${agent?.name ?: "the agent"}${if (there) ", below what was already there" else ""}.") // KEEP-3: never moved or joined in silence
        }
        draft = text
    }

    /** What ran (the row says; the call may be the `tool_call` bridge) and the whole row behind what [stepOutput] shows, for a patch's colours; none when only a shortened copy is there. */
    fun stepRow(t: LogItem.Tool): Pair<String, String>? =
        t.fullKey?.let { k -> history.firstOrNull { it.key == k } }?.takeIf { it.talaria_cut == null }?.let { (it.tool_name ?: t.tool) to it.text }

    /** Everything history holds for a step (a live step has only its short preview). */
    fun stepOutput(t: LogItem.Tool): Pair<String, Int?> {
        val m = t.fullKey?.let { k -> history.firstOrNull { it.key == k } } ?: return t.output to null
        return if (m.talaria_cut != null) m.text to m.talaria_cut else StepOutput.readable(m.text.trim()) to null
    }

    /** With what the chat shows, unless it may have arrived: then exactly as it was (docs/SENDING.md, rule 2). */
    fun retrySend(t: RunTracker) { if (t.state.value.sendFailed) modelChoice.retry(t) }

    /** A message that failed to send goes back into the box. Nothing is sent, and what is being typed stays. */
    fun takeBack(t: RunTracker) {
        if (!graph.runs.claimFailed(t)) return // just tapped "Try again", or tapped twice
        val st = t.state.value
        // Sent again from the box it is a new message: if the first one did arrive, the agent would do it twice.
        if (t.posted) toaster.explain("Your message is back in the box. It may have arrived after all. Check the chat before you send it again.")
        myRuns.remove(t.localId); held.remove(t.localId)
        val to = draftKey
        // In one write: dying in between leaves it in the one or in the other, never in both and never in neither.
        graph.scope.launch {
            var moved = Drafts.Moved.NotSaved
            t.removed { moved = graph.drafts.move(to, remove = graph.runs.records(t)) { it.copy(text = Drafts.joined(Drafts.joined(if (st.files.isEmpty()) st.userText else Parts.ownWords(st.userText), t.state.value.queued.orEmpty()), it.text), files = st.files + it.files) }; moved == Drafts.Moved.Yes }
            when (moved) {
                Drafts.Moved.Yes -> graph.runs.gone(t)
                Drafts.Moved.Changed -> graph.runs.discard(t) // the chat or the agent has gone, and it with them
                Drafts.Moved.NotSaved -> { graph.runs.relist(t); take(t); toaster.explain("The phone couldn't save that. The message is where it was.") }
            }
        }
    }

    enum class TakenBack { Yes, AlreadySent, Held, NotSaved }

    /**
     * 1.10.0: "Take back and edit" on the queued chip. The queued words leave the task and join the box (after what is
     * typed there) in one write, as when a chat is archived: it is never both sent and in the box. If the task has already
     * handed them over, they went as a message and nothing changes.
     */
    suspend fun takeQueuedBack(t: RunTracker): TakenBack {
        // The box is worked out under the task's lock, from its chat: a new chat that got its id meanwhile has moved its box there.
        val words = t.withdrawQueue { w ->
            val key = t.state.value.sessionId?.let { chatKey(agentId, it) } ?: draftKey
            graph.drafts.move(key, put = { graph.runs.record(t, null) }) { it.copy(text = Drafts.joined(it.text, w)) } == Drafts.Moved.Yes
        }
        val s = t.state.value
        return when {
            words != null -> TakenBack.Yes
            s.queued == null && s.queuedIfOk && s.outcome != null && !s.clean -> TakenBack.Held
            s.queued == null -> TakenBack.AlreadySent
            else -> TakenBack.NotSaved
        }
    }

    private val sentAgain = SentAgain(graph.runs::handedOn)
    /**
     * "Send again" under a reply, and `/retry`: while a task runs this goes after it (or into it), like a typed message. [turn] is the one it is
     * tapped under: its words go once until it is known what became of them (SEND-13), however far apart the taps are.
     */
    fun resend(text: String, turn: String? = null) {
        if (turn != null && sentAgain.onItsWay(turn)) { toaster.show("Already sent, or waiting to be sent."); return }
        if (moving) { toaster.show("Still saving your last message. Please try again."); return }
        undoSend() // #57: a waiting send is taken back first, so this one can't change where it would go
        dispatch(text, From.Nowhere, again = turn?.let { t -> sentAgain.start(t, text) })
    }

    /** The phone no longer has what was attached to it: the words go in the box, below what is there (once, however often it is tapped), and the owner decides. */
    fun resendWithout(text: String) {
        undoSend()
        val words = Parts.ownWords(text)
        val (quote, said) = ReplyQuote.split(words); val (quoted, there) = ReplyQuote.split(draft)
        val already = (quote == null || quoted?.contains(quote) == true) && ("\n\n" + there.trim()).endsWith("\n\n" + said.trim())
        if (!already) draft = Drafts.joined(draft, words)
        toaster.explain("What you attached isn't included any more. Add it again if it's needed, then send.")
    }
    /** What the owner asked last, by the history: not Hermes's own rows, nor what was added to a task. */
    private fun lastAsked(): Turn? = turnsNow().lastOrNull { it.userText != null && !it.machine && !it.added }
    fun lastHadFiles(): Boolean = shownTasks().lastOrNull()?.let { it.state.value.files.isNotEmpty() }
        ?: lastAsked().let { it != null && (it.userImages > 0 || it.userFiles.isNotEmpty()) }

    /** Hermes sends a chat's newest pictures again with every message: a provider that refuses one refuses the next message too. */
    fun picturesAbout(): Boolean = shownTasks().any { r -> r.state.value.files.any { it.kind == Attached.Kind.Picture } } ||
        built.of(visibleHistory).takeLast(12).any { it.userImages > 0 }

    /** The turn [lastUserText] is from. */
    fun lastTurn(): String? = shownTasks().lastOrNull()?.localId ?: lastAsked()?.key

    /** Empty when it was only attachments ([lastHadFiles]). */
    fun lastUserText(): String? =
        (shownTasks().lastOrNull()?.state?.value?.userText ?: lastAsked()?.userText)?.let { if (lastHadFiles()) Parts.ownWords(it) else it }

    /** WRITE-12: surely nothing to send again: a new chat, or one whose whole history is in, as the agent has it now, without a message of the owner's. Not sure is no. */
    fun nothingToRetry(): Boolean = isNew || serverSynced && !refreshing && loadError == null && !showingSaved && !hasOlder && !compactedOffered && lastUserText() == null

    // ------------------------------------------------------------ a new chat's agent, and the title

    /** A prefilled new chat ("Ask {agent} instead") that was left unsent shows up in the next ordinary one, if that is empty. */
    private fun adoptLeftover() = graph.drafts.moveIfEmpty(Drafts.newChat(agentId, prefilled = true), Drafts.newChat(agentId))

    /** New chat: agent and model are free until the first send (§7.2). */
    fun pickAgent(id: String) {
        undoSend() // #57: it was waiting to go to the agent it was sent to, not this one
        if (!isNew || id == agentId) return
        // What is attached belongs to this agent's box: there it stays, and there it goes from.
        if (files.isNotEmpty() || attaching > 0) { toaster.show("Take off what you attached to choose another agent."); return }
        val typed = draftKey
        chat.agentId = id
        if (!prefilled) adoptLeftover()
        graph.drafts.moveIfEmpty(typed, draftKey) // each agent keeps its own text; only text with nowhere to clash moves along
        modelChoice.anotherAgent()
        scope.launch { graph.models.load(id) }
    }

    private fun updateSession(s: SessionDto) { titleLooks.edited(); chat.session = s.keepingPreview(session) }
    private val titleLooks = TitleLooks()

    /**
     * The chat's title as Hermes has it now: one it gave a new chat, a rename or a title cleared somewhere else. Whether this
     * look may set it is [TitleLooks]'s to say (the newest look, and none from before an edit here).
     */
    private fun learnTitle(info: SessionDto, look: TitleLooks.Look) {
        val s = session
        if (s != null && info.id != s.id) return
        if (!titleLooks.mayTake(look)) return
        chat.session = if (s == null) info else if (info.title != s.title) s.copy(title = info.title) else s
    }

    /** The first words of this chat, for "Use my first message as the title": Hermes's listing, else its first row when all of it is loaded. */
    fun firstWords(): String? = session?.rawPreview?.takeIf { it.isNotBlank() && !JobWords.instructed(it) }
        ?: if (hasOlder) null else Transcript.turns(history).firstOrNull { !it.machine && it.userText != null }?.userText

    fun close() {
        graph.runs.hide(this) // only this screen's own mark
        otherScreens().forEach { it.keptHere.settle() } // a copy that stayed for this one
        // Finished runs nobody merged (screen left early) are released; live ones keep running. Another screen
        // that shows the same chat holds on to them itself.
        // Failed sends stay (with "Tap to retry") until retried or discarded.
        shownTasks().filter { it.state.value.synced }.forEach { graph.runs.release(it) }
        held.clear()
    }

    // Last: opening may already show and merge tasks, which needs everything above.
    init {
        scope.launch { graph.sessionEdits.collect { (a, s) -> if (a == agentId && s.id == sessionId) updateSession(s) } }
        if (session == null && !prefilled) adoptLeftover()
        // A first message that couldn't be sent has no chat yet: this is where it can be seen, tried again or taken back.
        if (session == null && !prefilled) graph.runs.trackers.value.filter { noChatYet(it) }.forEach { take(it) }
        session?.let { open(it) }
        scope.launch { graph.runs.states.collect { onRunStates() } }
        scope.launch { graph.drafts.loaded(); ownWords.lookAtPrompts() }
        // Again at once if the agent gets another address while the chat is open: what the bar and the picker say is from its list.
        scope.launch { graph.agents.map { l -> l.firstOrNull { it.id == this@ChatModel.agentId }?.baseUrl }.distinctUntilChanged().collect { graph.models.load(this@ChatModel.agentId) } }
    }

    companion object {
        /** One model, whichever provider is written in front of it (or none): the same one "Answered by" would name. */
        fun sameModel(a: String, b: String) = a.substringAfterLast('/') == b.substringAfterLast('/')
        const val PAGE = 30
        const val TRANSCRIPT_WINDOW = 100
        const val MAX_RECOVERY_PAGES = 10
        private val READ_AGAIN_MS = listOf(5_000L, 15_000L, 30_000L, 60_000L, 120_000L)
        const val ATTACHED_WAITS = "What you attached can be sent when the task has finished. Take it off to add only your words, or to have them sent when it's done."
        const val ATTACHED_AFTER_RESTART = "Tap Continue from here first. Then what you attached can be sent."
        /** CMP-1. */
        const val ASK_AGAIN = "A command you asked me to approve timed out while I was away. If it's still needed, ask me again now."
        private const val RESTART_ENDS_MS = 15_000L
        const val ALREADY_SENT = "It had already been sent."
        const val KEPT_BELOW = "Not sent, kept below: the task didn't succeed."
        /** One message waits for its Undo at a time: the box's, or a card's button. */
        const val ONE_WAITS = "A message is about to go. Undo it first."
        const val CARD_GONE = "Nothing was sent: the chat has moved on."
        const val CARD_UNSEEN = "Not sent: Undo was out of sight."
        const val GOES_ONCE_CLOSED = "Your message goes once the last task is closed. To attach something now, empty the box."
        /** The app has given up on closing the task it waits for. */
        const val NOT_GONE = "Your message hasn't gone yet. Tap Send again, or empty the box."
        const val SENDS_ONCE_CLOSED = "Sends once the last task is closed. Keep this chat open."
        /** #108: what "Continue from here" puts in the box. The agent checks its own work first: a step may have half happened. */
        const val CONTINUE = "Please continue from where you stopped. First check what you already completed, then finish the rest of the task."
    }
}
